package app.orchard.tv.camera

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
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
    private var liveLabel: TextView? = null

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

        val radius = dp(context, 16).toFloat()
        val popup = PopupLayout(context).apply {
            // Transparent behind the children so the translucent glass footer can pick up a little
            // of the app underneath; the video and the footer draw the card itself.
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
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

        // Apple TV style: a compact 16:9 picture with a light footer bar and an orange LIVE
        // badge. The default 320 dp picture is about a third of the 960 dp canvas; small and
        // large step down and up from there.
        val pictureWidth = when (request.optString("size", "medium")) {
            "small" -> dp(context, 240)
            "large" -> dp(context, 400)
            else -> dp(context, 320)
        }
        val pictureHeight = pictureWidth * 9 / 16
        val footerHeight = dp(context, 52)
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        popup.addView(column, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        val videoBox = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
        // The popup shows the camera's SD stream (848×480), decoded in software so an alert never
        // takes a hardware decoder away from a video app that is playing. TextureView lets the
        // picture and footer share one rounded card.
        val picture = TextureView(context).apply {
            // Only the top corners belong to the picture; extend the rounded rect below the view
            // so the bottom corners land on the footer instead of cutting the video's bottom edge.
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height + footerHeight, radius)
                }
            }
        }
        videoBox.addView(picture, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        val live = TextView(context).apply {
            text = context.getString(R.string.cam_popup_live)
            setTextColor(Color.WHITE)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(context, 9), dp(context, 3), dp(context, 9), dp(context, 3))
            background = GradientDrawable().apply {
                setColor(Color.rgb(255, 149, 0))
                cornerRadius = dp(context, 12).toFloat()
            }
            visibility = View.GONE
        }
        videoBox.addView(live, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, dp(context, 10), dp(context, 10))
        })

        val status = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(0xCC000000.toInt())
                cornerRadius = dp(context, 14).toFloat()
            }
            setPadding(dp(context, 14), dp(context, 7), dp(context, 14), dp(context, 7))
            text = context.getString(R.string.cam_popup_connecting)
        }
        videoBox.addView(status, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        column.addView(videoBox, LinearLayout.LayoutParams(pictureWidth, pictureHeight))

        // Plain translucent dark glass: this TV reports Blur supported on device: false, so the
        // footer has no blur, sheen or rim; it lets the app underneath show through at 25%.
        val footer = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                setColor(0xC0202022.toInt())
                cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, radius, radius, radius, radius)
            }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 12), 0, dp(context, 12), 0)
        }
        val icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_cam_popup)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(context, 6), dp(context, 6), dp(context, 6), dp(context, 6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x3DFFFFFF)
            }
        }
        row.addView(icon, LinearLayout.LayoutParams(dp(context, 28), dp(context, 28)))
        val event = eventText(context, request.optString("kind"))
        val cameraName = camera.name.ifBlank { camera.did }
        val title = TextView(context).apply {
            text = if (event.isEmpty()) cameraName else "$cameraName · $event"
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val hint = TextView(context).apply {
            text = context.getString(R.string.cam_popup_hint)
            setTextColor(0xCCEBEBF5.toInt())
            textSize = 11.5f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(hint)
        }
        row.addView(textColumn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(context, 10)
        })
        footer.addView(row, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        column.addView(footer, LinearLayout.LayoutParams(pictureWidth, footerHeight))

        eventLabel = title
        statusLabel = status
        liveLabel = live

        val lp = WindowManager.LayoutParams(
            pictureWidth, pictureHeight + footerHeight,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = when (request.optString("corner")) {
                "bottom_start" -> Gravity.BOTTOM or Gravity.START
                "top_end" -> Gravity.TOP or Gravity.END
                "top_start" -> Gravity.TOP or Gravity.START
                else -> Gravity.BOTTOM or Gravity.END
            }
            x = dp(context, 28)
            y = if (gravity and Gravity.TOP != 0) dp(context, 36) else dp(context, 28)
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
            live.visibility = View.VISIBLE
        } else {
            val liveStream = LiveStream(
                camera = camera,
                auth = auth,
                quality = "sd",
                onState = { state ->
                    main.post { showState(context, state) }
                },
                onVideoSize = { _, _ -> },
                onAudioUnsupported = {},
                preferSoftwareDecoder = true,
            )
            stream = liveStream
            liveStream.setListening(request.optBoolean("sound", false))
            var surface: Surface? = null
            fun attachSurface() {
                val texture = picture.surfaceTexture ?: return
                if (surface == null) surface = Surface(texture)
                liveStream.setSurface(surface)
            }
            picture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) { attachSurface() }
                override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}
                override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                    liveStream.setSurface(null)
                    surface?.release()
                    surface = null
                    return true
                }
                override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
            }
            if (picture.isAvailable) attachSurface()

            if (MiHomeSession.isRestored()) {
                liveStream.start()
            } else {
                // The Go bridge's account registry is per process; restore it before opening a stream.
                thread(name = "camera-popup-restore", isDaemon = true) {
                    val result = runCatching { MiHomeSession.restore(context) }.getOrNull()
                    main.post {
                        if (root == null) return@post
                        if (result is MiHomeLoginResult.Success) liveStream.start()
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
        val live = liveLabel
        when (state) {
            is StreamState.Connecting -> {
                label.text = context.getString(R.string.cam_popup_connecting)
                label.visibility = View.VISIBLE
                live?.visibility = View.GONE
            }
            is StreamState.WaitingPicture -> {
                label.text = context.getString(R.string.cam_popup_connecting)
                label.visibility = View.VISIBLE
                live?.visibility = View.GONE
            }
            is StreamState.Streaming -> {
                label.visibility = View.GONE
                live?.visibility = View.VISIBLE
            }
            is StreamState.Retrying -> {
                label.text = context.getString(R.string.cam_popup_connecting)
                label.visibility = View.VISIBLE
                live?.visibility = View.GONE
            }
            is StreamState.Failed -> {
                label.text = context.getString(R.string.cam_popup_failed)
                label.visibility = View.VISIBLE
                live?.visibility = View.GONE
            }
        }
    }

    private fun eventText(context: Context, key: String): String = when (CameraEventKind.of(key)) {
        CameraEventKind.BabyCry -> context.getString(R.string.cam_event_baby_cry)
        CameraEventKind.Motion -> context.getString(R.string.cam_event_motion)
        CameraEventKind.Person -> context.getString(R.string.cam_event_person)
        CameraEventKind.LoudSound -> context.getString(R.string.cam_event_loud)
        CameraEventKind.Pet -> context.getString(R.string.cam_event_pet)
        CameraEventKind.Doorbell -> context.getString(R.string.cam_event_doorbell)
        CameraEventKind.SomeoneAtDoor -> context.getString(R.string.cam_event_at_door)
        CameraEventKind.SomeonePassedBy -> context.getString(R.string.cam_event_passed_by)
        CameraEventKind.Tamper -> context.getString(R.string.cam_event_tamper)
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
        liveLabel = null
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
