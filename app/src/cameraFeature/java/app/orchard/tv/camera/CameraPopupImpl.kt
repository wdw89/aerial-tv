package app.orchard.tv.camera

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.orchard.tv.BuildConfig
import app.orchard.tv.R
import app.orchard.tv.camera.MiHomeAuth
import app.orchard.tv.camera.MiHomeLoginResult
import app.orchard.tv.camera.MiHomeSession
import app.orchard.tv.camera.engine.CameraStreamContext
import app.orchard.tv.camera.engine.LiveStream
import app.orchard.tv.camera.engine.StreamState
import kotlin.concurrent.thread
import org.json.JSONObject

/**
 * The small live camera window over the current app. One instance at a time: a newer event
 * replaces the current one, and dismiss/timeout releases the camera session and the decoder.
 */
object CameraPopupImpl {
    private val main = Handler(Looper.getMainLooper())
    private var window: WindowManager? = null
    private var root: PopupLayout? = null
    private var stream: LiveStream? = null
    private var autoHide: Runnable? = null
    private var fakePopup = false
    private var cameraDid = ""
    private var eventLabel: TextView? = null
    private var statusLabel: TextView? = null

    @Synchronized
    @JvmStatic
    fun show(context: Context, requestJson: String): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        val request = runCatching { JSONObject(requestJson) }.getOrNull() ?: return false
        main.post { showOnMain(context.applicationContext, request) }
        return true
    }

    /** Debug UI harness: the real overlay window and key handling, without a Mi Home session. */
    @JvmStatic
    fun showFake(context: Context, requestJson: String): Boolean {
        if (!BuildConfig.DEBUG) return false
        val request = runCatching { JSONObject(requestJson) }.getOrNull() ?: return false
        main.post { showOnMain(context.applicationContext, request, fake = true) }
        return true
    }

    @Synchronized
    @JvmStatic
    fun dismiss() {
        main.post { remove() }
    }

    @Synchronized
    @JvmStatic
    fun isShowing(): Boolean = root != null

    private fun showOnMain(context: Context, request: JSONObject, fake: Boolean = false) {
        remove()
        val camera = CameraDevice(
            did = request.optString("did"),
            name = request.optString("name"),
            model = request.optString("model"),
            ip = request.optString("ip"),
            channel = request.optString("channel"),
        )
        val auth = if (fake) MiHomeAuth("fake", "cn", "fake") else MiHomeAuthStore.load(context)
        if (auth == null) return
        CameraStreamContext.set(context)
        val wm = context.getSystemService(WindowManager::class.java) ?: return
        window = wm

        val popup = PopupLayout(context).apply {
            background = GradientDrawable().apply {
                setColor(Color.rgb(12, 14, 18))
                cornerRadius = dp(context, 14).toFloat()
                setStroke(dp(context, 1), Color.rgb(70, 76, 88))
            }
            isFocusable = true
            isFocusableInTouchMode = true
            setOnKey { key ->
                when (key) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { openPlayer(); true }
                    KeyEvent.KEYCODE_BACK -> { remove(); true }
                    else -> false
                }
            }
        }

        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        popup.addView(column, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val picture = SurfaceView(context)
        column.addView(picture, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        // The picture stays the video, with the event as a title and the remote hint as a subtitle
        // in the panel underneath it, as in the PIP mock-up.
        val name = TextView(context).apply {
            setTextColor(Color.WHITE); textSize = 14f; setText(camera.name.ifEmpty { camera.did })
            setPadding(dp(context, 16), dp(context, 8), dp(context, 16), 0)
        }
        popup.addView(name, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        val text = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(12, 14, 18))
        }
        column.addView(text, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 82)))
        val event = TextView(context).apply {
            setTextColor(Color.WHITE); textSize = 22f
            setPadding(dp(context, 16), dp(context, 6), dp(context, 16), 0)
            setText(eventText(context, request.optString("kind")))
        }
        text.addView(event)
        val hint = TextView(context).apply {
            setTextColor(Color.rgb(180, 188, 200)); textSize = 13f
            setText(context.getString(R.string.cam_popup_hint))
            setPadding(dp(context, 16), dp(context, 2), dp(context, 16), dp(context, 8))
        }
        text.addView(hint)
        eventLabel = event
        statusLabel = TextView(context).apply {
            setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER
            setText(context.getString(R.string.cam_popup_connecting))
        }
        popup.addView(statusLabel, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        val size = request.optString("size", "medium")
        val widthDp = if (size == "small") 320 else if (size == "large") 640 else 480
        val heightDp = if (size == "small") 200 else if (size == "large") 400 else 300
        val lp = WindowManager.LayoutParams(
            dp(context, widthDp), dp(context, heightDp),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = when (request.optString("corner")) {
                "bottom_start" -> Gravity.BOTTOM or Gravity.START
                "top_end" -> Gravity.TOP or Gravity.END
                "top_start" -> Gravity.TOP or Gravity.START
                else -> Gravity.BOTTOM or Gravity.END
            }
            x = dp(context, 32)
            y = if (gravity and Gravity.TOP != 0) dp(context, 96) else dp(context, 32)
        }
        try {
            wm.addView(popup, lp)
        } catch (e: Exception) {
            return
        }
        root = popup
        cameraDid = camera.did
        fakePopup = fake
        popup.requestFocus()
        // Some TV window managers grant focus a frame after the overlay is added.
        popup.post { if (root === popup) popup.requestFocus() }

        if (fake) {
            statusLabel?.visibility = View.GONE
        } else {
            val live = LiveStream(
                camera = camera,
                auth = auth,
                quality = request.optString("quality", "auto"),
                onState = { state ->
                    main.post { showState(context, state) }
                },
                onVideoSize = { _, _ -> },
                onAudioUnsupported = {},
            )
            stream = live
            live.setListening(request.optBoolean("sound", false))
            picture.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) { live.setSurface(holder.surface) }
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
                override fun surfaceDestroyed(holder: SurfaceHolder) { live.setSurface(null) }
            })

            if (MiHomeSession.isRestored()) {
                live.start()
            } else {
                // The Go bridge's account registry is per process; restore it before opening a stream.
                thread(name = "camera-popup-restore", isDaemon = true) {
                    val result = runCatching { MiHomeSession.restore(context) }.getOrNull()
                    main.post {
                        if (root == null) return@post
                        if (result is MiHomeLoginResult.Success) live.start()
                        else statusLabel?.text = context.getString(R.string.cam_popup_failed)
                    }
                }
            }
        }

        val seconds = request.optInt("duration", 25).coerceIn(5, 120)
        autoHide = Runnable { remove() }.also { main.postDelayed(it, seconds * 1000L) }
    }

    private fun showState(context: Context, state: StreamState) {
        val label = statusLabel ?: return
        when (state) {
            is StreamState.Connecting -> label.text = context.getString(R.string.cam_popup_connecting)
            is StreamState.WaitingPicture -> label.text = context.getString(R.string.cam_popup_connecting)
            is StreamState.Streaming -> label.visibility = View.GONE
            is StreamState.Retrying -> label.text = context.getString(R.string.cam_popup_connecting)
            is StreamState.Failed -> label.text = context.getString(R.string.cam_popup_failed)
        }
    }

    private fun eventText(context: Context, key: String): String = when (CameraEventKind.of(key)) {
        CameraEventKind.BabyCry -> context.getString(R.string.cam_event_baby_cry)
        CameraEventKind.Motion -> context.getString(R.string.cam_event_motion)
        CameraEventKind.Person -> context.getString(R.string.cam_event_person)
        CameraEventKind.LoudSound -> context.getString(R.string.cam_event_loud)
        CameraEventKind.Pet -> context.getString(R.string.cam_event_pet)
        null -> key
    }

    /** OK leaves the glance card and opens the same full-screen player as the Cameras shortcut. */
    private fun openPlayer() {
        val context = root?.context ?: return
        val did = cameraDid
        remove()
        if (did.isEmpty()) return
        runCatching {
            context.startActivity(
                Intent()
                    .setClassName(context.packageName, "app.orchard.tv.camera.engine.CameraStreamActivity")
                    .putExtra("did", did)
                    .putExtra("fake", fakePopup)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
            )
        }
    }

    private fun remove() {
        autoHide?.let { main.removeCallbacks(it) }
        autoHide = null
        val old = stream
        stream = null
        // Take the overlay away before waiting for the camera worker, so Back feels immediate.
        root?.let { view -> runCatching { window?.removeView(view) } }
        root = null
        window = null
        cameraDid = ""
        fakePopup = false
        eventLabel = null
        statusLabel = null
        old?.stop()
    }

    private fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private class PopupLayout(context: Context) : FrameLayout(context) {
        private var onKey: ((Int) -> Boolean)? = null
        fun setOnKey(listener: (Int) -> Boolean) { onKey = listener }
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN && onKey?.invoke(event.keyCode) == true) return true
            return super.dispatchKeyEvent(event)
        }
    }
}
