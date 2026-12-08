package eu.streamx.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private class Results(
    val movies: List<Entry>,
    val series: List<Entry>,
    val live: List<Entry>,
    val hiddenCount: Int = 0,
    val hiddenCats: List<String> = emptyList()
) {
    fun isEmpty() = movies.isEmpty() && series.isEmpty() && live.isEmpty()
}

private fun Entry.matchesQuery(q: String): Boolean {
    val n = name
    return n.contains(q, ignoreCase = true) || (n.any { it.code > 127 } && normalize(n).contains(q))
}

internal fun search(kind: Kind, q: String, hidden: Set<String>, active: () -> Boolean): List<Entry> {
    val found = ArrayList<Entry>()
    for (e in Catalog.list(kind)) {
        if (!active()) return emptyList()
        if (e.cat in hidden) continue
        if (e.matchesQuery(q)) {
            found.add(e)
            if (found.size >= 200) break
        }
    }
    return found.distinctBy { it.id }.sortedBy { if (normalize(cleanTitle(it.name)).startsWith(q)) 0 else 1 }.take(30)
}

private fun searchHidden(kind: Kind, q: String, hidden: Set<String>, active: () -> Boolean): Pair<Int, List<String>> {
    if (hidden.isEmpty()) return 0 to emptyList()
    val ids = HashSet<String>()
    val catIds = LinkedHashSet<String>()
    for (e in Catalog.list(kind)) {
        if (!active()) return 0 to emptyList()
        if (e.cat !in hidden) continue
        if (e.matchesQuery(q) && ids.add(e.id) && e.cat.isNotBlank()) {
            catIds.add(e.cat)
        }
    }
    if (ids.isEmpty()) return 0 to emptyList()
    val namesById = Catalog.categoriesOf(kind)?.associate { it.id to it.name }.orEmpty()
    val labels = catIds.map { namesById[it] ?: it }.distinct()
    return ids.size to labels
}

