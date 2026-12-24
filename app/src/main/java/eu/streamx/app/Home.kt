package eu.streamx.app

import android.widget.Toast
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val LocalResumeTick = androidx.compose.runtime.compositionLocalOf { 0 }

internal val heroPalette = listOf(
    Triple(Color(0xFFF4A860), Color(0xFFC86438), Color(0xFF171829)),
    Triple(Color(0xFF56D8FF), Color(0xFF2858C8), Color(0xFF0D152C)),
    Triple(Color(0xFFF6B44E), Color(0xFFB8452A), Color(0xFF1F1118)),
    Triple(Color(0xFF4AF2C8), Color(0xFF187A8C), Color(0xFF0A1D2A)),
    Triple(Color(0xFFC28BFF), Color(0xFF6B38E8), Color(0xFF150F2E)),
    Triple(Color(0xFFFF8FA3), Color(0xFFA2354F), Color(0xFF260F1A)),
)

/** Ouvre un titre : film ou série = sa fiche, chaîne = lecture directe. */
fun openItem(ctx: android.content.Context, account: Account, kind: Kind, item: Item, onDetail: OpenDetail) {
    when (kind) {
        Kind.SERIES, Kind.VOD -> onDetail(kind, item)
        Kind.LIVE -> {
            LivePreviewHost.stop()
            ctx.startActivity(
                playIntent(
                    ctx,
                    streamUrl(account, "live", item.id, "m3u8"),
                    cleanChannelName(item.name),
                    true,
                    alts = item.alts.map { streamUrl(account, "live", it, "m3u8") },
                    variants = item.variants.map { streamUrl(account, "live", it.id, "m3u8") to it.label }
                )
            )
        }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun HomeScreen(
    account: Account,
    bellDot: Boolean,
    onSearch: (String) -> Unit,
    onBell: () -> Unit,
    onDetail: OpenDetail,
    onNavigate: (Int) -> Unit,
    onSwitchProfile: () -> Unit = {},
    restoreSearchTick: Int = 0,
    restoreBellTick: Int = 0
) {
    val ctx = LocalContext.current
    val isCompact = LocalIsCompact.current
    val activeViewer = LocalViewerProfile.current
    val tick = LocalResumeTick.current
    val histVer = HistoryVersion.v
    val hv = HiddenVersion.v
    val cv = Catalog.version
    val hiddenVod = remember(hv) { HiddenStore.load(ctx, Kind.VOD) }
    val hiddenSeries = remember(hv) { HiddenStore.load(ctx, Kind.SERIES) }
    val hiddenLive = remember(hv) { HiddenStore.load(ctx, Kind.LIVE) }

    // Un titre d'une catégorie masquée disparaît aussi de « Reprendre la lecture ».
    val history = remember(tick, histVer, hv, hiddenVod, hiddenSeries, hiddenLive) {
        // Une seule carte par série (la plus récente) : pas un épisode par ligne.
        val seenSeries = HashSet<String>()
        History.recent(ctx).filter { w ->
            if (w.key.startsWith("ep:") && !seenSeries.add(cleanTitle(w.title.substringBefore(" · ").trim()).lowercase())) return@filter false
            when (w.kind) {
                Kind.VOD.key -> w.cat !in hiddenVod
                Kind.SERIES.key -> w.cat !in hiddenSeries
                Kind.LIVE.key -> w.cat !in hiddenLive
                else -> true
            }
        }
    }

    // Les tris portent sur des dizaines de milliers de titres : on les fait hors du fil principal.
    val newMovies by produceState(emptyList<Entry>(), cv, hv) { value = withContext(Dispatchers.Default) { Catalog.newest(Kind.VOD, hiddenVod, 24) } }
    val newSeries by produceState(emptyList<Entry>(), cv, hv) { value = withContext(Dispatchers.Default) { Catalog.newest(Kind.SERIES, hiddenSeries, 24) } }
    // Vraies tendances de la semaine, retrouvées dans le catalogue (nécessite la clé TMDB ; sinon rangées absentes).
    val trendMovies by produceState(emptyList<Entry>(), cv, hv) {
        val t = Tmdb.trending(Kind.VOD)
        value = withContext(Dispatchers.Default) { Catalog.matchTrends(Kind.VOD, t, hiddenVod) }
    }
    val trendSeries by produceState(emptyList<Entry>(), cv, hv) {
        val t = Tmdb.trending(Kind.SERIES)
        value = withContext(Dispatchers.Default) { Catalog.matchTrends(Kind.SERIES, t, hiddenSeries) }
    }
    // Affiches du moment mémorisées pour l'écran de veille.
    LaunchedEffect(trendMovies, trendSeries, newMovies, newSeries) {
        val all = (trendMovies + trendSeries + newMovies + newSeries).distinctBy { it.id }
        DreamPosters.save(ctx, all.mapNotNull { e -> sanitizeImageUrl(e.image)?.let { it to cleanTitle(e.name) } }.take(40))
    }
    val heroes = remember(newMovies, newSeries, trendMovies, trendSeries) {
        val out = ArrayList<Entry>()
        val s = trendSeries.ifEmpty { newSeries }
        val m = trendMovies.ifEmpty { newMovies }
        for (i in 0 until 2) { s.getOrNull(i)?.let { out.add(it) }; m.getOrNull(i)?.let { out.add(it) } }
        out
    }

    val padH = if (isCompact) 14.dp else 28.dp
    val rowPadding = PaddingValues(horizontal = padH, vertical = 7.dp)
    val scope = rememberCoroutineScope()
    val heroEntry = rememberSafeFocus()
    val searchFocus = rememberSafeFocus()
    val bellFocus = rememberSafeFocus()
    val lowRam = LocalLowRamMode.current
    val showSnow = remember { isChristmasSeason() } && !lowRam
    // Diffère d’une image les rangées hors écran pour un affichage initial immédiat de la bannière et de la 1re rangée.
    var belowFoldReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        belowFoldReady = true
    }
    LaunchedEffect(restoreSearchTick) {
        if (restoreSearchTick > 0) {
            delay(50)
            searchFocus.focusReliably()
        }
    }
    LaunchedEffect(restoreBellTick) {
        if (restoreBellTick > 0) {
            delay(50)
            bellFocus.focusReliably()
        }
    }

    val trendMovieItems = remember(trendMovies) { trendMovies.map { it.toItem() } }
    val trendSeriesItems = remember(trendSeries) { trendSeries.map { it.toItem() } }
    val newMovieItems = remember(newMovies) { newMovies.map { it.toItem() } }
    val newSeriesItems = remember(newSeries) { newSeries.map { it.toItem() } }

    val scrollState = rememberScrollState()
    var lastNavKeyMs by remember { mutableStateOf(0L) }
    // Bannière sortie de l'écran : neige, barre de progression et défilement s'arrêtent, sinon l'écran entier était redessiné
    // jusqu'à 60 fois par seconde pour rien (mesuré sur Chromecast 4K : 298 images en 5 s sans rien toucher).
    val heroPx = with(androidx.compose.ui.platform.LocalDensity.current) { HeroHeight.toPx() }
    val heroVisible by remember(heroPx) { androidx.compose.runtime.derivedStateOf { scrollState.value < heroPx } }

    Column(
        Modifier
            .fillMaxSize()
            .tvPageEntry(heroEntry, searchFocus)
            .onFocusChanged { lastNavKeyMs = android.os.SystemClock.uptimeMillis() }
            .verticalScroll(scrollState)
    ) {
        if (isCompact) {
            // Smartphone (façon Netflix Mobile) : barre de recherche propre au-dessus, puis grande affiche Hero centrée sans chevauchement.
            Row(
                Modifier
                    .fillMaxWidth()
                    .zIndex(2f)
                    .padding(top = 6.dp, start = padH, end = padH, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top
            ) {
                Box(Modifier.weight(1f)) {
                    HomeSearchBar(account, onSearch, onDetail, fieldFocus = searchFocus)
                }
                CatalogRefreshButton(account)
                HomeBellButton(bellDot, onBell, bellFocus)
            }
            MobileHeroCard(account, heroes, onDetail, Modifier.padding(horizontal = padH))
        } else {
            // TV / Tablette : barre de recherche et cloche intégrées en haut à droite de la bannière Hero (inchangé sur TV).
            Box(Modifier.zIndex(1f)) {
                Hero(account, heroes, onDetail, heroEntry, visible = heroVisible)
                if (showSnow) {
                    ChristmasSnowTopOverlay(
                        isNavigating = { !heroVisible || scrollState.isScrollInProgress || (android.os.SystemClock.uptimeMillis() - lastNavKeyMs) < 350L },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp)
                    )
                }
                Row(
                    Modifier.align(Alignment.TopEnd).padding(top = 18.dp, end = 28.dp),
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Box(Modifier.height(40.dp), contentAlignment = Alignment.Center) { HomeClockWeather() }
                    HomeSearchBar(account, onSearch, onDetail, fieldFocus = searchFocus)
                    CatalogRefreshButton(account)
                    HomeBellButton(bellDot, onBell, bellFocus)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        // Recommandation locale, sans serveur : des titres de la même catégorie que le dernier film ou la dernière série regardé.
        val because = remember(history, cv) {
            history.firstOrNull { (it.kind == Kind.VOD.key || it.kind == Kind.SERIES.key) && it.cat.isNotEmpty() }?.let { w ->
                val kind = if (w.kind == Kind.SERIES.key) Kind.SERIES else Kind.VOD
                val self = w.key.removePrefix("vod:")
                // Les plus récents de la catégorie d'abord, sans doublon de qualité ni titre déjà commencé.
                val started = history.mapTo(HashSet()) { cleanTitle(it.title.substringBefore(" · ").trim()).lowercase() }
                val items = Catalog.itemsInCategory(kind, w.cat).orEmpty().asSequence().filter { it.id != self && it.image != null }
                    .distinctBy { cleanTitle(it.name).lowercase() }.filter { cleanTitle(it.name).lowercase() !in started }.take(24).toList()
                if (items.isEmpty()) null else Triple(w, kind, items)
            }
        }
        if (history.isNotEmpty()) {
            // Peu de titres en cours : on complète la rangée avec des suggestions de même format (sinon un grand vide à droite).
            val fill = if (history.size < 4) because?.third?.takeLast(4 - history.size).orEmpty() else emptyList()
            // Le titre dit la vérité : « Reprendre ou découvrir » dès qu'une suggestion complète la rangée.
            SectionTitle(
                when {
                    fill.isEmpty() -> R.string.continue_watching
                    history.isEmpty() -> R.string.suggestions_for_you
                    else -> R.string.continue_or_discover
                },
                topPadding = 10.dp
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = rowPadding) {
                items(history, key = { it.key }, contentType = { "resume_card" }) { w -> ResumeCard(w, account, onDetail) }
                items(fill, key = { "fill_" + it.id }, contentType = { "suggest_card" }) { e -> SuggestCard(e, because!!.second) { openItem(ctx, account, because!!.second, e, onDetail) } }
            }
        }
        because?.let { (w, kind, items) ->
            val cleanWatched = remember(w.title) { cleanTitle(w.title).replace(Regex("\\s*[·\\-–]\\s*S\\d+\\s*E\\d+.*$"), "") }
            Text(
                stringResource(R.string.because_watched, cleanWatched), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = padH, end = padH, top = 10.dp, bottom = 8.dp)
            )
            RowKey("home_because") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = rowPadding) {
                    items(items, key = { "because_" + it.id }, contentType = { "poster_card" }) { it -> ItemCard(it, false) { openItem(ctx, account, kind, it, onDetail) } }
                }
            }
        }
        if (belowFoldReady) {
            TonightRow(account, rowPadding)
            if (trendMovieItems.isNotEmpty()) {
                SectionTitle(R.string.trend_movies, topPadding = 10.dp)
                RowKey("home_trend_movies") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = rowPadding) {
                        items(trendMovieItems, key = { it.id }, contentType = { "poster_card" }) { item -> ItemCard(item, false) { openItem(ctx, account, Kind.VOD, item, onDetail) } }
                    }
                }
            }
            if (trendSeriesItems.isNotEmpty()) {
                SectionTitle(R.string.trend_series, topPadding = 10.dp)
                RowKey("home_trend_series") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = rowPadding) {
                        items(trendSeriesItems, key = { it.id }, contentType = { "poster_card" }) { item -> ItemCard(item, false) { openItem(ctx, account, Kind.SERIES, item, onDetail) } }
                    }
                }
            }
            if (newMovieItems.isNotEmpty()) {
                SectionTitle(R.string.new_movies, topPadding = 10.dp)
                RowKey("home_new_movies") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = rowPadding) {
                        items(newMovieItems, key = { it.id }, contentType = { "poster_card" }) { item -> ItemCard(item, false) { openItem(ctx, account, Kind.VOD, item, onDetail) } }
                    }
                }
            }
            if (newSeriesItems.isNotEmpty()) {
                SectionTitle(R.string.new_series, topPadding = 10.dp)
                RowKey("home_new_series") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = rowPadding) {
                        items(newSeriesItems, key = { it.id }, contentType = { "poster_card" }) { item -> ItemCard(item, false) { openItem(ctx, account, Kind.SERIES, item, onDetail) } }
                    }
                }
            }
        }
        if (newMovies.isEmpty() && newSeries.isEmpty()) {
            if (!Catalog.loading && Catalog.failed) {
                LoadErrorRetry(stringResource(R.string.catalog_error_retry), Modifier.padding(start = padH, top = 16.dp)) {
                    scope.launch { Catalog.load(account, ctx.cacheDir, force = true) }
                }
            } else if (Catalog.loading) {
                SkeletonPosterRow(Modifier.padding(top = 16.dp), startPadding = padH, a11yLabel = skeletonLabel(catalog = true))
                SkeletonPosterRow(startPadding = padH)
            } else {
                Text(
                    stringResource(R.string.nothing_visible),
                    color = SX.Muted, fontSize = 12.sp, modifier = Modifier.padding(start = padH, top = 16.dp)
                )
            }
        }
        Spacer(Modifier.height(26.dp))
    }
}

