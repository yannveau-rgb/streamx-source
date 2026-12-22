package eu.streamx.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private val wordSplitRe = Regex("[^\\p{L}\\p{N}]+")

/** Fautes acceptées dans un mot : aucune s'il est court (« dune », « ncis »), une à partir de 5 lettres, deux à partir de 8. */
internal fun typosAllowed(len: Int): Int = when { len >= 8 -> 2; len >= 5 -> 1; else -> 0 }

/**
 * Nombre de fautes entre deux mots (lettre fausse, oubliée, en trop, ou deux lettres inversées), ou -1 au-delà de `max`.
 * Avec `prefix`, `b` peut continuer après `a` : le dernier mot est souvent en cours de frappe.
 */
internal fun typoDistance(a: String, b: String, max: Int, prefix: Boolean = false): Int {
    if (b.length < a.length - max || (!prefix && b.length > a.length + max)) return -1
    val n = if (prefix) minOf(b.length, a.length + max) else b.length
    var prev2 = IntArray(n + 1)
    var prev = IntArray(n + 1) { it }
    var cur = IntArray(n + 1)
    for (i in 1..a.length) {
        cur[0] = i
        var rowMin = i
        for (j in 1..n) {
            val same = a[i - 1] == b[j - 1]
            var d = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (same) 0 else 1)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d = minOf(d, prev2[j - 2] + 1)
            cur[j] = d
            if (d < rowMin) rowMin = d
        }
        if (rowMin > max) return -1
        val t = prev2; prev2 = prev; prev = cur; cur = t
    }
    val r = if (prefix) prev.min() else prev[n]
    return if (r <= max) r else -1
}

/** Requête découpée une fois pour toutes, comparée ensuite à chaque titre du catalogue. */
internal class SearchQuery(normalized: String) {
    val words: List<String> = normalized.split(wordSplitRe).filter { it.isNotEmpty() }
    private val glued = words.joinToString("")

    private fun wordsOf(name: String): List<String> = normalize(name).split(wordSplitRe).filter { it.isNotEmpty() }

    /** Tous les mots dans n'importe quel ordre, ou le titre sans espaces ni tirets (« spiderman » trouve « Spider-Man »). */
    fun matchesWords(name: String): Boolean {
        if (words.isEmpty()) return false
        val w = wordsOf(name)
        // Collé à partir d'un début de mot seulement : « the ring » ne doit pas trouver « The Gathering ».
        if (glued.length >= 4 && w.indices.any { i -> w.subList(i, w.size).joinToString("").startsWith(glued) }) return true
        return words.size > 1 && words.all { q -> w.any { it.startsWith(q) } }
    }

    /** Nombre total de fautes pour retrouver tous les mots dans ce titre, ou -1 s'il ne correspond pas. */
    fun typos(name: String): Int {
        if (words.isEmpty() || words.all { typosAllowed(it.length) == 0 }) return -1
        val w = wordsOf(name)
        var total = 0
        for ((i, q) in words.withIndex()) {
            val max = typosAllowed(q.length)
            var best = -1
            for (t in w) {
                val d = typoDistance(q, t, max, prefix = i == words.lastIndex)
                if (d >= 0 && (best < 0 || d < best)) best = d
                if (best == 0) break
            }
            if (best < 0) return -1
            total += best
        }
        return total
    }
}

/** Genres reconnus dans la recherche : mots français et anglais, identifiants TMDB pour les films et pour les séries (0 = aucun). */
internal class SearchGenre(val words: List<String>, val movie: Int, val tv: Int)

private val SEARCH_GENRES = listOf(
    SearchGenre(listOf("action"), 28, 10759),
    SearchGenre(listOf("aventure", "adventure"), 12, 10759),
    SearchGenre(listOf("animation", "dessin anime", "cartoon"), 16, 16),
    SearchGenre(listOf("comedie", "comedy", "humour"), 35, 35),
    SearchGenre(listOf("policier", "crime", "polar"), 80, 80),
    SearchGenre(listOf("documentaire", "documentary"), 99, 99),
    SearchGenre(listOf("drame", "drama"), 18, 18),
    SearchGenre(listOf("famille", "familial", "family"), 10751, 10751),
    SearchGenre(listOf("fantastique", "fantasy"), 14, 10765),
    SearchGenre(listOf("histoire", "historique", "history"), 36, 0),
    SearchGenre(listOf("horreur", "epouvante", "horror"), 27, 0),
    SearchGenre(listOf("musical", "comedie musicale"), 10402, 0),
    SearchGenre(listOf("mystere", "mystery"), 9648, 9648),
    SearchGenre(listOf("romance", "romantique", "amour", "romantic"), 10749, 0),
    SearchGenre(listOf("science fiction", "sf", "sci fi"), 878, 10765),
    SearchGenre(listOf("thriller", "suspense"), 53, 0),
    SearchGenre(listOf("guerre", "war"), 10752, 10768),
    SearchGenre(listOf("western"), 37, 37),
)

