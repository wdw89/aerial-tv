package app.orchard.tv.camera

import android.content.Context
import org.json.JSONObject

/** The alert kinds Aerial knows how to present; the label is localized by the UI. */
enum class CameraEventKind(val key: String) {
    BabyCry("baby_cry"),
    Motion("motion"),
    Person("person"),
    LoudSound("loud"),
    Pet("pet");

    companion object {
        fun of(key: String?): CameraEventKind? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Camera model → `siid`/`eiid` → alert kind, from `assets/camera_events.json`. A model or triple
 * that is not in the file is unknown and must not be guessed: the C700 China and global variants
 * use different ids for the same baby-cry event.
 */
class CameraEventCatalog private constructor(private val events: Map<String, Map<Pair<Int, Int>, CameraEventKind>>) {
    fun kind(model: String, siid: Int, eiid: Int): CameraEventKind? = events[model]?.get(siid to eiid)

    companion object {
        @Volatile private var cached: CameraEventCatalog? = null

        fun load(context: Context): CameraEventCatalog {
            cached?.let { return it }
            val text = context.assets.open("camera_events.json").bufferedReader().use { it.readText() }
            return parse(text).also { cached = it }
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
    }
}
