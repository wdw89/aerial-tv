package app.orchard.tv.camera

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** Which events raise a popup, and how long the same camera stays quiet. */
data class AlertPolicySettings(
    val enabledKinds: Set<CameraEventKind> = setOf(CameraEventKind.BabyCry),
    val cooldownMs: Long = 60_000,
    /** Per-camera event selection; a camera absent here uses [enabledKinds]. */
    val enabledKindsByCamera: Map<String, Set<CameraEventKind>> = emptyMap(),
)

/** The user's alert policy, kept in its own preferences next to the camera list. */
object CameraAlertPrefs {
    private const val PREFS = "camera_alert_policy"
    private const val KEY_KINDS = "kinds"
    private const val KEY_CAMERA_KINDS = "camera_kinds"
    private const val KEY_COOLDOWN = "cooldown_seconds"
    private const val KEY_POPUP = "popup_seconds"
    private const val KEY_QUALITY = "quality"
    private const val KEY_QUALITY_VERSION = "quality_version"
    private const val KEY_FULLSCREEN_SOFTWARE = "fullscreen_software"
    private const val KEY_GRID_SOFTWARE = "grid_software"
    private const val KEY_GRID_ORDER = "grid_order"
    private const val KEY_HIDDEN_CAMERAS = "hidden_cameras"
    private const val KEY_SOUND = "sound"
    private const val KEY_CORNER = "corner"
    private const val KEY_SIZE = "popup_size"
    private const val KEY_DEFAULT = "default_camera"
    private const val KEY_FULLSCREEN = "fullscreen_camera"
    private const val KEY_LAST = "last_camera"
    private const val KEY_GRID_MULTI = "grid_multi"

    private var started = false
    private lateinit var app: Context

    val DEFAULT_KINDS = setOf(CameraEventKind.BabyCry)
    private const val KEY_DEFAULTS = "defaults_version"
    private const val DEFAULTS_VERSION = 2

    var enabledKinds by mutableStateOf(DEFAULT_KINDS); private set
    var kindsByCamera by mutableStateOf(emptyMap<String, Set<CameraEventKind>>()); private set
    var cooldownSeconds by mutableIntStateOf(60); private set
    var popupSeconds by mutableIntStateOf(25); private set
    var quality by mutableStateOf("auto"); private set
    var sound by mutableStateOf(false); private set
    var corner by mutableStateOf("bottom_end"); private set
    var popupSize by mutableStateOf("medium"); private set
    var defaultCamera by mutableStateOf(""); private set
    /** The camera opened full screen when Xiaomi Cameras starts; empty opens the grid. */
    var fullscreenCamera by mutableStateOf(""); private set

    /** Full screen and grid each choose their decoder; alerts always use software. */
    var fullscreenSoftware by mutableStateOf(true); private set
    var gridSoftware by mutableStateOf(true); private set

    /** The order the cameras were moved into in the grid, and the ones hidden from it. */
    var gridOrder by mutableStateOf(emptyList<String>()); private set
    var hiddenCameras by mutableStateOf(emptySet<String>()); private set

    /** The camera grid plays every camera at once instead of only the current one. */
    var gridMulti by mutableStateOf(false); private set

    fun init(context: Context) {
        if (started) return
        started = true
        app = context.applicationContext
        enabledKinds = readKinds()
        kindsByCamera = readCameraKinds()
        cooldownSeconds = readInt(KEY_COOLDOWN, 60, 0..3600)
        popupSeconds = readInt(KEY_POPUP, 25, 5..120)
        // Quality version 2 added Auto (the highest stream the decoder keeps up with) and UHD.
        // Existing choices came from the old fixed HD/SD toggle, so they start on Auto once.
        if (prefs().getInt(KEY_QUALITY_VERSION, 1) < 2) {
            prefs().edit {
                putString(KEY_QUALITY, "auto")
                putInt(KEY_QUALITY_VERSION, 2)
            }
        }
        quality = readString(KEY_QUALITY, "auto", QUALITIES)
        sound = prefs().getBoolean(KEY_SOUND, false)
        corner = readString(KEY_CORNER, "bottom_end", CORNERS)
        popupSize = readString(KEY_SIZE, "medium", SIZES)
        defaultCamera = prefs().getString(KEY_DEFAULT, "").orEmpty()
        fullscreenCamera = prefs().getString(KEY_FULLSCREEN, "").orEmpty()
        gridMulti = prefs().getBoolean(KEY_GRID_MULTI, false)
        fullscreenSoftware = prefs().getBoolean(KEY_FULLSCREEN_SOFTWARE, true)
        gridSoftware = prefs().getBoolean(KEY_GRID_SOFTWARE, true)
        gridOrder = prefs().getString(KEY_GRID_ORDER, "").orEmpty().split("\n").filter { it.isNotEmpty() }
        hiddenCameras = prefs().getStringSet(KEY_HIDDEN_CAMERAS, null)?.toSet() ?: emptySet()
        // 2.0 shipped with Baby cry and Person on by default. People who never changed the set
        // keep only Baby cry; an explicit choice is left alone.
        if (prefs().getInt(KEY_DEFAULTS, 1) < DEFAULTS_VERSION) {
            if (enabledKinds == setOf(CameraEventKind.BabyCry, CameraEventKind.Person)) {
                enabledKinds = DEFAULT_KINDS
                prefs().edit { putString(KEY_KINDS, DEFAULT_KINDS.joinToString(",") { it.key }) }
            }
            prefs().edit { putInt(KEY_DEFAULTS, DEFAULTS_VERSION) }
        }
    }

