package app.orchard.tv.camera

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

/** Which events raise a popup, and how long the same camera stays quiet. */
data class AlertPolicySettings(
    val enabledKinds: Set<CameraEventKind> = setOf(CameraEventKind.BabyCry),
    val cooldownMs: Long = 60_000,
)

/** The user's alert policy, kept in its own preferences next to the camera list. */
object CameraAlertPrefs {
    private const val PREFS = "camera_alert_policy"
    private const val KEY_KINDS = "kinds"
    private const val KEY_COOLDOWN = "cooldown_seconds"
    private const val KEY_POPUP = "popup_seconds"
    private const val KEY_QUALITY = "quality"
    private const val KEY_SOUND = "sound"
    private const val KEY_CORNER = "corner"
    private const val KEY_SIZE = "popup_size"
    private const val KEY_DEFAULT = "default_camera"
    private const val KEY_LAST = "last_camera"

    private var started = false
    private lateinit var app: Context

    val DEFAULT_KINDS = setOf(CameraEventKind.BabyCry)
    private const val KEY_DEFAULTS = "defaults_version"
    private const val DEFAULTS_VERSION = 2

    var enabledKinds by mutableStateOf(DEFAULT_KINDS); private set
    var cooldownSeconds by mutableIntStateOf(60); private set
    var popupSeconds by mutableIntStateOf(25); private set
    var quality by mutableStateOf("auto"); private set
    var sound by mutableStateOf(false); private set
    var corner by mutableStateOf("bottom_end"); private set
    var popupSize by mutableStateOf("medium"); private set
    var defaultCamera by mutableStateOf(""); private set

    fun init(context: Context) {
        if (started) return
        started = true
        app = context.applicationContext
        enabledKinds = readKinds()
        cooldownSeconds = readInt(KEY_COOLDOWN, 60, 0..3600)
        popupSeconds = readInt(KEY_POPUP, 25, 5..120)
        quality = readString(KEY_QUALITY, "auto", setOf("auto", "sd", "hd"))
        sound = prefs().getBoolean(KEY_SOUND, false)
        corner = readString(KEY_CORNER, "bottom_end", CORNERS)
        popupSize = readString(KEY_SIZE, "medium", SIZES)
        defaultCamera = prefs().getString(KEY_DEFAULT, "").orEmpty()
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
        return AlertPolicySettings(enabledKinds, cooldownSeconds * 1000L)
    }

    fun enabledKinds(context: Context): Set<CameraEventKind> { init(context); return enabledKinds }

    fun setEnabledKinds(context: Context, kinds: Set<CameraEventKind>) {
        init(context)
        enabledKinds = kinds
        prefs().edit { putString(KEY_KINDS, kinds.joinToString(",") { it.key }) }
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

    /** "auto", "sd" or "hd": the quality the bridge asks the camera for. */
    fun quality(context: Context): String { init(context); return quality }

    fun setQuality(context: Context, value: String) {
        init(context)
        if (value !in setOf("auto", "sd", "hd")) return
        quality = value
        prefs().edit { putString(KEY_QUALITY, value) }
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

    private fun readKinds(): Set<CameraEventKind> {
        val stored = prefs().getString(KEY_KINDS, null) ?: return DEFAULT_KINDS
        return stored.split(",").mapNotNull { CameraEventKind.of(it) }.toSet()
    }

    private fun readInt(key: String, fallback: Int, range: IntRange): Int =
        prefs().getInt(key, fallback).takeIf { it in range } ?: fallback

    private fun readString(key: String, fallback: String, allowed: Set<String>): String =
        prefs().getString(key, fallback)?.takeIf { it in allowed } ?: fallback

    private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val CORNERS = setOf("bottom_end", "bottom_start", "top_end", "top_start")
    private val SIZES = setOf("small", "medium", "large")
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
        if (kind !in settings.enabledKinds) return suppress("kind_off")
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
