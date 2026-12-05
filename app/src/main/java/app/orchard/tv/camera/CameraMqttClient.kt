package app.orchard.tv.camera

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.eclipse.paho.mqttv5.client.IMqttToken
import org.eclipse.paho.mqttv5.client.MqttCallback
import org.eclipse.paho.mqttv5.client.MqttClient
import org.eclipse.paho.mqttv5.client.MqttConnectionOptions
import org.eclipse.paho.mqttv5.client.MqttDisconnectResponse
import org.eclipse.paho.mqttv5.client.persist.MemoryPersistence
import org.eclipse.paho.mqttv5.common.MqttException
import org.eclipse.paho.mqttv5.common.MqttMessage
import org.eclipse.paho.mqttv5.common.packet.MqttProperties
import org.json.JSONObject
import kotlin.concurrent.thread

data class CameraEvent(
    val did: String,
    val siid: Int,
    val eiid: Int,
    val arguments: String,
    val receivedAt: Long = System.currentTimeMillis(),
    val kind: CameraEventKind? = null,
)

/**
 * The cloud MQTT subscription: TLS on 8883, MQTT v5, one client per Aerial process. Paho's
 * automatic reconnect covers a broker that goes away; an initial failure retries with exponential
 * backoff (15 s, 30 s, 60 s, then 120 s) rather than hammering the broker.
 */
