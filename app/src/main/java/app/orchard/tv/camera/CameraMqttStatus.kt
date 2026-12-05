package app.orchard.tv.camera

import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

/** What the MQTT connection and the last event are doing; never contains a token. */
object CameraMqttStatus {
    @Volatile var connected = false
    @Volatile var state = "idle"
    @Volatile var lastError = ""
    @Volatile var lastEventAt = 0L
    @Volatile var lastEvent = ""
    @Volatile var lastKind = ""
    @Volatile var lastDecision = ""
    @Volatile var lastSuppressed = ""
    val suppressed = AtomicLong(0)

    fun reset() {
        connected = false
        state = "idle"
        lastError = ""
        lastEventAt = 0L
        lastEvent = ""
        lastKind = ""
        lastDecision = ""
        lastSuppressed = ""
        suppressed.set(0)
    }

    fun snapshot(): JSONObject = JSONObject()
        .put("connected", connected)
        .put("state", state)
        .put("lastError", lastError)
        .put("lastEventAt", lastEventAt)
        .put("lastEvent", lastEvent)
        .put("lastKind", lastKind)
        .put("lastDecision", lastDecision)
        .put("lastSuppressed", lastSuppressed)
        .put("suppressed", suppressed.get())
}
