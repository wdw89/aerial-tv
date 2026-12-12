package app.orchard.tv.system

import android.content.ComponentName
import android.content.Context
import android.content.IntentFilter
import android.provider.Settings
import app.orchard.tv.BuildConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SystemScreensaverTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val resolver get() = context.contentResolver
    private val daydream = ComponentName("com.android.tv.settings", "com.android.tv.settings.device.display.daydream.DaydreamActivity")

    @Test
    fun noScreensaverSettingsMeansNoSystemSaver() {
        assertFalse(SystemScreensaver.hasSystemSaver(context))
    }

    @Test
    fun sonySettingsCountAsASystemSaver() {
        selected()
        Settings.System.putLong(resolver, Settings.System.SCREEN_OFF_TIMEOUT, 2 * 60 * 60 * 1000L)
        assertTrue(SystemScreensaver.hasSystemSaver(context))
    }

    @Test
    fun xiaomiTimerCountsWithoutTheDreamTimeout() {
        selected()
        Settings.System.putLong(resolver, Settings.System.SCREEN_OFF_TIMEOUT, 0L)
        Settings.System.putLong(resolver, "screen_saver_timeout", 120_000L)
        assertTrue(SystemScreensaver.hasSystemSaver(context))
    }

    @Test
    fun settingsWithoutAValidTimeoutMeanNoSystemSaver() {
        selected()
        Settings.System.putLong(resolver, Settings.System.SCREEN_OFF_TIMEOUT, 0L)
        Settings.System.putLong(resolver, "screen_saver_timeout", 0L)
        assertFalse(SystemScreensaver.hasSystemSaver(context))
    }

    @Test
    fun aScreenThatNeverTurnsOffCannotStartADream() {
        selected()
        Settings.System.putLong(resolver, Settings.System.SCREEN_OFF_TIMEOUT, Int.MAX_VALUE.toLong())
        assertFalse(SystemScreensaver.hasSystemSaver(context))
    }

    @Test
    fun pickerResolvesToTheDaydreamPage() {
        addDaydream(exported = true)
        assertTrue(SystemScreensaver.hasSaverPicker(context))
    }

    @Test
    fun noPickerOnATvWithoutThePage() {
        assertFalse(SystemScreensaver.hasSaverPicker(context))
    }

    @Test
    fun unexportedPickerIsNotCounted() {
        addDaydream(exported = false)
        assertFalse(SystemScreensaver.hasSaverPicker(context))
    }

    @Test
    fun aerialAsTheSystemSaverWithATimerOwnsTheTiming() {
        selected()
        Settings.System.putLong(resolver, Settings.System.SCREEN_OFF_TIMEOUT, 2 * 60 * 60 * 1000L)
        assertTrue(SystemScreensaver.systemOwnsTiming(context))
    }

    @Test
    fun anotherSaverDoesNotOwnTheTiming() {
        Settings.Secure.putInt(resolver, "screensaver_enabled", 1)
        Settings.Secure.putString(resolver, "screensaver_components", "com.sony.dtv.braviashow/com.sony.dtv.braviashow.BraviaDayDreamService")
        Settings.System.putLong(resolver, Settings.System.SCREEN_OFF_TIMEOUT, 2 * 60 * 60 * 1000L)
        assertFalse(SystemScreensaver.systemOwnsTiming(context))
    }

    @Test
    fun aFailedDreamGivesTheTimingBack() {
        selected()
        Settings.System.putLong(resolver, Settings.System.SCREEN_OFF_TIMEOUT, 2 * 60 * 60 * 1000L)
        context.getSharedPreferences("system", Context.MODE_PRIVATE).edit()
            .putString("dream_fails_on", android.os.Build.FINGERPRINT).putInt("dream_fails", 2).commit()
        assertFalse(SystemScreensaver.systemOwnsTiming(context))
    }

    private fun addDaydream(exported: Boolean) {
        val pm = shadowOf(context.packageManager)
        pm.addActivityIfNotPresent(daydream).exported = exported
        pm.addIntentFilterForActivity(daydream, IntentFilter(Settings.ACTION_DREAM_SETTINGS))
    }

    private fun selected() {
        Settings.Secure.putInt(resolver, "screensaver_enabled", 1)
        Settings.Secure.putString(resolver, "screensaver_components", "${BuildConfig.APPLICATION_ID}/app.orchard.tv.dream.AerialDream")
    }
}