class CameraMqttClient(
    private val context: Context,
    private val onEvent: (CameraEvent) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var worker: Thread? = null
    private var client: MqttClient? = null
    private var stopped = false
    private var failures = 0

    @Volatile private var triedToken: String? = null

    /** Starts once; a second call while a connection is being made or is up does nothing. */
    @Synchronized
    fun start() {
        if (stopped || worker?.isAlive == true || client?.isConnected == true) return
        CameraMqttStatus.state = "connecting"
        worker = thread(name = "camera-mqtt", isDaemon = true) { connect() }
    }

    @Synchronized
    fun stop() {
        stopped = true
        handler.removeCallbacksAndMessages(null)
        runCatching { client?.disconnect() }
        runCatching { client?.close() }
        client = null
        CameraMqttStatus.connected = false
        CameraMqttStatus.state = "stopped"
    }

    /** Re-reads cameras after settings change and subscribes the new set on the live connection. */
    fun resubscribe() {
        val c = client
        if (c?.isConnected == true) {
            runCatching { subscribe(c) }.onFailure { fail(it) }
        } else {
            start()
        }
    }

    private fun connect() {
        val before = MqttAuthStore.load(context)
        if (!before.authorized) {
            CameraMqttStatus.state = "unauthorized"
            CameraMqttStatus.lastError = "not authorized"
            return
        }
        val auth = runCatching { XiaomiOAuth.refreshIfNeeded(context) }.getOrElse { before }
        if (!auth.authorized) {
            CameraMqttStatus.state = "reauth"
            CameraMqttStatus.lastError = "authorize again"
            return
        }
        try {
            val c = MqttClient(
                "ssl://${XiaomiOAuth.brokerHost(auth.region)}:8883",
                auth.deviceId,
                MemoryPersistence(),
            )
            c.setCallback(callback)
            triedToken = auth.accessToken
            val options = MqttConnectionOptions().apply {
                userName = XiaomiOAuth.CLIENT_ID
                password = auth.accessToken?.toByteArray(Charsets.UTF_8)
                isCleanStart = true
                isAutomaticReconnect = true
                maxReconnectDelay = 60_000
                connectionTimeout = 15
                keepAliveInterval = 60
            }
            synchronized(this) { client = c }
            c.connect(options)
        } catch (e: Exception) {
            synchronized(this) { client = null }
            fail(e)
        }
    }

    private val callback = object : MqttCallback {
        override fun connectComplete(reconnect: Boolean, serverURI: String?) {
            failures = 0
            // A successful CONNACK proves the token in the store is the one that works; this
            // also wins a race with an older client that reported the previous token rejected.
            if (triedToken == MqttAuthStore.load(context).accessToken) MqttAuthStore.markNeedsReauth(context, false)
            CameraMqttStatus.connected = true
            CameraMqttStatus.state = if (reconnect) "reconnected" else "connected"
            CameraMqttStatus.lastError = ""
            val c = client ?: return
            runCatching { subscribe(c) }.onFailure { fail(it) }
        }

        override fun disconnected(response: MqttDisconnectResponse?) {
            CameraMqttStatus.connected = false
            CameraMqttStatus.state = "reconnecting"
            CameraMqttStatus.lastError = response?.reasonString ?: "disconnected"
        }

        override fun mqttErrorOccurred(exception: MqttException?) {
            CameraMqttStatus.connected = false
            CameraMqttStatus.state = "reconnecting"
            CameraMqttStatus.lastError = exception?.message ?: "mqtt error"
        }

        override fun messageArrived(topic: String, message: MqttMessage) {
            runCatching { parse(topic, String(message.payload, Charsets.UTF_8)) }
                .onFailure { Log.w(TAG, "bad event on $topic", it) }
        }

        override fun deliveryComplete(token: IMqttToken?) {}

        override fun authPacketArrived(reasonCode: Int, properties: MqttProperties?) {}
    }

    private fun subscribe(c: MqttClient) {
        val cameras = CameraAlertConfig.cameras(context)
        if (cameras.isEmpty()) {
            Log.i(TAG, "no cameras configured")
            return
        }
        cameras.forEach { camera ->
            val topic = "device/${camera.did}/up/event_occured/#"
            c.subscribe(topic, 1)
            Log.i(TAG, "subscribed ${camera.name.ifEmpty { camera.did }}")
        }
    }

    private fun parse(topic: String, payload: String) {
        val parts = topic.split("/")
        if (parts.size < 6 || parts.getOrNull(3) != "event_occured") return
        val siid = parts.getOrNull(4)?.toIntOrNull() ?: return
        val eiid = parts.getOrNull(5)?.toIntOrNull() ?: return
        val did = parts.getOrNull(1).orEmpty()
        val arguments = runCatching {
            JSONObject(payload).optJSONObject("params")?.optJSONArray("arguments")?.toString() ?: "[]"
        }.getOrDefault("[]")
        val camera = CameraAlertConfig.cameras(context).firstOrNull { it.did == did }
        val kind = camera?.model?.takeIf { it.isNotEmpty() }?.let {
            CameraEventCatalog.load(context).kind(it, siid, eiid)
        }
        val event = CameraEvent(did, siid, eiid, arguments, kind = kind)
        CameraMqttStatus.lastEventAt = event.receivedAt
        CameraMqttStatus.lastEvent = "$siid/$eiid"
        CameraMqttStatus.lastKind = kind?.key ?: ""
        Log.i(TAG, "event ${event.did} siid=$siid eiid=$eiid kind=${kind?.key ?: "unknown"}")
        onEvent(event)
    }

    private fun fail(error: Throwable) {
        // An old client may fail after a new token has been saved (the service was restarted).
        // Its "not authorized" says nothing about the token that is current now.
        if (triedToken != null && triedToken != MqttAuthStore.load(context).accessToken) return
        CameraMqttStatus.connected = false
        CameraMqttStatus.lastError = error.message ?: error.javaClass.simpleName
        val text = CameraMqttStatus.lastError
        if (text.contains("not authorized", true) || text.contains("Not authorized", true)) {
            MqttAuthStore.markNeedsReauth(context, true)
            CameraMqttStatus.state = "reauth"
            return
        }
        CameraMqttStatus.state = "retrying"
        val delay = (15_000L shl failures.coerceAtMost(3)).coerceAtMost(120_000L)
        failures++
        Log.i(TAG, "connect failed: $text; retrying in ${delay / 1000}s")
        handler.postDelayed({ start() }, delay)
    }

    private companion object {
        const val TAG = "CameraMqtt"
    }
}
