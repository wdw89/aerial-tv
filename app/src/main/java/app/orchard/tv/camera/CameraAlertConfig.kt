package app.orchard.tv.camera

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** One camera that may raise alerts; the DID is Xiaomi's device id, the model its MIoT model. */
data class CameraDevice(
    val did: String,
    val name: String,
    val model: String,
    val alerts: Boolean = true,
    val ip: String = "",
    val channel: String = "",
)

/**
 * The cameras alerts are enabled for. Kept separate from the Mi Home account: a camera can be
 * listed here before the account that owns it is signed in, and the alert catalog is keyed by
 * model, not by the listing order.
 */
object CameraAlertConfig {
    private const val PREFS = "camera_alert_config"
    private const val KEY_CAMERAS = "cameras"

    /** Bumped when the list changes, so Home can add or remove camera tiles while it is open. */
    var version by mutableIntStateOf(0); private set

    fun cameras(context: Context): List<CameraDevice> {
        val raw = prefs(context).getString(KEY_CAMERAS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                CameraDevice(
                    o.optString("did"), o.optString("name"), o.optString("model"),
                    o.optBoolean("alerts", true), o.optString("ip"), o.optString("channel"),
                )
            }.filter { it.did.isNotEmpty() }
        }.getOrDefault(emptyList())
    }

    fun add(context: Context, camera: CameraDevice) {
        val list = cameras(context).filterNot { it.did == camera.did } + camera
        save(context, list)
    }

    fun remove(context: Context, did: String) {
        save(context, cameras(context).filterNot { it.did == did })
    }

    /** Updates a camera's address after a session found it somewhere the saved list did not. */
    fun updateIp(context: Context, did: String, ip: String) {
        if (did.isEmpty() || ip.isEmpty()) return
        val list = cameras(context)
        if (list.none { it.did == did && it.ip != ip }) return
        save(context, list.map { if (it.did == did) it.copy(ip = ip) else it })
    }

    fun save(context: Context, cameras: List<CameraDevice>) {
        val array = JSONArray()
        cameras.forEach { c ->
            array.put(JSONObject().put("did", c.did).put("name", c.name).put("model", c.model).put("alerts", c.alerts)
                .put("ip", c.ip).put("channel", c.channel))
        }
        prefs(context).edit { putString(KEY_CAMERAS, array.toString()) }
        version++
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
