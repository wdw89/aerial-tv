package app.orchard.tv.camera

import android.content.Context
import org.json.JSONObject

/**
 * The seam from the MQTT service (main source set) to the camera overlay (camera source set).
 * Reflective so the launcher builds compile without the AAR/engine classes.
 */
object CameraAlertHost {
    fun show(context: Context, camera: CameraDevice, event: CameraEvent, kind: CameraEventKind): Boolean {
        if (!CameraAlerts.supported()) return false
        val request = JSONObject()
            .put("did", camera.did)
            .put("name", camera.name)
            .put("model", camera.model)
            .put("ip", camera.ip)
            .put("channel", camera.channel)
            .put("siid", event.siid)
            .put("eiid", event.eiid)
            .put("kind", kind.key)
            .put("duration", CameraAlertPrefs.popupSeconds(context))
            .put("quality", CameraAlertPrefs.quality(context))
            .put("corner", CameraAlertPrefs.corner(context))
            .put("size", CameraAlertPrefs.popupSize(context))
            .put("sound", CameraAlertPrefs.sound(context))
        return try {
            val impl = Class.forName("app.orchard.tv.camera.CameraPopupImpl")
            impl.getMethod("show", Context::class.java, String::class.java)
                .invoke(null, context, request.toString()) as Boolean
        } catch (e: Throwable) {
            false
        }
    }

    /** Debug-only overlay window with a fake camera; used to check the remote keys. */
    fun showFake(context: Context): Boolean {
        if (!CameraAlerts.supported()) return false
        val request = JSONObject()
            .put("did", "fake-popup")
            .put("name", "测试摄像头")
            .put("model", "chuangmi.camera.81ac1")
            .put("kind", "baby_cry")
            .put("duration", 60)
            .put("corner", CameraAlertPrefs.corner(context))
            .put("size", CameraAlertPrefs.popupSize(context))
        return try {
            val impl = Class.forName("app.orchard.tv.camera.CameraPopupImpl")
            impl.getMethod("showFake", Context::class.java, String::class.java)
                .invoke(null, context, request.toString()) as Boolean
        } catch (e: Throwable) {
            false
        }
    }

    fun dismiss() {
        runCatching {
            Class.forName("app.orchard.tv.camera.CameraPopupImpl")
                .getMethod("dismiss").invoke(null)
        }
    }

    fun isShowing(): Boolean = runCatching {
        Class.forName("app.orchard.tv.camera.CameraPopupImpl")
            .getMethod("isShowing").invoke(null) as Boolean
    }.getOrDefault(false)
}
