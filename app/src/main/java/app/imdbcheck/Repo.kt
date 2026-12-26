package app.imdbcheck

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object Settings {
    private lateinit var prefs: SharedPreferences

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    var omdbKey: String
        get() = prefs.getString("omdbKey", "") ?: ""
        set(v) = prefs.edit().putString("omdbKey", v.trim()).apply()

    var germanTitles: Boolean
        get() = prefs.getBoolean("germanTitles", true)
        set(v) = prefs.edit().putBoolean("germanTitles", v).apply()

    var lastRefresh: Long
        get() = prefs.getLong("lastRefresh", 0L)
        set(v) = prefs.edit().putLong("lastRefresh", v).apply()

    var heatmapHorizontal: Boolean
        get() = prefs.getBoolean("heatmapHorizontal", false)
        set(v) = prefs.edit().putBoolean("heatmapHorizontal", v).apply()

    var sort: String
        get() = prefs.getString("sort", "rating") ?: "rating"
        set(v) = prefs.edit().putString("sort", v).apply()
}

/** Hält „Meine Liste“ (als JSON-Datei auf dem Handy) und einen kleinen Speicher für Details. */
object Repo {
    /** Für Arbeiten, die einen Bildschirmwechsel überleben sollen (Aktualisieren, Hinzufügen). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var file: File
    var items by mutableStateOf<List<ListItem>>(emptyList())
        private set
    var categories by mutableStateOf<List<String>>(emptyList())
        private set

    private val titleCache = java.util.concurrent.ConcurrentHashMap<String, TitleInfo>()
    private val episodeCache = java.util.concurrent.ConcurrentHashMap<String, List<Episode>>()
    private val statusCache = java.util.concurrent.ConcurrentHashMap<String, ShowStatus>()

    // ---------- Top 50 Serien ----------
    private lateinit var topFile: File
    var top by mutableStateOf<List<TitleInfo>>(emptyList())
        private set
    var topUpdated by mutableStateOf(0L)
        private set

    private fun TitleInfo.toTopJson(): JSONObject = JSONObject()
        .put("id", id).put("title", title).put("kind", kind)
        .put("original", originalTitle ?: JSONObject.NULL)
        .put("year", year ?: JSONObject.NULL).put("endYear", endYear ?: JSONObject.NULL)
        .put("rating", rating ?: JSONObject.NULL).put("votes", votes ?: JSONObject.NULL)
        .put("poster", poster ?: JSONObject.NULL)

    private fun topFromJson(o: JSONObject) = TitleInfo(
        id = o.getString("id"), title = o.optString("title"), originalTitle = o.optStr("original"),
        kind = o.optString("kind", "tvSeries"), year = o.optIntOrNull("year"), endYear = o.optIntOrNull("endYear"),
        rating = o.optDoubleOrNull("rating"), votes = o.optIntOrNull("votes"), poster = o.optStr("poster"),
        plot = null, genres = emptyList(), runtimeMin = null,
    )

    /** Lädt die Top 50 (höchstens einmal täglich neu, außer [force]). */
    suspend fun loadTop(force: Boolean = false) {
        if (!force && top.isNotEmpty() && System.currentTimeMillis() - topUpdated < 24 * 3600_000L) return
        val list = withContext(Dispatchers.IO) { Imdb.topSeries(50) }
        top = list
        topUpdated = System.currentTimeMillis()
        withContext(Dispatchers.IO) {
            runCatching {
                val arr = JSONArray(); list.forEach { arr.put(it.toTopJson()) }
                topFile.writeText(JSONObject().put("updated", topUpdated).put("items", arr).toString())
            }
        }
    }

    // ---------- FSK ----------
    private lateinit var fskFile: File

    /** id → FSK („0“, „6“, „12“, „16“, „18“) oder „“ = keine deutsche Freigabe bekannt. */
    val fsk = mutableStateMapOf<String, String>()
    private val fskChecked = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val fskLoading = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun fskOf(id: String): String? = fsk[id]?.ifEmpty { null }

    /** Lädt fehlende FSK-Angaben im Hintergrund nach (gefundene alle 90 Tage, fehlende alle 7 Tage neu). */
    fun requestFsk(ids: List<String>, force: Boolean = false) {
        if (ids.isEmpty()) return
        appScope.launch { runCatching { ensureFsk(ids, force) } }
    }

