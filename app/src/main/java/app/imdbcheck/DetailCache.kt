package app.imdbcheck

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

/** Schreibt erst in eine Nebendatei und tauscht dann aus, damit nie eine halbe Datei übrig bleibt. */
internal fun writeSafely(file: File, text: String) {
    val tmp = File(file.parentFile, file.name + ".tmp")
    FileOutputStream(tmp).use {
        it.write(text.toByteArray(Charsets.UTF_8))
        it.fd.sync()
    }
    tmp.renameTo(file)
}

/**
 * Zwischenspeicher für Detailseiten (Arbeitsspeicher + Datei): Schon einmal geöffnete Titel sind
 * sofort da und werden erst nach [MAX_AGE] im Hintergrund neu geladen. Nur in IO-Threads benutzen.
 */
internal class DetailCache<T : Any>(
    private val prefix: String,
    private val write: (T) -> JSONObject,
    private val read: (JSONObject) -> T,
) {
    class Saved<T>(val value: T, private val time: Long) {
        val fresh get() = System.currentTimeMillis() - time in 0 until MAX_AGE
    }

    private val memory = ConcurrentHashMap<String, Saved<T>>()

    private fun file(key: String) = File(dir, "$prefix-${key.filter { it.isLetterOrDigit() }}.json")

    fun get(key: String): Saved<T>? = memory[key] ?: runCatching {
        val o = JSONObject(file(key).readText())
        Saved(read(o.getJSONObject("v")), o.getLong("t"))
    }.getOrNull()?.also { memory[key] = it }

    /** Nur aus dem Arbeitsspeicher, auch im Main-Thread erlaubt. */
    fun peek(key: String): T? = memory[key]?.value

    fun put(key: String, value: T) {
        val now = System.currentTimeMillis()
        memory[key] = Saved(value, now)
        runCatching {
            dir.mkdirs()
            writeSafely(file(key), JSONObject().put("t", now).put("v", write(value)).toString())
        }
    }

    companion object {
        private const val MAX_AGE = 6 * 3600_000L
        lateinit var dir: File

        /** Lange nicht mehr geladene Titel entfernen. */
        fun trim() {
            val limit = System.currentTimeMillis() - 60 * 24 * 3600_000L
            dir.listFiles()?.forEach { if (it.lastModified() < limit) it.delete() }
        }
    }
}

internal fun TitleInfo.toJson(): JSONObject = JSONObject()
    .put("id", id).put("title", title).put("kind", kind)
    .put("original", originalTitle ?: JSONObject.NULL)
    .put("year", year ?: JSONObject.NULL).put("endYear", endYear ?: JSONObject.NULL)
    .put("rating", rating ?: JSONObject.NULL).put("votes", votes ?: JSONObject.NULL)
    .put("poster", poster ?: JSONObject.NULL).put("plot", plot ?: JSONObject.NULL)
    .put("genres", JSONArray(genres)).put("runtime", runtimeMin ?: JSONObject.NULL)

internal fun titleFromJson(o: JSONObject) = TitleInfo(
    id = o.getString("id"), title = o.optString("title"), originalTitle = o.optStr("original"),
    kind = o.optString("kind", "tvSeries"), year = o.optIntOrNull("year"), endYear = o.optIntOrNull("endYear"),
    rating = o.optDoubleOrNull("rating"), votes = o.optIntOrNull("votes"), poster = o.optStr("poster"),
    plot = o.optStr("plot"),
    genres = o.arr("genres")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
    runtimeMin = o.optIntOrNull("runtime"),
)

internal fun episodesToJson(list: List<Episode>): JSONObject {
    val arr = JSONArray()
    list.forEach { e ->
        arr.put(
            JSONObject().put("id", e.id).put("s", e.season).put("n", e.number).put("title", e.title)
                .put("r", e.rating ?: JSONObject.NULL).put("v", e.votes ?: JSONObject.NULL)
                .put("d", e.date ?: JSONObject.NULL)
        )
    }
    return JSONObject().put("items", arr)
}

internal fun episodesFromJson(o: JSONObject): List<Episode> {
    val out = ArrayList<Episode>()
    o.getJSONArray("items").forEachObj { e ->
        out += Episode(
            id = e.optString("id"), season = e.optInt("s"), number = e.optInt("n"), title = e.optString("title"),
            rating = e.optDoubleOrNull("r"), votes = e.optIntOrNull("v"), date = e.optStr("d"),
        )
    }
    return out
}

internal fun ShowStatus.toJson(): JSONObject = JSONObject()
    .put("status", status ?: JSONObject.NULL).put("next", next?.toJson() ?: JSONObject.NULL)

internal fun statusFromJson(o: JSONObject) =
    ShowStatus(o.optStr("status"), o.obj("next")?.let { NextEpisode.fromJson(it) })
