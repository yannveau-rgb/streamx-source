package eu.streamx.app

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.lerp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.TreeMap

data class Episode(val id: String, val num: Int, val title: String, val ext: String)

internal object EpisodesCache {
    private val map = object : LinkedHashMap<String, Map<Int, List<Episode>>>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<Int, List<Episode>>>?) = size > 40
    }
    @Synchronized fun get(id: String): Map<Int, List<Episode>>? = map[id]
    @Synchronized fun put(id: String, v: Map<Int, List<Episode>>) { map[id] = v }
    @Synchronized fun clear() = map.clear()
    @Synchronized fun remove(id: String) { map.remove(id) }
}

private val episodePrefixRe = Regex("^.*?\\bS\\d{1,2}\\s*E\\d{1,3}\\s*[-–:·]?\\s*", RegexOption.IGNORE_CASE)

/** « True Detective - S01E01 - La longue obscurité » devient « La longue obscurité » (vide s'il ne reste que le préfixe). */
fun cleanEpisodeTitle(t: String): String = episodePrefixRe.replaceFirst(t.trim(), "").trim()

suspend fun XtreamApi.episodes(a: Account, seriesId: String): Map<Int, List<Episode>>? {
    EpisodesCache.get(seriesId)?.let { return it }
    return withContext(Dispatchers.IO) {
        try {
            val text = XtreamHttp.getText(url(a, "get_series_info") + "&series_id=" + URLEncoder.encode(seriesId, "UTF-8"), 60000)
            fun parse(arr: JSONArray): List<Episode> = (0 until arr.length()).mapNotNull {
                val o = arr.optJSONObject(it) ?: return@mapNotNull null
                val id = o.optString("id")
                if (id.isBlank()) null else Episode(
                    id, o.optInt("episode_num", it + 1), cleanEpisodeTitle(o.optString("title")),
                    o.optString("container_extension").ifBlank { "mkv" }
                )
            }.distinctBy { it.id }
            val out = TreeMap<Int, List<Episode>>()
            val root = JSONObject(text)
            parseInfo(root.optJSONObject("info"))?.let { InfoCache.put("series:$seriesId", it) }
            when (val ep = root.opt("episodes")) {
                is JSONObject -> for (k in ep.keys()) {
                    val s = k.toIntOrNull() ?: continue
                    out[s] = parse(ep.optJSONArray(k) ?: continue)
                }
                is JSONArray -> for (i in 0 until ep.length()) {
                    val arr = ep.optJSONArray(i) ?: continue
                    out[i + 1] = parse(arr)
                }
            }
            EpisodesCache.put(seriesId, out)
            out
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * Point d'entrée d'une rangée de puces : quand une rangée le fournit, la puce SÉLECTIONNÉE s'y accroche,
 * et le focus arrive sur l'option active (et non sur la plus proche géométriquement).
 */
val LocalChipEntry = androidx.compose.runtime.staticCompositionLocalOf<SafeFocus?> { null }

@Composable
fun SelectChip(
    label: String, selected: Boolean, modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit
) {
    val entry = LocalChipEntry.current
    @Suppress("NAME_SHADOWING")
    val modifier = if (selected && entry != null) modifier.safeFocusTarget(entry) else modifier
    val lowRam = LocalLowRamMode.current
    val pill = RoundedCornerShape(50)
    var focused by remember { mutableStateOf(false) }
    val pState = rememberFocusProgress(focused)
    val restFill = if (selected) SXFocus.SelectedFill else SXFocus.RestFill
    val content = if (focused) SXFocus.On else if (selected) Color.White else SXFocus.RestText
    val lead = icon ?: if (selected) Icons.Outlined.Check else null
    Row(
        modifier
            .touchTarget48() // zone de toucher 48 dp en mode tactile seulement
            .height(36.dp)
            .onFocusChanged { focused = it.isFocused }
            .tvFocus(pill, scale = 1.08f, decorate = false, onClick = onClick)
            .focusShadow({ pState.value }, pill, enabled = !lowRam)
            .clip(pill)
            .drawBehind {
                val p = pState.value
                val cr = CornerRadius(size.height / 2f)
                drawRoundRect(lerp(restFill, SXFocus.Fill, p), cornerRadius = cr)
            }
            .padding(start = if (lead != null) 12.dp else 16.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (lead != null) {
            Icon(lead, null, tint = content, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(
            label, color = content, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, letterSpacing = 0.1.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
        )
    }
}

private data class SeasonArt(val byNum: Map<Int, EpisodeArt>, val settled: Boolean)

/**
 * Images et titres des épisodes de la saison. L'affichage (cartes ou liste) est choisi une seule fois par saison :
 * une réponse tardive n'échange pas la liste sous le focus, elle servira à la prochaine ouverture.
 */
@Composable
private fun rememberSeasonArt(art: ArtState, season: Int, eps: List<Episode>): androidx.compose.runtime.State<SeasonArt> {
    val ctx = LocalContext.current
    val none = remember { SeasonArt(emptyMap(), true) }
    val off = LocalLowRamMode.current || !Tmdb.enabled
    val st = remember(season, eps, off) { mutableStateOf(if (off) none else SeasonArt(emptyMap(), false)) }
    LaunchedEffect(st, art.settled, art.art?.id) {
        if (st.value.settled || !art.settled) return@LaunchedEffect
        val id = art.art?.id
        if (id == null) { st.value = none; return@LaunchedEffect }
        // Le délai court à part : une requête réseau en cours ne s'interrompt pas, elle ne doit pas retenir la liste.
        val patience = launch { kotlinx.coroutines.delay(3000); st.value = none }
        val list = TmdbArt.season(ctx, id, season)
        patience.cancel()
        val matched = TmdbArt.matchEpisodes(eps.map { it.num }, list)
        if (list.isNotEmpty() && eps.isNotEmpty()) TmdbArt.setShifted(ctx, id, season, matched.isEmpty())
        if (!st.value.settled) st.value = SeasonArt(matched, true)
    }
    return st
}

/** Épisodes en cartes illustrées (télévision) : image, numéro et titre, durée, résumé. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun EpisodeCards(
    eps: List<Episode>, season: Int, art: Map<Int, EpisodeArt>, watching: Map<String, Watch>, seen: Set<String>, show: Art?,
    padH: androidx.compose.ui.unit.Dp, seasonFocus: SafeFocus, onPlay: (Episode, Long) -> Unit
) {
    // La rangée s'ouvre sur l'épisode en cours, sinon sur le premier ; ensuite, sur le dernier épisode parcouru.
    val start = remember(season, eps) { eps.indexOfFirst { "ep:" + it.id in watching }.coerceAtLeast(0) }
    var entryId by remember(season, eps) { mutableStateOf(eps.getOrNull(start)?.id) }
    // Une cible par carte, toujours en place : l'ajouter ou la retirer selon la carte focalisée ferait perdre le focus.
    val targets = remember(season, eps) { eps.associate { it.id to SafeFocus() } }
    val state = remember(season, eps) { androidx.compose.foundation.lazy.LazyListState(start) }
    val shape = RoundedCornerShape(12.dp)
    LazyRow(
        Modifier.focusProperties { enter = { targets[entryId]?.orDefault() ?: FocusRequester.Default } }.focusGroup(),
        state = state,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(horizontal = padH, vertical = 8.dp)
    ) {
        items(eps, key = { it.id }, contentType = { "ep_card" }) { e ->
            val a = art[e.num]
            val key = "ep:" + e.id
            val w = watching[key]
            Column(Modifier.width(220.dp)) {
                Box(
                    Modifier
                        .safeFocusTarget(targets.getValue(e.id))
                        .fillMaxWidth()
                        .height(124.dp)
                        .onFocusChanged { if (it.isFocused) entryId = e.id }
                        .focusProperties { up = seasonFocus.orDefault() }
                        .tvFocus(shape, scale = 1.04f) { onPlay(e, w?.pos ?: 0L) }
                        .clip(shape)
                        .background(SX.Placeholder)
                ) {
                    NetImage(
                        url = TmdbArt.img(a?.still.orEmpty(), "w500") ?: TmdbArt.img(show?.backdrop.orEmpty(), "w780"),
                        widthDp = 220.dp, heightDp = 124.dp, modifier = Modifier.fillMaxSize()
                    )
                    if (key in seen) {
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(7.dp).size(20.dp).clip(RoundedCornerShape(50)).background(Color(0xCC0B0D19)),
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Outlined.Check, null, tint = Color.White, modifier = Modifier.size(13.dp)) }
                    }
                    if (w != null && w.dur > 0) {
                        Box(
                            Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp, vertical = 7.dp)
                                .fillMaxWidth().height(3.dp).clip(RoundedCornerShape(50)).background(Color(0x80505258))
                        ) {
                            Box(Modifier.fillMaxWidth((w.pos.toFloat() / w.dur).coerceIn(0.02f, 1f)).fillMaxHeight().background(Color.White))
                        }
                    }
                }
                val name = episodeName(e.title, a?.name)
                Text(
                    if (name.isEmpty()) stringResource(R.string.episode_label, e.num) else "${e.num}. $name",
                    color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.zIndex(3f).padding(top = 8.dp, start = 2.dp) // au-dessus de l'ombre de la carte focalisée
                )
                if ((a?.minutes ?: 0) > 0) Text(formatDuration(a!!.minutes.toString()), color = SX.Muted, fontSize = 12.sp, modifier = Modifier.zIndex(3f).padding(start = 2.dp))
                if (!a?.overview.isNullOrBlank()) {
                    Text(
                        a!!.overview, color = SX.Text2, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 2.dp, top = 2.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun SeriesScreen(account: Account, item: Item, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val isTouch = LocalIsTouch.current
    val isCompact = LocalIsCompact.current
    BackHandler(onBack = onBack)
    val tick = LocalResumeTick.current
    var data by remember(item.id) { mutableStateOf(EpisodesCache.get(item.id)) }
    var failed by remember(item.id) { mutableStateOf(false) }
    var season by remember(item.id) { mutableIntStateOf(data?.keys?.firstOrNull() ?: 1) }
    LaunchedEffect(item.id) {
        if (data == null) {
            val r = XtreamApi.episodes(account, item.id)
            if (r == null) failed = true else { data = r; season = r.keys.firstOrNull() ?: 1 }
        }
    }
    val histVer = HistoryVersion.v
    val watching = remember(tick, histVer, data) { History.load(ctx) }
    val seen = remember(tick, histVer, data) { History.seen(ctx) }

    fun play(e: Episode, s: Int, pos: Long) {
        val flat = data?.entries?.flatMap { (sn, l) -> l.map { sn to it } } ?: emptyList()
        val at = flat.indexOfFirst { it.second.id == e.id }
        val queue = if (at >= 0) flat.drop(at + 1).take(30).map { (sn, ep) ->
            val qKey = "ep:" + ep.id
            val qUrl = DownloadStore.resolvePlaybackUrl(ctx, qKey, streamUrl(account, "series", ep.id, ep.ext))
            QueueItem(qUrl, cleanTitle(item.name) + " · S$sn E${ep.num}", qKey)
        } else emptyList()
        val key = "ep:" + e.id
        val url = DownloadStore.resolvePlaybackUrl(ctx, key, streamUrl(account, "series", e.id, e.ext))
        ctx.startActivity(
            playIntent(
                ctx, url, cleanTitle(item.name) + " · S$s E${e.num}", false,
                item.image, key, pos, "series", item.cat, queue
            ).putExtra("series", item.name)
        )
    }

    val p = rememberPosterPalette(item.image, item.id)
    val artState by rememberArt(Kind.SERIES, item.name)
    val showPoster = rememberShowPoster(item, artState)
    val padH = if (isCompact) 16.dp else 28.dp
    Box(Modifier.fillMaxSize().detailEnter(item.id)) {
        DetailAmbientBackdrop(item, artState)
        Column(Modifier.fillMaxSize().padding(top = if (isCompact) 12.dp else 24.dp)) {
            if (isTouch) {
                Row(Modifier.padding(horizontal = padH, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionChip("← " + stringResource(R.string.back)) { onBack() }
                }
            }
            Row(Modifier.padding(horizontal = padH)) {
                // L'affiche ne sert que s'il n'y a pas d'image de fond (ou sur petit écran, à côté du titre).
                if (showPoster) {
                    PosterFrame(
                        item.image,
                        widthDp = if (isCompact) 100.dp else 130.dp,
                        heightDp = if (isCompact) 150.dp else 195.dp,
                        glowColor = p.first.copy(alpha = 0.42f)
                    )
                    Spacer(Modifier.width(if (isCompact) 14.dp else 20.dp))
                }
                Column(Modifier.weight(1f)) {
                    val info = if (data != null) InfoCache.get("series:" + item.id) else null
                    DetailTexts(Kind.SERIES, item, artState.art, info, plotLines = if (isCompact) 4 else if (info?.cast.isNullOrEmpty()) 3 else 2)
                    Spacer(Modifier.height(10.dp))
                    val d = data
                    val playFocus = rememberSafeFocus()
                    val listFocus = rememberSafeFocus()
                    val hasPlay = d?.isNotEmpty() == true
                    var listFocused by remember { mutableStateOf(false) }
                    LaunchedEffect(item.id, hasPlay, isTouch) {
                        if (!isTouch) {
                            delay(50)
                            if (hasPlay) {
                                playFocus.tryFocus()
                            } else if (!listFocused) {
                                listFocus.tryFocus()
                            }
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (d != null && d.isNotEmpty()) {
                            val ids = remember(d) { d.values.flatten().map { "ep:" + it.id }.toSet() }
                            val last = watching.firstOrNull { it.key in ids }
                            val found = last?.let { w -> d.entries.firstNotNullOfOrNull { (s, l) -> l.firstOrNull { "ep:" + it.id == w.key }?.let { s to it } } }
                            if (last != null && found != null) {
                                PillButton(stringResource(R.string.resume_episode, found.first, found.second.num), Icons.Filled.PlayArrow, true, Modifier.safeFocusTarget(playFocus)) {
                                    play(found.second, found.first, last.pos)
                                }
                            } else {
                                // Certains serveurs renvoient une saison vide : on prend la première qui a des épisodes.
                                d.entries.firstOrNull { it.value.isNotEmpty() }?.let { (s0, list0) ->
                                    val e0 = list0.first()
                                    PillButton(stringResource(R.string.play_episode, s0, e0.num), Icons.Filled.PlayArrow, true, Modifier.safeFocusTarget(playFocus)) { play(e0, s0, 0L) }
                                }
                            }
                        }
                        ListButton(Kind.SERIES, item, Modifier.safeFocusTarget(listFocus).onFocusChanged { listFocused = it.isFocused })
                        TrailerButton(Kind.SERIES, item)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            val d = data
            val dlVer = if (isTouch) DownloadStore.version else 0
            when {
                d == null -> if (failed) Text(stringResource(R.string.items_error), color = SX.Muted, fontSize = 13.sp, modifier = Modifier.padding(start = padH))
                else SkeletonListRows(Modifier.padding(start = padH, end = padH), count = 6, rowHeight = 52.dp, a11yLabel = skeletonLabel())
                d.isEmpty() -> Text(stringResource(R.string.items_empty), color = SX.Muted, fontSize = 13.sp, modifier = Modifier.padding(start = padH))
                else -> {
                    // Haut depuis le premier épisode revient toujours à la saison affichée (et pas sur « Favoris » au-dessus).
                    // SafeFocus : la puce de la saison affichée peut sortir de la rangée (défilement) ; on retombe alors
                    // sur le comportement par défaut au lieu de planter.
                    val seasonFocus = rememberSafeFocus()
                    LazyRow(
                        // En arrivant sur la rangée des saisons (depuis « Lire » au-dessus), le focus va à la saison affichée.
                        Modifier
                            .focusProperties { enter = { seasonFocus.orDefault() } }
                            .focusGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(horizontal = padH, vertical = 4.dp)
                    ) {
                        items(d.keys.toList(), key = { it }) { s ->
                            SelectChip(
                                stringResource(R.string.season_label, s), s == season,
                                if (s == season) Modifier.safeFocusTarget(seasonFocus) else Modifier
                            ) { season = s }
                        }
                        if (isTouch) {
                            item(key = "dl_season") {
                                val eps = d[season].orEmpty()
                                ActionChip(stringResource(R.string.dl_season), icon = Icons.Outlined.Download) {
                                    val n = DownloadEngine.enqueueSeason(ctx, account, item, season, eps)
                                    if (n > 0) {
                                        Toast.makeText(ctx, ctx.getString(R.string.dl_season_queued, n), Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    val watchingByKey = remember(watching) { watching.associateBy { it.key } }
                    val eps = d[season].orEmpty()
                    val epArt by rememberSeasonArt(artState, season, eps)
                    if (!epArt.settled) {
                        SkeletonListRows(Modifier.padding(start = padH, end = padH), count = 3, rowHeight = 52.dp, a11yLabel = skeletonLabel())
                    } else if (!isTouch && epArt.byNum.values.any { it.still.isNotEmpty() }) {
                        EpisodeCards(eps, season, epArt.byNum, watchingByKey, seen, artState.art, padH, seasonFocus) { e, pos -> play(e, season, pos) }
                    } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = padH, bottom = 20.dp)) {
                        val firstEpId = eps.firstOrNull()?.id
                        items(eps, key = { it.id }, contentType = { "ep_row" }) { e ->
                            val shape = RoundedCornerShape(SX.RTile)
                            val key = "ep:" + e.id
                            val w = watchingByKey[key]
                            val isSeen = key in seen
                            val dl = if (isTouch) remember(dlVer, key) { DownloadStore.get(ctx, key) } else null
                            var rowFocused by remember { mutableStateOf(false) }
                            val rpState = rememberFocusProgress(rowFocused)
                            val rowInk = if (rowFocused) SXFocus.On else Color.White
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(end = padH)
                                    .onFocusChanged { rowFocused = it.isFocused }
                                    .then(if (e.id == firstEpId) Modifier.focusProperties { up = seasonFocus.orDefault() } else Modifier)
                                    .tvFocus(shape, scale = 1.0f, decorate = false) { play(e, season, w?.pos ?: 0L) }
                                    .clip(shape)
                                    .drawBehind {
                                        drawRect(lerp(Color(0x0FFFFFFF), SXFocus.Fill, rpState.value))
                                    }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val still = TmdbArt.img(epArt.byNum[e.num]?.still.orEmpty(), "w300")
                                if (still != null) {
                                    Box(Modifier.width(96.dp).height(54.dp).clip(RoundedCornerShape(8.dp)).background(SX.Placeholder)) {
                                        NetImage(url = still, widthDp = 96.dp, heightDp = 54.dp, modifier = Modifier.fillMaxSize())
                                    }
                                    Spacer(Modifier.width(12.dp))
                                }
                                Text("E${e.num}", color = if (rowFocused) SXFocus.On else SX.Text2, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(if (still != null) 32.dp else 42.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        episodeName(e.title, epArt.byNum[e.num]?.name).ifBlank { e.title.ifBlank { stringResource(R.string.episode_label, e.num) } },
                                        color = if (isSeen) (if (rowFocused) SXFocus.On else SX.Muted) else rowInk, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                    if (w != null && w.dur > 0) {
                                        Spacer(Modifier.height(4.dp))
                                        val fillColor = if (rowFocused) SXFocus.On else Color(0xE6FFFFFF)
                                        Box(Modifier.fillMaxWidth().height(2.5.dp).clip(RoundedCornerShape(50)).background(if (rowFocused) Color(0x2E0B0D19) else Color(0x33FFFFFF))) {
                                            Box(
                                                Modifier
                                                    .fillMaxWidth((w.pos.toFloat() / w.dur).coerceIn(0.02f, 1f))
                                                    .fillMaxHeight()
                                                    .background(fillColor)
                                            )
                                        }
                                    }
                                }
                                if (isSeen) {
                                    Icon(Icons.Outlined.Check, null, tint = if (rowFocused) Color(0xFF0B6B5C) else SX.Turquoise, modifier = Modifier.size(16.dp))
                                }
                                if (isTouch) {
                                    Spacer(Modifier.width(10.dp))
                                    val btnShape = RoundedCornerShape(50)
                                    val isDone = dl?.state == "done"
                                    val isActive = dl?.state == "downloading" || dl?.state == "queued"
                                    val isPaused = dl?.state == "paused" || dl?.state == "error"
                                    Row(
                                        Modifier
                                            .clip(btnShape)
                                            .background(if (isDone) Color(0x263DE0C5) else Color(0x1EFFFFFF))
                                            .border(0.7.dp, if (isDone) SX.Turquoise.copy(alpha = 0.6f) else Color(0x30FFFFFF), btnShape)
                                            .tvFocus(btnShape, scale = 1.0f, decorate = false) {
                                                when {
                                                    dl == null -> DownloadEngine.enqueueEpisode(ctx, account, item, season, e)
                                                    isDone -> {
                                                        DownloadEngine.remove(ctx, key)
                                                        Toast.makeText(ctx, ctx.getString(R.string.dl_deleted), Toast.LENGTH_SHORT).show()
                                                    }
                                                    isActive -> DownloadEngine.pause(ctx, key)
                                                    else -> DownloadEngine.resume(ctx, key)
                                                }
                                            }
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        val ic = when {
                                            isDone -> Icons.Outlined.CloudDone
                                            isActive -> Icons.Outlined.Pause
                                            isPaused -> Icons.Outlined.PlayArrow
                                            else -> Icons.Outlined.Download
                                        }
                                        Icon(ic, null, tint = if (isDone) SX.Turquoise else Color.White, modifier = Modifier.size(15.dp))
                                        if (isActive && dl != null) {
                                            Spacer(Modifier.width(4.dp))
                                            Text("${dl.progressPercent}%", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                }
            }
        }
    }
}
