package app.orchard.tv.camera

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * The pan/tilt capability of a model that is not in [CameraModels]. The public MIoT spec names
 * the `ptz-camera` property; a positive answer is cached in `model_specs.json`, so the next
 * open shows the controls without waiting.
 *
 * Only the capability is fetched here. The camera stream and the motor command stay in the
 * existing engine; an unknown model is still watchable when the lookup fails.
 */
object CameraModelSpec {
    private const val TAG = "CameraModelSpec"
    private const val FILE = "model_specs.json"

    @Volatile private var loaded = false
    private val cache = mutableMapOf<String, Boolean>()
    private val loading = mutableSetOf<String>()
    private val main = Handler(Looper.getMainLooper())

    /** A cached answer, or null when the model has not been looked up yet. */
    fun cached(context: Context, model: String): Boolean? {
        if (CameraModels.motorised(model)) return true
        load(context)
        synchronized(cache) { return cache[model] }
    }

    /**
     * Looks the model up once in the background. [onResult] runs on the main thread. A failed
     * lookup calls nothing: the camera stays video-only and the next open can retry.
     */
    fun probe(context: Context, model: String, onResult: (Boolean) -> Unit) {
        if (CameraModels.motorised(model)) {
            main.post { onResult(true) }
            return
        }
        load(context)
        synchronized(cache) {
            cache[model]?.let { value -> main.post { onResult(value) }; return }
            if (!loading.add(model)) return
        }
        thread(name = "camera-model-spec", isDaemon = true) {
            val ptz = runCatching { fetch(model) }.getOrNull()
            synchronized(cache) {
                if (ptz != null) cache[model] = ptz
                loading.remove(model)
            }
            if (ptz != null) {
                save(context, model, ptz)
                main.post { onResult(ptz) }
            }
        }
    }

    private fun fetch(model: String): Boolean? {
        val connection = URL("https://home.miot-spec.com/api/spec/$model").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 6_000
            connection.readTimeout = 6_000
            connection.setRequestProperty("User-Agent", "aerial-android")
            if (connection.responseCode != 200) return null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            if (json.optJSONObject("spec")?.optBoolean("available", false) != true) return null
            val services = json.optJSONArray("services") ?: return null
            for (i in 0 until services.length()) {
                val properties = services.optJSONObject(i)?.optJSONArray("properties") ?: continue
                for (j in 0 until properties.length()) {
                    if (properties.optJSONObject(j)?.optString("type") == "ptz-camera") {
                        Log.i(TAG, "auto model $model: ptz")
                        return true
                    }
                }
            }
            Log.i(TAG, "auto model $model: no ptz")
            return false
        } finally {
            connection.disconnect()
        }
    }

    private fun load(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val file = File(context.filesDir, FILE)
            runCatching {
                val root = JSONObject(file.readText())
                root.keys().forEach { model ->
                    val value = root.optJSONObject(model)?.optBoolean("pan_tilt", false) ?: false
                    cache[model] = value
                }
            }
            loaded = true
        }
    }

    private fun save(context: Context, model: String, ptz: Boolean) {
        synchronized(cache) {
            val file = File(context.filesDir, FILE)
            val root = runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }
            root.put(model, JSONObject().put("pan_tilt", ptz))
            runCatching {
                val tmp = File(context.filesDir, "$FILE.tmp")
                tmp.writeText(root.toString())
                if (!tmp.renameTo(file)) {
                    file.writeText(root.toString())
                    tmp.delete()
                }
            }
        }
    }
}
