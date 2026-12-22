package eu.streamx.app

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Une chaîne de la grille : sa carte (identifiant du flux, qualités de secours), son numéro TNT (0 = aucun) et son nom affiché. */
@Immutable
data class GridChannel(val item: Item, val number: Int, val name: String)

private const val SLOT_MS = 30 * 60_000L
private const val BACK_MS = 2 * 60 * 60_000L
private const val SPAN_MS = 8 * 60 * 60_000L
private const val DAY_MS = 86_400_000L
private const val DP_PER_MIN = 4.5f
private val LABEL_W = 132.dp
private val ROW_H = 58.dp
private val HEADER_H = 26.dp
private const val NO_SEL = Long.MIN_VALUE

/** Une case de la grille, bornée à la fenêtre affichée. `prog == null` : trou sans information (ou chargement). */
@Immutable
private class GCell(val prog: EpgProg?, val start: Long, val end: Long)

/**
 * État partagé de la grille. La sélection est « virtuelle » : (rangée, instant). Le focus réel ne quitte jamais la racine de la grille,
 * ce qui garantit qu'il ne saute jamais ailleurs. Les cases se recalculent depuis l'instant, pas depuis un index.
 */
@Stable
private class GridState(val ws: Long, val we: Long) {
    var row by mutableIntStateOf(0)
    var t by mutableLongStateOf(0L)
    /** Incrémenté quand les données de la chaîne sélectionnée arrivent (le panneau d'info et la case sélectionnée se recalculent). */
    var tick by mutableIntStateOf(0)
    val cells = HashMap<String, List<GCell>>()
    val fallback: List<GCell> = listOf(GCell(null, ws, we))
}

private fun buildCells(progs: List<EpgProg>, ws: Long, we: Long): List<GCell> {
    val out = ArrayList<GCell>()
    var cur = ws
    for (p in progs.sortedBy { it.startMs }) {
        if (p.endMs <= cur || p.startMs >= we) continue
        val s = max(p.startMs, cur)
        if (s > cur) out.add(GCell(null, cur, s))
        val e = min(p.endMs, we)
        if (e <= s) continue
        out.add(GCell(p, s, e))
        cur = e
    }
    if (cur < we) out.add(GCell(null, cur, we))
    return out
}

private fun indexAt(cells: List<GCell>, t: Long): Int {
    for (i in cells.indices) if (t >= cells[i].start && t < cells[i].end) return i
    return if (t < cells.first().start) 0 else cells.lastIndex
}

private fun cellAt(cells: List<GCell>, t: Long): GCell = cells[indexAt(cells, t)]

private fun archiveDaysOf(item: Item, map: Map<String, Int>?): Int {
    if (map == null) return -1
    var d = map[item.id] ?: 0
    for (a in item.alts) d = max(d, map[a] ?: 0)
    return d
}

private fun cellWidth(c: GCell): Dp = ((c.end - c.start) / 60_000f * DP_PER_MIN).dp

/**
 * Grille des programmes plein écran. Lignes = chaînes, colonnes = temps (de -2 h à +6 h), défilement horizontal partagé.
 * Télécommande : Gauche/Droite = programme précédent/suivant, Haut/Bas = autre chaîne au même instant, OK = direct ou replay, Retour = fermer.
 */
