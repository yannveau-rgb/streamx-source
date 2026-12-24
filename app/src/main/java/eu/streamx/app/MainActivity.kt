package eu.streamx.app

import android.app.ActivityManager
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.ChildCare
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartDisplay
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.view.KeyEvent
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay

val LocalLowRamMode = compositionLocalOf { false }

object SX {
    val BgTop = Color(0xFF0B0D19)
    val BgBottom = Color(0xFF070811)
    val SideTop = Color(0xFF131418)
    val SideMid = Color(0xFF0F1013)
    val SideBottom = Color(0xFF0A0B0D)
    val Violet = Color(0xFF7B52FF)
    val VioletDeep = Color(0xFF5E38E8)
    val VioletLight = Color(0xFFB288FF)
    val PeachGlow = Color(0xFFE08258)
    val Text = Color(0xFFF5F6FA)
    val Muted = Color(0xFFA6ACC8)
    val Gold = Color(0xFFF6C244)
    val Lilac = Color(0xFFD6C2FF)
    val Turquoise = Color(0xFF3DE0C5)
    val Sky = Color(0xFF3DB6E0)
    val Text2 = Color(0xDCE2E8F5)
    val Overline = Color(0x99FFFFFF)
    val Placeholder = Color(0xFF1D1E23)
    val Scrim = Color(0xB30B0D19)
    val Danger = Color(0xFFFF6B7A)
    val Gutter = 28.dp
    val RBadge = 6.dp
    val RCard = 10.dp
    val RTile = 14.dp
    val RPanel = 18.dp
    /** Fonds neutres (fenêtres d'options, cartes sans image) : jamais de bleu ni de violet. */
    val Surface = Color(0xFF1C1D21)
    val SurfaceLow = Color(0xFF131417)
    /** Police de l'appli : Figtree (licence OFL, voir licenses/), un seul fichier à graisse variable. */
    @OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
    val Sans = FontFamily(
        listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold, FontWeight.Black).map { w ->
            androidx.compose.ui.text.font.Font(
                R.font.figtree, weight = w,
                variationSettings = androidx.compose.ui.text.font.FontVariation.Settings(androidx.compose.ui.text.font.FontVariation.weight(w.weight))
            )
        }
    )
    val SerifBold = FontFamily(Typeface.create("serif", Typeface.BOLD))
}

