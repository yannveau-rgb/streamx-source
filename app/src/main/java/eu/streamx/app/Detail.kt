package eu.streamx.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.setValue
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Bouton en pilule : discret au repos (principal un peu plus marqué), plein clair au focus (comme Google TV).
 * `active` : bascule activée (ex. « Dans ma liste ») : fond un peu plus clair, comme un choix sélectionné.
 */
@Composable
fun PillButton(
    label: String, icon: ImageVector?, primary: Boolean, modifier: Modifier = Modifier,
    active: Boolean = false, onClick: () -> Unit
) {
    val lowRam = LocalLowRamMode.current
    val pill = RoundedCornerShape(50)
    var focused by remember { mutableStateOf(false) }
    val pState = rememberFocusProgress(focused)
    val restFill = if (primary || active) SXFocus.SelectedFill else Color(0x24FFFFFF)
    val content = if (focused) SXFocus.On else if (primary || active) Color.White else Color(0xE6FFFFFF)
    Row(
        modifier.touchTarget48().height(40.dp) // zone de toucher 48 dp en mode tactile seulement
            .onFocusChanged { focused = it.isFocused }
            .tvFocus(pill, scale = 1.06f, decorate = false, onClick = onClick)
            .focusShadow({ pState.value }, pill, enabled = !lowRam)
            .clip(pill)
            .drawBehind {
                val p = pState.value
                val cr = CornerRadius(size.height / 2f)
                drawRoundRect(lerp(restFill, SXFocus.Fill, p), cornerRadius = cr)
            }
            .padding(horizontal = 20.dp),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, null, tint = content, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(label, color = content, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** Bouton en pilule sans icône. */
@Composable
fun PillButton(label: String, primary: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) =
    PillButton(label, null, primary, modifier, false, onClick)

/** Bouton « Bande-annonce » : n'apparaît que si une bande-annonce est trouvée (TMDB). */
@Composable
fun TrailerButton(kind: Kind, item: Item) {
    if (LocalKidsMode.current) return   // la bande-annonce ouvre YouTube, sans aucun filtre
    val ctx = LocalContext.current
    val key by produceState<String?>(null, kind, item.id) { value = Tmdb.trailerKey(kind, item.name) }
    val k = key ?: return
    PillButton(stringResource(R.string.trailer), Icons.Outlined.Movie, false) { openTrailer(ctx, k) }
}

/** Bouton « Ma liste » : bascule l'ajout / le retrait du titre. */
@Composable
fun ListButton(kind: Kind, item: Item, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val fv = FavVersion.v
    val inList = remember(fv, item.id) { Favorites.contains(ctx, kind, item.id) }
    PillButton(
        stringResource(if (inList) R.string.in_my_list else R.string.my_list),
        if (inList) Icons.Outlined.Check else Icons.Outlined.Add, false, modifier = modifier, active = inList
    ) { Favorites.toggle(ctx, kind, item) }
}

@Composable
fun PosterFrame(image: String?, widthDp: Dp = 130.dp, heightDp: Dp = 195.dp, glowColor: Color = Color(0x457B52FF), modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(SX.RTile)
    Box(
        modifier
            .width(widthDp)
            .height(heightDp)
            .drawBehind {
                drawCircle(
                    Brush.radialGradient(listOf(glowColor, Color.Transparent), center = center, radius = size.width * 1.1f),
                    radius = size.width * 1.1f,
                    center = center
                )
            }
            .clip(shape)
            .background(SX.Placeholder)
            .border(
                0.9.dp,
                Brush.verticalGradient(listOf(Color(0x55FFFFFF), Color(0x18FFFFFF))),
                shape
            )
    ) {
        NetImage(
            url = image,
            widthDp = widthDp,
            heightDp = heightDp,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    }
}

/** Fond atmosphérique en haut des fiches Film et Série : reprend la palette et l'affiche en fondu doux. */
@Composable
fun DetailAmbientBackdrop(item: Item, art: ArtState) {
    if (LocalLowRamMode.current) return
    val p = rememberPosterPalette(item.image, item.id)
    val wide = TmdbArt.img(art.art?.backdrop.orEmpty(), "w1280")
    when {
        wide != null -> DetailWideBackdrop(wide)
        art.settled -> DetailAmbientBackdropBase(item, p)
    }
}

/** Image de fond du titre en haut de la fiche : nette à droite, fondue vers le texte à gauche et vers le bas. */
@Composable
private fun DetailWideBackdrop(url: String) {
    val compact = LocalIsCompact.current
    val h = if (compact) 230.dp else 380.dp
    Box(
        // Fondu par transparence vers le bas : le fond de la page a sa propre teinte, une couleur unie y laissait une cassure.
        Modifier.fillMaxWidth().height(h)
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0f to Color.Black, 0.40f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
                if (!compact) drawRect(Brush.horizontalGradient(0f to Color.Transparent, 0.16f to Color.Black), blendMode = BlendMode.DstIn)
            }
    ) {
        NetImage(
            url = url, widthDp = if (compact) 420.dp else 896.dp, heightDp = h, contentScale = ContentScale.Crop,
            alignment = androidx.compose.ui.BiasAlignment(0f, -0.6f), modifier = Modifier.fillMaxSize()
        )
        Box(
            Modifier.fillMaxSize().cachedDraw(essential = true) {
                if (compact) {
                    drawRect(Color(0x800B0D19))
                } else {
                    drawRect(Brush.horizontalGradient(0f to SX.BgTop, 0.34f to Color(0xEB0B0D19), 0.66f to Color(0x1F0B0D19), 0.76f to Color.Transparent))
                }
            }
        )
    }
}

/** Affiche à côté du titre ? Une fois montrée, elle reste : une image de fond tardive ne décale plus les boutons. */
@Composable
fun rememberShowPoster(item: Item, art: ArtState): Boolean {
    val shown = remember(item.id) { booleanArrayOf(false) }
    if (LocalIsCompact.current || (art.settled && art.art?.backdrop.isNullOrEmpty())) shown[0] = true
    return shown[0]
}

/** Ligne d'infos d'un titre : note, année, saisons ou durée, genres. Ce que donne l'abonnement passe avant TMDB. */
@Composable
fun ArtMetaLine(kind: Kind, year: String?, rating: Float, art: Art?, genre: String, duration: String, modifier: Modifier = Modifier) {
    val length = when {
        kind == Kind.SERIES -> art?.seasons?.takeIf { it > 0 }?.let { androidx.compose.ui.res.pluralStringResource(R.plurals.season_count, it, it) }
        duration.isNotBlank() -> formatDuration(duration)
        else -> art?.minutes?.takeIf { it > 0 }?.let { formatDuration(it.toString()) }
    }
    val rest = listOfNotNull(year ?: art?.year, length, genre.ifBlank { art?.genres.orEmpty() }).filter { it.isNotBlank() }
    if (rating <= 0f && rest.isEmpty()) return
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (rating > 0f) {
            Text("★ " + "%.1f".format(rating), color = SX.Gold, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            if (rest.isNotEmpty()) Spacer(Modifier.width(9.dp))
        }
        Text(rest.joinToString("  ·  "), color = SX.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Titre (logo officiel si possible), infos, résumé et distribution en haut d'une fiche Film ou Série. */
@Composable
fun DetailTexts(kind: Kind, item: Item, art: Art?, info: Info?, plotLines: Int) {
    val compact = LocalIsCompact.current
    val title = cleanTitle(item.name)
    TitleLogo(art?.logo, title, if (compact) Modifier.size(width = 210.dp, height = 62.dp) else Modifier.size(width = 280.dp, height = 84.dp)) {
        Text(
            title, color = Color.White, fontSize = if (compact) 22.sp else 30.sp, lineHeight = if (compact) 25.sp else 33.sp,
            fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
    }
    ArtMetaLine(kind, yearOf(item.name), item.rating, art, info?.genre.orEmpty(), info?.duration.orEmpty(), Modifier.padding(top = 8.dp))
    val plot = info?.plot.orEmpty().ifBlank { art?.overview.orEmpty() }
    if (plot.isNotEmpty()) {
        Text(
            plot, color = SX.Text2, fontSize = 13.5.sp, lineHeight = 19.sp, maxLines = plotLines, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp).widthIn(max = 400.dp)
        )
    }
    val cast = info?.cast.orEmpty()
    if (cast.isNotEmpty()) {
        Text(
            stringResource(R.string.info_cast, cast), color = SX.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp).widthIn(max = 400.dp)
        )
    }
}

@Composable
private fun DetailAmbientBackdropBase(item: Item, p: Triple<Color, Color, Color>) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(260.dp)
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                drawRect(
                    Brush.verticalGradient(0f to Color.Black, 0.55f to Color(0x99000000), 1f to Color.Transparent),
                    blendMode = BlendMode.DstIn
                )
            }
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .cachedDraw {
                    drawRect(
                        Brush.radialGradient(
                            listOf(p.first.copy(alpha = 0.28f), p.second.copy(alpha = 0.14f), Color.Transparent),
                            center = Offset(size.width * 0.72f, size.height * 0.35f),
                            radius = size.width * 0.55f
                        )
                    )
                }
        )
        if (item.image != null) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .width(340.dp)
                    .height(240.dp)
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            Brush.horizontalGradient(0f to Color.Transparent, 0.45f to Color.Black, 1f to Color.Black),
                            blendMode = BlendMode.DstIn
                        )
                    }
            ) {
                NetImage(
                    url = item.image,
                    widthDp = 340.dp,
                    heightDp = 240.dp,
                    contentScale = ContentScale.Crop,
                    alpha = 0.20f,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

fun playMovie(ctx: android.content.Context, account: Account, item: Item, fromStart: Boolean) {
    val key = "vod:" + item.id
    val pos = if (fromStart) 0L else History.posFor(ctx, key)
    val url = DownloadStore.resolvePlaybackUrl(ctx, key, streamUrl(account, "movie", item.id, item.ext ?: "mp4"))
    ctx.startActivity(playIntent(ctx, url, item.name, false, item.image, key, pos, "vod", item.cat))
}

/** Fiche d'un film : affiche, infos, lecture / reprise, ma liste et titres de la même catégorie. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MovieScreen(account: Account, item: Item, onBack: () -> Unit, onDetail: OpenDetail) {
    BackHandler(onBack = onBack)
    val ctx = LocalContext.current
    val isTouch = LocalIsTouch.current
    val isCompact = LocalIsCompact.current
    val tick = LocalResumeTick.current
    val histVer = HistoryVersion.v
    val resumeMs = remember(item.id, tick, histVer) { History.posFor(ctx, "vod:" + item.id) }
    val cv = Catalog.version
    val kidsMode = LocalKidsMode.current
    val similar by produceState(emptyList<Entry>(), item.id, cv, kidsMode) {
        value = withContext(Dispatchers.Default) {
            // Mode enfant : mêmes règles que l'univers Enfants (une catégorie peut mélanger tous les publics).
            val catName = if (kidsMode) Catalog.categoriesOf(Kind.VOD)?.firstOrNull { it.id == item.cat }?.name else null
            Catalog.list(Kind.VOD).asSequence().filter { it.cat == item.cat && it.id != item.id && it.image != null }
                .filter { !kidsMode || HubMatcher.kidsVodAllowed(catName, it.name) }
                .sortedByDescending { it.added }.distinctBy { it.id }.take(20).toList()
        }
    }
    val p = rememberPosterPalette(item.image, item.id)
    val artState by rememberArt(Kind.VOD, item.name)
    val showPoster = rememberShowPoster(item, artState)
    val padH = if (isCompact) 16.dp else 28.dp
    Box(Modifier.fillMaxSize().detailEnter(item.id)) {
        DetailAmbientBackdrop(item, artState)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = padH, top = if (isCompact) 12.dp else 24.dp)) {
            if (isTouch) {
                Row(Modifier.padding(end = padH, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionChip("← " + stringResource(R.string.back)) { onBack() }
                }
            }
            Row(Modifier.padding(end = padH)) {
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
                    val info by produceState<Info?>(InfoCache.get("vod:" + item.id), item.id) { value = XtreamApi.vodInfo(account, item.id) }
                    DetailTexts(Kind.VOD, item, artState.art, info, plotLines = 4)
                    Spacer(Modifier.height(14.dp))
                    val playFocus = remember(item.id) { FocusRequester() }
                    LaunchedEffect(item.id, isTouch) {
                        if (!isTouch) {
                            delay(50)
                            runCatching { playFocus.requestFocus() }
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (resumeMs > 20_000) {
                            PillButton(stringResource(R.string.resume_at, (resumeMs / 60000).toInt()), Icons.Filled.PlayArrow, true, Modifier.focusRequester(playFocus)) { playMovie(ctx, account, item, false) }
                            PillButton(stringResource(R.string.restart), Icons.Outlined.Replay, false) { playMovie(ctx, account, item, true) }
                        } else {
                            PillButton(stringResource(R.string.play), Icons.Filled.PlayArrow, true, Modifier.focusRequester(playFocus)) { playMovie(ctx, account, item, true) }
                        }
                        ListButton(Kind.VOD, item)
                        MovieDownloadButton(account, item)
                        TrailerButton(Kind.VOD, item)
                    }
                }
            }
            if (similar.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Text(stringResource(R.string.similar), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 2.dp))
                LazyRow(
                    Modifier.bleedStart(padH),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(horizontal = padH, vertical = 7.dp)
                ) {
                    items(similar, key = { it.id }) { e -> ItemCard(e.toItem(), false) { onDetail(Kind.VOD, e.toItem()) } }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
