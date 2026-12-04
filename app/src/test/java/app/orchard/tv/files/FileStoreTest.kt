package app.orchard.tv.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class FileStoreTest {
    @Test
    fun namesCannotEscapeTheDownloadFolder() {
        assertEquals("evil.apk", FileStore.cleanName("../../evil.apk"))
        assertEquals("c.txt", FileStore.cleanName("a/b\\c.txt"))
        assertNull(FileStore.cleanName(".."))
        assertNull(FileStore.cleanName("   "))
    }

    @Test
    fun namesDropCharactersTheFilesystemRefuses() {
        assertEquals("abc.apk", FileStore.cleanName("a:b*c?.apk"))
    }

    @Test
    fun longNamesKeepTheirExtensionAndFitTheLimit() {
        val saved = FileStore.cleanName("x".repeat(300) + ".apk")
        assertTrue(saved != null)
        assertTrue(saved!!.length <= 120)
        assertTrue(saved.endsWith(".apk"))
    }

    @Test
    fun apkIsAlwaysTheInstallerMime() {
        assertEquals(FileStore.APK_MIME, FileStore.mimeOf("update.APK", "application/octet-stream"))
    }

    @Test
    fun providedTypeWinsButOctetStreamIsGuessed() {
        assertEquals("application/pdf", FileStore.mimeOf("a.bin", "application/pdf; charset=binary"))
        assertEquals("image/jpeg", FileStore.mimeOf("a.jpg", "application/octet-stream"))
    }

    @Test
    fun duplicateNamesGetANumberBeforeTheExtension() {
        val dir = File.createTempFile("aerial-files", "").let { file ->
            file.delete()
            file.mkdirs()
            file
        }
        try {
            assertEquals("a.txt", FileStore.uniqueName(dir, "a.txt").name)
            File(dir, "a.txt").writeText("one")
            assertEquals("a (1).txt", FileStore.uniqueName(dir, "a.txt").name)
            File(dir, "a (1).txt").writeText("two")
            assertEquals("a (2).txt", FileStore.uniqueName(dir, "a.txt").name)
        } finally {
            dir.deleteRecursively()
        }
    }
}
