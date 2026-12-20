package app.orchard.tv.camera

import android.content.Context
import app.orchard.tv.settings.AerialSettings
import org.json.JSONObject

/**
 * The camera alert state the phone page and diagnostics show. Tokens never go in here: only
 * whether there is one, when it expires, and whether Xiaomi rejected a refresh.
 */
object CameraAlertStatus {
    fun state(context: Context): JSONObject {
        val available = CameraAlerts.supported()
        val base = JSONObject()
            .put("available", available)
            .put("enabled", AerialSettings.cameraAlerts)
            .put("authorized", false)
            .put("needsReauth", false)
            .put("region", "cn")
            .put("deviceId", "")
        if (!available) {
            return base.put("mqtt", JSONObject().put("connected", false).put("state", "unavailable"))
                .put("events", org.json.JSONArray())
        }
        val auth = MqttAuthStore.load(context)
        val events = org.json.JSONArray()
        CameraEventList.snapshot().takeLast(10).forEach { e ->
            events.put(
                JSONObject().put("did", e.did).put("siid", e.siid).put("eiid", e.eiid)
                    .put("at", e.receivedAt),
            )
        }
        return base
            .put("authorized", auth.authorized)
            .put("needsReauth", auth.needsReauth)
            .put("region", auth.region)
            .put("deviceId", auth.deviceId)
            .put("expiresIn", auth.expiresInSeconds)
            .put("refreshDue", auth.refreshDue)
            .put("mqtt", CameraMqttStatus.snapshot())
            .put("mihome", JSONObject().apply {
                val account = MiHomeAuthStore.load(context)
                put("signedIn", account != null)
                put("needsReauth", MiHomeAuthStore.needsReauth(context))
                put("userId", account?.userId ?: "")
                put("region", account?.region ?: "cn")
            })
            .put("policy", JSONObject()
                .put("kinds", org.json.JSONArray().apply { CameraAlertPrefs.enabledKinds(context).forEach { put(it.key) } })
                .put("kindsByCamera", JSONObject().apply {
                    CameraAlertPrefs.kindsByCamera.forEach { (did, kinds) ->
                        put(did, org.json.JSONArray().apply { kinds.forEach { put(it.key) } })
                    }
                })
                .put("cooldown", CameraAlertPrefs.cooldownSeconds(context))
                .put("popup", CameraAlertPrefs.popupSeconds(context))
                .put("quality", CameraAlertPrefs.quality(context))
                .put("sound", CameraAlertPrefs.sound(context))
                .put("corner", CameraAlertPrefs.corner(context))
                .put("size", CameraAlertPrefs.popupSize(context))
                .put("fullscreenCamera", CameraAlertPrefs.fullscreenCamera(context))
                .put("fullscreenSoftware", CameraAlertPrefs.fullscreenSoftware(context))
                .put("gridSoftware", CameraAlertPrefs.gridSoftware(context)))
            .put("events", events)
            .put("cameras", org.json.JSONArray().apply {
                CameraAlertConfig.cameras(context).forEach { c ->
                    put(JSONObject().put("did", c.did).put("name", c.name).put("model", c.model).put("alerts", c.alerts)
                        .put("ip", c.ip).put("channel", c.channel))
                }
            })
    }
}
