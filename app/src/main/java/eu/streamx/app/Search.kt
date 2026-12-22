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
    val hiddenCats: List<String> = emptyList(),
    val corrected: Boolean = false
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
    val exact = found.distinctBy { it.id }.sortedBy { if (normalize(cleanTitle(it.name)).startsWith(q)) 0 else 1 }
    if (exact.size >= 5 || q.length < 4) return exact.take(30)
    // Peu de résultats : mêmes mots dans un autre ordre, ou tirets et espaces en plus ou en moins.
    val sq = SearchQuery(q)
    val ids = exact.mapTo(HashSet()) { it.id }
    val more = ArrayList<Entry>()
    for (e in Catalog.list(kind)) {
        if (!active()) return emptyList()
        if (e.cat in hidden || !sq.matchesWords(e.name) || !ids.add(e.id)) continue
        more.add(e)
        if (more.size >= 30) break
    }
    return (exact + more).take(30)
}

/** Titres les plus proches quand rien ne correspond exactement : les moins de fautes d'abord, puis les plus récents. */
private fun searchTypos(kind: Kind, q: String, hidden: Set<String>, active: () -> Boolean): List<Entry> {
    val sq = SearchQuery(q)
    val found = ArrayList<Pair<Entry, Int>>()
    for (e in Catalog.list(kind)) {
        if (!active()) return emptyList()
        if (e.cat in hidden) continue
        val d = sq.typos(cleanTitle(e.name))
        if (d >= 0) found.add(e to d)
    }
    return found.sortedWith(compareBy<Pair<Entry, Int>> { it.second }.thenByDescending { it.first.added }).map { it.first }.distinctBy { it.id }.take(30)
}

internal class TitleHits(val movies: List<Entry>, val series: List<Entry>, val live: List<Entry>, val corrected: Boolean)

/** Recherche dans les trois catalogues ; les fautes de frappe ne sont tolérées que si aucun titre ne correspond tel quel. */
internal fun searchAll(q: String, hVod: Set<String>, hSeries: Set<String>, hLive: Set<String>, active: () -> Boolean): TitleHits {
    val m = search(Kind.VOD, q, hVod, active)
    val s = search(Kind.SERIES, q, hSeries, active)
    val l = search(Kind.LIVE, q, hLive, active)
    if (m.isNotEmpty() || s.isNotEmpty() || l.isNotEmpty()) return TitleHits(m, s, l, false)
    return TitleHits(searchTypos(Kind.VOD, q, hVod, active), searchTypos(Kind.SERIES, q, hSeries, active), searchTypos(Kind.LIVE, q, hLive, active), true)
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
                val hits = searchAll(q, hVod, hSeries, hLive, active)
                Results(
                    hits.movies, hits.series, hits.live,
                    hiddenCount = hcVod + hcSeries + hcLive,
                    hiddenCats = (catsVod + catsSeries + catsLive).distinct().take(5),
                    corrected = hits.corrected
                )
            }
        }
    }
    // Acteur, réalisateur ou genre : demandé à TMDB une fois la frappe posée, affiché sous les titres trouvés.
    val extra by produceState<Pair<String, SearchExtra?>?>(null, query, cv, hv) {
        value = null
        val q = query.trim()
        if (normalize(q).length < 2) return@produceState
        // Déjà cherché (retour d'une fiche) : la rangée revient tout de suite et le focus retrouve sa vignette.
        if (!SearchPeople.isCached(q)) delay(600)
        value = q to SearchPeople.find(q, HiddenStore.load(ctx, Kind.VOD), HiddenStore.load(ctx, Kind.SERIES))
    }
    LaunchedEffect(Unit) {
        if (initial.isBlank()) {
            delay(40)
            inputFocus.tryFocus()
            hasFocusedOnce = true
        }
    }
    LaunchedEffect(results, extra) {
        val r = results ?: return@LaunchedEffect
        if (r.isEmpty() && extra == null && !hasFocusedOnce) return@LaunchedEffect // un acteur ou un genre peut encore arriver
        if (!hasFocusedOnce && initial.isNotBlank()) {
            if (FocusMemory.restore != null) {
                hasFocusedOnce = true
                return@LaunchedEffect
            }
            if (r.isEmpty() && extra?.second == null) {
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
            r.isEmpty() && extra == null -> Text(stringResource(R.string.search_running), color = SX.Muted, fontSize = 12.sp)
            r.isEmpty() && extra?.second == null -> {
                Text(stringResource(R.string.search_empty), color = SX.Muted, fontSize = 12.sp)
                if (r.hiddenCount > 0) {
                    Spacer(Modifier.height(6.dp))
                    HiddenHint(r.hiddenCount, r.hiddenCats)
                }
            }
            else -> {
                var assignedFirst = false
                if (r.corrected && !r.isEmpty()) {
                    Text(stringResource(R.string.search_corrected), color = SX.Muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
                }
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
                    assignedFirst = true
                }
                extra?.second?.let { x ->
                    val who = x.person ?: query.trim().replaceFirstChar { it.uppercase() }
                    val ofPerson = x.person != null
                    if (x.movies.isNotEmpty()) {
                        ResultRow(if (ofPerson) R.string.search_movies_with else R.string.search_movies_genre, x.movies, Kind.VOD, account, firstResult, !assignedFirst, onDetail, who)
                        assignedFirst = true
                    }
                    if (x.series.isNotEmpty()) {
                        ResultRow(if (ofPerson) R.string.search_series_with else R.string.search_series_genre, x.series, Kind.SERIES, account, firstResult, !assignedFirst, onDetail, who)
                    }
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
    onDetail: OpenDetail,
    titleArg: String? = null
) {
    if (list.isEmpty()) return
    val ctx = LocalContext.current
    val padH = if (LocalIsCompact.current) 14.dp else 28.dp
    Text(if (titleArg != null) stringResource(title, titleArg) else stringResource(title), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 2.dp))
    RowKey("search_${kind.key}" + if (titleArg != null) "_extra" else "") {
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