/** Bouton d'actualisation du catalogue (accueil, TV et mobile) : toast d'information, rechargement forcé, puis toast du résultat. */
@Composable
private fun CatalogRefreshButton(account: Account) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    RoundGlassButton(
        icon = Icons.Outlined.Refresh,
        hasNotification = false,
        spinning = Catalog.refreshing,
        onClick = {
            Toast.makeText(ctx, ctx.getString(R.string.catalog_refreshing), Toast.LENGTH_SHORT).show()
            if (!(Catalog.refreshing || Catalog.loading)) {
                scope.launch {
                    val ok = Catalog.load(account, ctx.cacheDir, force = true)
                    if (ok) SeriesWatch.check(ctx, account)
                    Toast.makeText(
                        ctx,
                        ctx.getString(if (ok) R.string.catalog_refreshed else R.string.catalog_refresh_failed),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        },
        description = stringResource(R.string.catalog_refresh)
    )
}

/** Cloche des notifications de l'accueil (point de notification, cible de focus mémorisée pour le retour). */
@Composable
private fun HomeBellButton(bellDot: Boolean, onBell: () -> Unit, bellFocus: SafeFocus) {
    RoundGlassButton(
        Icons.Outlined.Notifications, bellDot, onBell,
        description = stringResource(R.string.notifications),
        modifier = Modifier.safeFocusTarget(bellFocus)
    )
}

/** Largeur des cartes 16:9 « Reprendre la lecture ». */
internal val WideCardW = 208.dp
internal val WideCardH = 117.dp

/** Image 16:9 d'une carte large : image TMDB (épisode ou titre) avec son logo, sinon l'affiche recadrée. */
@Composable
internal fun WideCardImage(wide: String?, poster: String?, logo: String?, title: String, live: Boolean = false) {
    Box(Modifier.fillMaxSize().background(SX.Placeholder)) {
        NetImage(
            url = wide ?: poster, widthDp = WideCardW, heightDp = WideCardH,
            contentScale = if (live) ContentScale.Fit else ContentScale.Crop,
            // Une affiche recadrée en 16:9 montre plutôt son haut (visages) que son milieu.
            alignment = if (wide != null || live) Alignment.Center else androidx.compose.ui.BiasAlignment(0f, -0.4f),
            modifier = Modifier.fillMaxSize()
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color(0xB3000000))))
        if (wide != null && !logo.isNullOrBlank()) {
            TitleLogo(
                logo, title,
                Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 13.dp).size(width = 105.dp, height = 38.dp)
            ) {}
        }
    }
}