/** « films d'horreur », « Comédies » ou « SF » → le genre ; null si la requête contient autre chose. */
internal fun searchGenreOf(query: String): SearchGenre? {
    val skip = setOf("film", "films", "movie", "movies", "serie", "series", "de", "d", "des", "genre", "show", "shows")
    val w = normalize(query).split(wordSplitRe).filter { it.isNotEmpty() }
    val kept = w.filter { it !in skip }.ifEmpty { return null }
    val full = kept.joinToString(" ")
    val single = kept.joinToString(" ") { if (it.length > 3) it.removeSuffix("s") else it }
    return SEARCH_GENRES.firstOrNull { full in it.words || single in it.words }
        ?: if (single.length < 6) null else SEARCH_GENRES.firstOrNull { g -> g.words.any { it.length >= 6 && typoDistance(single, it, 1) >= 0 } }
}

/** Titres du catalogue retrouvés par personne ou par genre. `person` : nom affiché, null pour un genre. */
class SearchExtra(val person: String?, val movies: List<Entry>, val series: List<Entry>) {
    fun isEmpty() = movies.isEmpty() && series.isEmpty()
}

/** Recherche par acteur, réalisateur ou genre : TMDB donne les titres, seuls ceux de l'abonnement sont gardés. */
object SearchPeople {
    private class Found(val person: String?, val movies: List<Tmdb.Trend>, val series: List<Tmdb.Trend>)

    private val cache = object : LinkedHashMap<String, Found>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Found>?) = size > 30
    }

    private fun get(path: String): JSONObject {
        val c = URL("https://api.themoviedb.org/3/$path&language=fr-FR&api_key=" + BuildConfig.TMDB_KEY).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 10000
        try {
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally {
            c.disconnect()
        }
    }

    private fun JSONObject.list(k: String): List<JSONObject> = optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()

    private fun trends(l: List<JSONObject>, tv: Boolean): List<Tmdb.Trend> = l.mapNotNull { o ->
        val t = o.optString(if (tv) "name" else "title")
        if (t.isBlank()) null else Tmdb.Trend(
            t, o.optString(if (tv) "original_name" else "original_title"),
            o.optString(if (tv) "first_air_date" else "release_date").take(4).toIntOrNull()
        )
    }

    private fun byGenre(g: SearchGenre): Found {
        fun discover(type: String, id: Int): List<JSONObject> =
            if (id == 0) emptyList() else (1..4).flatMap { get("discover/$type?with_genres=$id&sort_by=popularity.desc&vote_count.gte=150&page=$it").list("results") }
        return Found(null, trends(discover("movie", g.movie), false), trends(discover("tv", g.tv), true))
    }

    private fun byPerson(q: String): Found? {
        val words = normalize(q).split(wordSplitRe).filter { it.isNotEmpty() }
        fun people(s: String) = get("search/person?query=" + URLEncoder.encode(s, "UTF-8")).list("results")
        val exact = people(q).filter { r ->
            val n = normalize(r.optString("name")).split(wordSplitRe)
            words.all { w -> n.any { it.startsWith(w) } }
        }.maxByOrNull { it.optDouble("popularity", 0.0) }
        // TMDB ne pardonne pas les fautes : on cherche alors chaque mot seul, et le nom complet doit être très proche de la saisie.
        val sq = SearchQuery(normalize(q))
        val p = exact ?: (if (words.size !in 2..3) null else words.filter { it.length >= 4 }.flatMap { people(it) }
            .filter { sq.typos(it.optString("name")) >= 0 }.maxByOrNull { it.optDouble("popularity", 0.0) }) ?: return null
        val o = get("person/${p.optInt("id")}/combined_credits?x=1")
        val credits = (o.list("cast").filter { c ->
            // Les passages « dans son propre rôle » (émissions, cérémonies) noieraient les vrais rôles.
            val ch = normalize(c.optString("character"))
            !ch.contains("self") && !ch.contains("lui-meme") && !ch.contains("elle-meme")
        } + o.list("crew").filter { it.optString("job") == "Director" })
            .distinctBy { it.optString("media_type") + it.optInt("id") }
            .sortedByDescending { it.optInt("vote_count") }
        return Found(
            p.optString("name"),
            trends(credits.filter { it.optString("media_type") == "movie" }, false),
            trends(credits.filter { it.optString("media_type") == "tv" }, true)
        )
    }

    fun isCached(query: String): Boolean = synchronized(cache) { cache.containsKey(normalize(query.trim())) }

    /** Null si rien n'est trouvé (ou hors ligne) : la recherche par titre reste affichée seule. */
    suspend fun find(query: String, hiddenVod: Set<String>, hiddenSeries: Set<String>): SearchExtra? {
        val q = query.trim()
        if (!Tmdb.enabled) return null
        val genre = searchGenreOf(q)
        if (genre == null && q.length < 4) return null
        val key = normalize(q)
        val found = synchronized(cache) { cache[key] } ?: withContext(Dispatchers.IO) {
            try {
                (if (genre != null) byGenre(genre) else byPerson(q)) ?: Found(null, emptyList(), emptyList())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }?.also { synchronized(cache) { cache[key] = it } } ?: return null
        return withContext(Dispatchers.Default) {
            SearchExtra(
                found.person,
                Catalog.matchTrends(Kind.VOD, found.movies, hiddenVod, 30),
                Catalog.matchTrends(Kind.SERIES, found.series, hiddenSeries, 30)
            )
        }.takeIf { !it.isEmpty() }
    }
}
