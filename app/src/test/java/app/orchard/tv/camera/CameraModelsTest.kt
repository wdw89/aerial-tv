package app.orchard.tv.camera

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraModelsTest {
    @Test fun c700HasPanAndTilt() {
        assertTrue(CameraModels.motorised("chuangmi.camera.81ac1"))
        assertTrue(CameraModels.motorised("chuangmi.camera.081ae2"))
    }

    @Test fun fourCHasPanAndTiltButNoAlerts() {
        assertTrue(CameraModels.motorised("xiaomi.camera.c302"))
        assertTrue(CameraModels.videoOnly("xiaomi.camera.c302"))
    }

    @Test fun doorbellAnd4CNeedSpecialHandling() {
        assertTrue(CameraModels.battery("madv.cateye.mi3iot"))
        assertTrue(CameraModels.prefersSoftware("xiaomi.camera.c302"))
        assertFalse(CameraModels.battery("chuangmi.camera.81ac1"))
    }
}
