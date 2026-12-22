package eu.streamx.app

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** Images et textes TMDB d'un titre. Les chemins sont relatifs (voir [TmdbArt.img]) ; vide = absent. */
@Immutable
data class Art(
    val id: Int, val backdrop: String, val logo: String, val overview: String,
    val genres: String, val year: String, val minutes: Int, val seasons: Int
)

@Immutable
data class EpisodeArt(val num: Int, val name: String, val still: String, val overview: String, val minutes: Int)

/** Résultat de recherche TMDB réduit à ce qui sert à décider si c'est bien le même titre. */
data class ArtCandidate(val id: Int, val title: String, val original: String, val year: Int?, val votes: Int)

private val artTagRe = Regex("[\\[(][^\\])]*[\\])]|\\b(4K|UHD|FHD|HDR|VOSTFR|VOST|MULTI|VFF|VFQ|VF)\\b", RegexOption.IGNORE_CASE)
private val nonWordRe = Regex("[^\\p{L}\\p{N}]+")

/** Titre du catalogue débarrassé des mentions techniques, pour interroger TMDB. */
fun artQuery(rawName: String): String {
    val t = cleanTitle(rawName)
    return artTagRe.replace(t, " ").replace(Regex("\\s+"), " ").trim(' ', '-', '|').ifBlank { t }
}

/** Forme de comparaison : sans accents, ponctuation ni majuscules. */
fun artKey(s: String): String = normalize(s).replace("œ", "oe").replace("&", " ").replace(nonWordRe, " ").trim()

/**
 * Choisit le titre TMDB correspondant, ou null dans le doute (pas d'image plutôt qu'une mauvaise) :
 * le nom doit être identique (français ou original) et l'année à un an près quand le catalogue la donne.
 * Sans année, plusieurs homonymes ne sont départagés que si l'un est nettement plus connu que les autres.
 */
fun pickArt(query: String, year: Int?, results: List<ArtCandidate>): ArtCandidate? {
    val k = artKey(query)
    if (k.isEmpty()) return null
    val same = results.filter { artKey(it.title) == k || artKey(it.original) == k }
    if (year != null) {
        return same.filter { it.year != null && kotlin.math.abs(it.year - year) <= 1 }
            .minWithOrNull(compareBy<ArtCandidate> { kotlin.math.abs(it.year!! - year) }.thenByDescending { it.votes })
    }
    val sorted = same.sortedByDescending { it.votes }
    val first = sorted.firstOrNull() ?: return null
    val second = sorted.getOrNull(1) ?: return first
    return first.takeIf { it.votes >= 50 && it.votes >= second.votes * 10 }
}