@Composable
fun EpgGridScreen(account: Account, channels: List<GridChannel>, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val isTouch = LocalIsTouch.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onClose)

    val chans = remember(channels) { channels.distinctBy { it.item.id } }
    val noneStr = stringResource(R.string.epgg_replay_none)
    val noChannelStr = stringResource(R.string.epgg_replay_no_channel)
    val tooOldStr = stringResource(R.string.epgg_replay_too_old)
    val checkingStr = stringResource(R.string.epgg_replay_checking)
    val failedStr = stringResource(R.string.epgg_replay_failed)

    Box(
        Modifier
            .fillMaxSize()
            // Le fond passe aussi sous les icônes du menu : pas de changement de teinte à leur droite.
            .drawBehind { drawRect(SX.BgBottom, androidx.compose.ui.geometry.Offset(-SIDEBAR_FULL.toPx() * 1.1f, 0f), androidx.compose.ui.geometry.Size(size.width + SIDEBAR_FULL.toPx() * 1.1f, size.height)) }
            // Le guide recouvre la page : on bloque les appuis qui traverseraient vers elle.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            }
    ) {
        if (chans.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(SX.Gutter), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.epgg_title), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.epgg_empty), color = SX.Muted, fontSize = 13.sp)
                Spacer(Modifier.height(14.dp))
                Text(stringResource(R.string.epgg_hint_back), color = SX.Muted, fontSize = 11.sp)
            }
            return@Box
        }

        val now0 = remember { System.currentTimeMillis() }
        val ws = remember { (now0 / SLOT_MS) * SLOT_MS - BACK_MS }
        val state = remember { GridState(ws, ws + SPAN_MS).also { it.t = now0 } }
        var nowMs by remember { mutableLongStateOf(now0) }
        var msg by remember { mutableStateOf<String?>(null) }
        var viewportPx by remember { mutableIntStateOf(0) }
        val scrollState = rememberScrollState()
        val listState = rememberLazyListState()
        val focusReq = remember { FocusRequester() }
        val archive by produceState<Map<String, Int>?>(null, account) { value = ArchiveInfo.get(account, ctx.cacheDir) }
        val archiveState = rememberUpdatedState(archive)

        fun minPx(ms: Long): Float = ms / 60_000f * DP_PER_MIN * density.density

        val selCell by remember(state, chans) {
            derivedStateOf {
                state.tick
                cellAt(state.cells[chans[state.row.coerceIn(0, chans.lastIndex)].item.id] ?: state.fallback, state.t)
            }
        }

        // Un seul lancement de replay à la fois : un deuxième appui sur OK pendant la vérification est ignoré.
        var replayBusy by remember { mutableStateOf(false) }
        val activate: (Int, GCell) -> Unit = remember(account, chans) {
            activate@{ row, cell ->
                val ch = chans.getOrNull(row)
                if (ch == null || replayBusy) return@activate
                val now = System.currentTimeMillis()
                val p = cell.prog
                val past = (p?.endMs ?: cell.end) <= now
                if (!past) {
                    openLiveZap(ctx, account, ch.item, chans.map { it.item })
                } else if (p == null) {
                    msg = noneStr
                } else {
                    replayBusy = true
                    scope.launch {
                      try {
                        val map = archiveState.value ?: ArchiveInfo.get(account, ctx.cacheDir)
                        val rid = (listOf(ch.item.id) + ch.item.alts).firstOrNull { (map[it] ?: 0) > 0 }
                        val days = rid?.let { map[it] } ?: 0
                        if (rid == null) msg = noChannelStr
                        else if (p.startMs < System.currentTimeMillis() - days * DAY_MS) msg = tooOldStr
                        else {
                            LivePreviewHost.stop()
                            PlaybackHost.closePip(iptvOnly = true) // le test d'adresse ouvrirait une seconde connexion
                            msg = checkingStr
                            // On teste les formes d'adresse de replay avant de lancer le lecteur : seule une réponse qui
                            // ressemble à de la vidéo (TS : octet 0x47, ou liste HLS « #EXTM3U ») est retenue.
                            val urls = replayUrls(account, rid, p)
                            val ok = withContext(Dispatchers.IO) {
                                urls.withIndex().firstOrNull { (i, u) ->
                                    val r = XtreamHttp.probe(u)
                                    val head = r?.second ?: ByteArray(0)
                                    val video = looksLikeVideo(head)
                                    android.util.Log.i("StreamX", "Replay : forme ${i + 1}/${urls.size} -> HTTP ${r?.first ?: "aucune réponse"}, vidéo=$video, octets=${head.size}, sync=${tsSyncOffset(head)}")
                                    r != null && r.first in 200..299 && video
                                }?.value
                            }
                            if (ok == null) msg = failedStr
                            else {
                                msg = null
                                ctx.startActivity(playIntent(ctx, ok, ch.name + " · " + p.title, false, ch.item.image))
                            }
                        }
                      } finally { replayBusy = false }
                    }
                }
            }
        }
        val onCell: (Int, GCell) -> Unit = remember(activate) {
            { row, cell ->
                state.row = row
                state.t = cell.start
                activate(row, cell)
            }
        }

        // L'heure avance : la barre « maintenant » se redessine (lecture dans la phase de dessin uniquement).
        LaunchedEffect(Unit) {
            while (true) {
                delay(30_000L)
                nowMs = System.currentTimeMillis()
            }
        }
        LaunchedEffect(msg) {
            if (msg != null) {
                delay(2800L)
                msg = null
            }
        }
        // Focus réel sur la racine de la grille dès l'ouverture.
        LaunchedEffect(Unit) {
            delay(50L)
            runCatching { focusReq.requestFocus() }
        }
        // Ouverture : « maintenant » à environ un cinquième de la largeur visible.
        LaunchedEffect(Unit) {
            snapshotFlow { viewportPx }.first { it > 0 }
            val x = minPx(now0 - ws) - viewportPx * 0.2f
            scrollState.scrollTo(x.roundToInt().coerceAtLeast(0))
        }
        // Garde la case sélectionnée visible horizontalement (sans bouger si une part suffisante l'est déjà).
        LaunchedEffect(Unit) {
            snapshotFlow { selCell }.collectLatest { c ->
                val vw = viewportPx
                if (vw <= 0) return@collectLatest
                val pad = 16.dp.value * density.density
                val x0 = minPx(c.start - ws)
                val x1 = minPx(c.end - ws)
                val sx = scrollState.value.toFloat()
                val visW = min(x1, sx + vw) - max(x0, sx)
                val need = min(x1 - x0, 160.dp.value * density.density)
                if (visW < need) {
                    val target = if (x1 - x0 <= vw - 2 * pad) {
                        if (x0 < sx) x0 - pad else x1 - vw + pad
                    } else x0 - pad
                    scrollState.animateScrollTo(target.roundToInt().coerceIn(0, scrollState.maxValue))
                }
            }
        }
        // Garde la rangée sélectionnée visible verticalement.
        LaunchedEffect(Unit) {
            snapshotFlow { state.row }.collectLatest { row ->
                val info = listState.layoutInfo
                val vis = info.visibleItemsInfo
                val it = vis.firstOrNull { v -> v.index == row }
                when {
                    vis.isEmpty() -> {}
                    it == null -> listState.animateScrollToItem(if (row < vis.first().index) row else (row - 2).coerceAtLeast(0))
                    it.offset < info.viewportStartOffset -> listState.animateScrollBy((it.offset - info.viewportStartOffset).toFloat())
                    it.offset + it.size > info.viewportEndOffset -> listState.animateScrollBy((it.offset + it.size - info.viewportEndOffset).toFloat())
                }
            }
        }

        Column(
            Modifier
                .fillMaxSize()
                .padding(top = 14.dp, bottom = 10.dp)
                .focusRequester(focusReq)
                .onPreviewKeyEvent { ev ->
                    val k = ev.key
                    val isNav = k == Key.DirectionLeft || k == Key.DirectionRight || k == Key.DirectionUp || k == Key.DirectionDown ||
                        k == Key.DirectionCenter || k == Key.Enter || k == Key.NumPadEnter
                    if (!isNav) return@onPreviewKeyEvent false
                    if (ev.type == KeyEventType.KeyDown) {
                        // La liste peut raccourcir pendant que la grille est ouverte (catalogue rafraîchi).
                        if (state.row > chans.lastIndex) state.row = chans.lastIndex
                        val cur = chans[state.row].item.id
                        when (k) {
                            Key.DirectionLeft -> {
                                val cells = state.cells[cur] ?: state.fallback
                                val i = indexAt(cells, state.t)
                                if (i > 0) state.t = cells[i - 1].start // sur la plus ancienne : on reste
                            }
                            Key.DirectionRight -> {
                                val cells = state.cells[cur] ?: state.fallback
                                val i = indexAt(cells, state.t)
                                if (i < cells.lastIndex) state.t = cells[i + 1].start // sur la dernière : on reste
                            }
                            Key.DirectionUp -> if (state.row > 0) state.row -= 1
                            Key.DirectionDown -> if (state.row < chans.lastIndex) state.row += 1
                            else -> if (ev.nativeKeyEvent.repeatCount == 0) {
                                val cells = state.cells[cur] ?: state.fallback
                                activate(state.row, cellAt(cells, state.t))
                            }
                        }
                    }
                    true
                }
                .focusable()
                .onSizeChanged { viewportPx = it.width - with(density) { LABEL_W.roundToPx() } }
        ) {
            GuideInfo(
                state, chans, { archiveState.value }, { nowMs },
                Modifier.padding(horizontal = SX.Gutter)
            )
            Spacer(Modifier.height(8.dp))

            Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                    TimeHeader(ws, scrollState)
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(chans, key = { _, c -> c.item.id }) { i, ch ->
                            val days = archiveDaysOf(ch.item, archive)
                            GuideRow(i, ch, state, days, scrollState, isTouch, account, minPx(now0 - ws), onCell)
                        }
                    }
                }
                // Barre verticale « maintenant » (dessin seul, ne reçoit aucun appui).
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp)
                        .drawBehind {
                            val x = LABEL_W.toPx() + minPx(nowMs - ws) - scrollState.value
                            if (x >= LABEL_W.toPx() && x <= size.width) {
                                val top = HEADER_H.toPx() - 2.dp.toPx()
                                drawLine(SX.Turquoise.copy(alpha = 0.85f), Offset(x, top), Offset(x, size.height), strokeWidth = 2.dp.toPx())
                                val tri = Path().apply {
                                    moveTo(x - 5.dp.toPx(), top - 7.dp.toPx())
                                    lineTo(x + 5.dp.toPx(), top - 7.dp.toPx())
                                    lineTo(x, top)
                                    close()
                                }
                                drawPath(tri, SX.Turquoise)
                            }
                        }
                )
            }
        }

        GuideToast({ msg }, Modifier.align(Alignment.BottomCenter).padding(bottom = 26.dp))
    }
}

