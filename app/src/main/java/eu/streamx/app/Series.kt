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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    val th = LocalNavTheme.current
    val lowRam = LocalLowRamMode.current
    val pill = RoundedCornerShape(50)
    var focused by remember { mutableStateOf(false) }
    val pState = rememberFocusProgress(focused)
    val restFill = if (selected) th.c1.copy(alpha = 0.22f) else SXFocus.RestFill
    val restStroke = if (selected) th.ring.copy(alpha = 0.72f) else SXFocus.RestStroke
    val focusStroke = if (selected) th.ring else Color.White
    val content = if (focused) SXFocus.On else if (selected) th.ring else SXFocus.RestText
    val ink = if (focused) lerp(th.c1, Color.Black, 0.35f) else th.ring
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
                val sw = if (p > 0.5f) 2.dp.toPx() else if (selected) 1.2.dp.toPx() else 1.dp.toPx()
                drawRoundRect(lerp(restStroke, focusStroke, p), cornerRadius = cr, style = Stroke(sw))
            }
            .padding(start = if (lead != null) 12.dp else 16.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (lead != null) {
            Icon(lead, null, tint = if (icon != null) content else ink, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(
            label, color = content, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, letterSpacing = 0.1.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
        )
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
            )
        )
    }

    val p = rememberPosterPalette(item.image, item.id)
    val padH = if (isCompact) 16.dp else 28.dp
    Box(Modifier.fillMaxSize().detailEnter(item.id)) {
        DetailAmbientBackdrop(item)
        Column(Modifier.fillMaxSize().padding(top = if (isCompact) 12.dp else 24.dp)) {
            if (isTouch) {
                Row(Modifier.padding(horizontal = padH, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionChip("← " + stringResource(R.string.back)) { onBack() }
                }
            }
            Row(Modifier.padding(horizontal = padH)) {
                PosterFrame(
                    item.image,
                    widthDp = if (isCompact) 100.dp else 130.dp,
                    heightDp = if (isCompact) 150.dp else 195.dp,
                    glowColor = p.first.copy(alpha = 0.42f)
                )
                Spacer(Modifier.width(if (isCompact) 14.dp else 20.dp))
                Column(Modifier.weight(1f)) {
                    val badge = RoundedCornerShape(SX.RBadge)
                    Text(
                        stringResource(R.string.badge_series),
                        color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.glass(badge, 0.95f).padding(horizontal = 9.dp, vertical = 2.5.dp)
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        cleanTitle(item.name), color = Color.White,
                        fontSize = if (isCompact) 22.sp else 28.sp,
                        lineHeight = if (isCompact) 24.sp else 28.sp,
                        fontFamily = SX.Condensed,
                        fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                    val meta = listOfNotNull(yearOf(item.name), item.rating.takeIf { it > 0f }?.let { "★ " + "%.1f".format(it) }).joinToString("  ·  ")
                    if (meta.isNotEmpty()) Text(meta, color = SX.Text2, fontSize = 11.5.sp, modifier = Modifier.padding(top = 3.dp))
                    InfoBlock(if (data != null) InfoCache.get("series:" + item.id) else null, Modifier.padding(top = 6.dp))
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
                                val s0 = d.keys.first()
                                val e0 = d[s0]!!.first()
                                PillButton(stringResource(R.string.play_episode, s0, e0.num), Icons.Filled.PlayArrow, true, Modifier.safeFocusTarget(playFocus)) { play(e0, s0, 0L) }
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
                    val themeC1 = LocalNavTheme.current.c1
                    val themeRing = LocalNavTheme.current.ring
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = padH, bottom = 20.dp)) {
                        val firstEpId = d[season]?.firstOrNull()?.id
                        items(d[season] ?: emptyList(), key = { it.id }, contentType = { "ep_row" }) { e ->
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
                                Text("E${e.num}", color = if (rowFocused) SXFocus.On else themeRing, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(42.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        e.title.ifBlank { stringResource(R.string.episode_label, e.num) },
                                        color = if (isSeen) (if (rowFocused) SXFocus.On else SX.Muted) else rowInk, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                    if (w != null && w.dur > 0) {
                                        Spacer(Modifier.height(4.dp))
                                        val fillColor = if (rowFocused) lerp(themeC1, Color.Black, 0.35f) else Color(0xE6FFFFFF)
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
