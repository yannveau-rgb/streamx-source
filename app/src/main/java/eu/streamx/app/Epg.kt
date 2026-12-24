package eu.streamx.app

import android.util.Base64
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import java.text.DateFormat
import java.util.Date

/** Un programme du guide : titre et horaires. */
data class Epg(val title: String, val startMs: Long, val endMs: Long)

private fun b64(s: String): String = try { String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8).trim() } catch (e: Exception) { s }

private val episodeCodeRx = Regex("(^|[^0-9])\\d{2}[xX]\\d{2}([^0-9]|$)")

/**
 * Guide d'une boucle de séries (« Amandaland 01x03 - New Job ») que certains fournisseurs collent sur de vraies chaînes
 * (LCP, L'Équipe, beIN Sports…). Aucun guide de télévision n'écrit ses épisodes ainsi.
 */
internal fun isSeriesLoopGuide(titles: List<String>): Boolean =
    titles.isNotEmpty() && titles.count { episodeCodeRx.containsMatchIn(it) } * 2 >= titles.size

private val loopChannelRx = Regex("24\\s*[/h-]?\\s*7|24\\s*h|non\\s*-?\\s*stop|marathon|serie|replay|vod")

/** Une chaîne qui passe vraiment des séries en boucle garde ce guide : son nom le dit, ou porte le titre de la série. */
internal fun isSeriesLoopChannel(name: String, titles: List<String>): Boolean {
    val n = normalize(name)
    return loopChannelRx.containsMatchIn(n) || titles.any { t ->
        val show = episodeCodeRx.find(t)?.let { normalize(t.substring(0, it.range.first)).substringBefore('|').trim() }.orEmpty()
        show.length >= 4 && show in n
    }
}

/** Vrai si ce guide n'est pas celui de la chaîne : mieux vaut ne rien afficher. */
private fun foreignGuide(streamId: String, titles: List<String>): Boolean =
    isSeriesLoopGuide(titles) && (streamId in LiveTntNumbers.byId ||
        Catalog.list(Kind.LIVE).firstOrNull { it.id == streamId }?.let { !isSeriesLoopChannel(it.name, titles) } == true)

/** Programme en cours et suivants d'une chaîne (guide fourni par l'abonnement, quand il existe). */
suspend fun XtreamApi.shortEpg(a: Account, streamId: String, full: Boolean = false): List<Epg>? = withContext(Dispatchers.IO) {
    try {
        // « get_short_epg » ne renvoie parfois que les programmes à venir ; la table complète contient aussi celui en cours.
        val action = if (full) "get_simple_data_table" else "get_short_epg"
        val text = XtreamHttp.getText(url(a, action) + "&stream_id=" + URLEncoder.encode(streamId, "UTF-8") + if (full) "" else "&limit=8", 15000)
        val arr = JSONObject(text).optJSONArray("epg_listings") ?: return@withContext emptyList()
        (0 until arr.length()).mapNotNull {
            val o = arr.optJSONObject(it) ?: return@mapNotNull null
            val s = o.optString("start_timestamp").toLongOrNull() ?: return@mapNotNull null
            val e = o.optString("stop_timestamp").toLongOrNull() ?: return@mapNotNull null
            val t = b64(o.optString("title"))
            if (t.isBlank()) null else Epg(t, s * 1000L, e * 1000L)
        }.let { l -> if (foreignGuide(streamId, l.map { it.title })) emptyList() else l }.sortedBy { it.startMs }.also { l -> if (full) EpgShift.learn(a, streamId, l.map { it.title to it.startMs }) }
            .let { l -> val s = EpgShift.of(a); if (s == 0L) l else l.map { it.copy(startMs = it.startMs - s, endMs = it.endMs - s) } }
    } catch (e: Exception) {
        null
    }
}

/**
 * Programme en cours et suivant d'une chaîne. La réponse est gardée 30 minutes tant qu'elle couvre l'instant présent
 * (elle contient déjà les programmes suivants), sinon 2 minutes ; une chaîne sans guide n'est redemandée qu'après 15 minutes.
 */
