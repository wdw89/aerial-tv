package app.orchard.tv.camera

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraAlertsTest {
    @Test fun androidEightIsTheOldestSupported() {
        assertFalse(CameraAlerts.atLeastOreo(25))
        assertTrue(CameraAlerts.atLeastOreo(26))
        assertTrue(CameraAlerts.atLeastOreo(34))
    }
}
