package app.orchard.tv.camera

import org.json.JSONObject

/**
 * The small seam to the Go bridge, which only the camera flavors carry. Reflective on purpose:
 * the launcher APKs compile this file without the AAR and never load `CameraBridgeImpl`.
 */
object CameraBridge {
    fun call(method: String, request: JSONObject = JSONObject()): JSONObject {
        if (!CameraAlerts.supported()) {
            return JSONObject().put("ok", false).put("error", "camera build required")
        }
        return try {
            val impl = Class.forName("app.orchard.tv.camera.CameraBridgeImpl")
            val text = impl.getMethod("call", String::class.java, String::class.java)
                .invoke(null, method, request.toString()) as String
            JSONObject(text)
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.cause?.message ?: e.message ?: e.javaClass.simpleName)
        }
    }

    fun JSONObject.isOk(): Boolean = optBoolean("ok", false)

    fun JSONObject.errorText(): String = optString("error", "unknown error")
}
