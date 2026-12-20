package app.orchard.tv.camera.engine

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.orchard.tv.BuildConfig
import app.orchard.tv.R
import app.orchard.tv.camera.CameraAlertConfig
import app.orchard.tv.camera.CameraAlertPrefs
import app.orchard.tv.camera.CameraDevice
import app.orchard.tv.camera.CameraModelSpec
import app.orchard.tv.camera.CameraModels
import app.orchard.tv.camera.MiHomeAuth
import app.orchard.tv.camera.MiHomeAuthStore
import app.orchard.tv.camera.MiHomeLoginResult
import app.orchard.tv.camera.MiHomeSession
import kotlin.concurrent.thread

/** Full-screen live view with the controls a TV remote needs: sound, quality, PTZ and retry. */
class CameraStreamActivity : Activity(), SurfaceHolder.Callback {
    private var stream: LiveStream? = null
    private var surface: SurfaceView? = null
    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    /** One overlay holding the gradient scrim and every control, so they hide together. */
    private lateinit var hud: FrameLayout
    private lateinit var ptzGroup: LinearLayout
    private lateinit var errorCard: LinearLayout
    private lateinit var errorTitle: TextView
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var errorText: TextView
    private lateinit var soundButton: ImageButton
    private lateinit var qualityButton: TextView
    private lateinit var decodeButton: TextView
    private lateinit var gridButton: View
    private var qualityMenu: LinearLayout? = null
    private var qualityMenuOpen = false
    private var fake = false
    private var cameraModel = ""
    private var cameraName = ""
    private var quality = "auto"
    private var decodeSoftware = true
    /** Height of the picture actually decoded; 0 until the first frame after a restart. */
    private var actualHeight = 0
    /** Decoded pictures per second from the decoder's one-second window. */
    private var fps = 0
    private var currentState: StreamState? = null
    private var listening = false
    private var motorised = false
    private var controlsVisible = true
    private var streaming = false
    private var streamToken = 0
    private val hide = Runnable { if (streaming) hideControls() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        // Debug UI harness: draw the player chrome without a Mi Home session or a real stream.
        fake = BuildConfig.DEBUG && intent.getBooleanExtra("fake", false)
        val did = intent.getStringExtra("did").orEmpty()
        val camera = if (fake) {
            CameraDevice(
                did.ifBlank { "fake-preview" },
                intent.getStringExtra("name") ?: "客厅 C700",
                intent.getStringExtra("model") ?: "chuangmi.camera.81ac1",
            )
        } else {
            CameraAlertConfig.cameras(this).firstOrNull { it.did == did }
        }
        val stored = if (fake) MiHomeAuth("fake", "cn", "fake") else MiHomeAuthStore.load(this)
        if (camera == null || stored == null) {
            Log.w(TAG, "missing camera or Mi Home session (did=$did)")
            finish()
            return
        }
        if (!fake) CameraAlertPrefs.setLastCamera(this, camera.did)
        cameraModel = camera.model
        cameraName = camera.name.ifBlank { camera.did }
        motorised = CameraModels.motorised(camera.model) ||
            CameraModelSpec.cached(this, camera.model) == true
        decodeSoftware = if (fake) true else CameraAlertPrefs.fullscreenSoftware(this)
        // Default is Auto: it asks for the clearest stream the chosen decoder keeps up with.
        val requested = intent.getStringExtra("quality") ?: CameraAlertPrefs.quality(this)
        quality = if (requested == "auto" || CameraModels.qualityOption(camera.model, requested) != null) {
            requested
        } else {
            "auto"
        }
        listening = CameraAlertPrefs.sound(this)
        if (!fake) {
            val restored = MiHomeSession.restore(this)
            if (restored is MiHomeLoginResult.Failure) {
                Log.w(TAG, "Mi Home session rejected: ${restored.message}")
                finish()
                return
            }
        }
        CameraStreamContext.set(this)

        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            // The controls take focus; the picture itself must not swallow the arrow keys.
            isFocusable = false
        }
        // A SurfaceView: software decoding never takes the TV's single main display path, and the
        // video layer then goes to a hardware plane instead of being drawn through the window's
        // GPU on every frame.
        surface = SurfaceView(this).apply { holder.addCallback(this@CameraStreamActivity) }
        root.addView(surface, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        buildHud()
        buildQualityMenu()
        buildErrorCard()
        setContentView(root)
        qualityButton.post { runCatching { qualityButton.requestFocus() } }
        currentState = StreamState.Connecting
        if (fake) {
            actualHeight = 1080
            fps = 20
            currentState = StreamState.Streaming
            updateButtons()
            updateSubtitle()
        }
        showControls()
        // A model not in CameraModels: ask the public MIoT spec for ptz-camera and add the
        // hint/buttons when it answers. The stream is already running meanwhile.
        if (!motorised && !fake) {
            CameraModelSpec.probe(this, cameraModel) { ptz -> if (ptz) enablePtz() }
        }
    }

