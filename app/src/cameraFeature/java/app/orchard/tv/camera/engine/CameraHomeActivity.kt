package app.orchard.tv.camera.engine

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.orchard.tv.BuildConfig
import app.orchard.tv.R
import app.orchard.tv.camera.CameraAlertConfig
import app.orchard.tv.camera.CameraAlertPrefs
import app.orchard.tv.camera.CameraDevice
import app.orchard.tv.camera.CameraModels
import app.orchard.tv.camera.MiHomeAuthStore
import app.orchard.tv.camera.MiHomeLoginResult
import app.orchard.tv.camera.MiHomeSession
import kotlin.concurrent.thread

/**
 * The built-in Cameras screen: a wall of live previews (two columns up to four cameras, three
 * above that), with the default camera first and focused. Selecting a preview opens the full-screen
 * player; Back returns here. Battery doorbells are shown as offline instead of being woken by the
 * grid, and an empty slot points to the phone page for adding cameras.
 */
class CameraHomeActivity : Activity() {
    private val cells = mutableListOf<CameraCell>()
    private var restored = false
    private var restoring = false
    private var visible = false
    private var openingDefault = false
    private var fake = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        CameraStreamContext.set(this)
        // Debug UI harness: three local cards without a Mi Home session or real streams.
        fake = BuildConfig.DEBUG && intent.getBooleanExtra("fake", false)
        val source = if (fake) fakeCameras() else CameraAlertConfig.cameras(this)
        val cameras = source.let { list ->
            val default = CameraAlertPrefs.defaultCamera(this)
            if (default.isNotEmpty() && list.any { it.did == default }) list.sortedBy { if (it.did == default) 0 else 1 } else list
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(13, 14, 18))
            setPadding(dp(28), dp(22), dp(28), dp(16))
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply {
            text = getString(R.string.cam_app_name)
            setTextColor(Color.WHITE)
            textSize = 28f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(this).apply {
            text = getString(R.string.cam_count, cameras.size)
            setTextColor(Color.rgb(150, 156, 168))
            textSize = 14f
        })
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(14) })

        if (cameras.isEmpty()) {
            root.addView(TextView(this).apply {
                text = getString(R.string.cam_no_cameras)
                setTextColor(Color.rgb(190, 196, 206))
                textSize = 16f
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            setContentView(root)
            return
        }

        // Two columns up to four cameras, then three; the cell size shrinks so whole rows fit.
        val columns = if (cameras.size <= 4) 2 else 3
        val rows = (cameras.size + columns - 1) / columns
        val side = dp(28)
        val gap = dp(12)
        val availableWidth = resources.displayMetrics.widthPixels - side * 2
        val availableHeight = resources.displayMetrics.heightPixels - side * 2 - dp(74)
        var cellWidth = (availableWidth - gap * (columns - 1)) / columns
        var cellHeight = cellWidth * 9 / 16
        val maxCellHeight = (availableHeight - gap * (rows - 1)) / rows
        if (maxCellHeight in 1 until cellHeight) {
            cellHeight = maxCellHeight
            cellWidth = cellHeight * 16 / 9
        }
        val grid = GridLayout(this).apply {
            columnCount = columns
            rowCount = rows
            alignmentMode = GridLayout.ALIGN_BOUNDS
            useDefaultMargins = false
        }
        fun tileParams(index: Int) = GridLayout.LayoutParams(
            GridLayout.spec(index / columns),
            GridLayout.spec(index % columns),
        ).apply {
            width = cellWidth
            height = cellHeight
            setGravity(Gravity.FILL)
            setMargins(gap / 2, gap / 2, gap / 2, gap / 2)
        }
        var hardwareTaken = false
        cameras.forEachIndexed { index, camera ->
            // The TV has very few hardware HEVC instances: give the first ordinary camera the
            // hardware decoder and keep every other preview on the software one.
            val software = CameraModels.prefersSoftware(camera.model) || hardwareTaken
            if (!software) hardwareTaken = true
            val cell = CameraCell(camera, software) { startActivity(Intent(this, CameraStreamActivity::class.java).putExtra("did", camera.did)) }
            cells += cell
            grid.addView(cell, tileParams(index))
        }
        if (cameras.size % columns != 0) {
            grid.addView(addTile(), tileParams(cameras.size))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(grid, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val scroll = android.widget.ScrollView(this).apply {
            isFillViewport = true
            addView(content, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        val defaultDid = CameraAlertPrefs.defaultCamera(this)
        val focusAt = cameras.indexOfFirst { it.did == defaultDid }.takeIf { it >= 0 } ?: 0
        grid.post { cells.getOrNull(focusAt)?.requestFocus() }
        if (!fake && savedInstanceState == null && defaultDid.isNotEmpty() && cameras.any { it.did == defaultDid }) {
            // As in the Mi Home viewer, the chosen camera opens by itself; Back reveals the grid.
            openingDefault = true
            startActivity(Intent(this, CameraStreamActivity::class.java).putExtra("did", defaultDid))
        }
    }

    override fun onResume() {
        super.onResume()
        visible = true
        if (openingDefault) {
            openingDefault = false
            return
        }
        if (fake) {
            startFake()
            return
        }
        startPreviews()
    }

    override fun onPause() {
        visible = false
        cells.forEach { it.stop() }
        super.onPause()
    }

    override fun onDestroy() {
        cells.forEach { it.stop() }
        super.onDestroy()
    }

    private fun startPreviews() {
        if (cells.isEmpty() || restoring) return
        val auth = MiHomeAuthStore.load(this)
        if (auth == null) {
            Log.w(TAG, "no Mi Home auth; asking the phone page to sign in")
            cells.forEach { it.status(getString(R.string.cam_no_cameras)) }
            return
        }
        if (restored || MiHomeSession.isRestored()) {
            restored = true
            startSelected(auth)
            return
        }
        restoring = true
        Log.i(TAG, "restoring the Mi Home session before previews")
        thread(name = "camera-home-restore", isDaemon = true) {
            val result = runCatching { MiHomeSession.restore(this) }.getOrNull()
            Log.i(TAG, "session restore: ${result?.javaClass?.simpleName}")
            runOnUiThread {
                restoring = false
                if (result is MiHomeLoginResult.Success) {
                    restored = true
                    startSelected(auth)
                } else {
                    cells.forEach { it.status(getString(R.string.cam_popup_failed)) }
                }
            }
        }
    }

    /**
     * Only one preview is live at a time: the camera last opened full screen (or the first
     * playable one). A second stream competes with other TV players, so the rest stay on a
     * still card until they are opened.
     */
    private fun fakeCameras(): List<CameraDevice> = listOf(
        CameraDevice("fake-c700", "客厅 C700", "chuangmi.camera.81ac1"),
        CameraDevice("fake-4c", "宝宝房 4C", "xiaomi.camera.c302"),
        CameraDevice("fake-doorbell", "门口门铃", "madv.cateye.mi3iot"),
    )

    private fun startFake() {
        if (!visible || cells.isEmpty()) return
        val last = CameraAlertPrefs.lastCamera(this)
        val playable = cells.filter { !it.battery }
        val target = playable.firstOrNull { it.did == last } ?: playable.firstOrNull() ?: cells.first()
        cells.forEach { if (it.did != target.did) it.standby() }
        target.requestFocus()
        target.fakeStart()
    }

    private fun startSelected(auth: app.orchard.tv.camera.MiHomeAuth) {
        if (!visible || cells.isEmpty()) return
        val last = CameraAlertPrefs.lastCamera(this)
        val playable = cells.filter { !it.battery }
        val target = playable.firstOrNull { it.did == last } ?: playable.firstOrNull() ?: cells.first()
        cells.forEach { cell ->
            if (cell.did != target.did) {
                cell.stop()
                cell.standby()
            }
        }
        target.requestFocus()
        target.start(auth)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    /** The empty slot in an odd grid: says where cameras are added, and stays out of focus order. */
    private fun addTile(): View = FrameLayout(this).apply {
        background = GradientDrawable().apply {
            setColor(Color.rgb(19, 20, 25))
            setStroke(dp(1), Color.rgb(52, 56, 66), dp(5).toFloat(), dp(5).toFloat())
            cornerRadius = dp(14).toFloat()
        }
        isFocusable = false
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        column.addView(TextView(context).apply {
            text = "+"
            setTextColor(Color.rgb(120, 126, 138))
            textSize = 32f
            gravity = Gravity.CENTER
        })
        column.addView(TextView(context).apply {
            text = getString(R.string.cam_add_hint)
            setTextColor(Color.rgb(120, 126, 138))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(4), dp(16), 0)
        })
        addView(column, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    private inner class CameraCell(
        private val camera: CameraDevice,
        private val software: Boolean,
        private val onOpen: () -> Unit,
    ) : FrameLayout(this@CameraHomeActivity) {
        private val picture = TextureView(context)
        private val corners = object : View(context) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

            override fun onDraw(canvas: Canvas) {
                // 3 dp of card padding sits between the 14 dp border and the picture.
                val radius = dp(11).toFloat()
                val width = width.toFloat()
                val height = height.toFloat()
                paint.color = if (this@CameraCell.isFocused) Color.rgb(44, 46, 58) else Color.rgb(26, 27, 33)
                fun corner(left: Float, top: Float, centerX: Float, centerY: Float) {
                    val mask = Path().apply {
                        addRect(left, top, left + radius, top + radius, Path.Direction.CW)
                        val inner = Path().apply {
                            addCircle(centerX, centerY, radius, Path.Direction.CW)
                        }
                        // Keep only the corner outside the quarter circle; a symmetric difference
                        // would also paint the circle's quarter that spills into the picture.
                        op(inner, Path.Op.DIFFERENCE)
                    }
                    canvas.drawPath(mask, paint)
                }
                corner(0f, 0f, radius, radius)
                corner(width - radius, 0f, width - radius, radius)
                corner(0f, height - radius, radius, height - radius)
                corner(width - radius, height - radius, width - radius, height - radius)
            }
        }
        private val label = TextView(context)
        private val state = TextView(context)
        private val center = TextView(context)
        private val dot = View(context)
        private var stream: LiveStream? = null
        private var surface: Surface? = null

        val did: String get() = camera.did
        val battery: Boolean get() = CameraModels.battery(camera.model)

        init {
            isFocusable = true
            isFocusableInTouchMode = true
            setPadding(dp(3), dp(3), dp(3), dp(3))
            setOnClickListener { onOpen() }
            contentDescription = camera.name
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                    setColor(Color.rgb(44, 46, 58)); setStroke(dp(3), Color.WHITE); cornerRadius = dp(14).toFloat()
                })
                addState(intArrayOf(), GradientDrawable().apply {
                    setColor(Color.rgb(26, 27, 33)); setStroke(dp(1), Color.rgb(62, 66, 76)); cornerRadius = dp(14).toFloat()
                })
            }
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(14).toFloat())
                }
            }
            picture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                    attachSurface()
                }
                override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}
                override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                    detachSurface()
                    return true
                }
                override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
            }
            addView(picture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(corners, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(View(context).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.BOTTOM_TOP,
                    intArrayOf(0x99000000.toInt(), 0x00000000),
                )
            }, LayoutParams(LayoutParams.MATCH_PARENT, dp(90), Gravity.BOTTOM))
            val nameRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = pill(0x99000000.toInt())
                setPadding(dp(10), dp(6), dp(12), dp(6))
            }
            dot.background = pill(Color.rgb(255, 179, 64), circle = true)
            nameRow.addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(7) })
            label.apply {
                text = camera.name.ifBlank { camera.did }
                setTextColor(Color.WHITE); textSize = 14f; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            nameRow.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(nameRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                setMargins(dp(10), 0, dp(10), dp(10))
            })
            state.apply {
                setTextColor(Color.WHITE); textSize = 12f
                text = getString(if (CameraModels.battery(camera.model)) R.string.cam_offline else R.string.cam_popup_connecting)
                background = pill(0x99000000.toInt())
                setPadding(dp(10), dp(5), dp(10), dp(5))
            }
            addView(state, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(dp(10), 0, dp(10), dp(10))
            })
            center.apply {
                setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER
                visibility = View.GONE
                setPadding(dp(16), 0, dp(16), 0)
            }
            addView(center, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }

        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            corners.invalidate()
        }

        private fun pill(color: Int, circle: Boolean = false): GradientDrawable = GradientDrawable().apply {
            setColor(color)
            cornerRadius = if (circle) dp(20).toFloat() else dp(20).toFloat()
        }

        private fun setStatus(text: String, color: Int) {
            state.text = text
            state.visibility = View.VISIBLE
            center.visibility = View.GONE
            dot.background = pill(color, circle = true)
        }

        private fun setMessage(text: String, color: Int) {
            state.visibility = View.GONE
            center.text = text
            center.visibility = View.VISIBLE
            dot.background = pill(color, circle = true)
        }

        fun status(text: String) = setStatus(text, Color.rgb(255, 69, 58))

        /** A still card for a camera whose stream is not running; OK opens it full screen. */
        fun standby() {
            if (battery) {
                setMessage(getString(R.string.cam_offline) + "\n" + getString(R.string.cam_offline_hint), Color.rgb(255, 69, 58))
            } else {
                setMessage(getString(R.string.cam_standby), Color.rgb(120, 126, 138))
            }
        }

        fun fakeStart() {
            if (!visible || stream != null) return
            setStatus(getString(R.string.cam_popup_connecting), Color.rgb(255, 179, 64))
            postDelayed({
                if (visible && stream == null) setMessage(getString(R.string.cam_popup_failed), Color.rgb(255, 69, 58))
            }, 3000)
        }

        fun start(auth: app.orchard.tv.camera.MiHomeAuth) {
            if (!visible || stream != null) return
            if (CameraModels.battery(camera.model)) {
                // A battery doorbell sleeps until someone rings it, so there is nothing to preview.
                setMessage(
                    getString(R.string.cam_offline) + "\n" + getString(R.string.cam_offline_hint),
                    Color.rgb(255, 69, 58),
                )
                return
            }
            Log.i(TAG, "preview ${camera.name} software=$software")
            setStatus(getString(R.string.cam_popup_connecting), Color.rgb(255, 179, 64))
            val live = LiveStream(
                camera = camera,
                auth = auth,
                quality = "sd",
                onState = { s ->
                    runOnUiThread {
                        when (s) {
                            is StreamState.Connecting, is StreamState.WaitingPicture ->
                                setStatus(getString(R.string.cam_popup_connecting), Color.rgb(255, 179, 64))
                            is StreamState.Streaming -> {
                                state.visibility = View.GONE
                                center.visibility = View.GONE
                                dot.background = pill(Color.rgb(76, 217, 100), circle = true)
                            }
                            is StreamState.Retrying ->
                                setStatus(getString(R.string.cam_popup_connecting), Color.rgb(255, 179, 64))
                            is StreamState.Failed ->
                                setMessage(
                                    if (CameraModels.battery(camera.model)) {
                                        getString(R.string.cam_offline) + "\n" + getString(R.string.cam_offline_hint)
                                    } else {
                                        getString(R.string.cam_popup_failed)
                                    },
                                    Color.rgb(255, 69, 58),
                                )
                        }
                    }
                },
                onVideoSize = { w, h -> Log.i(TAG, "${camera.name} ${w}x$h") },
                onAudioUnsupported = {},
                preferSoftwareDecoder = software || CameraModels.prefersSoftware(camera.model),
                maxAttempts = 1,
            )
            stream = live
            // TextureView may already have a surface texture; otherwise onSurfaceTextureAvailable starts it.
            if (picture.isAvailable) attachSurface()
        }

        private fun attachSurface() {
            val live = stream ?: return
            if (surface == null) {
                val texture = picture.surfaceTexture ?: return
                surface = Surface(texture)
            }
            live.setSurface(surface)
            live.start()
        }

        private fun detachSurface() {
            stream?.setSurface(null)
            surface?.release()
            surface = null
        }

        fun stop() {
            val old = stream ?: return
            stream = null
            detachSurface()
            // Closing a camera waits for its worker; keep that off the UI thread.
            thread(name = "camera-stop", isDaemon = true) { old.stop() }
        }
    }

    private companion object {
        const val TAG = "CameraHome"
    }
}
