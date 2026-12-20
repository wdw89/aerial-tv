package app.orchard.tv.system

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import app.orchard.tv.dream.AerialDream

/**
 * The TV's own screensaver: Android's dream where the firmware uses it (TCL, most Android TVs), or
 * the maker's own app where it runs outside it (Xiaomi HyperOS).
 */
object SystemScreensaver {
    private const val TAG = "AerialScreensaver"
    private const val COMPONENTS = "screensaver_components"
    private const val DEFAULT_COMPONENT = "screensaver_default_component"

    /** Xiaomi's screensaver, which HyperOS starts by its own timer (screen_saver_timeout), not as a dream. */
    const val XIAOMI = "com.xiaomi.mitv.hyper.screensaver"

    /** Android's dream that starts on demand (what "Start now" in Android's settings opens). */
    private val SOMNAMBULATOR = ComponentName("com.android.systemui", "com.android.systemui.Somnambulator")

    private fun dreamsOn(context: Context) =
        runCatching { Settings.Secure.getInt(context.contentResolver, "screensaver_enabled", 0) == 1 }.getOrDefault(false)

    private fun component(context: Context): String =
        runCatching { Settings.Secure.getString(context.contentResolver, COMPONENTS) }.getOrNull().orEmpty()

    private fun components(context: Context): List<String> =
        component(context).split(':', ',').map { it.trim() }.filter { it.isNotEmpty() }

    /** Aerial's own dream is the TV's screensaver (tools/install.sh sets it where dreams are on). */
    fun isAerials(context: Context): Boolean =
        dreamsOn(context) && components(context).firstOrNull() == ComponentName(context, AerialDream::class.java).flattenToString()

    /**
     * The system screensaver's own name, for the settings page. Null where none is set or the
     * component cannot be resolved: the caller shows "not set" and still lets the owner open the
     * TV's saver settings.
     */
    fun currentLabel(context: Context): String? {
        val value = components(context).firstOrNull() ?: return null
        if (value == ComponentName(context, AerialDream::class.java).flattenToString()) {
            return context.getString(app.orchard.tv.R.string.app_name)
        }
        val name = ComponentName.unflattenFromString(value) ?: return null
        val pm = context.packageManager
        val info = runCatching { pm.getServiceInfo(name, 0) }.getOrNull()
            ?: runCatching { pm.getActivityInfo(name, 0) }.getOrNull()
        val app = info?.applicationInfo
            ?: runCatching { pm.getApplicationInfo(name.packageName, 0) }.getOrNull()
        return app?.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
    }