    private suspend fun ensureFsk(ids: List<String>, force: Boolean) {
        val now = System.currentTimeMillis()
        val need = ids.distinct().filter { id ->
            val checked = fskChecked[id]
            val maxAge = if (fsk[id].isNullOrEmpty()) 7 * 24 * 3600_000L else 90 * 24 * 3600_000L
            (force || checked == null || now - checked > maxAge) && fskLoading.add(id)
        }
        if (need.isEmpty()) return
        try {
            for (chunk in need.chunked(20)) {
                val res = try {
                    withContext(Dispatchers.IO) { Imdb.fsk(chunk) }
                } catch (_: Exception) {
                    break // später erneut versuchen
                }
                val t = System.currentTimeMillis()
                res.forEach { (id, f) -> fsk[id] = f ?: ""; fskChecked[id] = t }
            }
            saveFsk()
        } finally {
            fskLoading.removeAll(need.toSet())
        }
    }

    private suspend fun saveFsk() {
        val o = JSONObject()
        fsk.toMap().forEach { (id, f) -> o.put(id, JSONObject().put("f", f).put("t", fskChecked[id] ?: 0L)) }
        withContext(Dispatchers.IO) {
            runCatching {
                val tmp = File(fskFile.parentFile, "fsk.json.tmp")
                tmp.writeText(o.toString())
                tmp.renameTo(fskFile)
            }
        }
    }

    // ---------- Streaming-Anbieter ----------
    private lateinit var streamFile: File

    /** id → Anbieter in Deutschland; leere Liste = derzeit keiner bekannt, kein Eintrag = noch nicht geladen. */
    val streams = mutableStateMapOf<String, List<StreamOffer>>()

    // Alles Folgende wird nur im Main-Thread angefasst
    private val streamChecked = HashMap<String, Long>()
    private val streamJobs = HashMap<String, Deferred<Unit>>()
    private var streamDirty = false
    private var streamSaving = false

    /** Angebote wechseln oft, deshalb nach 3 Tagen neu laden. */
    private fun streamsFresh(id: String): Boolean =
        id in streams && System.currentTimeMillis() - (streamChecked[id] ?: 0L) < 3 * 24 * 3600_000L

    /** Lädt die Anbieter eines Titels (läuft weiter, auch wenn der Bildschirm gewechselt wird). */
    suspend fun loadStream(q: StreamQuery, force: Boolean = false) {
        if (!force && streamsFresh(q.id)) return
        streamJobs.getOrPut(q.id) {
            appScope.async {
                try {
                    val offers = withContext(Dispatchers.IO) { JustWatch.offers(q) }
                    streams[q.id] = offers
                    streamChecked[q.id] = System.currentTimeMillis()
                    saveStreams()
                } finally {
                    streamJobs.remove(q.id)
                }
            }
        }.await()
    }

    /** Lädt fehlende Anbieter nacheinander nach; gibt nach mehreren Fehlern in Folge auf. */
    suspend fun loadStreams(queries: List<StreamQuery>) {
        var failed = 0
        for (q in queries) {
            if (streamsFresh(q.id)) continue
            try {
                loadStream(q)
                failed = 0
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (++failed >= 3) return // später erneut versuchen
            }
            delay(100)
        }
    }

