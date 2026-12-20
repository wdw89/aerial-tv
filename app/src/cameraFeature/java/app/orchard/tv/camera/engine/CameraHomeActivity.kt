package app.orchard.tv.camera.engine

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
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
    private lateinit var container: FrameLayout
    private lateinit var grid: CameraGrid
    private var addTileView: View? = null
    private var columns = 2
    private var restored = false
    private var restoring = false
    private var visible = false
    private var fake = false
    private var autoFullscreen: CameraDevice? = null
    private var movingCell: CameraCell? = null
    private var moveHint: TextView? = null
    private var menuOverlay: FrameLayout? = null
    private var menuCell: CameraCell? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        CameraStreamContext.set(this)
        // Debug UI harness: three local cards without a Mi Home session or real streams.
        fake = BuildConfig.DEBUG && intent.getBooleanExtra("fake", false)
        val source = if (fake) fakeCameras() else CameraAlertConfig.cameras(this)
        val hidden = if (fake) emptySet() else CameraAlertPrefs.hiddenCameras(this)
        val cameras = sortByGridOrder(source, if (fake) emptyList() else CameraAlertPrefs.gridOrder(this))
            .filter { it.did !in hidden }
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
                text = getString(if (source.isEmpty()) R.string.cam_no_cameras else R.string.cam_all_hidden)
                setTextColor(Color.rgb(190, 196, 206))
                textSize = 16f
                gravity = Gravity.CENTER
                setPadding(dp(40), 0, dp(40), 0)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                gravity = Gravity.CENTER
            })
            container = FrameLayout(this).apply { addView(root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)) }
            setContentView(container)
            return
        }

        // Two columns up to four cameras, then three; the cell size shrinks so whole rows fit.
        columns = if (cameras.size <= 4) 2 else 3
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
        // The preview stream is 848×480: a larger card would only scale it up.
        if (cellWidth > PREVIEW_WIDTH) {
            cellWidth = PREVIEW_WIDTH
            cellHeight = PREVIEW_HEIGHT
        }
        val grid = CameraGrid(this, columns, cellWidth, cellHeight, gap)
        this.grid = grid
        cameras.forEach { camera ->
            val cell = CameraCell(
                camera,
                onMore = { cell, anchor -> openCellMenu(cell, anchor) },
            ) {
                val open = Intent(this, CameraStreamActivity::class.java).putExtra("did", camera.did)
                // The debug harness stays fake through the grid too.
                if (fake) open.putExtra("fake", true)
                startActivity(open)
            }
            cells += cell
            grid.addView(cell)
        }
        addTileView = if (cameras.size % columns != 0) addTile().also { grid.addView(it) } else null
        grid.setOrder(cells + listOfNotNull(addTileView))
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(grid, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val scroll = android.widget.ScrollView(this).apply {
            isFillViewport = true
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            addView(content, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        container = FrameLayout(this).apply {
            addView(root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        setContentView(container)
        // The grid is the page: it opens focused on the top camera, and OK opens that one.
        grid.post { if (currentFocus == null) cells.getOrNull(0)?.requestFocus() }
        // A chosen default camera opens full screen first; Back then reveals this grid.
        val fullscreenDid = if (savedInstanceState == null) CameraAlertPrefs.fullscreenCamera(this) else ""
        autoFullscreen = cameras.firstOrNull { it.did == fullscreenDid }
    }

    private fun sortByGridOrder(cameras: List<CameraDevice>, order: List<String>): List<CameraDevice> {
        if (order.isEmpty()) return cameras
        val rank = order.withIndex().associate { it.value to it.index }
        return cameras.sortedBy { rank[it.did] ?: Int.MAX_VALUE }
    }

    override fun onResume() {
        super.onResume()
        visible = true
        val auto = autoFullscreen
        if (auto != null) {
            // Launch from onResume, not onCreate, so the grid previews do not start behind the
            // player. On return from the player this is null and the grid runs normally.
            autoFullscreen = null
            val open = Intent(this, CameraStreamActivity::class.java).putExtra("did", auto.did)
            if (fake) open.putExtra("fake", true)
            startActivity(open)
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
        endMove()
        closeCellMenu(focusCell = false)
        cells.forEach { it.stop() }
        super.onPause()
    }

    override fun onDestroy() {
        closeCellMenu(focusCell = false)
        cells.forEach { it.stop() }
        super.onDestroy()
    }

    /** Reorders, starts moving and hides cameras like the tiles on Home, but inside the grid. */
    private fun openCellMenu(cell: CameraCell, anchor: View) {
        if (movingCell != null) return
        closeCellMenu(focusCell = false)
        menuCell = cell
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(0x66000000.toInt())
            isFocusable = true
            isFocusableInTouchMode = true
            setOnClickListener { closeCellMenu() }
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.rgb(28, 30, 38))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.rgb(70, 76, 88))
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { }
        }
        fun item(label: Int, action: () -> Unit): TextView = TextView(this).apply {
            text = getString(label)
            textSize = 16f
            setTextColor(Color.WHITE)
            isFocusable = true
            isFocusableInTouchMode = true
            setPadding(dp(22), dp(12), dp(26), dp(12))
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                    setColor(Color.WHITE); cornerRadius = dp(12).toFloat()
                })
                addState(intArrayOf(), GradientDrawable().apply {
                    setColor(Color.TRANSPARENT); cornerRadius = dp(12).toFloat()
                })
            }
            setOnFocusChangeListener { v, focused -> (v as TextView).setTextColor(if (focused) Color.BLACK else Color.WHITE) }
            setOnClickListener { action() }
        }
        val move = item(R.string.cam_menu_move) {
            closeCellMenu(focusCell = false)
            startMove(cell)
        }
        val hide = item(R.string.cam_menu_hide) {
            closeCellMenu(focusCell = false)
            CameraAlertPrefs.setCameraHidden(this, cell.did, true)
            recreate()
        }
        panel.addView(move, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        panel.addView(hide, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val panelWidth = dp(200)
        overlay.addView(panel, FrameLayout.LayoutParams(panelWidth, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
        container.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        menuOverlay = overlay
        panel.post {
            val anchorLoc = IntArray(2)
            val containerLoc = IntArray(2)
            anchor.getLocationInWindow(anchorLoc)
            container.getLocationInWindow(containerLoc)
            val left = (anchorLoc[0] - containerLoc[0] + anchor.width - panelWidth)
                .coerceIn(dp(12), (container.width - panelWidth - dp(12)).coerceAtLeast(dp(12)))
            val top = (anchorLoc[1] - containerLoc[1] + anchor.height + dp(4))
                .coerceAtMost((container.height - panel.height - dp(12)).coerceAtLeast(dp(12)))
            val lp = panel.layoutParams as FrameLayout.LayoutParams
            lp.leftMargin = left
            lp.topMargin = top
            panel.layoutParams = lp
        }
        move.requestFocus()
        overlay.post { runCatching { move.requestFocus() } }
    }

    private fun closeCellMenu(focusCell: Boolean = true) {
        val overlay = menuOverlay ?: return
        menuOverlay = null
        container.removeView(overlay)
        val cell = menuCell
        menuCell = null
        if (focusCell) cell?.requestFocus()
    }

    private fun startMove(cell: CameraCell) {
        if (movingCell != null) return
        movingCell = cell
        val hint = moveHint ?: TextView(this).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(0xE614161C.toInt())
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), 0x4DFFFFFF.toInt())
            }
            setPadding(dp(20), dp(10), dp(20), dp(10))
            container.addView(this, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = dp(22)
            })
            moveHint = this
        }
        hint.text = getString(R.string.cam_move_hint)
        hint.visibility = View.VISIBLE
        cell.requestFocus()
    }

    private fun endMove() {
        if (movingCell == null) return
        movingCell = null
        moveHint?.visibility = View.GONE
    }

    private fun moveBy(delta: Int) {
        val cell = movingCell ?: return
        val from = cells.indexOf(cell)
        if (from < 0) return
        val to = (from + delta).coerceIn(0, cells.lastIndex)
        if (to == from) return
        cells.removeAt(from)
        cells.add(to, cell)
        grid.setOrder(cells + listOfNotNull(addTileView))
        if (!fake) CameraAlertPrefs.setGridOrder(this, cells.map { it.did })
        grid.post {
            cell.requestFocus()
            cell.requestRectangleOnScreen(Rect(0, 0, cell.width, cell.height), true)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (movingCell != null) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { moveBy(-1); return true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { moveBy(1); return true }
                    KeyEvent.KEYCODE_DPAD_UP -> { moveBy(-columns); return true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { moveBy(columns); return true }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK -> {
                        endMove()
                        return true
                    }
                }
            } else if (menuOverlay != null && event.keyCode == KeyEvent.KEYCODE_BACK) {
                closeCellMenu()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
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

    /**
     * One preview: the camera last opened full screen (or the first playable one), as before.
     * All of them (the Personalize option): every playable camera runs at once in SD, with the
     * focus still on the last/default one; battery doorbells stay offline.
     */
    private fun startSelected(auth: app.orchard.tv.camera.MiHomeAuth) {
        if (!visible || cells.isEmpty()) return
        val last = CameraAlertPrefs.lastCamera(this)
        val playable = cells.filter { !it.battery }
        val target = playable.firstOrNull { it.did == last } ?: playable.firstOrNull() ?: cells.first()
        if (CameraAlertPrefs.gridMulti(this)) {
            // Start one after another: two sessions opening in the same moment race the cloud
            // key request and the cameras' LAN handshakes, and the second one can time out.
            cells.forEachIndexed { index, cell ->
                if (cell.battery) {
                    cell.standby()
                } else {
                    cell.postDelayed({ if (visible) cell.start(auth) }, index * 700L)
                }
            }
        } else {
            cells.forEach { cell ->
                if (cell.did != target.did) {
                    cell.stop()
                    cell.standby()
                }
            }
            target.start(auth)
        }
        target.requestFocus()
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

    /**
     * Places tiles in rows and columns by an explicit order that can change without detaching the
     * views: moving a camera keeps its live TextureView surface instead of recreating it.
     */
    private inner class CameraGrid(
        context: android.content.Context,
        private val columns: Int,
        private val cellWidth: Int,
        private val cellHeight: Int,
        private val gap: Int,
    ) : ViewGroup(context) {
        private val ordered = mutableListOf<View>()

        fun setOrder(views: List<View>) {
            ordered.clear()
            ordered.addAll(views)
            requestLayout()
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val rows = (ordered.size + columns - 1) / columns
            val width = columns * cellWidth + (columns - 1) * gap
            val height = rows * cellHeight + (rows - 1).coerceAtLeast(0) * gap
            setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(height, heightMeasureSpec))
            for (i in 0 until childCount) {
                getChildAt(i).measure(
                    MeasureSpec.makeMeasureSpec(cellWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(cellHeight, MeasureSpec.EXACTLY),
                )
            }
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            ordered.forEachIndexed { index, child ->
                val col = index % columns
                val row = index / columns
                val left = col * (cellWidth + gap)
                val top = row * (cellHeight + gap)
                child.layout(left, top, left + cellWidth, top + cellHeight)
            }
        }

        override fun generateDefaultLayoutParams(): LayoutParams = LayoutParams(cellWidth, cellHeight)
    }

    /** Three dots on a translucent circle at the top-right of a grid picture. */
    private inner class MoreButton(context: android.content.Context) : View(context) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        init {
            isFocusable = false
            setWillNotDraw(false)
            setPadding(0, 0, 0, 0)
            background = GradientDrawable().apply {
                setColor(0x99000000.toInt())
                cornerRadius = dp(17).toFloat()
                setStroke(dp(1), 0x4DFFFFFF)
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            ink.color = Color.WHITE
            val density = resources.displayMetrics.density
            val radius = density * 1.7f
            val step = density * 5.4f
            val cy = height / 2f
            val cx = width / 2f
            canvas.drawCircle(cx - step, cy, radius, ink)
            canvas.drawCircle(cx, cy, radius, ink)
            canvas.drawCircle(cx + step, cy, radius, ink)
        }
    }

    private inner class CameraCell(
        private val camera: CameraDevice,
        private val onMore: (CameraCell, View) -> Unit,
        private val onOpen: () -> Unit,
    ) : FrameLayout(this@CameraHomeActivity) {
        private val picture = TextureView(context)
        private val label = TextView(context)
        private val state = TextView(context)
        private val center = TextView(context)
        private val dot = View(context)
        private val moreButton = MoreButton(context)
        private var stream: LiveStream? = null
        private var surface: Surface? = null

        val did: String get() = camera.did
        val battery: Boolean get() = CameraModels.battery(camera.model)

        init {
            isFocusable = true
            isFocusableInTouchMode = true
            setPadding(dp(3), dp(3), dp(3), dp(3))
            setOnClickListener { onOpen() }
            setOnLongClickListener {
                onMore(this@CameraCell, moreButton)
                true
            }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_MENU) {
                    onMore(this@CameraCell, moreButton)
                    true
                } else {
                    false
                }
            }
            contentDescription = camera.name
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                    setColor(Color.rgb(44, 46, 58)); cornerRadius = dp(14).toFloat()
                })
                addState(intArrayOf(), GradientDrawable().apply {
                    setColor(Color.rgb(26, 27, 33)); cornerRadius = dp(14).toFloat()
                })
            }
            // The highlight is a foreground so it draws over the picture, the bottom shade and the
            // labels; none of them can square off or dim the border at the corners. The card itself
            // is clipped to the outer 14 dp radius, the picture to the concentric 11 dp radius.
            foreground = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                    setColor(Color.TRANSPARENT); setStroke(dp(3), Color.WHITE); cornerRadius = dp(14).toFloat()
                })
                addState(intArrayOf(), GradientDrawable().apply {
                    setColor(Color.TRANSPARENT); setStroke(dp(1), Color.rgb(62, 66, 76)); cornerRadius = dp(14).toFloat()
                })
            }
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(14).toFloat())
                }
            }
            // Round the video itself; the TextureView draws its own layer on this TV, where the
            // parent's clip does not reach into it.
            picture.clipToOutline = true
            picture.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(11).toFloat())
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
            moreButton.apply {
                contentDescription = getString(R.string.cam_more)
                setOnClickListener { onMore(this@CameraCell, this) }
            }
            addView(moreButton, LayoutParams(dp(34), dp(34), Gravity.TOP or Gravity.END).apply {
                setMargins(dp(8), dp(8), dp(8), dp(8))
            })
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
            Log.i(TAG, "preview ${camera.name}")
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
                            is StreamState.Retrying -> {
                                Log.i(TAG, "${camera.name} retrying: ${s.reason}")
                                setStatus(getString(R.string.cam_popup_connecting), Color.rgb(255, 179, 64))
                            }
                            is StreamState.Failed -> {
                                Log.w(TAG, "${camera.name} failed: ${s.message}")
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
                    }
                },
                onVideoSize = { w, h -> Log.i(TAG, "${camera.name} ${w}x$h") },
                onAudioUnsupported = {},
                // Software unless the owner chose hardware for the grid: the TV's hardware decoders
                // belong to whatever video app is in the background, and asking for one makes the
                // system take it away from that app. Alerts always stay on software.
                preferSoftwareDecoder = CameraAlertPrefs.gridSoftware(this@CameraHomeActivity),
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

        private fun detachSurface(live: LiveStream? = stream) {
            live?.setSurface(null)
            surface?.release()
            surface = null
        }

        fun stop() {
            val old = stream ?: return
            stream = null
            detachSurface(old)
            // Closing a camera waits for its worker; keep that off the UI thread.
            thread(name = "camera-stop", isDaemon = true) { old.stop() }
        }
    }

    private companion object {
        const val TAG = "CameraHome"
        // The preview stream's own size, which the cards are laid out at.
        const val PREVIEW_WIDTH = 848
        const val PREVIEW_HEIGHT = 480
    }
}
