package app.orchard.tv.wallpaper

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StoredScreensaverTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("wallpaper", Context.MODE_PRIVATE)

    @Test
    fun systemIsNoLongerAContentType() {
        assertFalse(ScreensaverMode.entries.any { it.key == "system" })
    }

    @Test
    fun aMissingValueMeansAerialFilms() {
        assertEquals(ScreensaverMode.Aerial, storedScreensaver(null))
    }

    @Test
    fun theRemovedSystemValueMeansAerialFilms() {
        assertEquals(ScreensaverMode.Aerial, storedScreensaver("system"))
    }

    @Test
    fun followingTheWallpaperMeansAerialFilms() {
        assertEquals(ScreensaverMode.Aerial, storedScreensaver("follow"))
        assertEquals(ScreensaverMode.Aerial, storedScreensaver("wallpaper"))
    }

    @Test
    fun currentContentRoundTrips() {
        for (mode in ScreensaverMode.entries) assertEquals(mode, storedScreensaver(mode.key))
    }

    @Test
    fun anUnknownValueFallsBackToAerialFilms() {
        assertEquals(ScreensaverMode.Aerial, storedScreensaver("nonsense"))
    }

    @Test
    fun readingTheOldSystemValueRewritesItToAerial() {
        prefs.edit().putString("screensaver", "system").commit()
        assertEquals(ScreensaverMode.Aerial, readStoredScreensaver(prefs))
        assertEquals("aerial", prefs.getString("screensaver", null))
    }

    @Test
    fun readingTheOldFollowValueRewritesItToAerial() {
        prefs.edit().putString("screensaver", "follow").commit()
        assertEquals(ScreensaverMode.Aerial, readStoredScreensaver(prefs))
        assertEquals("aerial", prefs.getString("screensaver", null))
    }

    @Test
    fun readingPhotosKeepsThem() {
        prefs.edit().putString("screensaver", "photos").commit()
        assertEquals(ScreensaverMode.Photos, readStoredScreensaver(prefs))
        assertEquals("photos", prefs.getString("screensaver", null))
    }
}