@Composable
internal fun WideCardTexts(title: String, sub: String) {
    Text(
        title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.zIndex(3f).padding(top = 8.dp, start = 2.dp) // au-dessus de l'ombre de la carte focalisée
    )
    Text(sub, color = SX.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.zIndex(3f).padding(start = 2.dp))
}

/** Carte de suggestion au même format que « Reprendre la lecture » (sans progression). */
@Composable
fun SuggestCard(item: Item, kind: Kind, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val art by rememberArt(kind, item.name)
    val title = cleanTitle(item.name)
    Column(Modifier.width(WideCardW)) {
        Box(Modifier.fillMaxWidth().height(WideCardH).tvFocus(shape = shape, scale = 1.05f, onClick = onClick).clip(shape)) {
            WideCardImage(art.art?.backdrop?.let { TmdbArt.img(it, "w780") }, item.image, art.art?.logo, title)
        }
        WideCardTexts(title, stringResource(R.string.suggestion))
    }
}

@Composable
fun ResumeCard(w: Watch, account: Account, onDetail: OpenDetail) {
    val ctx = LocalContext.current
    val fv = FavVersion.v
    val cv = Catalog.version
    val shape = RoundedCornerShape(12.dp)
    val notStarted = w.dur <= 0L
    val remainingMin = ((w.dur - w.pos) / 60000).toInt().coerceAtLeast(1)
    val leftText = if (notStarted) stringResource(R.string.next_episode) else stringResource(R.string.minutes_left, remainingMin)
    // « Yellowjackets · S4 E2 » : nom de la série, saison et épisode.
    val ep = remember(w.title) { if (w.kind == Kind.SERIES.key) watchEpisodeRe.find(w.title) else null }
    val name = ep?.groupValues?.get(1) ?: w.title
    val season = ep?.groupValues?.get(2)?.toIntOrNull()
    val number = ep?.groupValues?.get(3)?.toIntOrNull()
    val live = w.kind == Kind.LIVE.key
    var showMenu by remember { mutableStateOf(false) }

    val favTarget = remember(w.key, w.title, cv) { resolveWatchFavItem(w) }
    val isFav = remember(favTarget, fv) {
        favTarget != null && Favorites.contains(ctx, favTarget.first, favTarget.second.id)
    }

    // Le nom du catalogue porte souvent l'année, que l'historique des séries n'a pas : la recherche TMDB est plus sûre avec.
    val artKind = when (w.kind) { Kind.SERIES.key -> Kind.SERIES; Kind.VOD.key -> Kind.VOD; else -> Kind.LIVE }
    val artState by rememberArt(artKind, favTarget?.second?.name ?: name)
    val art = artState.art
    val epArt by produceState<EpisodeArt?>(null, art?.id, season, number) {
        value = if (art != null && season != null && number != null && !TmdbArt.isShifted(ctx, art.id, season)) TmdbArt.season(ctx, art.id, season).firstOrNull { it.num == number } else null
    }
    val title = cleanTitle(name)
    val sub = if (season != null && number != null) {
        "S$season E$number  ·  " + (if (notStarted) epArt?.name?.let { episodeName("", it) }?.ifBlank { null } ?: leftText else leftText)
    } else leftText

    val resumePlay: () -> Unit = {
        // Série : on ouvre sa fiche d'abord, pour qu'un retour arrière y ramène (liste des épisodes) et non à l'accueil.
        if (favTarget != null && favTarget.first == Kind.SERIES) onDetail(favTarget.first, favTarget.second)
        val playUrl = DownloadStore.resolvePlaybackUrl(ctx, w.key, unmaskUrl(account, w.url))
        ctx.startActivity(playIntent(ctx, playUrl, w.title, false, w.image, w.key, w.pos, w.kind, w.cat).putExtra("series", favTarget?.second?.name))
    }

    if (showMenu) {
        val actions = buildList {
            add(
                QuickAction(
                    label = stringResource(R.string.action_remove_resume),
                    icon = Icons.Outlined.DeleteOutline,
                    accent = SX.Danger,
                    onSelect = { History.remove(ctx, w.key) }
                )
            )
            if (favTarget != null) {
                add(
                    QuickAction(
                        label = stringResource(if (isFav) R.string.action_remove_fav else R.string.action_add_fav),
                        icon = if (isFav) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                        accent = Color(0xFFEC4899),
                        onSelect = { Favorites.toggle(ctx, favTarget.first, favTarget.second) }
                    )
                )
            }
            add(
                QuickAction(
                    label = stringResource(R.string.action_resume_play),
                    icon = Icons.Filled.PlayArrow,
                    accent = Color.White,
                    onSelect = resumePlay
                )
            )
        }
        QuickActionModal(
            title = cleanTitle(w.title),
            subtitle = stringResource(R.string.continue_watching) + "  ·  " + leftText,
            image = w.image,
            landscapeImage = false,
            actions = actions,
            onDismiss = { showMenu = false }
        )
    }

    Column(Modifier.width(WideCardW)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(WideCardH)
                .tvFocus(shape = shape, scale = 1.05f, onLongClick = { showMenu = true }, onClick = resumePlay)
                .clip(shape)
        ) {
            val wide = TmdbArt.img(epArt?.still.orEmpty(), "w500") ?: TmdbArt.img(art?.backdrop.orEmpty(), "w780")
            WideCardImage(wide, w.image, art?.logo, title, live)
            if (isFav) FavBadge(Modifier.align(Alignment.TopEnd).padding(top = 7.dp, end = 7.dp), size = 18.dp)
            if (!notStarted) Box(
                Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp, vertical = 6.dp)
                    .fillMaxWidth().height(3.dp).clip(CircleShape).background(Color(0x59FFFFFF))
            ) {
                Box(
                    Modifier
                        .fillMaxWidth((w.pos.toFloat() / w.dur.coerceAtLeast(1L)).coerceIn(0.02f, 1f))
                        .fillMaxHeight()
                        .background(Color.White)
                )
            }
        }
        WideCardTexts(title, sub)
    }
}

