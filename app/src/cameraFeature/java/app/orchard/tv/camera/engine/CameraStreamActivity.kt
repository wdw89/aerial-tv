package app.orchard.tv.camera.engine

import android.app.Activity
import android.graphics.Color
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
    private lateinit var soundButton: TextView
    private lateinit var qualityButton: TextView
    private lateinit var backButton: TextView
    private var fake = false
    private var cameraModel = ""
    private var cameraName = ""
    private var quality = "auto"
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
        quality = intent.getStringExtra("quality") ?: CameraAlertPrefs.quality(this)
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
            isFocusable = true
            isFocusableInTouchMode = true
        }
        surface = SurfaceView(this).apply { holder.addCallback(this@CameraStreamActivity) }
        root.addView(surface, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(bottomScrim(), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(130), Gravity.BOTTOM))
        buildTopBar()
        buildBottomBar()
        buildBackButton()
        buildErrorCard()
        setContentView(root)
        root.requestFocus()
        if (fake) {
            status.text = getString(R.string.cam_live) + " · 1920×1080"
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
            background = pill(0xB3000000.toInt(), 18)
            setPadding(dp(14), dp(8), dp(16), dp(9))
        }
        title = TextView(this).apply {
            text = cameraName
            setTextColor(Color.WHITE)
            textSize = 18f
            maxLines = 1
            maxWidth = dp(420)
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        status = TextView(this).apply {
            setTextColor(0xFFB8BCC6.toInt())
            textSize = 12f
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
        soundButton = PillButton("").apply { setOnClickListener { toggleSound() } }
        qualityButton = PillButton("").apply { setOnClickListener { cycleQuality() } }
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
        val hint = TextView(this).apply {
            text = getString(R.string.cam_ptz_hint)
            setTextColor(0xFFB8BCC6.toInt())
            textSize = 11f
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
        backButton = PillButton("←", compact = true).apply {
            contentDescription = getString(R.string.cam_back)
            setOnClickListener { finish() }
        }
        root.addView(backButton, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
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
        stream = LiveStream(
            camera = camera,
            auth = auth,
            quality = quality,
            onState = { state -> runOnUiThread { render(state) } },
            onVideoSize = { w, h ->
                lastSize = "$w×$h"
                runOnUiThread { if (streaming) status.text = getString(R.string.cam_live) + " · $lastSize" }
            },
            onAudioUnsupported = {
                listening = false
                CameraAlertPrefs.setSound(this, false)
                runOnUiThread { updateButtons() }
            },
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

    private fun cycleQuality() {
        quality = when (quality) {
            "auto" -> "hd"
            "hd" -> "sd"
            else -> "auto"
        }
        CameraAlertPrefs.setQuality(this, quality)
        updateButtons()
        if (fake) return
        val old = stream
        stream = null
        thread(name = "camera-quality", isDaemon = true) { old?.stop() }
        createStream()
    }

    private fun updateButtons() {
        soundButton.text = getString(if (listening) R.string.cam_sound_on else R.string.cam_sound_off)
        qualityButton.text = when (quality) {
            "hd" -> getString(R.string.cam_quality_hd)
            "sd" -> getString(R.string.cam_quality_sd)
            else -> getString(R.string.cam_quality_auto)
        }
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
        controlsVisible = false
        topBar.animate().alpha(0f).setDuration(120).withEndAction { if (!controlsVisible) topBar.visibility = View.INVISIBLE }.start()
        bottomBar.animate().alpha(0f).setDuration(120).withEndAction { if (!controlsVisible) bottomBar.visibility = View.INVISIBLE }.start()
        backButton.animate().alpha(0f).setDuration(120).withEndAction { if (!controlsVisible) backButton.visibility = View.INVISIBLE }.start()
        root.requestFocus()
    }

    private fun scheduleHide() {
        main.removeCallbacks(hide)
        if (streaming && errorCard.visibility != View.VISIBLE) main.postDelayed(hide, 5000)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                // Leave the player: from the grid this reveals the grid; from an alert popup the
                // player was started in its own task, so this returns to the app that was underneath.
                finish()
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
            } else {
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
        root.requestFocus()
        if (!fake && stream == null && surface?.holder?.surface?.isValid == true) createStream()
    }

    override fun onDestroy() {
        main.removeCallbacks(hide)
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
            addState(intArrayOf(), pill(0xB3000000.toInt(), 22).apply { setStroke(dp(1), 0x4DFFFFFF.toInt()) })
        }
        setOnFocusChangeListener { view, focused -> (view as TextView).setTextColor(if (focused) Color.BLACK else Color.WHITE) }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8); marginEnd = dp(8)
        }
        layoutParams = lp
    }

    private companion object {
        const val TAG = "CameraStream"
    }
}