/**
 * Mise en avant de l'élément sélectionné à la télécommande : léger agrandissement, halo et liseré qui apparaissent en fondu.
 * Supporte aussi l'appui long sur OK (`onLongClick`) ou la touche Menu de la télécommande (ex. ajout rapide en favoris).
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tvFocus(
    shape: Shape,
    cornerRadius: Dp = 14.dp, // conservé pour compatibilité (n'a plus d'effet)
    scale: Float = 1.05f,
    onLongClick: (() -> Unit)? = null,
    decorate: Boolean = true,
    onClick: () -> Unit = {}
): Modifier = composed {
    val isTouch = LocalIsTouch.current
    if (isTouch) {
        val interactionSource = remember { MutableInteractionSource() }
        // Retour visible au toucher (tactile seulement) : léger enfoncement + atténuation tant que le doigt est posé.
        val pressedState = interactionSource.collectIsPressedAsState()
        return@composed this
            .graphicsLayer {
                if (pressedState.value) {
                    scaleX = 0.96f
                    scaleY = 0.96f
                    alpha = 0.82f
                }
            }
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick
            )
    }
    val lowRam = LocalLowRamMode.current
    var focused by remember { mutableStateOf(false) }
    var armedForClick by remember { mutableStateOf(false) }
    var longPressConsumed by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val animProgress = if (lowRam) null else animateFloatAsState(
        targetValue = if (focused) 1f else 0f,
        animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
        label = "focus"
    )
    this
        .zIndex(if (focused) 2f else 0f)
        .then(
            if (lowRam) Modifier else Modifier.graphicsLayer {
                val p = animProgress?.value ?: 0f
                val k = 1f + (scale - 1f) * p
                scaleX = k
                scaleY = k
                if (decorate) {
                    shadowElevation = 12.dp.toPx() * p
                    this.shape = shape
                    clip = false
                    ambientShadowColor = Color.Black
                    spotShadowColor = Color.Black
                }
            }
        )
        .drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val ringW = 2.5.dp.toPx()
            val outerW = 4.5.dp.toPx()
            onDrawWithContent {
                drawContent()
                val a = if (!decorate) 0f else if (lowRam) (if (focused) 1f else 0f) else (animProgress?.value ?: 0f)
                if (a > 0.01f) {
                    drawOutline(outline, Color(0xFF050711), alpha = a * 0.65f, style = Stroke(outerW))
                    drawOutline(outline, Color.White, alpha = a, style = Stroke(ringW))
                }
            }
        }
        .onFocusChanged {
            focused = it.isFocused
            if (!it.isFocused) {
                armedForClick = false
                longPressConsumed = false
            }
        }
        .onPreviewKeyEvent { ev ->
            val nk = ev.nativeKeyEvent
            val code = nk.keyCode
            val isCenter = code == KeyEvent.KEYCODE_DPAD_CENTER ||
                code == KeyEvent.KEYCODE_ENTER ||
                code == KeyEvent.KEYCODE_NUMPAD_ENTER
            val isMenu = code == KeyEvent.KEYCODE_MENU ||
                code == KeyEvent.KEYCODE_BOOKMARK ||
                code == KeyEvent.KEYCODE_STAR
            when {
                onLongClick != null && isMenu && nk.action == KeyEvent.ACTION_DOWN && nk.repeatCount == 0 -> {
                    armedForClick = false
                    longPressConsumed = true
                    onLongClick()
                    true
                }
                isCenter && nk.action == KeyEvent.ACTION_DOWN -> {
                    if (nk.repeatCount == 0) {
                        armedForClick = true
                        longPressConsumed = false
                        false
                    } else if (onLongClick != null && armedForClick && !longPressConsumed) {
                        longPressConsumed = true
                        armedForClick = false
                        onLongClick()
                        true
                    } else {
                        // Consomme toutes les répétitions (empêche qu'une modale fraîchement ouverte prenne la répétition pour un clic)
                        true
                    }
                }
                isCenter && nk.action == KeyEvent.ACTION_UP -> {
                    if (!armedForClick || longPressConsumed) {
                        armedForClick = false
                        longPressConsumed = false
                        true
                    } else {
                        armedForClick = false
                        false
                    }
                }
                else -> false
            }
        }
        .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
}

object SXFocus {
    val Fill = Color(0xFFF4F5FA)
    val On = Color(0xFF0B0D19)
    val RestFill = Color(0x1AFFFFFF)
    /** Choix sélectionné, ou action principale au repos : gris plus clair, sans couleur. */
    val SelectedFill = Color(0x42FFFFFF)
    val RestStroke = Color(0x26FFFFFF)
    val RestText = Color(0xDEFFFFFF)
    val Easing = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0f, 0f, 1f)
}

@Composable
fun rememberFocusProgress(focused: Boolean): androidx.compose.runtime.State<Float> {
    val lowRam = LocalLowRamMode.current
    return animateFloatAsState(
        if (focused) 1f else 0f,
        if (lowRam) androidx.compose.animation.core.snap() else tween(180, easing = SXFocus.Easing),
        label = "sxFocus"
    )
}

/** Ombre portée de focus (noire, suit la forme exacte). Remplace l'ancien halo radial qui formait une plaque. */
fun Modifier.focusShadow(p: () -> Float, shape: Shape, elevation: Dp = 10.dp, enabled: Boolean = true): Modifier =
    if (!enabled) this else this.graphicsLayer {
        shadowElevation = elevation.toPx() * p()
        this.shape = shape
        clip = false
        ambientShadowColor = Color.Black
        spotShadowColor = Color.Black
    }

enum class NavIconType { HOME, LIVE, MOVIES, SERIES, KIDS, MUSIC, TUBE, FAVORITES, DOWNLOADS, M3U, SETTINGS }