    /** Speichert gebündelt, damit beim Nachladen vieler Titel nicht jedes Mal geschrieben wird. */
    private fun saveStreams() {
        streamDirty = true
        if (streamSaving) return
        streamSaving = true
        appScope.launch {
            try {
                while (streamDirty) {
                    delay(2000)
                    streamDirty = false
                    val snapshot = streams.toMap()
                    val times = HashMap(streamChecked)
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val o = JSONObject()
                            snapshot.forEach { (id, l) ->
                                val arr = JSONArray(); l.forEach { arr.put(it.toJson()) }
                                o.put(id, JSONObject().put("o", arr).put("t", times[id] ?: 0L))
                            }
                            val tmp = File(streamFile.parentFile, "streams.json.tmp")
                            tmp.writeText(o.toString())
                            tmp.renameTo(streamFile)
                        }
                    }
                }
            } finally {
                streamSaving = false
            }
        }
    }

    fun init(ctx: Context) {
        Settings.init(ctx)
        topFile = File(ctx.filesDir, "top50.json")
        runCatching {
            val o = JSONObject(topFile.readText())
            val arr = o.getJSONArray("items")
            top = (0 until arr.length()).map { topFromJson(arr.getJSONObject(it)) }
            topUpdated = o.optLong("updated")
        }
        fskFile = File(ctx.filesDir, "fsk.json")
        runCatching {
            val o = JSONObject(fskFile.readText())
            o.keys().forEach { id ->
                val e = o.optJSONObject(id) ?: return@forEach
                fsk[id] = e.optString("f", "")
                fskChecked[id] = e.optLong("t")
            }
        }
        streamFile = File(ctx.filesDir, "streams.json")
        runCatching {
            val o = JSONObject(streamFile.readText())
            o.keys().forEach { id ->
                val e = o.optJSONObject(id) ?: return@forEach
                streams[id] = StreamOffer.listFromJson(e.optJSONArray("o"))
                streamChecked[id] = e.optLong("t")
            }
        }
        file = File(ctx.filesDir, "list.json")
        runCatching {
            val text = file.readText()
            items = parse(text)
            categories = parseCategories(text)
        }
    }

    private fun parse(text: String): List<ListItem> {
        val root = JSONObject(text)
        val arr = root.optJSONArray("items") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { runCatching { ListItem.fromJson(it) }.getOrNull() }
        }
    }

    private fun parseCategories(text: String): List<String> {
        val a = JSONObject(text).optJSONArray("categories") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optString(it).ifBlank { null } }.distinct()
    }

    fun exportJson(): String {
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        return JSONObject().put("app", "ImdbCheck").put("version", 2)
            .put("categories", JSONArray(categories))
            .put("items", arr).toString(2)
    }

    /** Fügt importierte Einträge hinzu (vorhandene bleiben). Liefert die Anzahl neuer Einträge. */
    fun importJson(text: String): Int {
        val incoming = parse(text)
        val have = items.map { it.id }.toSet()
        val fresh = incoming.filter { it.id !in have }
        val cats = (categories + parseCategories(text) + incoming.flatMap { it.categories }).distinct()
        save(items + fresh, cats)
        return fresh.size
    }

    private fun save(list: List<ListItem>, cats: List<String> = categories) {
        items = list
        categories = cats
        runCatching {
            val tmp = File(file.parentFile, "list.json.tmp")
            tmp.writeText(exportJson())
            tmp.renameTo(file)
        }
    }

    fun contains(id: String) = items.any { it.id == id }

    fun add(item: ListItem) {
        if (contains(item.id)) return
        save(items + item)
    }

    fun remove(id: String) = save(items.filterNot { it.id == id })

    fun setWatched(id: String, watched: Boolean) =
        save(items.map { if (it.id == id) it.copy(watched = watched) else it })

    // ---------- Kategorien ----------

    /** Legt eine Kategorie an (falls neu) und liefert ihren Namen. */
    fun addCategory(name: String): String? {
        val n = name.trim()
        if (n.isEmpty()) return null
        categories.firstOrNull { it.equals(n, ignoreCase = true) }?.let { return it }
        save(items, categories + n)
        return n
    }

    fun renameCategory(old: String, new: String) {
        val n = new.trim()
        if (n.isEmpty() || n == old) return
        val target = categories.firstOrNull { it.equals(n, ignoreCase = true) && it != old } ?: n
        save(
            items.map { i -> if (old in i.categories) i.copy(categories = (i.categories.map { if (it == old) target else it }).distinct()) else i },
            categories.map { if (it == old) target else it }.distinct(),
        )
    }

    fun deleteCategory(name: String) = save(
        items.map { if (name in it.categories) it.copy(categories = it.categories - name) else it },
        categories - name,
    )

    fun toggleCategory(id: String, cat: String) = save(items.map {
        if (it.id != id) it
        else it.copy(categories = if (cat in it.categories) it.categories - cat else it.categories + cat)
    })

    private fun applyStatus(id: String, st: ShowStatus) {
        if (!contains(id)) return
        save(items.map { if (it.id == id) it.copy(status = st.status, next = st.next) else it })
    }

    private fun applyInfo(info: TitleInfo) {
        if (!contains(info.id)) return
        val now = System.currentTimeMillis()
        save(items.map {
            if (it.id != info.id) it else it.copy(
                title = info.title,
                yearText = info.yearText ?: it.yearText,
                year = info.year ?: it.year,
                kind = info.kind,
                poster = info.poster ?: it.poster,
                rating = info.rating ?: it.rating,
                votes = info.votes ?: it.votes,
                updatedAt = now,
            )
        })
    }

    // ---------- Netz ----------

    /** Titel-Details: erst IMDb, bei Fehler OMDb (falls Key eingetragen). */
    suspend fun title(id: String, force: Boolean = false, minimal: Boolean = false): TitleInfo =
        withContext(Dispatchers.IO) {
            if (!force) titleCache[id]?.let { return@withContext it }
            val info = try {
                Imdb.title(id, minimal)
            } catch (e: Exception) {
                if (Settings.omdbKey.isBlank()) throw e
                Omdb.title(id)
            }
            if (!minimal) titleCache[id] = info
            withContext(Dispatchers.Main) { applyInfo(info) }
            info
        }

    suspend fun episodes(id: String, force: Boolean = false, onProgress: (Int) -> Unit = {}): List<Episode> =
        withContext(Dispatchers.IO) {
            if (!force) episodeCache[id]?.let { return@withContext it }
            val eps = try {
                Imdb.episodes(id, onProgress)
            } catch (e: Exception) {
                if (Settings.omdbKey.isBlank()) throw e
                Omdb.episodes(id, onProgress)
            }
            val sorted = eps.distinctBy { it.season to it.number }.sortedWith(compareBy({ it.season }, { it.number }))
            episodeCache[id] = sorted
            sorted
        }

    suspend fun suggest(q: String): List<Suggestion> = withContext(Dispatchers.IO) { Imdb.suggest(q) }

    /** Fügt einen Vorschlag hinzu und holt direkt die Wertung nach. */
    suspend fun addSuggestion(s: Suggestion, cats: List<String> = emptyList()) {
        val now = System.currentTimeMillis()
        add(
            ListItem(
                id = s.id, title = s.title, yearText = s.yearText, year = s.year, kind = s.kind,
                poster = s.poster, rating = null, votes = null, addedAt = now, updatedAt = 0L,
                categories = cats,
            )
        )
        runCatching { title(s.id, force = true, minimal = true) }
        if (s.isSeries) runCatching { showStatus(s.id, force = true) }
    }

    fun addInfo(info: TitleInfo, cats: List<String> = emptyList()) {
        val now = System.currentTimeMillis()
        add(
            ListItem(
                id = info.id, title = info.title, yearText = info.yearText, year = info.year, kind = info.kind,
                poster = info.poster, rating = info.rating, votes = info.votes, addedAt = now, updatedAt = now,
                categories = cats, status = statusCache[info.id]?.status, next = statusCache[info.id]?.next,
            )
        )
    }

    /** Serienstatus + nächste Folge (TVmaze). */
    suspend fun showStatus(id: String, force: Boolean = false): ShowStatus = withContext(Dispatchers.IO) {
        if (!force) statusCache[id]?.let { return@withContext it }
        val st = TvMaze.status(id)
        statusCache[id] = st
        withContext(Dispatchers.Main) { applyStatus(id, st) }
        st
    }

    /** Aktualisiert die Wertungen aller Einträge. Liefert die Anzahl der Fehler. */
    suspend fun refreshAll(onProgress: (done: Int, total: Int) -> Unit): Int {
        val ids = items.map { it.id }
        var errors = 0
        ids.forEachIndexed { i, id ->
            onProgress(i, ids.size)
            try { title(id, force = true, minimal = true) } catch (_: Exception) { errors++ }
            val item = items.firstOrNull { it.id == id }
            // Beendete Serien brauchen keinen neuen Sendetermin
            if (item != null && item.isSeries && item.status != "Ended") {
                runCatching { showStatus(id, force = true) }
            }
            delay(150)
        }
        onProgress(ids.size, ids.size)
        if (errors < ids.size) Settings.lastRefresh = System.currentTimeMillis()
        return errors
    }
}