@Composable
private fun GuideToast(msg: () -> String?, modifier: Modifier) {
    val m = msg() ?: return
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .clip(shape)
            .background(Color(0xE61C1D21))
            .border(1.dp, Color(0x40FFFFFF), shape)
            .padding(horizontal = 18.dp, vertical = 9.dp)
    ) {
        Text(m, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun TimeHeader(ws: Long, scroll: ScrollState) {
    val ctx = LocalContext.current
    val fmt = remember { DateFormat.getTimeFormat(ctx) }
    val slots = (SPAN_MS / SLOT_MS).toInt()
    val labels = remember(ws) { List(slots) { fmt.format(Date(ws + it * SLOT_MS)) } }
    Row(Modifier.height(HEADER_H).fillMaxWidth()) {
        Spacer(Modifier.width(LABEL_W))
        Row(Modifier.weight(1f).fillMaxHeight().horizontalScroll(scroll, enabled = false)) {
            val w = (SLOT_MS / 60_000f * DP_PER_MIN).dp
            labels.forEachIndexed { i, l ->
                Box(
                    Modifier
                        .width(w)
                        .fillMaxHeight()
                        .drawBehind { drawLine(Color(0x26FFFFFF), Offset(0f, size.height * 0.35f), Offset(0f, size.height), strokeWidth = 1.dp.toPx()) },
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        l, color = if (i % 2 == 0) Color(0xDEFFFFFF) else SX.Muted, fontSize = 11.sp, maxLines = 1,
                        fontWeight = if (i % 2 == 0) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun GuideRow(
    index: Int, ch: GridChannel, state: GridState, archiveDays: Int, scroll: ScrollState, isTouch: Boolean,
    account: Account, loadingPadPx: Float, onCell: (Int, GCell) -> Unit
) {
    val id = ch.item.id
    var cells by remember(id) { mutableStateOf(state.cells[id]) }
    LaunchedEffect(id) {
        if (cells == null) {
            if (index > 0) delay(150L) // laisse passer un défilement rapide avant de charger
            val progs = EpgGridCache.get(account, id)
            val built = withContext(kotlinx.coroutines.Dispatchers.Default) { buildCells(progs ?: emptyList(), state.ws, state.we) }
            state.cells[id] = built
            cells = built
            if (state.row == index) state.tick++
        }
    }
    // Début de la case sélectionnée si cette rangée est la rangée sélectionnée : seule la rangée concernée est invalidée.
    val selStart by remember(id, index) {
        derivedStateOf { if (state.row == index) cellAt(cells ?: state.fallback, state.t).start else NO_SEL }
    }
    val rowSelected by remember(index) { derivedStateOf { state.row == index } }
    val now = System.currentTimeMillis()
    val density = LocalDensity.current

    Row(Modifier.fillMaxWidth().height(ROW_H), verticalAlignment = Alignment.CenterVertically) {
        ChannelLabel(ch, rowSelected)
        Row(Modifier.weight(1f).fillMaxHeight().horizontalScroll(scroll, enabled = isTouch)) {
            val list = cells
            if (list == null) {
                Box(
                    Modifier.width((SPAN_MS / 60_000f * DP_PER_MIN).dp).fillMaxHeight().padding(vertical = 3.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)).background(Color(0x0AFFFFFF)))
                    Text(
                        stringResource(R.string.epgg_loading), color = SX.Muted, fontSize = 11.sp, maxLines = 1,
                        modifier = Modifier.padding(start = with(density) { loadingPadPx.toDp() } + 10.dp)
                    )
                }
            } else {
                for (c in list) {
                    val p = c.prog
                    val replayable = archiveDays > 0 && p != null && p.endMs <= now && p.startMs >= now - archiveDays * DAY_MS
                    GuideCell(c, c.start == selStart, now, replayable, isTouch) { onCell(index, c) }
                }
            }
        }
    }
}

@Composable
private fun ChannelLabel(ch: GridChannel, selected: Boolean) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .width(LABEL_W)
            .fillMaxHeight()
            .padding(end = 6.dp, top = 3.dp, bottom = 3.dp)
            .clip(shape)
            .background(if (selected) Color(0x24FFFFFF) else Color(0x10FFFFFF))
            .padding(horizontal = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.width(40.dp).height(30.dp).clip(RoundedCornerShape(7.dp)).background(SX.Placeholder).padding(3.dp),
            contentAlignment = Alignment.Center
        ) {
            val logoUrl = remember(ch.item.id) { ChannelLogos.logo(ch.item.name, ch.item.image) }
            if (!logoUrl.isNullOrBlank()) {
                NetImage(url = logoUrl, widthDp = 34.dp, heightDp = 24.dp, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            } else {
                Text(ch.name.take(3), color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
        Spacer(Modifier.width(7.dp))
        Column(Modifier.weight(1f)) {
            if (ch.number > 0) {
                Text(ch.number.toString(), color = if (selected) SX.Turquoise else SX.Muted, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            Text(
                ch.name, color = if (selected) Color.White else SX.Text2, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun GuideCell(c: GCell, selected: Boolean, now: Long, replayable: Boolean, isTouch: Boolean, onClick: () -> Unit) {
    val p = c.prog
    val w = cellWidth(c)
    val isNow = c.start <= now && now < c.end
    val past = (p?.endMs ?: c.end) <= now
    val shape = RoundedCornerShape(8.dp)
    val fill = when {
        selected -> SXFocus.Fill
        p == null -> Color(0x08FFFFFF)
        isNow -> Color(0x38FFFFFF)
        else -> SXFocus.RestFill
    }
    val stroke = if (selected) Color.White else if (isNow && p != null) Color(0x73FFFFFF) else SXFocus.RestStroke
    val ink = when {
        selected -> SXFocus.On
        past -> Color(0x99FFFFFF)
        else -> Color.White
    }
    val sub = if (selected) Color(0xB30B0D19) else SX.Muted
    val base = Modifier
        .width(w)
        .fillMaxHeight()
        .padding(horizontal = 1.5.dp, vertical = 3.dp)
    Box(
        (if (isTouch) base.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick) else base)
            .clip(shape)
            .background(fill)
            .border(if (selected) 2.dp else 0.8.dp, stroke, shape)
    ) {
        if (w >= 56.dp) {
            Column(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.Center) {
                if (p != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            p.title, color = ink, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)
                        )
                        if (replayable && w >= 90.dp) {
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                Icons.Outlined.Replay, stringResource(R.string.epgg_replay_icon_a11y),
                                tint = if (selected) SXFocus.On else SX.Turquoise.copy(alpha = 0.8f), modifier = Modifier.size(12.dp)
                            )
                        }
                    }
                    if (w >= 96.dp) {
                        val ctx = LocalContext.current
                        val fmt = remember { DateFormat.getTimeFormat(ctx) }
                        val times = remember(p.startMs, p.endMs) { fmt.format(Date(p.startMs)) + " – " + fmt.format(Date(p.endMs)) }
                        Text(times, color = sub, fontSize = 10.5.sp, maxLines = 1)
                    }
                } else if (w >= 120.dp) {
                    Text(stringResource(R.string.epgg_unavailable), color = sub, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Panneau du haut : titre, horaires, description et statut du programme sélectionné. Seul ce panneau lit la sélection. */
@Composable
private fun GuideInfo(
    state: GridState, chans: List<GridChannel>, archive: () -> Map<String, Int>?, nowProvider: () -> Long, modifier: Modifier
) {
    val ctx = LocalContext.current
    val fmt = remember { DateFormat.getTimeFormat(ctx) }
    val row = state.row.coerceIn(0, chans.lastIndex)
    state.tick
    val ch = chans[row]
    val loaded = state.cells[ch.item.id]
    val cell = cellAt(loaded ?: state.fallback, state.t)
    val p = cell.prog
    val now = nowProvider()
    val past = (p?.endMs ?: cell.end) <= now
    val days = archiveDaysOf(ch.item, archive())
    val replayOk = past && p != null && days > 0 && p.startMs >= now - days * DAY_MS

    val shape = RoundedCornerShape(SX.RPanel)
    Row(
        modifier.fillMaxWidth().height(112.dp).glass(shape, 0.9f).padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (if (ch.number > 0) ch.number.toString() + "  " else "") + ch.name, color = SX.Muted, fontSize = 11.sp,
                    fontWeight = FontWeight.Medium, maxLines = 1
                )
                val badge: Pair<String, Color>? = when {
                    p == null -> null
                    !past && cell.start <= now -> stringResource(R.string.epgg_on_now) to SX.Turquoise
                    !past -> stringResource(R.string.epgg_upcoming) to SX.Text2
                    replayOk -> stringResource(R.string.epgg_replay_ok) to SX.Turquoise
                    else -> null
                }
                if (badge != null) {
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.clip(RoundedCornerShape(5.dp)).background(badge.second.copy(alpha = 0.18f)).padding(horizontal = 6.dp, vertical = 1.dp)) {
                        Text(badge.first, color = badge.second, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                p?.title ?: stringResource(if (loaded == null) R.string.epgg_loading else R.string.epgg_unavailable),
                color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (p != null) {
                val mins = ((p.endMs - p.startMs) / 60_000L).toInt()
                Text(
                    fmt.format(Date(p.startMs)) + " – " + fmt.format(Date(p.endMs)) + "  ·  " + stringResource(R.string.epgg_minutes, mins),
                    color = SX.Muted, fontSize = 11.5.sp, maxLines = 1
                )
                Text(
                    p.desc.ifBlank { stringResource(R.string.epgg_no_info) },
                    color = SX.Text2, fontSize = 11.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(horizontalAlignment = Alignment.End) {
            val hint = when {
                p == null && past -> null
                !past -> stringResource(R.string.epgg_hint_live)
                replayOk -> stringResource(R.string.epgg_hint_replay)
                else -> null
            }
            if (hint != null) Text(hint, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.epgg_hint_back), color = SX.Muted, fontSize = 10.5.sp, maxLines = 1)
        }
    }
}


/** Décalage du premier paquet MPEG-TS (octet 0x47 répété tous les 188 octets), ou -1. */
internal fun tsSyncOffset(b: ByteArray): Int {
    for (off in 0 until minOf(188, b.size)) {
        var ok = true
        var i = off
        var hits = 0
        while (i < b.size) { if (b[i] != 0x47.toByte()) { ok = false; break }; hits++; i += 188 }
        if (ok && hits >= 3) return off
    }
    return -1
}

/** Début de flux vidéo plausible : MPEG-TS (même décalé) ou liste HLS. */
internal fun looksLikeVideo(b: ByteArray): Boolean =
    b.isNotEmpty() && (tsSyncOffset(b) >= 0 || String(b, 0, minOf(b.size, 16), Charsets.ISO_8859_1).trimStart().startsWith("#EXTM3U"))
