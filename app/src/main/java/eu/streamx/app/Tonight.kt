package eu.streamx.app

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

private const val MIN = 60_000L

/** Heure d'horloge du jour donné ; une simple addition se tromperait d'une heure les jours de changement d'heure. */
internal fun clockTime(day: Long, h: Int, m: Int): Long = Calendar.getInstance().apply {
    timeInMillis = day
    set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

/**
 * Programme de la première partie de soirée : le premier d'au moins 40 minutes qui commence entre 20 h 40 et 21 h 50,
 * sinon celui qui occupe l'antenne à 21 h 30. `midnight` = début de la journée.
 */
internal fun eveningPick(progs: List<EpgProg>, midnight: Long, at: (Int, Int) -> Long = { h, m -> clockTime(midnight, h, m) }): EpgProg? {
    val from = at(20, 40)
    val to = at(21, 50)
    val mid = at(21, 30)
    return progs.filter { it.startMs in from..to && it.endMs - it.startMs >= 40 * MIN }.minByOrNull { it.startMs }
        ?: progs.firstOrNull { it.startMs <= mid && mid < it.endMs }
}

private val eveningSeriesRe = Regex("(?i)^(.+?)\\s*[-:,(]?\\s*(S\\d{1,2}\\s*[-.]?\\s*E[P]?\\d{1,3}|\\d{1,2}x\\d{1,3}|\\(?saison\\s*\\d+).*$")
/** « (Extended) », « (version longue) »… : mentions du guide absentes du titre officiel. */
private val eveningSuffixRe = Regex("\\s*\\([^)]*\\)\\s*$")
private val eveningYearRe = Regex("\\b(19[3-9]\\d|20[0-4]\\d)\\b")
private val eveningFilmRe = Regex("(?i)\\b(film|comédie|drame|thriller|policier|western|horreur|animation|aventures?|action|science[- ]fiction|fantastique|biopic|movie)\\b")

/**
 * Titre à chercher sur TMDB pour illustrer un programme, seulement quand le guide dit clairement ce que c'est :
 * un épisode numéroté, ou un film avec son année. Sinon null, et la carte garde le logo de la chaîne.
 */
internal fun eveningArtTitle(title: String, desc: String): Pair<Kind, String>? {
    eveningSeriesRe.find(title)?.let { return Kind.SERIES to it.groupValues[1].trim(' ', '-', ':', ',', '(') }
    val head = desc.take(160)
    if (Regex("(?i)^\\W*(S\\d{1,2}\\s*E\\d{1,3}|saison\\s*\\d+)").containsMatchIn(head)) return Kind.SERIES to title
    val year = eveningYearRe.find(head)?.value ?: return null
    return if (eveningFilmRe.containsMatchIn(head)) Kind.VOD to "$title ($year)" else null
}

internal data class TonightItem(val channel: FeaturedFrenchChannel, val prog: EpgProg)

/** Première partie de soirée des grandes chaînes ; gardée sur l'appareil jusqu'au lendemain (rafraîchie après 6 h). */
internal object Tonight {
    private const val MAX_CHANNELS = 20

    fun midnight(now: Long = System.currentTimeMillis()): Long = clockTime(now, 0, 0)

    /** La rangée n'a de sens qu'en journée et jusqu'à 23 h 15. */
    fun relevant(now: Long): Boolean = now in clockTime(now, 6, 0)..clockTime(now, 23, 15)

    private fun file(ctx: Context) = File(ctx.cacheDir, "tonight.json")
    private fun owner(a: Account): Int = EpgShift.owner(a)

    private fun read(ctx: Context, a: Account, day: Long, now: Long): Map<String, EpgProg>? = try {
        val o = JSONObject(file(ctx).readText())
        if (o.optLong("day") != day || o.optInt("owner") != owner(a) || o.optLong("shift", -1L) != EpgShift.of(a) || now - o.optLong("at") > (if ((o.optJSONArray("items")?.length() ?: 0) < 3) 1 else 6) * 3600_000L) null
        else {
            val arr = o.getJSONArray("items")
            (0 until arr.length()).associate { i ->
                val p = arr.getJSONObject(i)
                p.getString("id") to EpgProg(p.getString("t"), p.optString("d"), p.getLong("s"), p.getLong("e"), "")
            }
        }
    } catch (e: Exception) {
        null
    }

    private fun write(ctx: Context, a: Account, day: Long, now: Long, items: List<TonightItem>) {
        runCatching {
            val arr = JSONArray()
            items.forEach {
                arr.put(JSONObject().put("id", it.channel.item.id).put("t", it.prog.title).put("d", it.prog.desc).put("s", it.prog.startMs).put("e", it.prog.endMs))
            }
            file(ctx).writeText(JSONObject().put("day", day).put("owner", owner(a)).put("at", now).put("shift", EpgShift.of(a)).put("items", arr).toString())
        }
    }

    /** Les chaînes qui permettent de recaler les horaires passent en premier : les suivantes sont alors justes d'emblée. */
    private suspend fun learnShift(a: Account, channels: List<FeaturedFrenchChannel>) {
        channels.filter { it.number in 1..2 }.forEach { EpgGridCache.get(a, it.item.id) }
    }

    suspend fun load(ctx: Context, a: Account): List<TonightItem> {
        val now = System.currentTimeMillis()
        if (a.isM3u) return emptyList()
        val show = relevant(now)
        if (!show && EpgShift.known(a)) return emptyList()
        LiveCatalogCache.prewarm(ctx)
        val channels = LiveCatalogCache.peekData(Catalog.version, HiddenVersion.v)?.featuredFrench.orEmpty()
            .sortedBy { if (it.canonicalName == "Canal+") 7.5 else it.number.toDouble() } // Canal+ (40) reste parmi les grandes chaînes du soir
            .distinctBy { it.item.id } // un même flux peut correspondre à deux chaînes (« LCP / France 4 »)
            .take(MAX_CHANNELS)
        if (channels.isEmpty()) return emptyList()
        if (!show) { learnShift(a, channels); return emptyList() }
        val day = midnight(now)
        val stored = withContext(Dispatchers.IO) { read(ctx, a, day, now) }
        if (stored != null) {
            val l = channels.mapNotNull { c -> stored[c.item.id]?.let { TonightItem(c, it) } }
            return l
        }
        // Laisse d'abord l'accueil s'afficher ; EpgGridCache limite ensuite à 3 requêtes en même temps.
        delay(1500)
        learnShift(a, channels)
        val guides = coroutineScope { channels.map { c -> async { c to EpgGridCache.get(a, c.item.id) } }.awaitAll() }
        val l = guides.mapNotNull { (c, g) -> g?.let { eveningPick(it, day) }?.let { TonightItem(c, it) } }
        // Un guide vide est retenu une heure (sinon 20 requêtes à chaque retour sur l'accueil), une panne réseau ne l'est pas.
        if (guides.count { it.second != null } * 2 >= channels.size) withContext(Dispatchers.IO) { write(ctx, a, day, now, l) }
        return l
    }
}

/** Rangée « Ce soir à la TV » de l'accueil ; absente si le guide de l'abonnement ne couvre pas au moins 3 grandes chaînes. */
@Composable
internal fun TonightRow(account: Account, padding: PaddingValues) {
    val ctx = LocalContext.current
    val tick = LocalResumeTick.current
    val all by produceState(emptyList<TonightItem>(), account, Catalog.version, HiddenVersion.v, tick) { value = Tonight.load(ctx, account) }
    val now = remember(all, tick) { System.currentTimeMillis() }
    val items = remember(all, now) { all.filter { it.prog.endMs > now } }
    if (items.size < 3) return
    val zap = remember(items) { items.map { it.channel.item } }
    SectionTitle(R.string.tonight_title, topPadding = 10.dp)
    RowKey("home_tonight") {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = padding) {
            items(items, key = { it.channel.item.id }, contentType = { "tonight_card" }) { t ->
                TonightCard(t, onAir = t.prog.startMs <= now) { openLiveZap(ctx, account, t.channel.item, zap) }
            }
        }
    }
}