    /** The picture runs to the screen edge; the system clock would sit on the camera's timestamp. */
    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    /** Whole HUD: one bottom scrim, name/status at left, PTZ at center, controls at right. */
    private fun buildHud() {
        hud = FrameLayout(this)
        hud.addView(HudScrim(this), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(180), Gravity.BOTTOM))

        val nameColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
        }
        title = TextView(this).apply {
            text = cameraName
            setTextColor(Color.WHITE)
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            maxWidth = dp(300)
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        subtitle = TextView(this).apply {
            setTextColor(0xCCEBEBF5.toInt())
            textSize = 13f
            maxLines = 1
            maxWidth = dp(300)
            ellipsize = android.text.TextUtils.TruncateAt.END
            text = getString(R.string.cam_popup_connecting)
        }
        nameColumn.addView(title)
        nameColumn.addView(subtitle)
        hud.addView(nameColumn, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(dp(32), 0, 0, dp(22))
        })

        ptzGroup = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        if (motorised) addPtzButtons()
        hud.addView(ptzGroup, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            setMargins(0, 0, 0, dp(22))
        })

        qualityButton = hudTextButton("").apply { setOnClickListener { openQualityMenu() } }
        decodeButton = hudTextButton("").apply { setOnClickListener { toggleDecoder() } }
        soundButton = ImageButton(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            isFocusable = true
            isFocusableInTouchMode = true
            background = hudBackground()
            setOnClickListener { toggleSound() }
            setOnFocusChangeListener { v, focused -> (v as ImageButton).setColorFilter(if (focused) Color.BLACK else Color.WHITE) }
        }
        gridButton = GridButton(this)
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        right.addView(qualityButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)))
        right.addView(decodeButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginStart = dp(6) })
        right.addView(soundButton, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(6) })
        right.addView(gridButton, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(6) })
        hud.addView(right, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, dp(28), dp(22))
        })

        root.addView(hud, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        updateButtons()
        updateSubtitle()
    }

    /** A text control without a resting plate; focus is the app's usual white pill, dark text. */
    private fun hudTextButton(label: String): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 15f
        gravity = Gravity.CENTER
        includeFontPadding = false
        isFocusable = true
        isFocusableInTouchMode = true
        setPadding(dp(14), 0, dp(14), 0)
        background = hudBackground()
        setOnFocusChangeListener { v, focused -> (v as TextView).setTextColor(if (focused) Color.BLACK else Color.WHITE) }
    }

    private fun hudBackground(): StateListDrawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), pill(Color.WHITE, 22))
        addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
    }

    private fun addPtzButtons() {
        if (ptzGroup.childCount > 0) return
        listOf("left" to "←", "up" to "↑", "down" to "↓", "right" to "→").forEach { (direction, arrow) ->
            val button = hudTextButton(arrow).apply {
                textSize = 20f
                setPadding(0, 0, 0, 0)
                setOnClickListener { stream?.step(direction) }
            }
            ptzGroup.addView(button, LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                if (ptzGroup.childCount > 0) marginStart = dp(6)
            })
        }
    }

    private fun enablePtz() {
        if (motorised || isFinishing || isDestroyed) return
        motorised = true
        addPtzButtons()
        showControls()
    }

    /** Black gradient behind the HUD, gone with it when the controls hide. */
    private inner class HudScrim(context: android.content.Context) : View(context) {
        private val paint = Paint()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            if (w <= 0 || h <= 0) return
            paint.shader = LinearGradient(
                0f, h.toFloat(), 0f, 0f,
                intArrayOf(0xCC000000.toInt(), 0x99000000.toInt(), 0x40000000, 0x00000000),
                floatArrayOf(0f, 0.35f, 0.72f, 1f),
                Shader.TileMode.CLAMP,
            )
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }
    }

    private fun buildErrorCard() {
        errorCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = pill(0xE6000000.toInt(), 18)
            setPadding(dp(28), dp(22), dp(28), dp(22))
            visibility = View.GONE
        }
        errorTitle = TextView(this).apply {
            text = getString(R.string.cam_popup_failed)
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
        }
        errorCard.addView(errorTitle)
        errorText = TextView(this).apply {
            setTextColor(0xFFB8BCC6.toInt())
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(14))
        }
        errorCard.addView(errorText)
        errorCard.addView(PillButton(getString(R.string.cam_retry)).apply {
            setOnClickListener { retry() }
        })
        root.addView(errorCard, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    private fun createStream() {
        if (fake) return
        val camera = CameraAlertConfig.cameras(this).firstOrNull { it.did == intent.getStringExtra("did") } ?: return
        val auth = MiHomeAuthStore.load(this) ?: return
        val token = ++streamToken
        stream?.stop()
        actualHeight = 0
        fps = 0
        streaming = false
        currentState = StreamState.Connecting
        updateButtons()
        updateSubtitle()
        val option = if (quality == "auto") {
            CameraModels.autoQuality(camera.model, decodeSoftware)
        } else {
            CameraModels.qualityOption(camera.model, quality)
                ?: CameraModels.autoQuality(camera.model, decodeSoftware)
        }
        val live = LiveStream(
            camera = camera,
            auth = auth,
            quality = option.request,
            onState = { state -> runOnUiThread { if (token == streamToken) render(state) } },
            onVideoSize = { _, height ->
                runOnUiThread {
                    if (token == streamToken) {
                        actualHeight = height
                        updateButtons()
                    }
                }
            },
            onAudioUnsupported = {
                if (token == streamToken) {
                    listening = false
                    CameraAlertPrefs.setSound(this, false)
                    runOnUiThread { if (token == streamToken) updateButtons() }
                }
            },
            preferSoftwareDecoder = decodeSoftware,
            maxAttempts = if (CameraModels.battery(camera.model)) 1 else Int.MAX_VALUE,
            onFps = { value ->
                runOnUiThread {
                    if (token == streamToken && currentState is StreamState.Streaming) {
                        fps = value
                        updateSubtitle()
                    }
                }
            },
        )
        stream = live
        live.setSurface(surface?.holder?.surface)
        live.setListening(listening)
        live.start()
    }

    private fun render(state: StreamState) {
        currentState = state
        when (state) {
            is StreamState.Connecting -> {
                streaming = false
                fps = 0
                errorCard.visibility = View.GONE
            }
            is StreamState.WaitingPicture -> {
                streaming = false
                fps = 0
                errorCard.visibility = View.GONE
            }
            is StreamState.Streaming -> {
                streaming = true
                errorCard.visibility = View.GONE
                scheduleHide()
            }
            is StreamState.Retrying -> {
                streaming = false
                fps = 0
            }
            is StreamState.Failed -> {
                streaming = false
                fps = 0
                val battery = CameraModels.battery(cameraModel)
                errorTitle.text = getString(if (battery) R.string.cam_offline else R.string.cam_popup_failed)
                errorText.text = if (battery) getString(R.string.cam_offline_hint) else state.message
                errorCard.visibility = View.VISIBLE
                showControls()
            }
        }
        updateSubtitle()
    }

    private fun toggleSound() {
        listening = !listening
        CameraAlertPrefs.setSound(this, listening)
        stream?.setListening(listening)
        updateButtons()
        scheduleHide()
    }

    private fun toggleDecoder() {
        decodeSoftware = !decodeSoftware
        if (!fake) CameraAlertPrefs.setFullscreenSoftware(this, decodeSoftware)
        updateButtons()
        if (fake) return
        restartStream()
        scheduleHide()
    }

    private fun qualityButtonLabel(): String {
        if (actualHeight > 0) return getString(R.string.cam_quality_p, actualHeight)
        if (quality != "auto") {
            val option = CameraModels.qualityOption(cameraModel, quality)
            if (option != null) return getString(R.string.cam_quality_p, option.height)
        }
        return getString(R.string.cam_quality_auto)
    }

    private fun updateButtons() {
        soundButton.setImageResource(if (listening) R.drawable.ic_cam_sound_on else R.drawable.ic_cam_sound_off)
        soundButton.contentDescription = getString(if (listening) R.string.cam_sound_on else R.string.cam_sound_off)
        qualityButton.text = qualityButtonLabel()
        decodeButton.text = getString(if (decodeSoftware) R.string.cam_decode_software else R.string.cam_decode_hardware)
    }

    private fun updateSubtitle() {
        if (!::subtitle.isInitialized) return
        subtitle.text = when (val state = currentState) {
            is StreamState.Streaming -> if (fps > 0) {
                getString(R.string.cam_stream_fps, getString(R.string.cam_stream_streaming), fps)
            } else {
                getString(R.string.cam_stream_streaming)
            }
            is StreamState.WaitingPicture -> getString(R.string.cam_popup_waiting)
            is StreamState.Retrying -> getString(R.string.cam_popup_retrying, state.seconds)
            is StreamState.Failed -> getString(
                if (CameraModels.battery(cameraModel)) R.string.cam_offline else R.string.cam_popup_failed,
            )
            is StreamState.Connecting, null -> getString(R.string.cam_popup_connecting)
        }
    }

    private fun restartStream() {
        if (fake) {
            updateButtons()
            return
        }
        actualHeight = 0
        fps = 0
        streaming = false
        currentState = StreamState.Connecting
        updateButtons()
        updateSubtitle()
        val old = stream
        stream = null
        if (old != null) thread(name = "camera-restart", isDaemon = true) { old.stop() }
        createStream()
    }

    /** The quality list opens upwards above its button; Back closes it without leaving the player. */
    private fun buildQualityMenu() {
        qualityMenu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pill(0xF214161C.toInt(), 16).apply { setStroke(dp(1), 0x4DFFFFFF.toInt()) }
            setPadding(dp(6), dp(6), dp(6), dp(6))
            visibility = View.GONE
        }
        root.addView(qualityMenu, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
    }

    private fun openQualityMenu() {
        val menu = qualityMenu ?: return
        if (qualityMenuOpen) {
            closeQualityMenu()
            return
        }
        menu.removeAllViews()
        val entries = mutableListOf("auto" to getString(R.string.cam_quality_auto))
        CameraModels.qualityOptions(cameraModel).forEach { option ->
            entries += option.id to "${option.width}×${option.height}"
        }
        var selectedRow: TextView? = null
        entries.forEach { (id, label) ->
            val selected = id == quality
            val row = TextView(this).apply {
                text = (if (selected) "✓ " else "  ") + label
                textSize = 16f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(11), dp(22), dp(11))
                isFocusable = true
                isFocusableInTouchMode = true
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), pill(Color.WHITE, 12))
                    addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = dp(12).toFloat() })
                }
                setOnFocusChangeListener { v, focused -> (v as TextView).setTextColor(if (focused) Color.BLACK else Color.WHITE) }
                setOnClickListener { chooseQuality(id) }
            }
            menu.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            if (selected) selectedRow = row
        }
        menu.visibility = View.VISIBLE
        qualityMenuOpen = true
        main.removeCallbacks(hide)
        menu.measure(
            View.MeasureSpec.makeMeasureSpec((root.width - dp(32)).coerceAtLeast(0), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val buttonLoc = IntArray(2)
        val rootLoc = IntArray(2)
        qualityButton.getLocationInWindow(buttonLoc)
        root.getLocationInWindow(rootLoc)
        val menuWidth = menu.measuredWidth
        val menuHeight = menu.measuredHeight
        val lp = menu.layoutParams as FrameLayout.LayoutParams
        lp.width = menuWidth
        lp.height = menuHeight
        lp.leftMargin = (buttonLoc[0] - rootLoc[0] + (qualityButton.width - menuWidth) / 2)
            .coerceIn(dp(12), (root.width - menuWidth - dp(12)).coerceAtLeast(dp(12)))
        lp.topMargin = (buttonLoc[1] - rootLoc[1] - menuHeight - dp(10)).coerceAtLeast(dp(12))
        menu.layoutParams = lp
        menu.requestLayout()
        val target = selectedRow ?: menu.getChildAt(0)
        target?.requestFocus()
        root.post { runCatching { target?.requestFocus() } }
    }

    private fun closeQualityMenu(focusButton: Boolean = true) {
        if (!qualityMenuOpen) return
        qualityMenuOpen = false
        qualityMenu?.visibility = View.GONE
        if (focusButton && controlsVisible) {
            qualityButton.requestFocus()
            scheduleHide()
        }
    }

    private fun chooseQuality(id: String) {
        closeQualityMenu()
        if (quality == id) return
        quality = id
        CameraAlertPrefs.setQuality(this, id)
        restartStream()
    }

    private fun retry() {
        if (fake) {
            errorCard.visibility = View.GONE
            showControls()
            return
        }
        errorCard.visibility = View.GONE
        restartStream()
    }

    private fun showControls() {
        controlsVisible = true
        hud.visibility = View.VISIBLE
        hud.animate().cancel()
        hud.animate().alpha(1f).setDuration(120).start()
        scheduleHide()
    }

    private fun hideControls() {
        if (!controlsVisible) return
        main.removeCallbacks(hide)
        closeQualityMenu(focusButton = false)
        controlsVisible = false
        root.clearFocus()
        hud.animate().cancel()
        hud.animate().alpha(0f).setDuration(120).withEndAction {
            if (!controlsVisible) {
                hud.visibility = View.INVISIBLE
                root.clearFocus()
            }
        }.start()
    }

    private fun scheduleHide() {
        main.removeCallbacks(hide)
        if (streaming && controlsVisible && !qualityMenuOpen && errorCard.visibility != View.VISIBLE) {
            main.postDelayed(hide, 5000)
        }
    }

    private fun goToGrid() {
        // Grid always means the camera wall. Opened from a popup the player is its own task over
        // another app, so put the grid under it before finishing; Back from the grid then still
        // returns to the app that was underneath.
        if (isTaskRoot) startActivity(Intent(this, CameraHomeActivity::class.java))
        finish()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                // Back closes the quality list, then hides the HUD, then returns to whatever was
                // underneath the player (the grid or the app behind a popup).
                when {
                    qualityMenuOpen -> closeQualityMenu()
                    controlsVisible -> hideControls()
                    else -> finish()
                }
                return true
            }
            if (qualityMenuOpen) {
                // Keep the quality list modal: arrows move inside it and left/right do nothing, so
                // focus cannot slip onto the controls underneath and toggle something by accident.
                val rows = qualityMenu?.let { menu -> (0 until menu.childCount).map { menu.getChildAt(it) } }.orEmpty()
                val at = rows.indexOf(currentFocus)
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> rows.getOrNull((at - 1).coerceAtLeast(0))?.requestFocus()
                    KeyEvent.KEYCODE_DPAD_DOWN -> rows.getOrNull((if (at < 0) 0 else at + 1).coerceAtMost(rows.lastIndex))?.requestFocus()
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        (rows.getOrNull(at) ?: rows.firstOrNull())?.performClick()
                        if (at < 0) rows.firstOrNull()?.requestFocus()
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {}
                    else -> return super.dispatchKeyEvent(event)
                }
                return true
            }
            if (!controlsVisible) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        showControls()
                        qualityButton.requestFocus()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (motorised) { stream?.step("left"); return true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> if (motorised) { stream?.step("right"); return true }
                    KeyEvent.KEYCODE_DPAD_UP -> if (motorised) { stream?.step("up"); return true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> if (motorised) { stream?.step("down"); return true }
                }
            } else if (!qualityMenuOpen) {
                scheduleHide()
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (fake) return
        if (stream == null) createStream() else stream?.setSurface(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stream?.setSurface(null)
    }

    override fun onPause() {
        main.removeCallbacks(hide)
        stream?.stop()
        stream = null
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        if (controlsVisible) qualityButton.post { runCatching { qualityButton.requestFocus() } } else root.clearFocus()
        if (!fake && stream == null && surface?.holder?.surface?.isValid == true) createStream()
    }

    override fun onDestroy() {
        main.removeCallbacks(hide)
        closeQualityMenu(focusButton = false)
        stream?.stop()
        stream = null
        super.onDestroy()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun pill(color: Int, radius: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun PillButton(label: String, compact: Boolean = false): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 15f
        gravity = Gravity.CENTER
        isFocusable = true
        isFocusableInTouchMode = true
        setPadding(dp(if (compact) 14 else 20), dp(9), dp(if (compact) 14 else 20), dp(9))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), pill(Color.WHITE, 22).apply { setStroke(dp(1), Color.WHITE) })
            addState(intArrayOf(), pill(0x99000000.toInt(), 22).apply { setStroke(dp(1), 0x4DFFFFFF.toInt()) })
        }
        setOnFocusChangeListener { view, focused -> (view as TextView).setTextColor(if (focused) Color.BLACK else Color.WHITE) }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8); marginEnd = dp(8)
        }
        layoutParams = lp
    }


    /** The four-square shortcut back to the camera wall; no resting plate, white pill when focused. */
    private inner class GridButton(context: android.content.Context) : FrameLayout(context) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        init {
            isFocusable = true
            isFocusableInTouchMode = true
            setWillNotDraw(false)
            contentDescription = getString(R.string.cam_grid)
            background = hudBackground()
            setOnClickListener { goToGrid() }
            setOnFocusChangeListener { view, focused -> (view as GridButton).invalidate() }
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            ink.color = if (isFocused) Color.BLACK else Color.WHITE
            // Small enough to read as an icon beside the pills, not as four tiles of its own.
            val s = dp(18).toFloat()
            val gap = dp(3).toFloat()
            val cell = (s - gap) / 2f
            val left = (width - s) / 2f
            val top = (height - s) / 2f
            val r = cell * 0.28f
            canvas.drawRoundRect(left, top, left + cell, top + cell, r, r, ink)
            canvas.drawRoundRect(left + cell + gap, top, left + s, top + cell, r, r, ink)
            canvas.drawRoundRect(left, top + cell + gap, left + cell, top + s, r, r, ink)
            canvas.drawRoundRect(left + cell + gap, top + cell + gap, left + s, top + s, r, r, ink)
        }
    }

    private companion object {
        const val TAG = "CameraStream"
    }
}