@Composable
fun SearchScreen(
    account: Account,
    initial: String = "",
    onQueryChange: (String) -> Unit = {},
    onClose: () -> Unit,
    onDetail: OpenDetail
) {
    BackHandler(onBack = onClose)
    val ctx = LocalContext.current
    var query by remember { mutableStateOf(initial) }
    val inputFocus = rememberSafeFocus()
    val firstResult = rememberSafeFocus()
    var hasFocusedOnce by remember { mutableStateOf(false) }
    var firstQueryRun by remember { mutableStateOf(true) }
    val cv = Catalog.version
    val hv = HiddenVersion.v
    val results by produceState<Results?>(null, query, cv, hv) {
        val q = normalize(query.trim())
        if (q.length < 2) {
            firstQueryRun = false
            value = null
        } else {
            if (!firstQueryRun) delay(250)
            firstQueryRun = false
            value = withContext(Dispatchers.Default) {
                val active = { isActive }
                val hVod = HiddenStore.load(ctx, Kind.VOD)
                val hSeries = HiddenStore.load(ctx, Kind.SERIES)
                val hLive = HiddenStore.load(ctx, Kind.LIVE)
                val (hcVod, catsVod) = searchHidden(Kind.VOD, q, hVod, active)
                val (hcSeries, catsSeries) = searchHidden(Kind.SERIES, q, hSeries, active)
                val (hcLive, catsLive) = searchHidden(Kind.LIVE, q, hLive, active)
                Results(
                    search(Kind.VOD, q, hVod, active),
                    search(Kind.SERIES, q, hSeries, active),
                    search(Kind.LIVE, q, hLive, active),
                    hiddenCount = hcVod + hcSeries + hcLive,
                    hiddenCats = (catsVod + catsSeries + catsLive).distinct().take(5)
                )
            }
        }
    }
    LaunchedEffect(Unit) {
        if (initial.isBlank()) {
            delay(40)
            inputFocus.tryFocus()
            hasFocusedOnce = true
        }
    }
    LaunchedEffect(results) {
        val r = results ?: return@LaunchedEffect
        if (!hasFocusedOnce && initial.isNotBlank()) {
            if (FocusMemory.restore != null) {
                hasFocusedOnce = true
                return@LaunchedEffect
            }
            if (r.isEmpty()) {
                delay(40)
                inputFocus.tryFocus()
                hasFocusedOnce = true
                return@LaunchedEffect
            }
            repeat(15) {
                delay(40)
                if (firstResult.tryFocus()) {
                    hasFocusedOnce = true
                    return@LaunchedEffect
                }
            }
            inputFocus.tryFocus()
            hasFocusedOnce = true
        }
    }
    val isCompact = LocalIsCompact.current
    val isTouch = LocalIsTouch.current
    val padH = if (isCompact) 14.dp else 28.dp
    Column(Modifier.fillMaxSize().tvPageEntry(if (initial.isBlank()) inputFocus else firstResult, inputFocus).verticalScroll(rememberScrollState()).padding(start = padH, top = if (isCompact) 12.dp else 24.dp)) {
        if (isTouch) {
            androidx.compose.foundation.layout.Row(Modifier.padding(end = padH, bottom = 8.dp)) {
                ActionChip("← " + stringResource(R.string.back)) { onClose() }
            }
        }
        Text(stringResource(R.string.search_title), color = Color.White, fontSize = if (isCompact) 20.sp else 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        GlassInputBox(
            value = query,
            onValueChange = { query = it; onQueryChange(it) },
            hint = stringResource(R.string.search_hint),
            shape = RoundedCornerShape(50),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            fontSizeSp = 13f,
            horizontalPadding = 16.dp,
            verticalPadding = 11.dp,
            modifier = Modifier.padding(end = padH).fillMaxWidth(),
            fieldModifier = Modifier.safeFocusTarget(inputFocus),
            onSubmit = { firstResult.tryFocus() }
        )
        Spacer(Modifier.height(12.dp))
        val r = results
        when {
            Catalog.list(Kind.VOD).isEmpty() && Catalog.loading ->
                Text(stringResource(R.string.catalog_loading), color = SX.Muted, fontSize = 12.sp)
            r == null -> Unit
            r.isEmpty() -> {
                Text(stringResource(R.string.search_empty), color = SX.Muted, fontSize = 12.sp)
                if (r.hiddenCount > 0) {
                    Spacer(Modifier.height(6.dp))
                    HiddenHint(r.hiddenCount, r.hiddenCats)
                }
            }
            else -> {
                var assignedFirst = false
                if (r.movies.isNotEmpty()) {
                    ResultRow(R.string.movies, r.movies, Kind.VOD, account, firstResult, !assignedFirst, onDetail)
                    assignedFirst = true
                }
                if (r.series.isNotEmpty()) {
                    ResultRow(R.string.series, r.series, Kind.SERIES, account, firstResult, !assignedFirst, onDetail)
                    assignedFirst = true
                }
                if (r.live.isNotEmpty()) {
                    ResultRow(R.string.live, r.live, Kind.LIVE, account, firstResult, !assignedFirst, onDetail)
                }
                if (r.hiddenCount > 0) {
                    HiddenHint(r.hiddenCount, r.hiddenCats)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun HiddenHint(count: Int, cats: List<String>) {
    val shown = cats.take(4).joinToString(", ")
    val catsText = if (cats.size > 4) "$shown…" else shown
    val text = if (count == 1) stringResource(R.string.search_hidden_one, catsText) else stringResource(R.string.search_hidden_many, count, catsText)
    Text(text, color = Color.White.copy(0.72f), fontSize = 12.sp, modifier = Modifier.padding(end = 28.dp))
}

@Composable
private fun ResultRow(
    title: Int,
    list: List<Entry>,
    kind: Kind,
    account: Account,
    firstFocus: SafeFocus,
    attachFirst: Boolean,
    onDetail: OpenDetail
) {
    if (list.isEmpty()) return
    val ctx = LocalContext.current
    val padH = if (LocalIsCompact.current) 14.dp else 28.dp
    Text(stringResource(title), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 2.dp))
    RowKey("search_${kind.key}") {
        LazyRow(
            Modifier.bleedStart(padH),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(horizontal = padH, vertical = 7.dp)
        ) {
            items(list, key = { it.id }) { e ->
                ItemCard(
                    e.toItem(),
                    kind == Kind.LIVE,
                    extraFocus = if (attachFirst && e.id == list.first().id) firstFocus else null
                ) { openItem(ctx, account, kind, e.toItem(), onDetail) }
            }
        }
    }
    Spacer(Modifier.height(10.dp))
}