object EpgNow {
    private class Kept(val at: Long, val shift: Long, val list: List<Epg>, val deep: Boolean)
    private val cache = HashMap<String, Kept>()
    /** Cartes non survolées : deux demandes à la fois, pour laisser passer la chaîne survolée et ménager le fournisseur. */
    private val quiet = kotlinx.coroutines.sync.Semaphore(2)

    private fun key(a: Account, streamId: String) = a.server + "|" + a.user + "|" + streamId

    private fun fresh(k: Kept, now: Long): Boolean {
        val age = now - k.at
        return age in 0 until when {
            k.list.any { it.startMs <= now && now < it.endMs } -> 1_800_000L
            k.list.isEmpty() -> 900_000L
            else -> 120_000L
        }
    }

    private fun peek(a: Account, streamId: String, now: Long, deep: Boolean): List<Epg>? {
        val shift = EpgShift.of(a)
        return synchronized(this) { cache[key(a, streamId)] }?.takeIf { k ->
            k.shift == shift && fresh(k, now) && (k.deep || !deep || k.list.any { it.startMs <= now && now < it.endMs })
        }?.list
    }

    /** Programme en cours pour une carte ; [deep] : consulte aussi la table complète si le guide court ne le donne pas. */
    suspend fun forCard(a: Account, streamId: String, focused: Boolean, deep: Boolean): Epg? {
        val now = System.currentTimeMillis()
        val l = peek(a, streamId, now, deep)
            ?: if (focused) listFor(a, streamId, now) else quiet.withPermit { listFor(a, streamId, now, deep) }
        return l?.firstOrNull { it.startMs <= now && now < it.endMs }
    }

    /** Une chaîne présente dans plusieurs rangées n'est demandée qu'une fois : les autres cartes attendent la réponse. */
    private val busy = HashMap<String, kotlinx.coroutines.sync.Mutex>()

    private suspend fun listFor(a: Account, streamId: String, now: Long, deep: Boolean = true): List<Epg>? {
        peek(a, streamId, now, deep)?.let { return it }
        val lock = synchronized(this) { busy.getOrPut(key(a, streamId)) { kotlinx.coroutines.sync.Mutex() } }
        return lock.withLock { peek(a, streamId, now, deep) ?: fetch(a, streamId, now, deep) }
    }

    private suspend fun fetch(a: Account, streamId: String, now: Long, deep: Boolean): List<Epg>? {
        val shift = EpgShift.of(a)
        return run {
                var l = XtreamApi.shortEpg(a, streamId)
                if (deep && (l == null || l.none { it.startMs <= now && now < it.endMs })) {
                    val f = XtreamApi.shortEpg(a, streamId, full = true)
                    if (f != null && f.isNotEmpty()) l = f
                }
                l?.filter { it.endMs > now }?.take(12)?.also {
                    synchronized(this) {
                        if (cache.size >= 400) cache.remove(cache.minByOrNull { e -> e.value.at }?.key)
                        cache[key(a, streamId)] = Kept(now, shift, it, deep)
                    }
                }
            }
    }

    suspend fun current(a: Account, streamId: String): Epg? {
        val now = System.currentTimeMillis()
        return listFor(a, streamId, now)?.firstOrNull { it.startMs <= now && now < it.endMs }
    }

    suspend fun currentAndNext(a: Account, streamId: String): Pair<Epg?, Epg?> {
        val now = System.currentTimeMillis()
        val list = listFor(a, streamId, now) ?: return null to null
        val cur = list.firstOrNull { it.startMs <= now && now < it.endMs }
        val next = list.firstOrNull { it.startMs >= (cur?.endMs ?: now) }
        return cur to next
    }
}