data class NavItem(val label: Int, val type: NavIconType)

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(AppLang.wrap(newBase))

    override fun onStart() {
        super.onStart()
        DownloadEngine.resumePending(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        EpgShift.init(this)
        val ff = detectFormFactor(this)
        if (ff != FormFactor.TV) {
            @Suppress("DEPRECATION")
            window.statusBarColor = 0xFF0B0D19.toInt()
            @Suppress("DEPRECATION")
            window.navigationBarColor = 0xFF070811.toInt()
        }
        setContent {
            val context = LocalContext.current
            val pv = PerfPrefs.version
            val lowRam = remember(pv) { PerfPrefs.isLite(context) }
            val formFactor = remember { detectFormFactor(context) }
            val isTouch = formFactor != FormFactor.TV
            val isCompact = isTouch && LocalConfiguration.current.screenWidthDp < 640
            CompositionLocalProvider(
                LocalLowRamMode provides lowRam,
                LocalFormFactor provides formFactor,
                LocalIsTouch provides isTouch,
                LocalIsCompact provides isCompact,
                androidx.compose.material3.LocalTextStyle provides androidx.compose.ui.text.TextStyle(fontFamily = SX.Sans)
            ) {
                StreamXApp()
            }
        }
    }
}

/** Défilement de la télécommande : garde une marge de confort autour de la carte focalisée pour ne jamais rogner sa bordure ni son ombre. */
private fun tvScrollDistance(offset: Float, size: Float, containerSize: Float, marginFrac: Float): Float {
    if (containerSize <= 0f) return 0f
    val margin = containerSize * marginFrac
    val maxTrailing = containerSize - margin
    val trailing = offset + size
    if (size > maxTrailing - margin) {
        return when {
            offset <= 0f && trailing >= containerSize -> 0f
            offset < 0f -> offset
            trailing > containerSize -> trailing - containerSize
            else -> 0f
        }
    }
    return when {
        offset < margin -> offset - margin
        trailing > maxTrailing -> trailing - maxTrailing
        else -> 0f
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private val TvBringIntoView = object : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = tween(durationMillis = 220, easing = FastOutSlowInEasing)
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        tvScrollDistance(offset, size, containerSize, 0.08f)
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private val TvBringIntoViewLite = object : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = tween(durationMillis = 100, easing = FastOutSlowInEasing)
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        tvScrollDistance(offset, size, containerSize, 0.06f)
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun MainShell(
    account: Account,
    profiles: List<Account>,
    onSwitch: (Account) -> Unit,
    onAddProfile: () -> Unit,
    onUpdateAccount: (Account, AccountInfo?) -> Unit = { _, _ -> },
    onSwitchProfile: () -> Unit = {},
    onLogout: () -> Unit
) {
    val isTouch = LocalIsTouch.current
    val isCompact = LocalIsCompact.current
    val viewer = LocalViewerProfile.current
    val items = remember(isTouch) {
        buildList {
            add(NavItem(R.string.home, NavIconType.HOME))
            add(NavItem(R.string.live, NavIconType.LIVE))
            add(NavItem(R.string.movies, NavIconType.MOVIES))
            add(NavItem(R.string.series, NavIconType.SERIES))
            add(NavItem(R.string.nav_kids, NavIconType.KIDS))
            add(NavItem(R.string.nav_tube, NavIconType.TUBE))
            add(NavItem(R.string.favorites, NavIconType.FAVORITES))
            if (isTouch) add(NavItem(R.string.dl_nav, NavIconType.DOWNLOADS))
            add(NavItem(R.string.settings, NavIconType.SETTINGS))
        }
    }
    var selected by remember { mutableIntStateOf(if (account.isM3u) 1 else 0) }
    var searchQuery by remember { mutableStateOf("") }
    var showM3u by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<Pair<Kind, Item>?>(null) }
    var inSubScreen by remember { mutableStateOf(false) }
    var restoreSearchTick by remember { mutableIntStateOf(0) }
    var restoreBellTick by remember { mutableIntStateOf(0) }
    var restoreM3uTick by remember { mutableIntStateOf(0) }
    val openDetail: OpenDetail = { k, i ->
        // Ne pas écraser la vignette d'origine si l'utilisateur ouvre un titre similaire depuis une fiche déjà ouverte.
        if (detail == null) FocusMemory.onOpenDetail()
        detail = k to i
    }
    // Retour d'une fiche : la page d'origine est recréée (défilement conservé ci-dessous) et la vignette qui avait le focus le retrouve.
    val closeDetail: () -> Unit = { FocusMemory.onCloseDetail(); detail = null }
    val pages = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    LaunchedEffect(detail) {
        if (detail == null) { delay(2000); FocusMemory.restore = null }
    }
    var searching by remember { mutableStateOf(false) }
    var showNotifs by remember { mutableStateOf(false) }
    val accountInfo = LocalAccountInfo.current
    val resumeTick = LocalResumeTick.current
    // Mise à jour : au lancement et à chaque retour dans l'app ; un 2e essai si le réseau n'était pas prêt ; puis toutes les 2 heures.
    LaunchedEffect(resumeTick) {
        var r = Updater.check()
        if (r == null) { delay(20_000); r = Updater.check() }
        UpdateState.info = r
        while (true) {
            delay(2L * 3600 * 1000)
            UpdateState.info = Updater.check()
        }
    }
    val bellDot = rememberBellDot(accountInfo)
    val chimeCtx = LocalContext.current
    var dismissedUpdateCode by remember { mutableIntStateOf(0) }
    val pendingUpdate = UpdateState.info
    LaunchedEffect(pendingUpdate?.versionCode, isTouch) {
        if (isTouch && pendingUpdate != null) {
            UpdateNotifier.notifyIfNeeded(chimeCtx, pendingUpdate)
        }
    }
    // Nouveaux épisodes / saisons des séries en favoris : au lancement, au retour dans l'app, puis toutes les 3 heures.
    // Univers Enfants, TV en direct et franchises calculés à froid une fois le chargement terminé (zéro concurrence CPU au démarrage).
    LaunchedEffect(Catalog.version, HiddenVersion.v, Catalog.loading, Catalog.refreshing) {
        if (Catalog.loading || Catalog.refreshing) return@LaunchedEffect
        delay(3500)
        runCatching { LiveCatalogCache.prewarm(chimeCtx) }
        delay(800)
        runCatching { prewarmHubs(chimeCtx) }
        delay(800)
        runCatching { Franchises.prewarm(chimeCtx) }
    }
    LaunchedEffect(account, resumeTick) {
        delay(6000)
        while (true) {
            runCatching { SeriesWatch.check(chimeCtx, account) }
            delay(3L * 3600 * 1000)
        }
    }
    LaunchedEffect(bellDot, accountInfo, UpdateState.info) {
        if (bellDot && NotifState.shouldChime(chimeCtx, accountInfo)) {
            Chime.play(chimeCtx)
            NotifState.markChimed(chimeCtx, accountInfo)
        }
    }
    val goTo: (Int) -> Unit = { selected = it; detail = null; searching = false; showNotifs = false; showM3u = false; inSubScreen = false }

    // --- Télécommande : la barre latérale et le contenu sont deux zones de focus distinctes.
    val navReqs = remember(items.size) { List(items.size) { FocusRequester() } }
    val contentReq = remember { FocusRequester() }
    val mainFocus = androidx.compose.ui.platform.LocalFocusManager.current
    var contentFocused by remember { mutableStateOf(false) }
    var enterTick by remember { mutableIntStateOf(0) }
    var firstRun by remember { mutableStateOf(true) }
    val onSidebarSelect: (Int) -> Unit = { goTo(it); enterTick++ }

    // Transfert vers le haut logique du contenu uniquement sur sélection explicite dans la barre latérale (TV).
    LaunchedEffect(enterTick, isTouch) {
        if (isTouch) return@LaunchedEffect
        if (firstRun) { firstRun = false; return@LaunchedEffect }
        delay(55)
        repeat(12) {
            if (contentFocused) return@LaunchedEffect
            runCatching { contentReq.requestFocus() }
            if (contentFocused) return@LaunchedEffect
            delay(45)
        }
    }

    // Retour : bloqué tant qu'un sous-écran ou panneau gère son propre Retour ; sinon, retour à la barre latérale puis à l'accueil.
    val overlay = detail != null || searching || showNotifs || showM3u || inSubScreen
    BackHandler(enabled = !overlay && (if (isCompact) selected != 0 else (contentFocused || selected != 0))) {
        if (!isCompact && contentFocused) {
            runCatching { navReqs[selected.coerceIn(navReqs.indices)].requestFocus() }
        } else {
            goTo(0)
            if (!isCompact) runCatching { navReqs[0].requestFocus() }
        }
    }

    // Sur l'Accueil, barre latérale : un premier Retour prévient, le second (dans les 2,5 s) quitte. Évite de fermer l'appli par erreur.
    var lastBackAt by remember { mutableLongStateOf(0L) }
    val backCtx = LocalContext.current
    BackHandler(enabled = !overlay && !isCompact && selected == 0 && !contentFocused) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastBackAt < 2500L) {
            (backCtx as? android.app.Activity)?.finish()
        } else {
            lastBackAt = now
            android.widget.Toast.makeText(backCtx, backCtx.getString(R.string.back_again_to_exit), android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // Au retour du choix de profil (l'écran principal est alors recréé), rien n'a le focus et le premier appui
    // sur la télécommande serait perdu : on le place sur la rubrique active si personne ne l'a pris.
    var rootHasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (isTouch || isCompact) return@LaunchedEffect
        repeat(20) {
            delay(100)
            if (rootHasFocus) return@LaunchedEffect
            runCatching { navReqs[selected.coerceIn(navReqs.indices)].requestFocus() }
        }
    }

    val lowRam = LocalLowRamMode.current
    Box(
        Modifier
            .fillMaxSize()
            .onFocusChanged { rootHasFocus = it.hasFocus }
            // Touche Recherche de la télécommande : ouvre l'écran de recherche depuis n'importe quelle rubrique (sans effet s'il est déjà ouvert,
            // pour ne pas gêner la saisie ; le lecteur est une autre activité, il n'est donc pas concerné).
            .onPreviewKeyEvent { ev ->
                val nk = ev.nativeKeyEvent
                if (nk.keyCode != KeyEvent.KEYCODE_SEARCH || searching) {
                    false
                } else {
                    if (nk.action == KeyEvent.ACTION_DOWN && nk.repeatCount == 0) {
                        searchQuery = ""
                        goTo(selected)
                        searching = true
                    }
                    true
                }
            }
            .then(
                if (lowRam) {
                    Modifier.background(SX.BgTop)
                } else {
                    Modifier.cachedDraw(essential = true) {
                        drawRect(Brush.verticalGradient(listOf(SX.BgTop, SX.BgBottom)))
                        drawRect(
                            Brush.radialGradient(
                                listOf(Color(0x263DE0C5), Color.Transparent),
                                center = Offset(0f, size.height * 0.28f),
                                radius = size.width * 0.34f
                            )
                        )
                        drawRect(
                            Brush.radialGradient(
                                listOf(Color(0x265B42D6), Color.Transparent),
                                center = Offset(size.width * 0.22f, size.height * 0.92f),
                                radius = size.width * 0.45f
                            )
                        )
                        drawRect(
                            Brush.radialGradient(
                                listOf(Color(0x262568B8), Color.Transparent),
                                center = Offset(size.width * 0.85f, size.height * 0.65f),
                                radius = size.width * 0.42f
                            )
                        )
                    }
                }
            )
    ) {
        val safeSelected = selected.coerceIn(items.indices)
        val sectionType = when (detail?.first) {
            Kind.SERIES -> NavIconType.SERIES
            Kind.VOD -> NavIconType.MOVIES
            else -> items[safeSelected].type
        }
        val contentHost: @Composable (Modifier) -> Unit = { hostMod ->
            CompositionLocalProvider(
                LocalBringIntoViewSpec provides (if (lowRam) TvBringIntoViewLite else TvBringIntoView),
                LocalNavTheme provides navThemeOf(sectionType),
                LocalNavInset provides (if (isCompact) 0.dp else if (!isTouch) SIDEBAR_RAIL else SIDEBAR_TOUCH),
                LocalNotifySubScreen provides { inSubScreen = it }
            ) {
                Box(
                    hostMod
                        .onFocusChanged { contentFocused = it.hasFocus }
                        // Gauche doit toujours finir par ouvrir le menu. Depuis le premier filtre d'une page (« Tout »), Compose ne trouve
                        // aucune cible : on y va alors directement.
                        .onKeyEvent { ev ->
                            val nk = ev.nativeKeyEvent
                            if (isTouch || isCompact || overlay || nk.keyCode != KeyEvent.KEYCODE_DPAD_LEFT || nk.action != KeyEvent.ACTION_DOWN) false
                            else {
                                if (!mainFocus.moveFocus(FocusDirection.Left)) runCatching { navReqs[safeSelected].requestFocus() }
                                true
                            }
                        }
                        .focusRequester(contentReq)
                        .focusProperties {
                            exit = { d ->
                                when (d) {
                                    // Un appui Gauche de trop dans un sous-écran (fiche, recherche, catégories…) ne doit pas éjecter vers la barre latérale.
                                    FocusDirection.Left -> if (overlay || isCompact) FocusRequester.Cancel else navReqs[safeSelected]
                                    FocusDirection.Up, FocusDirection.Down, FocusDirection.Right -> FocusRequester.Cancel
                                    else -> FocusRequester.Default
                                }
                            }
                        }
                        .focusGroup()
                ) {
                    val d = detail
                    // Les fiches ont leur propre apparition (detailEnter) ; ici, les pages.
                    val pageKey = if (d != null) "detail" else if (showM3u) "m3u" else if (searching) "search" else items[safeSelected].type.name
                    Box(Modifier.fillMaxSize().then(if (d != null) Modifier else Modifier.pageEnter(pageKey))) {
                    when {
                        d != null && d.first == Kind.SERIES -> SeriesScreen(account, d.second) { closeDetail() }
                        d != null -> MovieScreen(account, d.second, { closeDetail() }, openDetail)
                        showM3u -> M3uScreen { showM3u = false; restoreM3uTick++ }
                        searching -> SearchScreen(
                            account = account,
                            initial = searchQuery,
                            onQueryChange = { searchQuery = it },
                            onClose = { searching = false; restoreSearchTick++ },
                            onDetail = openDetail
                        )
                        else -> pages.SaveableStateProvider("page_${items[safeSelected].type.name}") {
                            when (items[safeSelected].type) {
                                NavIconType.HOME -> HomeScreen(
                                    account, bellDot,
                                    onSearch = { q -> searchQuery = q; searching = true },
                                    onBell = { showNotifs = !showNotifs },
                                    onDetail = openDetail,
                                    onNavigate = { goTo(it) },
                                    onSwitchProfile = onSwitchProfile,
                                    restoreSearchTick = restoreSearchTick,
                                    restoreBellTick = restoreBellTick
                                )
                                NavIconType.LIVE -> LiveTvScreen(account, openDetail)
                                NavIconType.MOVIES -> BrowseScreen(Kind.VOD, account, R.string.movies, openDetail)
                                NavIconType.SERIES -> BrowseScreen(Kind.SERIES, account, R.string.series, openDetail)
                                NavIconType.KIDS -> ThemedHubScreen(HubTheme.KIDS, account, openDetail)
                                NavIconType.TUBE -> TubeScreen()
                                NavIconType.FAVORITES -> FavoritesScreen(account, openDetail)
                                NavIconType.DOWNLOADS -> DownloadsScreen()
                                else -> AccountScreen(
                                    account, profiles, onSwitch, onAddProfile, onUpdateAccount,
                                    { showM3u = true }, onSwitchProfile, onLogout, restoreM3uTick
                                )
                            }
                        }
                    }
                    }
                    if (showNotifs) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(Color(0x70050711))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { showNotifs = false; restoreBellTick++ }
                                )
                        ) {
                            NotificationsPanel(
                                Modifier.align(if (isCompact) Alignment.TopCenter else Alignment.TopEnd),
                                accountInfo,
                                onOpenSeries = { showNotifs = false; openDetail(Kind.SERIES, it) },
                                onClose = { showNotifs = false; restoreBellTick++ }
                            )
                        }
                    }
                }
            }
        }
        val insetMod = if (isTouch) Modifier.statusBarsPadding().navigationBarsPadding() else Modifier
        val showMobileUpdateBanner = isTouch && pendingUpdate != null && dismissedUpdateCode != pendingUpdate.versionCode && !overlay
        if (isCompact) {
            Column(Modifier.fillMaxSize().then(insetMod)) {
                if (!overlay) {
                    MobileTopBar(items, safeSelected, viewer, onSelect = { goTo(it) }, onSwitchProfile = onSwitchProfile)
                }
                if (showMobileUpdateBanner && pendingUpdate != null) {
                    MobileUpdateBanner(
                        info = pendingUpdate,
                        onDismiss = { dismissedUpdateCode = pendingUpdate.versionCode },
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                    )
                }
                contentHost(Modifier.weight(1f).fillMaxSize())
                if (!overlay) {
                    MobileBottomBar(items, safeSelected, onSelect = { goTo(it) })
                }
            }
        } else {
            Row(Modifier.fillMaxSize().then(insetMod)) {
                // Télécommande : la barre se réduit aux icônes dès que le focus est dans la page, et s'ouvre quand on y revient.
                val rail = !isTouch
                var navOpen by remember { mutableStateOf(true) }
                val navP = androidx.compose.animation.core.animateFloatAsState(
                    if (navOpen || !rail) 1f else 0f, // tactile : toujours ouverte
                    if (lowRam) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(220, easing = SXFocus.Easing),
                    label = "navOpen"
                )
                Sidebar(
                    items, safeSelected, navReqs, contentReq, onSidebarSelect, viewer = viewer, onSwitchProfile = onSwitchProfile,
                    open = { navP.value }, collapsible = rail, onOpenChange = { navOpen = it }
                )
                Column(Modifier.fillMaxSize()) {
                    if (showMobileUpdateBanner && pendingUpdate != null) {
                        MobileUpdateBanner(
                            info = pendingUpdate,
                            onDismiss = { dismissedUpdateCode = pendingUpdate.versionCode },
                            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp)
                        )
                    }
                    contentHost(Modifier.weight(1f).fillMaxSize())
                }
            }
        }
    }
}

