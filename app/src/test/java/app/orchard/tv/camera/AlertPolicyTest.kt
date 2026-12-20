package app.orchard.tv.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertPolicyTest {
    private val camera = CameraDevice("did-1", "C700", "chuangmi.camera.81ac1")
    private val settings = AlertPolicySettings()
    private var clock = 1_000_000L
    private val policy = AlertPolicy { clock }

    private fun event(kind: CameraEventKind?, siid: Int = 8, eiid: Int = 7) =
        CameraEvent("did-1", siid, eiid, "[]", clock, kind)

    private fun decide(event: CameraEvent = event(CameraEventKind.BabyCry), camera: CameraDevice? = this.camera, screenOn: Boolean = true, restricted: Boolean = false) =
        policy.decide(camera, event, settings, screenOn, restricted)

    @Test fun babyCryShowsOncePerCooldown() {
        assertTrue(decide() is AlertDecision.Show)
        clock += 1_000
        assertEquals(AlertDecision.Suppress("cooldown"), decide())
        clock += 60_000
        assertTrue(decide() is AlertDecision.Show)
    }

    @Test fun personIsNotOnByDefault() {
        assertEquals(AlertDecision.Suppress("kind_off"), decide(event(CameraEventKind.Person)))
    }

    @Test fun disabledKindIsFiltered() {
        assertEquals(AlertDecision.Suppress("kind_off"), decide(event(CameraEventKind.Motion)))
        assertTrue(decide(event(CameraEventKind.BabyCry)) is AlertDecision.Show)
    }

    @Test fun cameraEnablement() {
        assertEquals(AlertDecision.Suppress("camera_off"), decide(camera = this.camera.copy(alerts = false)))
        assertEquals(AlertDecision.Suppress("unknown_camera"), decide(camera = null))
    }

    @Test fun screenOffSuppresses() {
        assertEquals(AlertDecision.Suppress("screen_off"), decide(screenOn = false))
    }

    @Test fun restrictedModeSuppresses() {
        assertEquals(AlertDecision.Suppress("restricted"), decide(restricted = true))
    }

    @Test fun unknownEventIsNotGuessed() {
        assertEquals(AlertDecision.Suppress("unknown_event"), decide(event(null)))
    }

    @Test fun suppressedReasonsAreCounted() {
        decide(event(CameraEventKind.Motion))
        decide(screenOn = false)
        assertEquals(1, policy.suppressed("kind_off"))
        assertEquals(1, policy.suppressed("screen_off"))
        assertEquals(2L, policy.suppressedTotal)
    }

    @Test fun perCameraKindsOverrideGlobalSet() {
        val other = camera.copy(did = "did-2")
        val perCamera = AlertPolicySettings(
            enabledKinds = setOf(CameraEventKind.BabyCry, CameraEventKind.Person),
            enabledKindsByCamera = mapOf("did-1" to setOf(CameraEventKind.Person)),
        )
        val p = AlertPolicy { clock }
        assertTrue(p.decide(camera, event(CameraEventKind.Person), perCamera, true, false) is AlertDecision.Show)
        assertEquals(
            AlertDecision.Suppress("kind_off"),
            p.decide(camera, event(CameraEventKind.BabyCry), perCamera, true, false),
        )
        val otherEvent = CameraEvent("did-2", 8, 7, "[]", clock, CameraEventKind.BabyCry)
        assertTrue(p.decide(other, otherEvent, perCamera, true, false) is AlertDecision.Show)
    }
}