@Composable
private fun TonightCard(t: TonightItem, onAir: Boolean, onWatch: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val df = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val hour = df.format(Date(t.prog.startMs))
    val query = remember(t.prog) { eveningArtTitle(t.prog.title, t.prog.desc) }
    // Programme de film (80 min et plus) sans autre indice : seulement si un film très connu porte exactement ce titre.
    val guess = query == null && t.prog.endMs - t.prog.startMs >= 80 * MIN
    val art by rememberArt(
        query?.first ?: if (guess) Kind.VOD else Kind.LIVE,
        query?.second ?: t.prog.title.replace(eveningSuffixRe, "").trim(),
        minVotes = if (guess) 300 else 0
    )
    val wide = TmdbArt.img(art.art?.backdrop.orEmpty(), "w780")
    val logo = ChannelLogos.logo(t.channel.item.name, t.channel.item.image)
    var details by remember { mutableStateOf(false) }

    if (details) QuickActionModal(
        title = t.prog.title,
        subtitle = stringResource(R.string.tonight_resume_from, hour, df.format(Date(t.prog.endMs)), t.channel.canonicalName) +
            t.prog.desc.trim().takeIf { it.isNotEmpty() }?.let { "\n" + if (it.length > 220) it.take(220).substringBeforeLast(' ') + "…" else it }.orEmpty(),
        image = logo,
        landscapeImage = true,
        subtitleLines = 7,
        actions = listOf(QuickAction(stringResource(R.string.tonight_watch), Icons.Filled.PlayArrow, Color.White, onWatch)),
        onDismiss = { details = false }
    )

    Column(Modifier.width(WideCardW)) {
        // En cours : la chaîne s'ouvre. Pas encore commencé : le programme d'abord, pour ne pas tomber sur autre chose.
        Box(Modifier.fillMaxWidth().height(WideCardH).tvFocus(shape = shape, scale = 1.05f) { if (onAir) onWatch() else details = true }.clip(shape)) {
            if (wide != null) {
                WideCardImage(wide, null, null, t.prog.title)
                NetImage(logo, 44.dp, 26.dp, contentScale = ContentScale.Fit, modifier = Modifier.align(Alignment.BottomStart).padding(10.dp).size(44.dp, 26.dp))
            } else {
                Box(
                    Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF2C2D33), Color(0xFF17181C)))),
                    contentAlignment = Alignment.Center
                ) {
                    if (!logo.isNullOrBlank()) NetImage(logo, 96.dp, 54.dp, contentScale = ContentScale.Fit, modifier = Modifier.size(96.dp, 54.dp))
                    else Text(t.channel.canonicalName, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
            Text(
                if (onAir) stringResource(R.string.epg_now) else hour,
                color = if (onAir) SXFocus.On else Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(6.dp))
                    .background(if (onAir) SXFocus.Fill else Color(0xCC1C1D21)).padding(horizontal = 7.dp, vertical = 2.dp)
            )
        }
        WideCardTexts(t.prog.title, t.channel.canonicalName)
    }
}
