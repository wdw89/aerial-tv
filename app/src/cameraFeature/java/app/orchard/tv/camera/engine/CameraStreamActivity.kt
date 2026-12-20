package app.orchard.tv.camera.engine

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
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
    private lateinit var topBar: LinearLayout
    private lateinit var nameColumn: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var ptzGroup: LinearLayout
    private var ptzHint: TextView? = null
    private lateinit var errorCard: LinearLayout
    private lateinit var errorTitle: TextView
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var errorText: TextView
    private lateinit var soundButton: ImageButton
    private lateinit var qualityButton: TextView
    private lateinit var backButton: View
    private var qualityMenu: LinearLayout? = null
    private var qualityMenuOpen = false
    private var fake = false
    private var cameraModel = ""
    private var cameraName = ""
    private var quality = "auto"
    private var decodeSoftware = true
    /** Resolution class of the picture actually decoded, 0 until first frame restarts the label. */
    private var actualQualityLabel = 0
    private var listening = false
    private var motorised = false
    private var controlsVisible = true
    private var streaming = false
    private var lastSize = ""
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
        root.addView(bottomScrim(), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(130), Gravity.BOTTOM))
        buildTopBar()
        buildBottomBar()
        buildQualityMenu()
        buildBackButton()
        buildErrorCard()
        setContentView(root)
        backButton.post { runCatching { backButton.requestFocus() } }
        if (fake) {
            status.text = getString(R.string.cam_live) + " · 1920×1080"
            actualQualityLabel = CameraModels.qualityLabelRes(1920, 1080)
            updateButtons()
        }
        showControls()
        // A model not in CameraModels: ask the public MIoT spec for ptz-camera and add the
        // hint/buttons when it answers. The stream is already running meanwhile.
        if (!motorised && !fake) {
            CameraModelSpec.probe(this, cameraModel) { ptz -> if (ptz) enablePtz() }
        }
    }

    private fun bottomScrim(): View = View(this).apply {
        background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xB3000000.toInt(), 0x00000000))
        isClickable = false
        isFocusable = false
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

    private fun buildTopBar() {
        // Top-left belongs to the camera's own timestamp, so the player's chrome sits top-right.
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        title = OutlinedText(this).apply {
            text = cameraName
            setTextColor(Color.WHITE)
            textSize = 18f
            maxLines = 1
            maxWidth = dp(420)
            gravity = Gravity.END
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        status = OutlinedText(this).apply {
            setTextColor(0xFFB8BCC6.toInt())
            textSize = 12f
            gravity = Gravity.END
            text = getString(R.string.cam_popup_connecting)
        }
        nameColumn.addView(title)
        nameColumn.addView(status)
        if (motorised) addPtzHint()
        topBar.addView(nameColumn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(topBar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            setMargins(0, dp(18), dp(20), 0)
        })
    }

    private fun buildBottomBar() {
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(12), dp(24), dp(24))
        }
        soundButton = ImageButton(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            isFocusable = true
            isFocusableInTouchMode = true
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), pill(Color.WHITE, 22))
                addState(intArrayOf(), pill(0x99000000.toInt(), 22).apply { setStroke(dp(1), 0x4DFFFFFF.toInt()) })
            }
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply {
                marginStart = dp(8); marginEnd = dp(8)
            }
            setOnClickListener { toggleSound() }
            setOnFocusChangeListener { v, focused -> (v as ImageButton).setColorFilter(if (focused) Color.BLACK else Color.WHITE) }
        }
        qualityButton = PillButton("").apply { setOnClickListener { openQualityMenu() } }
        bottomBar.addView(soundButton)
        bottomBar.addView(qualityButton)
        ptzGroup = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        bottomBar.addView(ptzGroup)
        if (motorised) addPtzButtons()
        updateButtons()
        root.addView(bottomBar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    }

    private fun addPtzHint() {
        if (ptzHint != null) return
        val hint = OutlinedText(this).apply {
            text = getString(R.string.cam_ptz_hint)
            setTextColor(0xFFB8BCC6.toInt())
            textSize = 11f
            gravity = Gravity.END
            setPadding(0, dp(2), 0, 0)
        }
        ptzHint = hint
        nameColumn.addView(hint)
    }

    private fun addPtzButtons() {
        if (ptzGroup.childCount > 0) return
        ptzGroup.addView(PillButton("←").apply { setOnClickListener { stream?.step("left") } })
        ptzGroup.addView(PillButton("↑").apply { setOnClickListener { stream?.step("up") } })
        ptzGroup.addView(PillButton("↓").apply { setOnClickListener { stream?.step("down") } })
        ptzGroup.addView(PillButton("→").apply { setOnClickListener { stream?.step("right") } })
    }

    private fun enablePtz() {
        if (motorised || isFinishing || isDestroyed) return
        motorised = true
        addPtzHint()
        addPtzButtons()
        showControls()
    }

    private fun buildBackButton() {
        // Bottom-left, next to the other controls; the top-left belongs to the camera timestamp.
        // A grid icon rather than an arrow: it says where it goes, and Back still works.
        backButton = GridButton(this)
        root.addView(backButton, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM or Gravity.START).apply {
            setMargins(dp(24), 0, 0, dp(24))
        })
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
        stream?.stop()
        val option = if (quality == "auto") {
            CameraModels.autoQuality(camera.model, decodeSoftware)
        } else {
            CameraModels.qualityOption(camera.model, quality)
                ?: CameraModels.autoQuality(camera.model, decodeSoftware)
        }
        actualQualityLabel = 0
        updateButtons()
        stream = LiveStream(
            camera = camera,
            auth = auth,
            quality = option.request,
            onState = { state -> runOnUiThread { render(state) } },
            onVideoSize = { w, h ->
                lastSize = "$w×$h"
                actualQualityLabel = CameraModels.qualityLabelRes(w, h)
                runOnUiThread {
                    if (streaming) status.text = getString(R.string.cam_live) + " · $lastSize"
                    updateButtons()
                }
            },
            onAudioUnsupported = {
                listening = false
                CameraAlertPrefs.setSound(this, false)
                runOnUiThread { updateButtons() }
            },
            preferSoftwareDecoder = decodeSoftware,
            maxAttempts = if (CameraModels.battery(camera.model)) 1 else Int.MAX_VALUE,
        ).also { live ->
            live.setSurface(surface?.holder?.surface)
            live.setListening(listening)
            live.start()
        }
    }

    private fun render(state: StreamState) {
        when (state) {
            is StreamState.Connecting -> {
                streaming = false
                status.text = getString(R.string.cam_popup_connecting)
                errorCard.visibility = View.GONE
            }
            is StreamState.WaitingPicture -> {
                streaming = false
                status.text = getString(R.string.cam_popup_waiting)
                errorCard.visibility = View.GONE
            }
            is StreamState.Streaming -> {
                streaming = true
                status.text = if (lastSize.isEmpty()) getString(R.string.cam_live) else getString(R.string.cam_live) + " · $lastSize"
                errorCard.visibility = View.GONE
                scheduleHide()
            }
            is StreamState.Retrying -> {
                streaming = false
                status.text = getString(R.string.cam_popup_retrying, state.seconds)
            }
            is StreamState.Failed -> {
                streaming = false
                val battery = CameraModels.battery(cameraModel)
                errorTitle.text = getString(if (battery) R.string.cam_offline else R.string.cam_popup_failed)
                status.text = getString(if (battery) R.string.cam_offline else R.string.cam_popup_failed)
                errorText.text = if (battery) getString(R.string.cam_offline_hint) else state.message
                errorCard.visibility = View.VISIBLE
                showControls()
            }
        }
    }

    private fun toggleSound() {
        listening = !listening
        CameraAlertPrefs.setSound(this, listening)
        stream?.setListening(listening)
        updateButtons()
        scheduleHide()
    }

    private fun selectionLabelRes(): Int {
        if (quality != "auto") {
            val option = CameraModels.qualityOption(cameraModel, quality)
            if (option != null) return CameraModels.qualityLabelRes(option.width, option.height)
        }
        return R.string.cam_quality_auto
    }

    private fun updateButtons() {
        soundButton.setImageResource(if (listening) R.drawable.ic_cam_sound_on else R.drawable.ic_cam_sound_off)
        soundButton.contentDescription = getString(if (listening) R.string.cam_sound_on else R.string.cam_sound_off)
        val label = actualQualityLabel.takeIf { it != 0 } ?: selectionLabelRes()
        qualityButton.text = getString(label)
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
            val label = getString(CameraModels.qualityLabelRes(option.width, option.height))
            entries += option.id to "$label  ${option.width}×${option.height}"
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
        actualQualityLabel = 0
        updateButtons()
        if (fake) return
        val old = stream
        stream = null
        thread(name = "camera-quality", isDaemon = true) { old?.stop() }
        createStream()
    }

    private fun retry() {
        if (fake) {
            errorCard.visibility = View.GONE
            showControls()
            return
        }
        errorCard.visibility = View.GONE
        val old = stream
        stream = null
        thread(name = "camera-retry", isDaemon = true) { old?.stop() }
        createStream()
    }

    private fun showControls() {
        controlsVisible = true
        topBar.visibility = View.VISIBLE
        bottomBar.visibility = View.VISIBLE
        backButton.visibility = View.VISIBLE
        topBar.animate().alpha(1f).setDuration(120).start()
        bottomBar.animate().alpha(1f).setDuration(120).start()
        backButton.animate().alpha(1f).setDuration(120).start()
        scheduleHide()
    }

    private fun hideControls() {
        if (!controlsVisible) return
        main.removeCallbacks(hide)
        closeQualityMenu(focusButton = false)
        controlsVisible = false
        topBar.animate().alpha(0f).setDuration(120).withEndAction { if (!controlsVisible) topBar.visibility = View.INVISIBLE }.start()
        bottomBar.animate().alpha(0f).setDuration(120).withEndAction { if (!controlsVisible) bottomBar.visibility = View.INVISIBLE }.start()
        backButton.animate().alpha(0f).setDuration(120).withEndAction { if (!controlsVisible) backButton.visibility = View.INVISIBLE }.start()
        root.clearFocus()
    }

    private fun scheduleHide() {
        main.removeCallbacks(hide)
        if (streaming && controlsVisible && !qualityMenuOpen && errorCard.visibility != View.VISIBLE) {
            main.postDelayed(hide, 5000)
        }
    }

    private fun exitToDesktop() {
        main.removeCallbacks(hide)
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(home) }
        finish()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                // Back hides the controls first; with nothing on screen it leaves for the desktop.
                when {
                    qualityMenuOpen -> closeQualityMenu()
                    controlsVisible -> hideControls()
                    else -> exitToDesktop()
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
                        soundButton.requestFocus()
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
        if (controlsVisible) backButton.post { runCatching { backButton.requestFocus() } } else root.clearFocus()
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

    /** White text with a black outline, readable over any camera picture without a back plate. */
    private inner class OutlinedText(context: android.content.Context) : TextView(context) {
        private val outline = 1.6f * resources.displayMetrics.density

        override fun onDraw(canvas: Canvas) {
            val p = paint
            val color = currentTextColor
            p.style = Paint.Style.STROKE
            p.strokeJoin = Paint.Join.ROUND
            p.strokeWidth = outline
            p.color = Color.BLACK
            super.onDraw(canvas)
            p.style = Paint.Style.FILL
            p.color = color
            super.onDraw(canvas)
        }
    }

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


    /** The four-square shortcut back to the camera wall, with a semi-transparent pill. */
    private inner class GridButton(context: android.content.Context) : FrameLayout(context) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        init {
            isFocusable = true
            isFocusableInTouchMode = true
            setWillNotDraw(false)
            contentDescription = getString(R.string.cam_grid)
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), pill(Color.WHITE, 22))
                addState(intArrayOf(), pill(0x99000000.toInt(), 22).apply { setStroke(dp(1), 0x4DFFFFFF.toInt()) })
            }
            setOnClickListener { finish() }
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
