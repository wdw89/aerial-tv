package app.orchard.tv.guard

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import app.orchard.tv.BuildConfig
import org.junit.Assert.assertEquals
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
class GuardWantedTest {
    private val application: Application = RuntimeEnvironment.getApplication()
    private val context: Context get() = application
    private val prefs get() = context.getSharedPreferences("system", Context.MODE_PRIVATE)
    private val me get() = ComponentName(context, HomeGuardService::class.java).flattenToString()

    @Test
    fun aFreshInstallDoesNotWantTheGuard() {
        GuardSetup.migrateWanted(context)
        assertFalse(GuardSetup.guardWanted(context))
    }

    @Test
    fun anInstallAlreadyRunningTheGuardKeepsIt() {
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, me)
        GuardSetup.migrateWanted(context)
        assertTrue(GuardSetup.guardWanted(context))
    }

    @Test
    fun anotherServiceOnlyDoesNotCount() {
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "com.other/.Service")
        GuardSetup.migrateWanted(context)
        assertFalse(GuardSetup.guardWanted(context))
    }

    @Test
    fun aClaimedScreensaverKeepsBeingKept() {
        prefs.edit().putBoolean("own_screensaver", true).commit()
        GuardSetup.migrateWanted(context)
        assertTrue(GuardSetup.aerialClaimsSaver(context))
    }

    @Test
    fun theMigrationRunsOnlyOnce() {
        GuardSetup.migrateWanted(context)
        assertFalse(GuardSetup.guardWanted(context))
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, me)
        GuardSetup.migrateWanted(context)
        assertFalse(GuardSetup.guardWanted(context))
    }

    @Test
    fun wantedAndClaimedReadBack() {
        GuardSetup.setGuardWanted(context, true)
        assertTrue(GuardSetup.guardWanted(context))
        GuardSetup.setAerialClaimsSaver(context, false)
        assertFalse(GuardSetup.aerialClaimsSaver(context))
    }

    @Test
    fun thePermissionAloneDoesNotAddTheGuard() {
        shadowOf(application).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "com.other/.Service")
        assertFalse(GuardSetup.ensureEnabled(context))
        assertEquals(
            "com.other/.Service",
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
        )
    }

    @Test
    fun anExplicitRequestAddsItWithoutRemovingOthers() {
        shadowOf(application).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "com.other/.Service")
        GuardSetup.setGuardWanted(context, true)
        assertTrue(GuardSetup.ensureEnabled(context))
        assertEquals(
            "com.other/.Service:$me",
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
        )
        assertEquals(1, Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, -1))
    }

    @Test
    fun afterTheMigrationTheInstallFlagAloneDoesNotRewriteTheComponent() {
        prefs.edit().putBoolean("guard_wanted_migrated", true).putBoolean("own_screensaver", true).commit()
        shadowOf(application).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        Settings.Secure.putString(context.contentResolver, "screensaver_components", "com.sony.dtv.bravia/com.sony.dtv.bravia.BraviaDayDreamService")
        GuardSetup.ensureEnabled(context)
        assertEquals(
            "com.sony.dtv.bravia/com.sony.dtv.bravia.BraviaDayDreamService",
            Settings.Secure.getString(context.contentResolver, "screensaver_components"),
        )
    }

    @Test
    fun aClaimedScreensaverIsPutBack() {
        shadowOf(application).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        Settings.Secure.putString(context.contentResolver, "screensaver_components", "com.sony.dtv.bravia/com.sony.dtv.bravia.BraviaDayDreamService")
        GuardSetup.setOwnScreensaver(context, true)
        assertEquals(
            "${BuildConfig.APPLICATION_ID}/app.orchard.tv.dream.AerialDream",
            Settings.Secure.getString(context.contentResolver, "screensaver_components"),
        )
    }

    @Test
    fun removingTheGuardLeavesOtherServices() {
        shadowOf(application).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "com.other/.Service:$me")
        GuardSetup.removeFromEnabledList(context)
        assertEquals(
            "com.other/.Service",
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
        )
    }

    @Test
    fun removingWithoutPermissionWritesNothing() {
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "com.other/.Service:$me")
        GuardSetup.removeFromEnabledList(context)
        assertEquals(
            "com.other/.Service:$me",
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
        )
    }

}