/** Grande carte Hero portrait façon Netflix Mobile (uniquement sur smartphone). */
@Composable
private fun MobileHeroCard(
    account: Account,
    entries: List<Entry>,
    onDetail: OpenDetail,
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    var index by remember { mutableIntStateOf(0) }
    LaunchedEffect(entries.size) {
        index = 0
        while (entries.size > 1) {
            delay(8000)
            index = (index + 1) % entries.size
        }
    }
    val e = entries.getOrNull(index) ?: return
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier
            .fillMaxWidth()
            .height(356.dp)
            .clip(shape)
            .border(1.dp, Color(0x30FFFFFF), shape)
            .tvFocus(shape, scale = 1.0f, decorate = false) {
                openItem(ctx, account, e.kind, e.toItem(), onDetail)
            }
    ) {
        Crossfade(targetState = e, animationSpec = tween(450), label = "mobileHeroImg") { cur ->
            val p = rememberPosterPalette(cur.image, cur.id)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(p.second, p.third)))) {
                if (cur.image != null) {
                    NetImage(
                        url = cur.image,
                        widthDp = 360.dp,
                        heightDp = 356.dp,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color(0x220B0D19),
                        0.42f to Color(0x440B0D19),
                        0.72f to Color(0xCC0B0D19),
                        1f to Color(0xFA0B0D19)
                    )
                )
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val badge = RoundedCornerShape(SX.RBadge)
            Text(
                stringResource(if (e.kind == Kind.SERIES) R.string.badge_series else R.string.badge_movie),
                color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.glass(badge, 0.95f).padding(horizontal = 10.dp, vertical = 3.dp)
            )
            Spacer(Modifier.height(6.dp))
            Text(
                cleanTitle(e.name),
                color = Color.White,
                fontSize = 25.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            val sub = listOfNotNull(yearOf(e.name), e.rating.takeIf { it > 0f }?.let { "★ " + "%.1f".format(it) }).joinToString("  ·  ")
            if (sub.isNotEmpty()) {
                Text(sub, color = SX.Text2, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
            ) {
                PillButton(
                    stringResource(if (e.kind == Kind.SERIES) R.string.episodes else R.string.play),
                    Icons.Filled.PlayArrow,
                    true,
                    Modifier.weight(1f)
                ) {
                    if (e.kind == Kind.VOD) playMovie(ctx, account, e.toItem(), false) else openItem(ctx, account, e.kind, e.toItem(), onDetail)
                }
                ListButton(e.kind, e.toItem(), Modifier.weight(1f))
            }
            if (entries.size > 1) {
                Spacer(Modifier.height(12.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    entries.indices.forEach { i ->
                        val on = i == index
                        Box(
                            Modifier
                                .width(if (on) 22.dp else 7.dp)
                                .height(3.dp)
                                .clip(CircleShape)
                                .background(if (on) Color.White else Color(0x4DFFFFFF))
                        )
                    }
                }
            }
        }
    }
}

private val HeroHeight = 290.dp

@Composable
fun Hero(
    account: Account,
    entries: List<Entry>,
    onDetail: OpenDetail,
    primaryFocus: SafeFocus = rememberSafeFocus(),
    visible: Boolean = true
) {
    val ctx = LocalContext.current
    val lowRam = LocalLowRamMode.current
    val shown by androidx.compose.runtime.rememberUpdatedState(visible)
    var index by remember { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    var heroFocused by remember { mutableStateOf(false) }
    LaunchedEffect(entries.size, lowRam) {
        index = 0
        if (lowRam) return@LaunchedEffect
        while (entries.size > 1) {
            delay(8000)
            if (!paused && shown) index = (index + 1) % entries.size
        }
    }
    Box(Modifier.fillMaxWidth().height(HeroHeight).onFocusChanged { heroFocused = it.hasFocus }) {
        val e = entries.getOrNull(index)
        // En mode allégé, on évite la couche Offscreen + BlendMode.DstIn coûteuse sur les GPU modestes
        Box(
            Modifier
                .fillMaxSize()
                .then(
                    if (lowRam) Modifier else Modifier
                        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                Brush.verticalGradient(0f to Color.Black, 0.52f to Color.Black, 0.82f to Color(0x66000000), 1f to Color.Transparent),
                                blendMode = BlendMode.DstIn
                            )
                            // Bord gauche fondu aussi : l'image se perd sous les icônes du menu, sans ligne verticale.
                            drawRect(Brush.horizontalGradient(0f to Color.Transparent, 0.16f to Color.Black), blendMode = BlendMode.DstIn)
                        }
                )
        ) {
            Crossfade(targetState = e, animationSpec = tween(if (lowRam) 0 else 500), label = "heroBackdrop") { cur ->
                val p = rememberPosterPalette(cur?.image, cur?.id ?: "")
                if (cur != null && cur === e) PublishAccent(p.first)
                val st = if (cur != null) rememberArt(cur.kind, cur.name).value else ArtState(null, false)
                val wide = TmdbArt.img(st.art?.backdrop.orEmpty(), "w1280")
                val base = if (wide != null || !st.settled) Brush.linearGradient(listOf(SX.BgTop, SX.BgTop))
                else Brush.linearGradient(listOf(p.third, p.second.copy(alpha = 0.75f), p.first.copy(alpha = 0.9f)))
                Box(Modifier.fillMaxSize().background(base)) {
                    if (wide != null) {
                        NetImage(
                            url = wide, widthDp = 896.dp, heightDp = HeroHeight, contentScale = ContentScale.Crop,
                            alignment = androidx.compose.ui.BiasAlignment(0f, -0.6f), modifier = Modifier.fillMaxSize()
                        )
                    }
                    if (wide == null && st.settled && cur?.image != null) {
                        if (!lowRam) {
                            // Affiche d'ambiance fondue sur son bord gauche (aucune cassure verticale)
                            Box(
                                Modifier
                                    .align(Alignment.CenterEnd)
                                    .fillMaxHeight()
                                    .fillMaxWidth(0.64f)
                                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                                    .drawWithContent {
                                        drawContent()
                                        drawRect(
                                            Brush.horizontalGradient(0f to Color.Transparent, 0.35f to Color.Black, 1f to Color.Black),
                                            blendMode = BlendMode.DstIn
                                        )
                                    }
                            ) {
                                NetImage(
                                    url = cur.image,
                                    widthDp = 320.dp,
                                    heightDp = HeroHeight,
                                    contentScale = ContentScale.Crop,
                                    alpha = 0.30f,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                        val card = RoundedCornerShape(14.dp)
                        Box(
                            Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 64.dp, bottom = 32.dp)
                                .width(100.dp)
                                .height(150.dp)
                                .then(
                                    if (lowRam) Modifier else Modifier.drawBehind {
                                        drawCircle(
                                            Brush.radialGradient(listOf(p.first.copy(alpha = 0.50f), Color.Transparent), center = center, radius = size.width * 1.15f),
                                            radius = size.width * 1.15f,
                                            center = center
                                        )
                                    }
                                )
                                .clip(card)
                                .border(0.8.dp, Color(0x45FFFFFF), card)
                        ) {
                            NetImage(
                                url = cur.image,
                                widthDp = 100.dp,
                                heightDp = 150.dp,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    // Au-dessus de l'image : la bande-annonce apparaît en fondu par-dessus, sans trou noir entre les deux.
                    if (cur != null && cur === e && !lowRam) HeroTrailerLayer(cur, heroFocused) {}
                }
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .cachedDraw(essential = true) {
                        drawRect(Brush.horizontalGradient(0f to SX.BgTop, 0.30f to Color(0xE60B0D19), 0.62f to Color(0x1A0B0D19), 0.72f to Color.Transparent))
                        drawRect(Brush.verticalGradient(0f to Color(0x990B0D19), 0.30f to Color.Transparent))
                        if (lowRam) {
                            drawRect(Brush.verticalGradient(0.55f to Color.Transparent, 1f to SX.BgTop))
                        }
                    }
            )
        }

        if (e != null) {
            Column(Modifier.align(Alignment.BottomStart).padding(start = 28.dp, bottom = 14.dp).width(340.dp)) {
                Crossfade(targetState = e, animationSpec = tween(400), label = "heroText") { cur ->
                    val art = rememberArt(cur.kind, cur.name).value.art
                    // Calé en bas : le bloc change de hauteur selon le titre, les boutons ne bougent pas.
                    Column {
                        TitleLogo(art?.logo, cleanTitle(cur.name), Modifier.size(width = 280.dp, height = 84.dp)) {
                            Text(
                                cleanTitle(cur.name), color = Color.White, fontSize = 30.sp, lineHeight = 33.sp,
                                fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                        }
                        ArtMetaLine(cur.kind, yearOf(cur.name), cur.rating, art, "", "", Modifier.padding(top = 8.dp))
                        if (!art?.overview.isNullOrBlank()) {
                            Text(
                                art!!.overview, color = SX.Text2, fontSize = 13.5.sp, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.onFocusChanged { paused = it.hasFocus }, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton(stringResource(if (e.kind == Kind.SERIES) R.string.episodes else R.string.play), Icons.Filled.PlayArrow, true, Modifier.safeFocusTarget(primaryFocus)) {
                        if (e.kind == Kind.VOD) playMovie(ctx, account, e.toItem(), false) else openItem(ctx, account, e.kind, e.toItem(), onDetail)
                    }
                    ListButton(e.kind, e.toItem())
                }
            }
        } else if (!Catalog.loading && Catalog.failed) {
            val retryScope = rememberCoroutineScope()
            LoadErrorRetry(
                stringResource(R.string.catalog_error_retry),
                Modifier.align(Alignment.BottomStart).padding(start = 28.dp, bottom = 28.dp)
            ) {
                retryScope.launch { Catalog.load(account, ctx.cacheDir, force = true) }
            }
        } else if (Catalog.loading) {
            SkeletonTextLines(Modifier.align(Alignment.BottomStart).padding(start = 28.dp, bottom = 36.dp), skeletonLabel(catalog = true))
        } else {
            Text(
                stringResource(R.string.nothing_visible),
                color = SX.Muted, fontSize = 12.sp, modifier = Modifier.align(Alignment.BottomStart).padding(start = 28.dp, bottom = 28.dp)
            )
        }

        if (entries.size > 1) {
            // Indicateur façon « stories » : de fines barres, la courante se remplit pendant les 8 s avant le changement.
            val progress = remember { androidx.compose.animation.core.Animatable(0f) }
            var lastIdx by remember { mutableIntStateOf(-1) }
            LaunchedEffect(index, paused, lowRam, visible) {
                if (lowRam) { progress.snapTo(1f); return@LaunchedEffect }
                if (lastIdx != index) { progress.snapTo(0f); lastIdx = index }
                // La barre fait une cinquantaine de pixels : un pas toutes les 150 ms suffit, au lieu de 60 images par seconde.
                while (!paused && visible && progress.value < 1f) {
                    delay(150)
                    progress.snapTo((progress.value + 150f / 8000f).coerceAtMost(1f))
                }
            }
            Row(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 64.dp, bottom = 12.dp)
                    .width(100.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                entries.indices.forEach { i ->
                    val on = i == index
                    val w by androidx.compose.animation.core.animateDpAsState(if (on) 26.dp else 8.dp, tween(300), label = "heroSeg")
                    Box(
                        Modifier
                            .width(w)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(Color(0x40FFFFFF))
                            .then(
                                if (on) {
                                    // Dessin direct sur le GPU (zéro passe de layout à 60 fps pendant les 8 s)
                                    Modifier.drawWithContent {
                                        drawContent()
                                        val frac = progress.value.coerceIn(0f, 1f)
                                        if (frac > 0f) {
                                            drawRect(Color.White, size = Size(size.width * frac, size.height))
                                        }
                                    }
                                } else Modifier
                            )
                    )
                }
            }
        }
    }
}

/**
 * Chute de neige hivernale délicate et moderne sur le haut de la page d’accueil (active pendant les fêtes) :
 * - Petits flocons blancs nets, de trois tailles et d’opacités variables, portés par une brise douce (aucun halo flou).
 * - S’estompe progressivement en douceur vers le bas de la bannière pour ne jamais gêner les titres ni les affiches.
 * - Zéro allocation par image et zéro recomposition : états stockés dans des tableaux primitifs et rendus dans un calque GPU isolé.
 */
@Composable
private fun ChristmasSnowTopOverlay(
    isNavigating: () -> Boolean,
    modifier: Modifier = Modifier
) {
    val count = 24
    // 7 flottants par flocon : [0]=x(0..1), [1]=y(0..1), [2]=vitesseY, [3]=rayonDp, [4]=alphaBase, [5]=phase, [6]=type (0=fin, 1=nacré, 2=cristal)
    val flakes = remember {
        val rnd = java.util.Random(20261225L)
        FloatArray(count * 7).also { a ->
            for (i in 0 until count) {
                val base = i * 7
                val kind = when {
                    i < 13 -> 0f
                    i < 21 -> 1f
                    else -> 2f
                }
                a[base + 0] = rnd.nextFloat()
                a[base + 1] = rnd.nextFloat()
                a[base + 2] = when (kind) {
                    0f -> 0.045f + rnd.nextFloat() * 0.030f
                    1f -> 0.068f + rnd.nextFloat() * 0.040f
                    else -> 0.060f + rnd.nextFloat() * 0.032f
                }
                // Rayon en dp : petits flocons nets (plus de halos flous, qui ressemblaient à des poussières grises)
                a[base + 3] = when (kind) {
                    0f -> 0.9f + rnd.nextFloat() * 0.5f
                    1f -> 1.3f + rnd.nextFloat() * 0.6f
                    else -> 1.7f + rnd.nextFloat() * 0.6f
                }
                // Opacité variable mais discrète : 0,35 à 0,80 (les plus gros sont les plus présents)
                a[base + 4] = when (kind) {
                    0f -> 0.35f + rnd.nextFloat() * 0.20f
                    1f -> 0.45f + rnd.nextFloat() * 0.22f
                    else -> 0.55f + rnd.nextFloat() * 0.25f
                }
                a[base + 5] = rnd.nextFloat() * 6.2831855f
                a[base + 6] = kind
            }
        }
    }

    var frameTimeSec by remember { mutableFloatStateOf(0f) }
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        var elapsed = 0f
        while (true) {
            // Cadence douce (~20 images/s) et pause automatique pendant les déplacements télécommande pour laisser 100 % du GPU au focus
            delay(50L)
            if (!lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) || isNavigating()) {
                continue
            }
            val dt = 0.05f
            elapsed += dt
            val breeze = sin((elapsed * 0.25f).toDouble()).toFloat() * 0.007f
            for (i in 0 until count) {
                val b = i * 7
                var y = flakes[b + 1] + flakes[b + 2] * dt
                var x = flakes[b + 0]
                val sway = sin((elapsed * 0.8f + flakes[b + 5]).toDouble()).toFloat() * 0.011f
                x += (breeze + sway) * dt
                if (y > 1.04f) {
                    y -= 1.08f
                    x = (x + 0.137f) % 1f
                }
                if (x < -0.02f) x += 1.04f else if (x > 1.02f) x -= 1.04f
                flakes[b + 0] = x
                flakes[b + 1] = y
            }
            frameTimeSec = elapsed
        }
    }

    Canvas(modifier) {
        val t = frameTimeSec
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val densityPx = density

        for (i in 0 until count) {
            val b = i * 7
            val yf = flakes[b + 1]
            if (yf < -0.04f || yf > 1f) continue
            val topFade = ((yf + 0.04f) / 0.12f).coerceIn(0f, 1f)
            val bottomFade = ((1f - yf) / 0.48f).coerceIn(0f, 1f).let { it * it }
            val alpha = (flakes[b + 4] * topFade * bottomFade).coerceIn(0f, 1f)
            if (alpha < 0.015f) continue

            val cx = flakes[b + 0] * w
            val cy = yf * h
            val rPx = flakes[b + 3] * densityPx
            // Disque blanc net, un seul tracé par flocon (coût de rendu minimal)
            drawCircle(Color.White.copy(alpha = alpha), radius = rPx, center = Offset(cx, cy))
        }
    }
}