@Composable
fun SectionTitle(label: Int, topPadding: Dp = 12.dp) {
    val startPad = if (LocalIsCompact.current) 14.dp else 28.dp
    Text(
        text = stringResource(label),
        color = Color.White,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
        modifier = Modifier.padding(start = startPad, top = topPadding, bottom = 2.dp)
    )
}

@Composable
fun StreamXLogoIcon(modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.logo), contentDescription = null, modifier = modifier)
}

@Composable
fun SidebarNavIcon(type: NavIconType, active: Boolean, tint: Color, modifier: Modifier = Modifier) {
    // Icônes dessinées pour StreamX (voir NavIcons.kt) ; les icônes Material ci-dessous ne servent plus que de secours.
    NavIcons.get(type, active)?.let { Icon(it, contentDescription = null, tint = tint, modifier = modifier); return }
    when (type) {
        NavIconType.HOME -> Icon(
            if (active) Icons.Filled.Home else Icons.Outlined.Home,
            contentDescription = null,
            tint = tint,
            modifier = modifier
        )
        NavIconType.LIVE -> Icon(Icons.Outlined.Tv, contentDescription = null, tint = tint, modifier = modifier)
        NavIconType.MOVIES -> Icon(Icons.Outlined.Movie, contentDescription = null, tint = tint, modifier = modifier)
        NavIconType.SERIES -> Icon(Icons.Outlined.Layers, contentDescription = null, tint = tint, modifier = modifier)
        NavIconType.KIDS -> Icon(Icons.Outlined.ChildCare, contentDescription = null, tint = tint, modifier = modifier)
        NavIconType.MUSIC -> Icon(Icons.Outlined.MusicNote, contentDescription = null, tint = tint, modifier = modifier)
        NavIconType.TUBE -> Icon(Icons.Outlined.SmartDisplay, contentDescription = null, tint = tint, modifier = modifier)
        NavIconType.FAVORITES -> Icon(Icons.Outlined.FavoriteBorder, contentDescription = null, tint = tint, modifier = modifier)
        NavIconType.DOWNLOADS -> Icon(Icons.Outlined.Download, contentDescription = null, tint = tint, modifier = modifier)
        NavIconType.M3U -> Icon(Icons.Outlined.Link, contentDescription = null, tint = tint, modifier = modifier)
        NavIconType.SETTINGS -> Icon(Icons.Outlined.Settings, contentDescription = null, tint = tint, modifier = modifier)
    }
}

@Composable
fun CrownIcon(modifier: Modifier = Modifier, tint: Color) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.12f, h * 0.78f)
            lineTo(w * 0.08f, h * 0.28f)
            lineTo(w * 0.34f, h * 0.52f)
            lineTo(w * 0.50f, h * 0.20f)
            lineTo(w * 0.66f, h * 0.52f)
            lineTo(w * 0.92f, h * 0.28f)
            lineTo(w * 0.88f, h * 0.78f)
            close()
        }
        drawPath(path = path, color = tint)
    }
}