    fun settings(context: Context): AlertPolicySettings {
        init(context)
        return AlertPolicySettings(enabledKinds, cooldownSeconds * 1000L, kindsByCamera)
    }

    fun enabledKinds(context: Context): Set<CameraEventKind> { init(context); return enabledKinds }

    fun setEnabledKinds(context: Context, kinds: Set<CameraEventKind>) {
        init(context)
        enabledKinds = kinds
        prefs().edit { putString(KEY_KINDS, kinds.joinToString(",") { it.key }) }
    }

    /** The event kinds selected for one camera in the TV's per-camera alert tabs. */
    fun kindsFor(context: Context, camera: CameraDevice): Set<CameraEventKind> {
        init(context)
        if (!camera.alerts) return emptySet()
        return kindsByCamera[camera.did] ?: enabledKinds
    }

    fun setKindsFor(context: Context, did: String, kinds: Set<CameraEventKind>) {
        init(context)
        if (did.isEmpty()) return
        val next = kindsByCamera + (did to kinds)
        kindsByCamera = next
        val root = JSONObject()
        next.forEach { (key, set) -> root.put(key, JSONArray().apply { set.forEach { put(it.key) } }) }
        prefs().edit { putString(KEY_CAMERA_KINDS, root.toString()) }
    }

    fun cooldownSeconds(context: Context): Int { init(context); return cooldownSeconds }

    fun setCooldownSeconds(context: Context, seconds: Int) {
        init(context)
        cooldownSeconds = seconds.coerceIn(0, 3600)
        prefs().edit { putInt(KEY_COOLDOWN, cooldownSeconds) }
    }

    fun popupSeconds(context: Context): Int { init(context); return popupSeconds }

    fun setPopupSeconds(context: Context, seconds: Int) {
        init(context)
        popupSeconds = seconds.coerceIn(5, 120)
        prefs().edit { putInt(KEY_POPUP, popupSeconds) }
    }

    /**
     * "auto", "sd", "hd" or "uhd": the quality option the full-screen player asks for. The
     * camera model decides what each option resolves to (see [CameraModels.qualityOptions]).
     */
    fun quality(context: Context): String { init(context); return quality }

    fun setQuality(context: Context, value: String) {
        init(context)
        if (value !in QUALITIES) return
        quality = value
        prefs().edit { putString(KEY_QUALITY, value) }
    }

    /** Software by default: it uses neither the TV's hardware decoder nor its main output path. */
    fun fullscreenSoftware(context: Context): Boolean { init(context); return fullscreenSoftware }

    fun setFullscreenSoftware(context: Context, on: Boolean) {
        init(context)
        fullscreenSoftware = on
        prefs().edit { putBoolean(KEY_FULLSCREEN_SOFTWARE, on) }
    }

    fun gridSoftware(context: Context): Boolean { init(context); return gridSoftware }

    fun setGridSoftware(context: Context, on: Boolean) {
        init(context)
        gridSoftware = on
        prefs().edit { putBoolean(KEY_GRID_SOFTWARE, on) }
    }

    /** The grid order chosen by moving cards; cameras not listed keep their saved list order. */
    fun gridOrder(context: Context): List<String> { init(context); return gridOrder }

    fun setGridOrder(context: Context, order: List<String>) {
        init(context)
        val cleaned = order.filter { it.isNotEmpty() }.distinct()
        gridOrder = cleaned
        prefs().edit { putString(KEY_GRID_ORDER, cleaned.joinToString("\n")) }
    }

    /** Cameras hidden from the grid; they keep raising alerts and remain in the camera list. */
    fun hiddenCameras(context: Context): Set<String> { init(context); return hiddenCameras }

    fun setHiddenCameras(context: Context, dids: Set<String>) {
        init(context)
        hiddenCameras = dids
        prefs().edit { putStringSet(KEY_HIDDEN_CAMERAS, dids) }
    }

    fun setCameraHidden(context: Context, did: String, hidden: Boolean) {
        init(context)
        setHiddenCameras(context, if (hidden) hiddenCameras + did else hiddenCameras - did)
    }

    /** Camera sound is muted by default; this is the viewer's choice for the next popup too. */
    fun sound(context: Context): Boolean { init(context); return sound }

    fun setSound(context: Context, on: Boolean) {
        init(context)
        sound = on
        prefs().edit { putBoolean(KEY_SOUND, on) }
    }

    /** bottom_end (default), bottom_start, top_end or top_start. */
    fun corner(context: Context): String { init(context); return corner }

    fun setCorner(context: Context, value: String) {
        init(context)
        if (value !in CORNERS) return
        corner = value
        prefs().edit { putString(KEY_CORNER, value) }
    }

