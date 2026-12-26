package app.imdbcheck

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Ein Anbieter, bei dem der Titel in Deutschland zu sehen ist. */
data class StreamOffer(
    val name: String,
    val type: Type,
    val url: String?,
    val icon: String?,
) {
    enum class Type(val label: String) {
        ABO("Im Abo"),
        FREE("Kostenlos"),
        RENT("Leihen oder kaufen"),
    }

    /** Zusatzkanal bei Amazon oder Apple (extra zu buchen). */
    val isChannel get() = name.endsWith("Channel")

    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("type", type.name)
        .put("url", url ?: JSONObject.NULL).put("icon", icon ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject): StreamOffer? {
            val type = Type.entries.firstOrNull { it.name == o.optString("type") } ?: return null
            return StreamOffer(o.optStr("name") ?: return null, type, o.optStr("url"), o.optStr("icon"))
        }

        fun listFromJson(a: JSONArray?): List<StreamOffer> =
            (0 until (a?.length() ?: 0)).mapNotNull { i -> a?.optJSONObject(i)?.let(::fromJson) }
    }
}

/** Was JustWatch zum Wiederfinden eines IMDb-Titels braucht. */
data class StreamQuery(val id: String, val titles: List<String>, val year: Int?, val isSeries: Boolean)

/**
 * JustWatch (dieselbe Schnittstelle, die justwatch.com nutzt, ohne Key): Anbieter in Deutschland.
 * Gesucht wird nach Titel, zugeordnet über die IMDb-ID.
 */
object JustWatch {
    private const val ENDPOINT = "https://apis.justwatch.com/graphql"
    private const val IMAGES = "https://images.justwatch.com"

    private const val QUERY = """
        query GetSearchTitles(${'$'}searchTitlesFilter: TitleFilter!, ${'$'}country: Country!, ${'$'}language: Language!,
            ${'$'}first: Int!, ${'$'}formatOfferIcon: ImageFormat, ${'$'}filter: OfferFilter!) {
          popularTitles(country: ${'$'}country, filter: ${'$'}searchTitlesFilter, first: ${'$'}first, sortBy: POPULAR, sortRandomSeed: 0) {
            edges { node { ...TitleDetails } }
          }
        }
        fragment TitleDetails on MovieOrShowOrSeasonOrEpisode {
          id
          objectType
          content(country: ${'$'}country, language: ${'$'}language) { title originalReleaseYear ...FullContentDetails }
          offers(country: ${'$'}country, platform: WEB, filter: ${'$'}filter) {
            monetizationType
            standardWebURL
            package { clearName icon(profile: S100, format: ${'$'}formatOfferIcon) }
          }
        }
        fragment FullContentDetails on MovieOrShowOrSeasonContent { externalIds { imdbId } }
    """

    /** Anbieter eines Titels; leere Liste = derzeit nirgends verfügbar oder bei JustWatch unbekannt. */
    fun offers(q: StreamQuery): List<StreamOffer> = offers(q) { Http.postJson(ENDPOINT, it) }

    internal fun offers(q: StreamQuery, post: (String) -> String): List<StreamOffer> {
        val titles = q.titles.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy(::norm)
        val seen = mutableListOf<JSONObject>()
        for (t in titles) {
            val nodes = search(JSONObject().put("searchQuery", t), post)
            nodes.firstOrNull { imdbId(it) == q.id }?.let { return parseOffers(it) }
            seen += nodes
        }
        // Allerweltstitel („Es“, „Dark“): zusätzlich auf Jahr und Art eingrenzen
        if (q.year != null) for (t in titles) {
            val filter = JSONObject().put("searchQuery", t)
                .put("objectTypes", JSONArray().put(if (q.isSeries) "SHOW" else "MOVIE"))
                .put("releaseYear", JSONObject().put("min", q.year - 1).put("max", q.year + 1))
            val nodes = try { search(filter, post) } catch (_: IOException) { break }
            nodes.firstOrNull { imdbId(it) == q.id }?.let { return parseOffers(it) }
            seen += nodes
        }
        // Einträge ohne IMDb-ID: nur bei gleichem Titel, gleicher Art und passendem Jahr
        val names = titles.map(::norm).toSet()
        return seen.firstOrNull { n ->
            val c = n.obj("content")
            val y = c?.optIntOrNull("originalReleaseYear")
            imdbId(n) == null && norm(c?.optStr("title") ?: "") in names &&
                n.optString("objectType") == (if (q.isSeries) "SHOW" else "MOVIE") &&
                y != null && q.year != null && y in q.year - 1..q.year + 1
        }?.let(::parseOffers) ?: emptyList()
    }

    private fun search(filter: JSONObject, post: (String) -> String): List<JSONObject> {
        val vars = JSONObject()
            .put("searchTitlesFilter", filter)
            .put("country", "DE").put("language", "de").put("first", 10)
            .put("formatOfferIcon", "PNG")
            .put("filter", JSONObject().put("bestOnly", true))
        val body = JSONObject().put("operationName", "GetSearchTitles").put("variables", vars).put("query", QUERY)
        val res = JSONObject(post(body.toString()))
        val conn = res.obj("data")?.obj("popularTitles")
            ?: throw IOException("JustWatch: " + (res.arr("errors")?.optJSONObject(0)?.optStr("message") ?: "keine Daten"))
        val out = mutableListOf<JSONObject>()
        conn.arr("edges")?.forEachObj { e -> e.obj("node")?.let(out::add) }
        return out
    }

    private fun imdbId(node: JSONObject): String? = node.obj("content")?.obj("externalIds")?.optStr("imdbId")

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    private fun parseOffers(node: JSONObject): List<StreamOffer> {
        val out = mutableListOf<StreamOffer>()
        node.arr("offers")?.forEachObj { o ->
            val type = when (o.optString("monetizationType")) {
                "FLATRATE", "FLATRATE_AND_BUY" -> StreamOffer.Type.ABO
                "FREE", "ADS", "FAST" -> StreamOffer.Type.FREE
                "RENT", "BUY" -> StreamOffer.Type.RENT
                else -> return@forEachObj // z. B. Kino
            }
            val p = o.obj("package") ?: return@forEachObj
            val name = p.optStr("clearName")?.let(::serviceName) ?: return@forEachObj
            out += StreamOffer(
                name = name,
                type = type,
                url = o.optStr("standardWebURL")?.takeIf { it.startsWith("https://") || it.startsWith("http://") },
                icon = p.optStr("icon")?.let { if (it.startsWith("/")) IMAGES + it else it },
            )
        }
        // Werbe-Tarife, Leihen + Kaufen usw. je Dienst zusammenfassen; eigene Dienste vor Zusatzkanälen
        return out.distinctBy { it.type to it.name }.sortedWith(compareBy({ it.type }, { it.isChannel }))
    }

    /** „Netflix Standard with Ads“ → „Netflix“ */
    private fun serviceName(s: String) =
        s.trim().replace(Regex("\\s+((Standard|Basic)\\s+)?with Ads$", RegexOption.IGNORE_CASE), "")
}
