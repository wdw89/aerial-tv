package app.orchard.tv.camera

import android.content.Context
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

/** The alert kinds Aerial knows how to present; the label is localized by the UI. */
enum class CameraEventKind(val key: String) {
    BabyCry("baby_cry"),
    Motion("motion"),
    Person("person"),
    LoudSound("loud"),
    Pet("pet"),

    /** Doorbell events (Xiaomi Smart Doorbell 3 and family). */
    Doorbell("doorbell"),
    SomeoneAtDoor("at_door"),
    SomeonePassedBy("passed_by"),
    Tamper("tamper");

    companion object {
        fun of(key: String?): CameraEventKind? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Camera model → `siid`/`eiid` → alert kind. It starts with assets/camera_events.json and is
 * completed at runtime from the public MIoT spec for models that are not listed there, so a
 * new camera works without a code change. The fetched map is cached on the device.
 *
 * A model or triple that is still unknown is never guessed: the same event has different ids
 * on different models and regions.
 */
class CameraEventCatalog private constructor(
    initial: Map<String, Map<Pair<Int, Int>, CameraEventKind>>,
) {
    @Volatile private var events = initial

    fun kind(model: String, siid: Int, eiid: Int): CameraEventKind? =
        events[model]?.get(siid to eiid)

    fun hasModel(model: String): Boolean = events.containsKey(model)

    /** The alert kinds a model actually has, in the app's fixed order; null when unknown. */
    fun kindsFor(model: String): List<CameraEventKind>? =
        events[model]?.values?.toSet()?.sortedBy { it.ordinal }

    @Synchronized
    fun put(model: String, list: Map<Pair<Int, Int>, CameraEventKind>) {
        events = events + (model to list)
    }

    fun snapshot(): Map<String, Map<Pair<Int, Int>, CameraEventKind>> = events

    companion object {
        private const val TAG = "CameraEventCatalog"
        private const val AUTO_FILE = "camera_events_auto.json"

        @Volatile private var cached: CameraEventCatalog? = null
        @Volatile private var refreshing = false

        fun load(context: Context): CameraEventCatalog {
            cached?.let { return it }
            synchronized(this) {
                cached?.let { return it }
                val base = parse(
                    context.assets.open("camera_events.json").bufferedReader().use { it.readText() },
                )
                val auto = runCatching { File(context.filesDir, AUTO_FILE).readText() }.getOrNull()
                val merged = base.snapshot().toMutableMap()
                auto?.let {
                    val parsed = runCatching { parse(it) }.getOrNull()
                    parsed?.snapshot()?.forEach { (model, list) -> merged.putIfAbsent(model, list) }
                    if (parsed != null) Log.i(TAG, "auto cache: ${parsed.snapshot().size} models")
                }
                return CameraEventCatalog(merged).also { cached = it }
            }
        }

        /**
         * Fetches the MIoT spec for models not in the asset or the cache. Called on a
         * background thread by the alert service; MQTT starts immediately.
         */
        fun refresh(context: Context, models: Collection<String>) {
            if (refreshing) return
            val catalog = load(context)
            val missing = models.map { it.trim() }
                .filter { model ->
                    model.isNotEmpty() &&
                        (!catalog.hasModel(model) || catalog.kindsFor(model).isNullOrEmpty())
                }
                .distinct()
            if (missing.isEmpty()) return
            refreshing = true
            try {
                val added = mutableMapOf<String, Map<Pair<Int, Int>, CameraEventKind>>()
                for (model in missing) {
                    val list = fetchSpec(model) ?: continue
                    catalog.put(model, list)
                    added[model] = list
                }
                if (added.isNotEmpty()) saveAuto(context, added)
            } finally {
                refreshing = false
            }
        }

        fun parse(text: String): CameraEventCatalog {
            val models = JSONObject(text).getJSONObject("models")
            val result = mutableMapOf<String, Map<Pair<Int, Int>, CameraEventKind>>()
            models.keys().forEach { model ->
                val entries = models.getJSONObject(model).getJSONArray("events")
                val map = mutableMapOf<Pair<Int, Int>, CameraEventKind>()
                for (i in 0 until entries.length()) {
                    val e = entries.getJSONObject(i)
                    CameraEventKind.of(e.optString("kind"))?.let { map[e.getInt("siid") to e.getInt("eiid")] = it }
                }
                result[model] = map
            }
            return CameraEventCatalog(result)
        }

        private fun fetchSpec(model: String): Map<Pair<Int, Int>, CameraEventKind>? {
            val connection = try {
                URL("https://home.miot-spec.com/api/spec/$model").openConnection() as HttpURLConnection
            } catch (e: Exception) {
                return null
            }
            return try {
                connection.requestMethod = "GET"
                connection.connectTimeout = 6_000
                connection.readTimeout = 6_000
                connection.setRequestProperty("User-Agent", "aerial-android")
                if (connection.responseCode != 200) return null
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                parseSpec(body)?.also { Log.i(TAG, "auto catalog $model: ${it.size} events") }
            } catch (e: Exception) {
                Log.w(TAG, "auto catalog $model failed", e)
                null
            } finally {
                connection.disconnect()
            }
        }

        /** Maps the events of the public MIoT spec; null when the model has no spec. */
        fun parseSpec(text: String): Map<Pair<Int, Int>, CameraEventKind>? {
            val json = JSONObject(text)
            if (json.optJSONObject("spec")?.optBoolean("available", false) != true) return null
            val services = json.optJSONArray("services") ?: return null
            val out = mutableMapOf<Pair<Int, Int>, CameraEventKind>()
            for (i in 0 until services.length()) {
                val service = services.optJSONObject(i) ?: continue
                val siid = service.optInt("iid", -1)
                val entries = service.optJSONArray("events") ?: continue
                for (j in 0 until entries.length()) {
                    val event = entries.optJSONObject(j) ?: continue
                    val eiid = event.optInt("iid", -1)
                    val kind = kindOfType(event.optString("type")) ?: continue
                    if (siid >= 0 && eiid >= 0) out[siid to eiid] = kind
                }
            }
            return out
        }

        private fun kindOfType(type: String): CameraEventKind? = when (type) {
            "detected-babycry-event" -> CameraEventKind.BabyCry
            "object-motion" -> CameraEventKind.Motion
            "someone-appeared" -> CameraEventKind.Person
            "abnormal-sound", "louder-sound" -> CameraEventKind.LoudSound
            "pet-appeared" -> CameraEventKind.Pet
            "doorbell-ring" -> CameraEventKind.Doorbell
            "someone-at-the-door" -> CameraEventKind.SomeoneAtDoor
            "someone-passed-by" -> CameraEventKind.SomeonePassedBy
            "doorbell-forcibly-removed" -> CameraEventKind.Tamper
            else -> null
        }

        private fun saveAuto(
            context: Context,
            added: Map<String, Map<Pair<Int, Int>, CameraEventKind>>,
        ) {
            val file = File(context.filesDir, AUTO_FILE)
            val root = runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }
            val models = root.optJSONObject("models") ?: JSONObject().also { root.put("models", it) }
            added.forEach { (model, list) ->
                val array = JSONArray()
                list.forEach { (key, kind) ->
                    array.put(
                        JSONObject()
                            .put("siid", key.first)
                            .put("eiid", key.second)
                            .put("kind", kind.key),
                    )
                }
                models.put(model, JSONObject().put("events", array))
            }
            runCatching {
                val tmp = File(context.filesDir, "$AUTO_FILE.tmp")
                tmp.writeText(root.toString())
                if (!tmp.renameTo(file)) {
                    file.writeText(root.toString())
                    tmp.delete()
                }
            }.onFailure { Log.w(TAG, "cannot save auto catalog", it) }
        }
    }
}