    /** small, medium or large; the overlay's fixed window size. */
    fun popupSize(context: Context): String { init(context); return popupSize }

    fun setPopupSize(context: Context, value: String) {
        init(context)
        if (value !in SIZES) return
        popupSize = value
        prefs().edit { putString(KEY_SIZE, value) }
    }

    /** The camera the grid previews; set whenever a camera is opened full screen. */
    fun lastCamera(context: Context): String {
        init(context)
        return prefs().getString(KEY_LAST, "").orEmpty()
    }

    fun setLastCamera(context: Context, did: String) {
        init(context)
        prefs().edit { putString(KEY_LAST, did) }
    }

    /** The camera the app selects first; empty means the first loaded camera. */
    fun defaultCamera(context: Context): String { init(context); return defaultCamera }

    fun setDefaultCamera(context: Context, did: String) {
        init(context)
        defaultCamera = did
        prefs().edit { putString(KEY_DEFAULT, did) }
    }

    /** The camera to open full screen when the camera page starts; empty shows the grid first. */
    fun fullscreenCamera(context: Context): String { init(context); return fullscreenCamera }

    fun setFullscreenCamera(context: Context, did: String) {
        init(context)
        fullscreenCamera = did
        prefs().edit { putString(KEY_FULLSCREEN, did) }
    }

    fun gridMulti(context: Context): Boolean { init(context); return gridMulti }

    fun setGridMulti(context: Context, on: Boolean) {
        init(context)
        gridMulti = on
        prefs().edit { putBoolean(KEY_GRID_MULTI, on) }
    }

    private fun readKinds(): Set<CameraEventKind> {
        val stored = prefs().getString(KEY_KINDS, null) ?: return DEFAULT_KINDS
        return stored.split(",").mapNotNull { CameraEventKind.of(it) }.toSet()
    }

    private fun readCameraKinds(): Map<String, Set<CameraEventKind>> {
        val stored = prefs().getString(KEY_CAMERA_KINDS, null) ?: return emptyMap()
        return runCatching {
            val root = JSONObject(stored)
            root.keys().asSequence().associateWith { did ->
                val array = root.optJSONArray(did) ?: JSONArray()
                (0 until array.length()).mapNotNull { i -> CameraEventKind.of(array.optString(i)) }.toSet()
            }
        }.getOrDefault(emptyMap())
    }

    private fun readInt(key: String, fallback: Int, range: IntRange): Int =
        prefs().getInt(key, fallback).takeIf { it in range } ?: fallback

    private fun readString(key: String, fallback: String, allowed: Set<String>): String =
        prefs().getString(key, fallback)?.takeIf { it in allowed } ?: fallback

    private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val CORNERS = setOf("bottom_end", "bottom_start", "top_end", "top_start")
    private val SIZES = setOf("small", "medium", "large")
    private val QUALITIES = setOf("auto", "sd", "hd", "uhd")
}

sealed interface AlertDecision {
    data class Show(val camera: CameraDevice, val event: CameraEvent, val kind: CameraEventKind) : AlertDecision
    data class Suppress(val reason: String) : AlertDecision
}

/**
 * The gate between an MQTT event and the overlay: camera enablement, event kinds, cooldown for a
 * duplicate burst, and Aerial's own quiet states (screen off, Kids/Elders). One [AlertPolicy] per
 * service process; [now] is injectable for tests.
 */
class AlertPolicy(private val now: () -> Long = System::currentTimeMillis) {
    private val lastShown = mutableMapOf<String, Long>()
    private val suppressedByReason = mutableMapOf<String, Int>()
    var suppressedTotal = 0L
        private set
    var lastSuppressed: String = ""
        private set

    @Synchronized
    fun decide(
        camera: CameraDevice?,
        event: CameraEvent,
        settings: AlertPolicySettings,
        screenOn: Boolean,
        restricted: Boolean,
    ): AlertDecision {
        if (camera == null) return suppress("unknown_camera")
        if (!camera.alerts) return suppress("camera_off")
        val kind = event.kind ?: return suppress("unknown_event")
        if (kind !in (settings.enabledKindsByCamera[camera.did] ?: settings.enabledKinds)) return suppress("kind_off")
        if (!screenOn) return suppress("screen_off")
        if (restricted) return suppress("restricted")
        val at = now()
        val previous = lastShown[camera.did]
        if (previous != null && at - previous < settings.cooldownMs) return suppress("cooldown")
        lastShown[camera.did] = at
        return AlertDecision.Show(camera, event, kind)
    }

    @Synchronized
    fun reset() {
        lastShown.clear()
        suppressedByReason.clear()
        suppressedTotal = 0
        lastSuppressed = ""
    }

    @Synchronized
    fun suppressed(reason: String): Int = suppressedByReason[reason] ?: 0

    private fun suppress(reason: String): AlertDecision {
        suppressedTotal++
        lastSuppressed = reason
        suppressedByReason[reason] = (suppressedByReason[reason] ?: 0) + 1
        return AlertDecision.Suppress(reason)
    }
}
