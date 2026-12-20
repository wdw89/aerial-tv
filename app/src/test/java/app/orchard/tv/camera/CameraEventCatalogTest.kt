package app.orchard.tv.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class CameraEventCatalogTest {
    private val catalog = CameraEventCatalog.parse(File("src/main/assets/camera_events.json").readText())

    @Test fun chinaC700BabyCry() {
        assertEquals(CameraEventKind.BabyCry, catalog.kind("chuangmi.camera.81ac1", 8, 7))
    }

    @Test fun globalC700BabyCry() {
        assertEquals(CameraEventKind.BabyCry, catalog.kind("chuangmi.camera.081ae2", 8, 1))
    }

    @Test fun otherC700Events() {
        val model = "chuangmi.camera.81ac1"
        assertEquals(CameraEventKind.Motion, catalog.kind(model, 8, 10))
        assertEquals(CameraEventKind.Person, catalog.kind(model, 8, 2))
        assertEquals(CameraEventKind.LoudSound, catalog.kind(model, 8, 11))
        assertEquals(CameraEventKind.Pet, catalog.kind(model, 8, 6))
    }

    @Test fun unknownTripleIsNotGuessed() {
        assertNull(catalog.kind("chuangmi.camera.81ac1", 8, 1))
        assertNull(catalog.kind("chuangmi.camera.81ac1", 9, 7))
        assertNull(catalog.kind("chuangmi.camera.unknown", 8, 7))
    }

    @Test fun kindsForModelListsOnlyItsEvents() {
        assertEquals(
            listOf(
                CameraEventKind.BabyCry, CameraEventKind.Motion, CameraEventKind.Person,
                CameraEventKind.LoudSound, CameraEventKind.Pet,
            ),
            catalog.kindsFor("chuangmi.camera.81ac1"),
        )
        assertEquals(listOf(CameraEventKind.BabyCry), catalog.kindsFor("chuangmi.camera.081ae2"))
        assertNull(catalog.kindsFor("xiaomi.camera.unknown"))
    }

    @Test fun doorbellEvents() {
        val model = "madv.cateye.mi3iot"
        assertEquals(CameraEventKind.Tamper, catalog.kind(model, 2, 1))
        assertEquals(CameraEventKind.Doorbell, catalog.kind(model, 2, 2))
        assertEquals(CameraEventKind.SomeoneAtDoor, catalog.kind(model, 2, 3))
        assertEquals(CameraEventKind.SomeonePassedBy, catalog.kind(model, 2, 4))
        assertEquals(
            listOf(
                CameraEventKind.Doorbell, CameraEventKind.SomeoneAtDoor,
                CameraEventKind.SomeonePassedBy, CameraEventKind.Tamper,
            ),
            catalog.kindsFor(model),
        )
    }
}