    /**
     * The TV's screensaver page. The dream page is the right one; where the firmware has no such
     * page (some emulators and older boxes), display settings or the settings root still give the
     * owner a way in rather than hiding the button.
     */
    fun settingsIntent(context: Context): Intent? {
        SystemProbe.screensaverSettingsIntent(context)?.let { return it }
        return listOf(Intent(Settings.ACTION_DISPLAY_SETTINGS), Intent(Settings.ACTION_SETTINGS))
            .firstOrNull { runCatching { context.packageManager.resolveActivity(it, 0) }.getOrNull() != null }
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** The dream the firmware came with, or null where it has none on record. */
    fun firmwareDream(context: Context): String? =
        runCatching { Settings.Secure.getString(context.contentResolver, DEFAULT_COMPONENT) }.getOrNull()
            ?.takeIf { it.isNotBlank() && !it.startsWith(context.packageName + "/") }

    /**
     * Whether the TV has a system screensaver Aerial can hand over to: the settings that select and
     * switch it exist, and one of the timeouts the firmware uses is valid. Sony BRAVIA VH21
     * (Android 12) has both (screen_off_timeout 2 h). Xiaomi HyperOS runs its saver outside
     * Android's dream and keeps screen_saver_timeout, which counts as the timer there.
     */
    fun hasSystemSaver(context: Context): Boolean {
        val resolver = context.contentResolver
        val enabled = runCatching { Settings.Secure.getInt(resolver, "screensaver_enabled", -1) }.getOrDefault(-1)
        val components = runCatching { Settings.Secure.getString(resolver, COMPONENTS) }.getOrNull()?.takeIf { it.isNotBlank() }
        if (enabled == -1 && components == null) return false
        val off = runCatching { Settings.System.getLong(resolver, Settings.System.SCREEN_OFF_TIMEOUT, -1L) }.getOrDefault(-1L)
        val saver = runCatching { Settings.System.getLong(resolver, "screen_saver_timeout", -1L) }.getOrDefault(-1L)
        return off in 1 until 24 * 60 * 60 * 1000L || saver > 0
    }

    /** Whether the TV has a page where the screensaver can be chosen; see SystemProbe.screensaverSettingsIntent. */
    fun hasSaverPicker(context: Context): Boolean = SystemProbe.screensaverSettingsIntent(context) != null

    /**
     * After how long the firmware starts its own screensaver, for "System" chosen: Xiaomi's own
     * timer (system/screen_saver_timeout, 60000 on MiTV-MFTR0, -1 when off), else Android's dream
     * after screen_off_timeout (TCL MT5879: 120000). 0 when it is off; null where it is not known.
     */
    fun firmwareDelayMs(context: Context): Long? {
        val resolver = context.contentResolver
        val xiaomi = runCatching { context.packageManager.getPackageInfo(XIAOMI, 0) }.isSuccess
        if (xiaomi) {
            val ms = runCatching { Settings.System.getLong(resolver, "screen_saver_timeout") }.getOrNull() ?: return null
            return if (ms > 0) ms else 0
        }
        if (!dreamsOn(context)) return 0
        return runCatching { Settings.System.getLong(resolver, Settings.System.SCREEN_OFF_TIMEOUT) }.getOrNull()
            ?.takeIf { it in 1 until 24 * 60 * 60 * 1000L }
    }

    /**
     * When Home last asked for Aerial's dream, and when Home's window went away after that (both
     * elapsed time, -1 for none): how long the screen had nothing to show is measured from there to
     * the dream's first frame (dreamFirstFrame). Coocaa C10 (Android 9, issue #915) showed the dream
     * every time, but only after cold-starting SystemUI, with 1.2 to 2.7 s of black after Home went.
     */
    @Volatile private var dreamAskedAt = -1L
    @Volatile private var homeHiddenAt = -1L

    fun noteDreamAsked() {
        dreamAskedAt = SystemClock.elapsedRealtime()
        homeHiddenAt = -1L
    }

    fun forgetDreamAsked() { dreamAskedAt = -1L }

    fun noteHomeHidden() {
        val asked = dreamAskedAt
        if (asked >= 0 && homeHiddenAt < 0 && SystemClock.elapsedRealtime() - asked < DREAM_ANSWER_MS) homeHiddenAt = SystemClock.elapsedRealtime()
    }

    /**
     * For the screensaver's first frame: how long the screen was black before it, when Home had
     * asked for the dream a moment ago; null for any other first frame (Home's own screensaver,
     * the dream the TV started by its own timer).
     */
    fun dreamFirstFrame(): Long? {
        val asked = dreamAskedAt
        val now = SystemClock.elapsedRealtime()
        if (asked < 0 || now - asked > DREAM_FRAME_MS) return null
        dreamAskedAt = -1L
        return now - (homeHiddenAt.takeIf { it >= 0 } ?: asked)
    }

    private const val DREAM_ANSWER_MS = 5_000L
    private const val DREAM_FRAME_MS = 15_000L

    /**
     * The system's dream did not show when asked: for the rest of the process, and from the second
     * time on this firmware build also for later ones. Known only for the process, every first
     * screensaver after Aerial restarted waited on a dream that never came and showed black
     * meanwhile (Coocaa C10, Android 9, issue #915). Twice, so that one slow start does not give up
     * a dream that works; a dream that shows, or a firmware update, starts the count again.
     */
    @Volatile private var dreamFailsNow = false
    private const val DREAM_FAILS_ON = "dream_fails_on"
    private const val DREAM_FAILS = "dream_fails"
    private const val DREAM_BLACK_MS = 2_000L

    fun dreamFails(context: Context): Boolean = dreamFailsNow || dreamFailCount(context) >= 2

    private fun dreamFailCount(context: Context): Int {
        val prefs = context.getSharedPreferences("system", Context.MODE_PRIVATE)
        return if (prefs.getString(DREAM_FAILS_ON, null) == Build.FINGERPRINT) prefs.getInt(DREAM_FAILS, 0) else 0
    }

    fun noteDreamFails(context: Context) {
        dreamFailsNow = true
        context.getSharedPreferences("system", Context.MODE_PRIVATE).edit()
            .putString(DREAM_FAILS_ON, Build.FINGERPRINT).putInt(DREAM_FAILS, dreamFailCount(context) + 1).apply()
    }

    /**
     * The dream Home asked for showed its first frame [blackMs] after Home's window went. Slower
     * than Home's own screensaver would have been counts as not showing: Coocaa C10 (Android 9,
     * issue #915) cold-started SystemUI for every dream, 1.2 to 2.7 s of black each time, for
     * the first eight screensavers after every boot, since the dream did show in the end.
     */
    fun dreamShowedAfter(context: Context, blackMs: Long) {
        if (blackMs <= DREAM_BLACK_MS) return noteDreamShown(context)
        DiagLog.i("the system's dream showed after $blackMs ms of black; Aerial's own screensaver from now on")
        noteDreamFails(context)
    }

    private fun noteDreamShown(context: Context) {
        if (dreamFailCount(context) > 0) context.getSharedPreferences("system", Context.MODE_PRIVATE).edit().remove(DREAM_FAILS).apply()
    }

    /**
     * Whether the TV's own screensaver is the one that should start, so Aerial must not run its own
     * timer or hold the screen on: Aerial's dream is the TV's screensaver, the TV has a timer for
     * it, and the dream has not been failing on this firmware. See MainActivity.restartIdleTimer.
     */
    fun systemOwnsTiming(context: Context): Boolean =
        isAerials(context) && hasSystemSaver(context) && !dreamFails(context)

    /** Starts the TV's dream now, whichever it is; false where that is not possible. */
    fun startDream(context: Context): Boolean {
        if (!dreamsOn(context)) return false
        val intent = Intent(Intent.ACTION_MAIN).setComponent(SOMNAMBULATOR).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.packageManager.resolveActivity(intent, 0) }.getOrNull() == null) return false
        return runCatching { context.startActivity(intent) }
            .onFailure { Log.w(TAG, "could not start the dream", it) }.isSuccess
    }

    /**
     * Starts the firmware's own screensaver now, for Back with "System" chosen: Xiaomi's app where it
     * is installed, else the dream. False where neither can be started.
     */
    fun startFirmware(context: Context): Boolean {
        val pm = context.packageManager
        val xiaomi = runCatching { pm.getPackageInfo(XIAOMI, 0) }.isSuccess
        if (xiaomi) {
            // Its MainActivity is the screensaver. HyperOS starts it from a protected broadcast with
            // these extras; without them it opens with its style picker over it (and an ad).
            // MiTV-MFTR0, screensaver 3.04.115.
            val saver = Intent(Intent.ACTION_MAIN).setClassName(XIAOMI, "$XIAOMI.MainActivity")
                .putExtra("show_saver_list", false)
                .putExtra("show_widget_view", false)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(saver) }.isSuccess) return true
            Log.w(TAG, "could not open Xiaomi's screensaver")
        }
        return startDream(context)
    }
}