/** Recherche des images TMDB, gardées sur l'appareil (30 jours ; 3 jours quand rien n'a été trouvé). */
object TmdbArt {
    private const val DAY = 24 * 3600_000L
    private val gate = Semaphore(3)
    private val mem = object : LinkedHashMap<String, JSONObject>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, JSONObject>?) = size > 200
    }

    fun img(path: String, size: String): String? = path.takeIf { it.isNotBlank() }?.let { "https://image.tmdb.org/t/p/$size$it" }

    private val lang: String get() = if (Locale.getDefault().language == "en") "en" else "fr"

    /** Réponse mise en cache (mémoire puis fichier). `fetch` renvoie un objet vide si TMDB n'a rien ; une exception (réseau) n'est pas mémorisée. */
    private suspend fun cached(ctx: Context, key: String, okDays: Int, fetch: () -> JSONObject): JSONObject? {
        synchronized(mem) { mem[key]?.let { return it } }
        // Deux éléments d'écran demandent souvent le même titre en même temps : le second attend la réponse du premier.
        return locks.getOrPut(key) { kotlinx.coroutines.sync.Mutex() }.withLock { cachedLocked(ctx, key, okDays, fetch) }
    }

    private suspend fun cachedLocked(ctx: Context, key: String, okDays: Int, fetch: () -> JSONObject): JSONObject? {
        synchronized(mem) { mem[key]?.let { return it } }
        return withContext(Dispatchers.IO) {
            val dir = File(ctx.cacheDir, "tmdb_art")
            val hash = java.security.MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
            val f = File(dir, "$hash.json")
            val stored = runCatching { if (f.exists()) JSONObject(f.readText()) else null }.getOrNull()
            val age = System.currentTimeMillis() - f.lastModified()
            if (stored != null && age < (if (stored.length() == 0) 3 else okDays) * DAY) {
                synchronized(mem) { mem[key] = stored }
                return@withContext stored
            }
            val fresh = try {
                gate.withPermit { fetch() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withContext stored // hors ligne : on garde l'ancienne réponse
            }
            runCatching {
                dir.mkdirs()
                val tmp = File(dir, "$hash.${System.nanoTime()}.tmp")
                tmp.writeText(fresh.toString())
                if (!tmp.renameTo(f)) tmp.delete()
            }
            synchronized(mem) { mem[key] = fresh }
            fresh
        }
    }

    private val locks = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()

    private class NotFound : java.io.IOException()

    private fun get(path: String, query: String): JSONObject {
        val c = URL("https://api.themoviedb.org/3/$path?$query&api_key=" + BuildConfig.TMDB_KEY).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 10000
        try {
            // Seul un 404 veut dire « inconnu » ; une panne passagère (429, 503…) ne doit pas être mémorisée.
            if (c.responseCode == 404) throw NotFound()
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally {
            c.disconnect()
        }
    }

    /** Intro, résumé et générique de fin d'un épisode (base ouverte TheIntroDB, interrogée avec le seul numéro TMDB). */
    internal suspend fun segments(ctx: Context, tvId: Int, season: Int, episode: Int): Segments? {
        val o = cached(ctx, "segments1|$tvId|$season|$episode", 14) {
            val c = URL("https://api.theintrodb.org/v2/media?tmdb_id=$tvId&season=$season&episode=$episode").openConnection() as HttpURLConnection
            c.connectTimeout = 6000
            c.readTimeout = 8000
            c.setRequestProperty("User-Agent", "Mozilla/5.0")
            try {
                if (c.responseCode == 404) JSONObject() else JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            } finally {
                c.disconnect()
            }
        } ?: return null
        return parseSegments(o)
    }

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    private fun JSONObject.str(k: String): String = if (isNull(k)) "" else optString(k).trim()

    /** `minVotes` : n'accepte que des titres assez connus, quand rien d'autre ne confirme qu'il s'agit du bon (guide TV). */
    suspend fun load(ctx: Context, kind: Kind, rawName: String, minVotes: Int = 0): Art? {
        if (!Tmdb.enabled || kind == Kind.LIVE) return null
        val title = artQuery(rawName)
        val year = yearOf(rawName)?.toIntOrNull()
        val lg = lang
        val o = cached(ctx, "art1|$lg|${kind.key}|${artKey(title)}|${year ?: ""}" + (if (minVotes > 0) "|v$minVotes" else ""), 30) {
            val tv = kind == Kind.SERIES
            val type = if (tv) "tv" else "movie"
            val region = if (lg == "en") "en-US" else "fr-FR"
            val q = URLEncoder.encode(title, "UTF-8")
            fun search(extra: String) = get("search/$type", "query=$q$extra&language=$region").optJSONArray("results").objects().map {
                ArtCandidate(
                    it.optInt("id"), it.str(if (tv) "name" else "title"), it.str(if (tv) "original_name" else "original_title"),
                    it.str(if (tv) "first_air_date" else "release_date").take(4).toIntOrNull(), it.optInt("vote_count")
                )
            }.filter { it.votes >= minVotes }
            val withYear = if (year == null) null else pickArt(title, year, search(if (tv) "&first_air_date_year=$year" else "&year=$year"))
            val hit = withYear ?: pickArt(title, year, search(""))
            if (hit == null) JSONObject() else {
                val other = if (lg == "en") "fr" else "en"
                val d = get("$type/${hit.id}", "language=$region&append_to_response=images&include_image_language=$lg,$other,null")
                val images = d.optJSONObject("images")
                val backs = images?.optJSONArray("backdrops").objects()
                val logos = images?.optJSONArray("logos").objects().filter { it.str("file_path").endsWith(".png", true) }
                fun logoIn(l: String) = logos.firstOrNull { it.str("iso_639_1") == l }?.str("file_path")
                JSONObject()
                    .put("id", hit.id)
                    .put("back", backs.firstOrNull { it.str("iso_639_1").isEmpty() }?.str("file_path") ?: d.str("backdrop_path"))
                    .put("logo", logoIn(lg) ?: logoIn(other) ?: logoIn("") ?: "")
                    .put("plot", d.str("overview"))
                    .put("genres", d.optJSONArray("genres").objects().map { it.str("name") }.filter { it.isNotEmpty() }.take(3).joinToString(", "))
                    .put("year", d.str(if (tv) "first_air_date" else "release_date").take(4))
                    .put("min", d.optInt("runtime"))
                    .put("seasons", d.optInt("number_of_seasons"))
            }
        } ?: return null
        if (o.optInt("id") <= 0) return null
        return Art(
            o.optInt("id"), o.str("back"), o.str("logo"), o.str("plot"), o.str("genres"), o.str("year"), o.optInt("min"), o.optInt("seasons")
        )
    }

    /** Titres, images et résumés des épisodes d'une saison (vide si TMDB ne la connaît pas). */
    suspend fun season(ctx: Context, tvId: Int, season: Int): List<EpisodeArt> {
        if (!Tmdb.enabled) return emptyList()
        val lg = lang
        val o = cached(ctx, "season1|$lg|$tvId|$season", 5) {
            val region = if (lg == "en") "en-US" else "fr-FR"
            val src = try {
                get("tv/$tvId/season/$season", "language=$region")
            } catch (e: NotFound) {
                JSONObject() // saison inconnue (404)
            }
            val eps = JSONArray()
            src.optJSONArray("episodes").objects().forEach {
                eps.put(
                    JSONObject().put("n", it.optInt("episode_number")).put("t", it.str("name")).put("s", it.str("still_path"))
                        .put("o", it.str("overview")).put("m", it.optInt("runtime"))
                )
            }
            if (eps.length() == 0) JSONObject() else JSONObject().put("eps", eps)
        }
        return o?.optJSONArray("eps").objects().map { EpisodeArt(it.optInt("n"), it.str("t"), it.str("s"), it.str("o"), it.optInt("m")) }
    }

    /** Saisons que l'abonnement découpe autrement que TMDB (constaté sur la fiche) : la carte « Reprendre » s'abstient aussi. */
    private fun shifted(ctx: Context) = ctx.getSharedPreferences("tmdb_shifted", Context.MODE_PRIVATE)
    fun isShifted(ctx: Context, tvId: Int, season: Int): Boolean = shifted(ctx).getBoolean("$tvId|$season", false)
    fun setShifted(ctx: Context, tvId: Int, season: Int, value: Boolean) {
        if (isShifted(ctx, tvId, season) != value) shifted(ctx).edit().putBoolean("$tvId|$season", value).apply()
    }

    /**
     * Épisodes TMDB par numéro, seulement si la numérotation de l'abonnement tient dans celle de TMDB :
     * au-delà (saisons découpées autrement), les titres et images seraient décalés, donc on s'abstient.
     */
    fun matchEpisodes(nums: List<Int>, eps: List<EpisodeArt>): Map<Int, EpisodeArt> {
        val byNum = eps.associateBy { it.num }
        val max = nums.maxOrNull() ?: return emptyMap()
        val maxTmdb = eps.maxOfOrNull { it.num } ?: return emptyMap()
        return if (max <= maxTmdb) byNum else emptyMap()
    }
}

private val genericEpisodeRe = Regex("(?i)^([éÉ]pisode|episode|ep\\.?|e)?\\s*\\d*$")

/** Titre d'épisode à afficher : celui de l'abonnement s'il dit quelque chose, sinon celui de TMDB (vide si aucun). */
fun episodeName(provider: String, tmdb: String?): String = when {
    provider.isNotBlank() && !genericEpisodeRe.matches(provider.trim()) -> provider.trim()
    !tmdb.isNullOrBlank() && !genericEpisodeRe.matches(tmdb.trim()) -> tmdb.trim()
    else -> ""
}

/** `settled` : la recherche est finie, ou trop longue pour faire attendre l'écran (l'image arrivera ensuite si elle existe). */
@Immutable
data class ArtState(val art: Art?, val settled: Boolean)

/** Images TMDB d'un titre. Rien en mode allégé : l'écran garde alors l'affiche. */
@Composable
fun rememberArt(kind: Kind, rawName: String, minVotes: Int = 0): State<ArtState> {
    val ctx = LocalContext.current
    val lowRam = LocalLowRamMode.current
    val off = lowRam || kind == Kind.LIVE || !Tmdb.enabled
    val st = remember(kind, rawName, off) { mutableStateOf(ArtState(null, off)) }
    LaunchedEffect(st) {
        if (off) return@LaunchedEffect
        val patience = launch { delay(2500); st.value = st.value.copy(settled = true) }
        val a = TmdbArt.load(ctx, kind, rawName, minVotes)
        patience.cancel()
        st.value = ArtState(a, true)
    }
    return st
}

private class Logo(val image: ImageBitmap, val dark: Boolean)

private object LogoCache {
    private val map = object : LinkedHashMap<String, Logo>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Logo>?) = size > 24
    }
    @Synchronized fun get(k: String): Logo? = map[k]
    @Synchronized fun put(k: String, v: Logo) { map[k] = v }

    /** Logo presque noir : illisible sur nos fonds sombres, il sera dessiné en blanc. */
    fun isDark(b: Bitmap): Boolean {
        var sum = 0.0
        var n = 0
        val sx = (b.width / 48).coerceAtLeast(1)
        val sy = (b.height / 24).coerceAtLeast(1)
        for (y in 0 until b.height step sy) for (x in 0 until b.width step sx) {
            val c = b.getPixel(x, y)
            if (android.graphics.Color.alpha(c) > 128) {
                sum += 0.299 * android.graphics.Color.red(c) + 0.587 * android.graphics.Color.green(c) + 0.114 * android.graphics.Color.blue(c)
                n++
            }
        }
        return n > 0 && sum / n < 55
    }
}

/** Logo officiel du titre ; `fallback` (le titre en texte) tant qu'il n'est pas chargé, ou s'il n'existe pas. */
@Composable
fun TitleLogo(path: String?, title: String, modifier: Modifier, fallback: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val url = path?.let { TmdbArt.img(it, "w500") }
    val logo by produceState(url?.let { LogoCache.get(it) }, url) {
        value = url?.let { LogoCache.get(it) }
        if (url == null || value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            try {
                val r = SingletonImageLoader.get(ctx).execute(ImageRequest.Builder(ctx).data(url).allowHardware(false).build())
                (r as? SuccessResult)?.image?.toBitmap()?.let { b -> Logo(b.asImageBitmap(), LogoCache.isDark(b)).also { LogoCache.put(url, it) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
    }
    val l = logo
    if (l == null) Box { fallback() } else Image(
        l.image, contentDescription = title, modifier = modifier, alignment = Alignment.BottomStart, contentScale = ContentScale.Fit,
        colorFilter = if (l.dark) ColorFilter.tint(Color.White) else null
    )
}