/** Bandeau EPG enrichi au bas de « TV en direct » : logo de la chaîne, nom nettoyé, programme en cours avec jauge dégradée et programme suivant. */
@Composable
fun EpgBar(channel: Item?, epg: List<Epg>?, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier
            .fillMaxWidth()
            .height(60.dp)
            .glass(shape, 0.95f)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (channel == null) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(SX.Turquoise))
            Spacer(Modifier.width(9.dp))
            Text(stringResource(R.string.epg_hint), color = SX.Muted, fontSize = 11.5.sp)
            return@Row
        }

        // Vignette du logo de la chaîne
        val logoShape = RoundedCornerShape(9.dp)
        Box(
            Modifier
                .width(56.dp)
                .height(42.dp)
                .clip(logoShape)
                .background(SX.Placeholder)
                .border(0.6.dp, Color(0x30FFFFFF), logoShape)
                .padding(5.dp),
            contentAlignment = Alignment.Center
        ) {
            val logoUrl = ChannelLogos.logo(channel.name, channel.image)
            if (!logoUrl.isNullOrBlank()) {
                NetImage(
                    url = logoUrl,
                    widthDp = 46.dp,
                    heightDp = 32.dp,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().fillMaxHeight()
                )
            } else {
                Text(
                    text = cleanChannelName(channel.name).take(4),
                    color = Color.White,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }

        Spacer(Modifier.width(12.dp))

        val ctx = LocalContext.current
        val fv = FavVersion.v
        val isFav = remember(channel.id, fv) { Favorites.contains(ctx, Kind.LIVE, channel.id) }
        val cleanName = remember(channel.name) { cleanChannelName(channel.name) }
        val now = System.currentTimeMillis()
        val cur = epg?.firstOrNull { it.startMs <= now && now < it.endMs }
        val next = epg?.firstOrNull { it.startMs >= (cur?.endMs ?: now) }
        val df = DateFormat.getTimeInstance(DateFormat.SHORT)

        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = cleanName,
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0x283DE0C5))
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = stringResource(R.string.epg_now).uppercase(),
                        color = SX.Turquoise,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.weight(1f))
                // Indication claire pour ajouter/retirer la chaîne en favoris à la télécommande
                Box(
                    Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isFav) Color(0x33EC4899) else Color(0x1FFFFFFF))
                        .border(0.6.dp, if (isFav) Color(0x80EC4899) else Color(0x33FFFFFF), RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = stringResource(if (isFav) R.string.epg_fav_on else R.string.epg_fav_hint),
                        color = if (isFav) Color(0xFFF9A8D4) else SX.Muted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            when {
                epg == null -> Text(stringResource(R.string.cat_loading), color = SX.Muted, fontSize = 10.5.sp)
                cur == null && next == null -> Text(stringResource(R.string.epg_none), color = SX.Muted, fontSize = 10.5.sp)
                else -> Row(verticalAlignment = Alignment.CenterVertically) {
                    if (cur != null) {
                        Text(
                            text = cur.title,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Box(
                            Modifier
                                .padding(horizontal = 9.dp)
                                .height(4.dp)
                                .width(85.dp)
                                .clip(CircleShape)
                                .background(Color(0x2EFFFFFF))
                        ) {
                            val frac = ((now - cur.startMs).toFloat() / (cur.endMs - cur.startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
                            Box(
                                Modifier
                                    .fillMaxWidth(frac)
                                    .fillMaxHeight()
                                    .background(Color.White)
                            )
                        }
                        Text(
                            text = df.format(Date(cur.startMs)) + " – " + df.format(Date(cur.endMs)),
                            color = SX.Muted,
                            fontSize = 10.5.sp,
                            maxLines = 1
                        )
                    }
                    if (next != null) {
                        Text(
                            text = "   •   " + stringResource(R.string.epg_next) + " : " + next.title + " (" + df.format(Date(next.startMs)) + ")",
                            color = SX.Muted,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(0.9f, fill = false)
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// Grille des programmes (EpgGrid.kt) : programmes détaillés d'une chaîne, informations d'archive (replay) et adresse de replay.
// ---------------------------------------------------------------------------------------------------------------------

/** Un programme détaillé : titre, description, horaires et date de début telle que le serveur l'écrit (« 2024-05-01 20:00:00 »). */
data class EpgProg(val title: String, val desc: String, val startMs: Long, val endMs: Long, val startStr: String)

/** Table complète du guide d'une chaîne (programmes passés, en cours et à venir quand l'abonnement les fournit). */
suspend fun XtreamApi.fullEpg(a: Account, streamId: String): List<EpgProg>? = withContext(Dispatchers.IO) {
    try {
        val text = XtreamHttp.getText(url(a, "get_simple_data_table") + "&stream_id=" + URLEncoder.encode(streamId, "UTF-8"), 20000)
        val arr = JSONObject(text).optJSONArray("epg_listings") ?: return@withContext emptyList()
        (0 until arr.length()).mapNotNull {
            val o = arr.optJSONObject(it) ?: return@mapNotNull null
            val s = o.optString("start_timestamp").toLongOrNull() ?: return@mapNotNull null
            val e = o.optString("stop_timestamp").toLongOrNull() ?: return@mapNotNull null
            if (e <= s) return@mapNotNull null
            val t = b64(o.optString("title"))
            if (t.isBlank()) null else EpgProg(t, b64(o.optString("description")), s * 1000L, e * 1000L, o.optString("start"))
        }.let { l -> if (foreignGuide(streamId, l.map { it.title })) emptyList() else l }.sortedBy { it.startMs }.also { l -> EpgShift.learn(a, streamId, l.map { it.title to it.startMs }) }
            .let { l -> val s = EpgShift.of(a); if (s == 0L) l else l.map { it.copy(startMs = it.startMs - s, endMs = it.endMs - s) } }
    } catch (e: Exception) {
        null
    }
}

/** Programmes détaillés des chaînes de la grille : cache de 5 minutes, au plus 3 requêtes en même temps. */
object EpgGridCache {
    private class Kept(val at: Long, val shift: Long, val list: List<EpgProg>)
    private val cache = HashMap<String, Kept>()
    private val gate = kotlinx.coroutines.sync.Semaphore(3)

    private fun k(a: Account, streamId: String) = a.server + "|" + a.user + "|" + streamId

    fun peek(a: Account, streamId: String): List<EpgProg>? = synchronized(this) {
        cache[k(a, streamId)]?.takeIf { System.currentTimeMillis() - it.at < 300_000L && it.shift == EpgShift.of(a) }?.list
    }

    suspend fun get(a: Account, streamId: String): List<EpgProg>? {
        peek(a, streamId)?.let { return it }
        // Décalage lu avant la requête : s'il change pendant, cette entrée sera relue au lieu de rester fausse.
        val shift = EpgShift.of(a)
        val r = gate.withPermit { XtreamApi.fullEpg(a, streamId) }
        if (r != null) synchronized(this) {
            // Borné : on retire les guides expirés, puis les plus anciens au-delà de 60 chaînes (clés TV à peu de mémoire).
            val now = System.currentTimeMillis()
            cache.entries.removeAll { now - it.value.at >= 300_000L }
            while (cache.size >= 60) cache.remove(cache.minByOrNull { it.value.at }?.key ?: break)
            cache[k(a, streamId)] = Kept(now, shift, r)
        }
        return r
    }
}

/** Chaînes dont l'abonnement garde une archive (champs « tv_archive » et « tv_archive_duration » de get_live_streams) : identifiant -> jours. */
object ArchiveInfo {
    private var cache: Pair<Long, Map<String, Int>>? = null
    private var cacheUser: String? = null

    @Synchronized private fun cached(a: Account): Map<String, Int>? =
        cache?.takeIf { cacheUser == a.server + "|" + a.user && System.currentTimeMillis() - it.first < 30 * 60_000L }?.second

    @Synchronized private fun store(a: Account, m: Map<String, Int>) { cache = System.currentTimeMillis() to m; cacheUser = a.server + "|" + a.user }

    private fun readLoose(r: android.util.JsonReader): String? = when (r.peek()) {
        android.util.JsonToken.NULL -> { r.nextNull(); null }
        android.util.JsonToken.STRING, android.util.JsonToken.NUMBER, android.util.JsonToken.BOOLEAN -> r.nextString()
        else -> { r.skipValue(); null }
    }

    suspend fun get(a: Account, cacheDir: java.io.File): Map<String, Int> = withContext(Dispatchers.IO) {
        if (a.isM3u) return@withContext emptyMap()
        cached(a)?.let { return@withContext it }
        // Fichier propre à chaque appel : deux chargements simultanés ne s'écrasent plus.
        val f = java.io.File.createTempFile("epg_archive_", ".json", cacheDir)
        try {
            XtreamHttp.downloadTo(XtreamApi.url(a, "get_live_streams"), f)
            val out = HashMap<String, Int>()
            android.util.JsonReader(java.io.InputStreamReader(f.inputStream().buffered(), Charsets.UTF_8)).use { r ->
                r.beginArray()
                while (r.hasNext()) {
                    r.beginObject()
                    var id: String? = null
                    var arch: String? = null
                    var dur: String? = null
                    while (r.hasNext()) {
                        when (r.nextName()) {
                            "stream_id" -> id = readLoose(r)
                            "tv_archive" -> arch = readLoose(r)
                            "tv_archive_duration" -> dur = readLoose(r)
                            else -> r.skipValue()
                        }
                    }
                    r.endObject()
                    if (id != null && arch == "1") out[id] = (dur?.toIntOrNull() ?: 0).let { if (it > 0) it else 3 }
                }
                r.endArray()
            }
            store(a, out)
            out
        } catch (e: Exception) {
            emptyMap()
        } finally {
            f.delete()
        }
    }
}

/** Adresse de replay Xtream : /timeshift/utilisateur/mot_de_passe/durée_en_minutes/AAAA-MM-JJ:HH-MM/identifiant.ts (heure du serveur). */
fun replayUrl(a: Account, streamId: String, p: EpgProg): String {
    val minutes = ((p.endMs - p.startMs + 59_999L) / 60_000L).coerceAtLeast(1L)
    val m = Regex("""^(\d{4}-\d{2}-\d{2})[ T](\d{2}):(\d{2})""").find(p.startStr)
    val stamp = if (m != null) "${m.groupValues[1]}:${m.groupValues[2]}-${m.groupValues[3]}"
    else java.text.SimpleDateFormat("yyyy-MM-dd:HH-mm", java.util.Locale.US).format(Date(p.startMs + EpgShift.of(a)))
    return streamUrl(a, "timeshift", "$minutes/$stamp/$streamId", "ts")
}

/**
 * Les serveurs Xtream ne servent pas tous le replay de la même façon : on essaie d'abord le point d'entrée PHP
 * (le plus répandu), puis le chemin /timeshift/ en HLS et en TS. Le lecteur passe à l'adresse suivante en cas d'échec.
 */
fun replayUrls(a: Account, streamId: String, p: EpgProg): List<String> {
    val ts = replayUrl(a, streamId, p)
    val minutes = ((p.endMs - p.startMs + 59_999L) / 60_000L).coerceAtLeast(1L)
    val stamp = ts.substringBeforeLast('/').substringAfterLast('/')
    val u = java.net.URLEncoder.encode(a.user, "UTF-8")
    val pw = java.net.URLEncoder.encode(a.pass, "UTF-8")
    val php = XtreamApi.normalize(a.server) + "/streaming/timeshift.php?username=$u&password=$pw&stream=$streamId&start=$stamp&duration=$minutes"
    return listOf(php, ts.removeSuffix(".ts") + ".m3u8", ts)
}
