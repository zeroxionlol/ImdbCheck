package app.imdbcheck

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.structuralEqualityPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object Settings {
    private lateinit var prefs: SharedPreferences
    private lateinit var tvMaze: SharedPreferences

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        tvMaze = ctx.getSharedPreferences("tvmaze", Context.MODE_PRIVATE)
    }

    /** TVmaze-Nummer einer Serie, 0 = noch nicht nachgeschlagen. */
    fun tvMazeId(imdbId: String): Int = tvMaze.getInt(imdbId, 0)
    fun setTvMazeId(imdbId: String, id: Int) = tvMaze.edit().putInt(imdbId, id).apply()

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

    /** IDs aller Einträge: ändert sich nur beim Hinzufügen und Entfernen, nicht bei neuen Wertungen. */
    val ids: Set<String> by derivedStateOf(structuralEqualityPolicy()) { items.mapTo(HashSet()) { it.id } }

    private val titleCache = DetailCache("titel", TitleInfo::toJson, ::titleFromJson)
    private val episodeCache = DetailCache("folgen", ::episodesToJson, ::episodesFromJson)
    private val statusCache = DetailCache("status", ShowStatus::toJson, ::statusFromJson)

    /** Titel und Folgennamen hängen von der eingestellten Sprache ab. */
    private fun langKey(id: String) = if (Settings.germanTitles) id + "de" else id

    /** Fertig, sobald Top 50, FSK und Anbieter von der Datei gelesen sind (läuft beim Start im Hintergrund). */
    private lateinit var cachesReady: Job

    // ---------- Top 50 Serien ----------
    private lateinit var topFile: File
    var top by mutableStateOf<List<TitleInfo>>(emptyList())
        private set
    var topUpdated by mutableStateOf(0L)
        private set

    /** Lädt die Top 50 (höchstens einmal täglich neu, außer [force]). */
    suspend fun loadTop(force: Boolean = false) {
        cachesReady.join()
        if (!force && top.isNotEmpty() && System.currentTimeMillis() - topUpdated < 24 * 3600_000L) return
        val list = withContext(Dispatchers.IO) { Imdb.topSeries(50) }
        top = list
        topUpdated = System.currentTimeMillis()
        withContext(Dispatchers.IO) {
            runCatching {
                val arr = JSONArray(); list.forEach { arr.put(it.toJson()) }
                writeSafely(topFile, JSONObject().put("updated", topUpdated).put("items", arr).toString())
            }
        }
    }

    // ---------- FSK ----------
    private lateinit var fskFile: File

    /** id → FSK („0“, „6“, „12“, „16“, „18“) oder „“ = keine deutsche Freigabe bekannt. */
    val fsk = mutableStateMapOf<String, String>()
    private val fskChecked = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val fskWrites = Mutex()
    private val fskLoading = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun fskOf(id: String): String? = fsk[id]?.ifEmpty { null }

    /** Lädt fehlende FSK-Angaben im Hintergrund nach (gefundene alle 90 Tage, fehlende alle 7 Tage neu). */
    fun requestFsk(ids: List<String>, force: Boolean = false) {
        if (ids.isEmpty()) return
        appScope.launch { runCatching { ensureFsk(ids, force) } }
    }

    private suspend fun ensureFsk(ids: List<String>, force: Boolean) {
        cachesReady.join()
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
                res.keys.forEach { fskChecked[it] = t }
                fsk.putAll(res.mapValues { it.value ?: "" })
            }
            saveFsk()
        } finally {
            fskLoading.removeAll(need.toSet())
        }
    }

    private suspend fun saveFsk() {
        val snapshot = fsk.toMap()
        fskWrites.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    val o = JSONObject()
                    snapshot.forEach { (id, f) -> o.put(id, JSONObject().put("f", f).put("t", fskChecked[id] ?: 0L)) }
                    writeSafely(fskFile, o.toString())
                }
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
        cachesReady.join()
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

    /**
     * Lädt fehlende Anbieter nach, zehn Titel je Anfrage. Bremst JustWatch, geht es nach einer Pause weiter;
     * nach mehreren anderen Fehlern in Folge wird später erneut versucht. Nur im Main-Thread aufrufen.
     */
    suspend fun loadStreams(queries: List<StreamQuery>) {
        cachesReady.join()
        val fails = Fails()
        val single = mutableListOf<StreamQuery>()
        for (chunk in queries.filterNot { streamsFresh(it.id) }.chunked(10)) {
            val open = chunk.filterNot { streamsFresh(it.id) }
            if (open.isEmpty()) continue
            // Läuft im appScope zu Ende, damit das Ergebnis bei einem Tab-Wechsel nicht verloren geht
            val found = attempt(fails) {
                appScope.async {
                    val res = withContext(Dispatchers.IO) { JustWatch.offersOfMany(open) }
                    val now = System.currentTimeMillis()
                    streams.putAll(res)
                    res.keys.forEach { streamChecked[it] = now }
                    if (res.isNotEmpty()) saveStreams()
                    res.keys
                }.await()
            }
            if (fails.giveUp) return
            single += open.filterNot { found != null && it.id in found }
            delay(200)
        }
        // Was die Sammelanfrage nicht eindeutig findet, gründlicher einzeln suchen
        for (q in single) {
            attempt(fails) { loadStream(q) }
            if (fails.giveUp) return
            delay(300)
        }
    }

    private class Fails {
        var inRow = 0
        val giveUp get() = inRow >= 3
    }

    /** Führt [block] aus und wartet, solange der Server bremst. null = fehlgeschlagen. */
    private suspend fun <T> attempt(fails: Fails, block: suspend () -> T): T? {
        repeat(6) {
            try {
                return block().also { fails.inRow = 0 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if ((e as? HttpException)?.tooMany != true) {
                    fails.inRow++
                    return null
                }
                delay(20_000)
            }
        }
        fails.inRow = 3
        return null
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
                            writeSafely(streamFile, o.toString())
                        }
                    }
                }
            } finally {
                streamSaving = false
            }
        }
    }

    fun init(ctx: Context) {
        if (::file.isInitialized) return
        Settings.init(ctx)
        topFile = File(ctx.filesDir, "top50.json")
        fskFile = File(ctx.filesDir, "fsk.json")
        streamFile = File(ctx.filesDir, "streams.json")
        DetailCache.dir = File(ctx.cacheDir, "details")
        // Nur die eigene Liste wird für das erste Bild gebraucht
        file = File(ctx.filesDir, "list.json")
        runCatching {
            val root = JSONObject(file.readText())
            items = parse(root)
            categories = parseCategories(root)
        }
        appScope.launch(Dispatchers.IO) {
            for ((list, cats) in listWrites) runCatching { writeSafely(file, listJson(list, cats).toString()) }
        }
        cachesReady = appScope.launch {
            val topJob = async(Dispatchers.IO) { runCatching { readTop() }.getOrNull() }
            val fskJob = async(Dispatchers.IO) { runCatching { readFsk() }.getOrNull() }
            val streamJob = async(Dispatchers.IO) { runCatching { readStreams() }.getOrNull() }
            val t = topJob.await(); val f = fskJob.await(); val s = streamJob.await()
            Snapshot.withMutableSnapshot {
                t?.let { (list, time) -> top = list; topUpdated = time }
                f?.let { fsk.putAll(it) }
                s?.let { (offers, times) -> streams.putAll(offers); streamChecked.putAll(times) }
            }
        }
        appScope.launch(Dispatchers.IO) { runCatching { DetailCache.trim() } }
    }

    private fun readTop(): Pair<List<TitleInfo>, Long> {
        val o = JSONObject(topFile.readText())
        val arr = o.getJSONArray("items")
        return (0 until arr.length()).map { titleFromJson(arr.getJSONObject(it)) } to o.optLong("updated")
    }

    private fun readFsk(): Map<String, String> {
        val o = JSONObject(fskFile.readText())
        val out = HashMap<String, String>()
        o.keys().forEach { id ->
            val e = o.optJSONObject(id) ?: return@forEach
            out[id] = e.optString("f", "")
            fskChecked[id] = e.optLong("t")
        }
        return out
    }

    private fun readStreams(): Pair<Map<String, List<StreamOffer>>, Map<String, Long>> {
        val o = JSONObject(streamFile.readText())
        val offers = HashMap<String, List<StreamOffer>>()
        val times = HashMap<String, Long>()
        o.keys().forEach { id ->
            val e = o.optJSONObject(id) ?: return@forEach
            offers[id] = StreamOffer.listFromJson(e.optJSONArray("o"))
            times[id] = e.optLong("t")
        }
        return offers to times
    }

    private fun parse(root: JSONObject): List<ListItem> {
        val arr = root.optJSONArray("items") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { runCatching { ListItem.fromJson(it) }.getOrNull() }
        }
    }

    private fun parseCategories(root: JSONObject): List<String> {
        val a = root.optJSONArray("categories") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optString(it).ifBlank { null } }.distinct()
    }

    private fun listJson(list: List<ListItem>, cats: List<String>): JSONObject {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        return JSONObject().put("app", "ImdbCheck").put("version", 2)
            .put("categories", JSONArray(cats))
            .put("items", arr)
    }

    fun exportJson(): String = listJson(items, categories).toString(2)

    /** Fügt importierte Einträge hinzu (vorhandene bleiben). Liefert die Anzahl neuer Einträge. */
    fun importJson(text: String): Int {
        val root = JSONObject(text)
        val incoming = parse(root)
        val have = items.map { it.id }.toSet()
        val fresh = incoming.filter { it.id !in have }
        val cats = (categories + parseCategories(root) + incoming.flatMap { it.categories }).distinct()
        save(items + fresh, cats)
        return fresh.size
    }

    /** Nur der jeweils neueste Stand wird geschrieben, sofort und im Hintergrund. */
    private val listWrites = Channel<Pair<List<ListItem>, List<String>>>(Channel.CONFLATED)

    private fun save(list: List<ListItem>, cats: List<String> = categories) {
        items = list
        categories = cats
        listWrites.trySend(list to cats)
    }

    fun contains(id: String) = id in ids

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
        val item = items.firstOrNull { it.id == id } ?: return
        if (item.status == st.status && item.next == st.next) return
        save(items.map { if (it.id == id) it.copy(status = st.status, next = st.next) else it })
    }

    private fun applyInfos(infos: Map<String, TitleInfo>) {
        if (infos.keys.none(::contains)) return
        val now = System.currentTimeMillis()
        save(items.map {
            val info = infos[it.id]
            if (info == null) it else it.copy(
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
            if (!force) titleCache.get(langKey(id))?.takeIf { it.fresh }?.let { return@withContext it.value }
            val info = try {
                Imdb.title(id, minimal)
            } catch (e: Exception) {
                if (Settings.omdbKey.isBlank()) throw e
                Omdb.title(id)
            }
            withContext(Dispatchers.Main) { applyInfos(mapOf(id to info)) }
            if (!minimal) titleCache.put(langKey(id), info)
            info
        }

    // Zuletzt gespeicherter Stand, auch wenn er älter ist: zum sofortigen Anzeigen, während neu geladen wird
    suspend fun savedTitle(id: String): TitleInfo? = withContext(Dispatchers.IO) { titleCache.get(langKey(id))?.value }
    suspend fun savedEpisodes(id: String): List<Episode>? = withContext(Dispatchers.IO) { episodeCache.get(langKey(id))?.value }
    suspend fun savedStatus(id: String): ShowStatus? = withContext(Dispatchers.IO) { statusCache.get(id)?.value }

    suspend fun episodes(id: String, force: Boolean = false, onProgress: (Int) -> Unit = {}): List<Episode> =
        withContext(Dispatchers.IO) {
            if (!force) episodeCache.get(langKey(id))?.takeIf { it.fresh }?.let { return@withContext it.value }
            val eps = try {
                Imdb.episodes(id, onProgress)
            } catch (e: Exception) {
                if (Settings.omdbKey.isBlank()) throw e
                Omdb.episodes(id, onProgress)
            }
            val sorted = eps.distinctBy { it.season to it.number }.sortedWith(compareBy({ it.season }, { it.number }))
            if (sorted.isNotEmpty()) episodeCache.put(langKey(id), sorted)
            sorted
        }

    /** Letzte Suchanfragen, damit Zurücklöschen und Zurückkehren ohne Wartezeit gehen. Nur im Main-Thread. */
    private val suggestCache = object : LinkedHashMap<String, List<Suggestion>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Suggestion>>?) = size > 60
    }

    fun savedSuggest(q: String): List<Suggestion>? = suggestCache[q.lowercase()]

    suspend fun suggest(q: String): List<Suggestion> =
        withContext(Dispatchers.IO) { Imdb.suggest(q) }.also { suggestCache[q.lowercase()] = it }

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
                categories = cats, status = statusCache.peek(info.id)?.status, next = statusCache.peek(info.id)?.next,
            )
        )
    }

    /** Serienstatus + nächste Folge (TVmaze). */
    suspend fun showStatus(id: String, force: Boolean = false): ShowStatus = withContext(Dispatchers.IO) {
        if (!force) statusCache.get(id)?.takeIf { it.fresh }?.let { saved ->
            withContext(Dispatchers.Main) { applyStatus(id, saved.value) }
            return@withContext saved.value
        }
        val st = loadStatus(id)
        withContext(Dispatchers.Main) { applyStatus(id, st) }
        statusCache.put(id, st)
        st
    }

    private suspend fun loadStatus(id: String): ShowStatus {
        repeat(2) {
            try {
                return TvMaze.status(id)
            } catch (e: HttpException) {
                if (!e.tooMany) throw e
                delay(5000) // zu viele Anfragen: TVmaze kurz Luft lassen
            }
        }
        return TvMaze.status(id)
    }

    /** Aktualisiert alle Einträge: erst die Wertungen (20 Titel je Abfrage), dann die Sendetermine. Liefert die Anzahl der Fehler. */
    suspend fun refreshAll(onProgress: (done: Int, total: Int) -> Unit): Int {
        // Beendete Serien brauchen keinen neuen Sendetermin
        fun running() = items.filter { it.isSeries && it.status != "Ended" }.map { it.id }

        val all = items.map { it.id }
        val total = all.size + running().size
        var done = 0
        var errors = 0
        var offline = false
        onProgress(0, total)
        for (chunk in all.chunked(20)) {
            val infos = if (offline) emptyMap() else try {
                withContext(Dispatchers.IO) { Imdb.titles(chunk) }
            } catch (_: Exception) {
                emptyMap()
            }
            applyInfos(infos)
            // Was die Sammelabfrage nicht liefert, einzeln holen (dort springt auch OMDb ein)
            var failed = 0
            for (id in chunk) {
                if (id in infos) continue
                if (offline) { errors++; continue }
                try {
                    title(id, force = true, minimal = true)
                    failed = 0
                } catch (_: Exception) {
                    errors++
                    if (++failed >= 3 && infos.isEmpty()) offline = true
                }
            }
            done += chunk.size
            onProgress(done, total)
        }
        if (!offline) coroutineScope {
            val open = running().iterator()
            repeat(3) {
                launch {
                    while (open.hasNext()) {
                        runCatching { showStatus(open.next(), force = true) }
                        onProgress(minOf(++done, total), total)
                    }
                }
            }
        }
        onProgress(total, total)
        if (errors < all.size) Settings.lastRefresh = System.currentTimeMillis()
        return errors
    }
}
