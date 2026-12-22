package eu.streamx.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import java.util.Calendar

/** Saison de Noël : actif automatiquement du 20 novembre au 6 janvier inclus. */
internal fun isChristmasSeason(): Boolean {
    val cal = Calendar.getInstance()
    val m = cal.get(Calendar.MONTH) // 0 = janv., 10 = nov., 11 = déc.
    val d = cal.get(Calendar.DAY_OF_MONTH)
    return (m == Calendar.NOVEMBER && d >= 20) || m == Calendar.DECEMBER || (m == Calendar.JANUARY && d <= 6)
}

/**
 * Thème chromatique signature de chaque rubrique (teinte de la goutte, halo et liseré).
 */
data class NavTheme(val c1: Color, val c2: Color, val glow: Color, val ring: Color)

val LocalNavTheme = androidx.compose.runtime.staticCompositionLocalOf { navThemeOf(NavIconType.HOME) }

fun navThemeOf(type: NavIconType): NavTheme = when (type) {
    NavIconType.HOME -> NavTheme(Color(0xFF7B52FF), Color(0xFF3DE0C5), Color(0x788B5CF6), Color(0xFFB99AFF))
    NavIconType.LIVE -> NavTheme(Color(0xFF2563EB), Color(0xFF06B6D4), Color(0x7806B6D4), Color(0xFF67E8F9))
    NavIconType.MOVIES -> NavTheme(Color(0xFFF59E0B), Color(0xFFFACC15), Color(0x78F59E0B), Color(0xFFFCD34D))
    NavIconType.SERIES -> NavTheme(Color(0xFF6366F1), Color(0xFFD946EF), Color(0x78C084FC), Color(0xFFE879F9))
    // Enfants : agrume (citron vert vers jaune soleil). Ancien orange FF8A3D vers rose FF4D94 : le dégradé passait par un corail rouge.
    NavIconType.KIDS -> NavTheme(Color(0xFFA3E635), Color(0xFFFDE047), Color(0x78A3E635), Color(0xFFD9F99D))
    NavIconType.MUSIC -> NavTheme(Color(0xFFEC4899), Color(0xFF8B5CF6), Color(0x78EC4899), Color(0xFFF472B6))
    // Tube : turquoise vers violet, dans la palette de l'appli (pas de rouge YouTube).
    NavIconType.TUBE -> NavTheme(Color(0xFF2DD4BF), Color(0xFF7B52FF), Color(0x782DD4BF), Color(0xFF99F6E4))
    NavIconType.FAVORITES -> NavTheme(Color(0xFFF472B6), Color(0xFF8B5CF6), Color(0x78F472B6), Color(0xFFF9A8D4))
    NavIconType.DOWNLOADS -> NavTheme(Color(0xFF06B6D4), Color(0xFF7B52FF), Color(0x7806B6D4), Color(0xFF67E8F9))
    NavIconType.M3U -> NavTheme(Color(0xFF0EA5E9), Color(0xFF6366F1), Color(0x7838BDF8), Color(0xFF7DD3FC))
    NavIconType.SETTINGS -> NavTheme(Color(0xFF10B981), Color(0xFF3B82F6), Color(0x7810B981), Color(0xFF6EE7B7))
}

/** Place réservée aux icônes, et largeur des rubriques une fois ouvertes (télé) ou toujours visibles (tablette). */
val SIDEBAR_RAIL = 64.dp
val SIDEBAR_FULL = 208.dp
val SIDEBAR_TOUCH = 212.dp

/**
 * Pour la télécommande, une rubrique repliable n'occupe que son icône, même si son dessin s'étend par-dessus la page :
 * sinon, un petit bouton de la page (« Tout ») ne serait plus « à droite » du menu et la flèche Gauche ne l'ouvrirait pas.
 */
private fun Modifier.focusAsIcon(on: Boolean): Modifier = if (!on) this else layout { m, c ->
    val pl = m.measure(c.copy(minWidth = c.maxWidth))
    layout(44.dp.roundToPx(), pl.height) { pl.place(0, 0) }
}

/** Les libellés arrivent dans la seconde moitié de l'ouverture, en cascade de haut en bas : on ne voit jamais de mots coupés. */
private fun labelAlpha(open: Float, i: Int = 0): Float = ((open - 0.25f - i * 0.035f) / 0.45f).coerceIn(0f, 1f)

/**
 * Pastille « liquide » du menu : son bord avant part vite, son bord arrière suit avec du retard. Elle s'étire donc comme une goutte
 * en changeant de rubrique, puis se referme avec un léger rebond. Positions en pixels dans le menu.
 */
private class Glider {
    val top = Animatable(-1f)
    val bottom = Animatable(-1f)

    suspend fun moveTo(r: Rect, instant: Boolean) {
        if (instant || top.value < 0f) { top.snapTo(r.top); bottom.snapTo(r.bottom); return }
        val down = r.center.y > (top.value + bottom.value) / 2f
        val lead = spring<Float>(dampingRatio = 0.82f, stiffness = 900f)
        val trail = spring<Float>(dampingRatio = 0.70f, stiffness = 260f)
        coroutineScope {
            launch { top.animateTo(r.top, if (down) trail else lead) }
            launch { bottom.animateTo(r.bottom, if (down) lead else trail) }
        }
    }
}

/**
 * Menu de gauche sans panneau : les icônes flottent sur la page, comme sur les interfaces télé actuelles.
 * À la télécommande, il s'ouvre par-dessus la page avec de grands libellés ; un dégradé sombre assure la lecture, sans bord ni trait.
 * Une seule pastille glisse d'une rubrique à l'autre (voir Glider), avec derrière elle une lumière à la couleur de la rubrique.
 * Au repos, il ne reste que cette lumière et un fin repère à gauche de l'icône affichée.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun Sidebar(
    items: List<NavItem>,
    selected: Int,
    requesters: List<FocusRequester>,
    enterContent: FocusRequester,
    onSelect: (Int) -> Unit,
    viewer: ViewerProfile? = null,
    onSwitchProfile: (() -> Unit)? = null,
    /** Ouverture, de 0 (icônes seules) à 1 (avec les libellés). Lue au dessin seulement : rien n'est recomposé. */
    open: () -> Float = { 1f },
    collapsible: Boolean = false,
    onOpenChange: (Boolean) -> Unit = {}
) {
    val profileKey = -2
    var focusedKey by remember { mutableIntStateOf(-1) }
    val activeKey = selected.coerceIn(items.indices)
    val profileFocus = remember { FocusRequester() }
    val hasProfileBtn = viewer != null && onSwitchProfile != null

    val lite = LocalLowRamMode.current
    var root by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val rects = remember { mutableStateMapOf<Int, Rect>() }
    val place: (Int, LayoutCoordinates) -> Unit = { k, c -> root?.takeIf { it.isAttached && c.isAttached }?.let { rects[k] = it.localBoundingBoxOf(c, clipBounds = false) } }
    val targetKey = if (focusedKey != -1) focusedKey else activeKey
    val glider = remember { Glider() }
    val target = rects[targetKey]
    // Même rubrique mais position différente : la liste défile au doigt, la pastille suit sans retard.
    val lastKey = remember { intArrayOf(-1) }
    LaunchedEffect(targetKey, target, lite) {
        if (target != null) { val same = lastKey[0] == targetKey; lastKey[0] = targetKey; glider.moveTo(target, lite || same) }
    }
    val listScroll = rememberScrollState()
    var listArea by remember { mutableStateOf<Rect?>(null) }
    // La lumière change de teinte en glissant.
    val theme = navThemeOf(items.getOrNull(targetKey)?.type ?: NavIconType.HOME)
    val c1 = animateColorAsState(theme.c1, tween(420), label = "navGlow1")
    val c2 = animateColorAsState(theme.c2, tween(420), label = "navGlow2")
    val held = animateFloatAsState(if (focusedKey != -1) 1f else 0f, tween(if (lite) 0 else 200), label = "navPill")

    Column(
        // Repliable : la place réservée reste celle des icônes, le menu ouvert déborde par-dessus la page.
        Modifier.zIndex(1f).layout { m, c ->
            val pl = m.measure(androidx.compose.ui.unit.Constraints.fixed((if (collapsible) SIDEBAR_FULL else SIDEBAR_TOUCH).roundToPx(), c.maxHeight))
            layout(if (collapsible) SIDEBAR_RAIL.roundToPx() else pl.width, c.maxHeight) { pl.place(0, 0) }
        }
            .onGloballyPositioned { root = it }
            .onFocusChanged { onOpenChange(it.hasFocus) }
            .drawBehind {
                val o = if (collapsible) open() else 0f
                if (o > 0.01f) {
                    val w = 480.dp.toPx()
                    drawRect(
                        Brush.horizontalGradient(
                            0f to SX.BgTop.copy(alpha = o), 0.45f to SX.BgTop.copy(alpha = 0.99f * o),
                            0.62f to SX.BgTop.copy(alpha = 0.86f * o), 0.80f to SX.BgTop.copy(alpha = 0.40f * o), 1f to SX.BgTop.copy(alpha = 0f), endX = w
                        ),
                        size = Size(w, size.height)
                    )
                }
                val top = glider.top.value
                val h = glider.bottom.value - top
                // Écran bas : la rubrique active peut avoir défilé hors de la liste, sa lumière ne doit pas passer sur le logo.
                val area = listArea
                val hidden = !collapsible && listScroll.maxValue > 0 && targetKey >= 0 && area != null && (top + h / 2f < area.top || top + h / 2f > area.bottom)
                if (top >= 0f && h > 0f && !hidden) {
                    val f = held.value
                    val x = 10.dp.toPx()
                    val cy = top + h / 2f
                    val spread = if (collapsible) o else 1f
                    if (!lite) {
                        fun light(c: Color, cx: Float, r: Float, a: Float) = drawCircle(
                            Brush.radialGradient(0f to c.copy(alpha = a), 0.45f to c.copy(alpha = a * 0.42f), 1f to c.copy(alpha = 0f), center = Offset(cx, cy), radius = r),
                            radius = r, center = Offset(cx, cy)
                        )
                        light(c1.value, x + 22.dp.toPx(), (46f + 34f * f).dp.toPx() + h * 0.15f, 0.50f + 0.20f * f)
                        light(c2.value, x + (22f + 118f * spread).dp.toPx(), (40f + 62f * spread).dp.toPx(), 0.26f + 0.26f * f)
                    }
                    if (f > 0.01f) {
                        // La pastille grandit depuis l'icône pendant que le menu s'ouvre.
                        val pw = 44.dp.toPx() + (size.width - 2 * x - 44.dp.toPx()) * spread
                        drawRoundRect(SXFocus.Fill.copy(alpha = f), Offset(x, top), Size(pw, h), CornerRadius(22.dp.toPx()))
                    }
                    if (f < 0.99f) {
                        val bh = (h * 0.42f)
                        drawRoundRect(
                            Brush.verticalGradient(listOf(c1.value, c2.value), startY = cy - bh / 2f, endY = cy + bh / 2f),
                            Offset(3.dp.toPx(), cy - bh / 2f), Size(3.dp.toPx(), bh), CornerRadius(2.dp.toPx()), alpha = 1f - f
                        )
                    }
                }
            }
            .padding(start = 10.dp, end = 10.dp, top = 16.dp, bottom = 16.dp)
            .focusProperties {
                exit = { d ->
                    when (d) {
                        // Droite sur une rubrique surlignée mais pas encore ouverte : on l'ouvre (et le focus y entre),
                        // au lieu d'entrer dans la page affichée derrière (ex. « Films » surligné → on arrivait dans l'Accueil).
                        FocusDirection.Right -> if (focusedKey >= 0 && focusedKey != activeKey && focusedKey in items.indices) {
                            onSelect(focusedKey)
                            FocusRequester.Cancel
                        } else {
                            enterContent
                        }
                        FocusDirection.Left -> FocusRequester.Cancel
                        else -> FocusRequester.Default
                    }
                }
                // Au premier passage dans la barre (lancement, retour), le focus va à la rubrique active, pas à « Recherche ».
                enter = { requesters.getOrNull(selected) ?: FocusRequester.Default }
            }
            .focusGroup()
    ) {
        SidebarLogoHeader(open)

        // Rubriques groupées au milieu, à portée de pouce ; elles défilent au doigt si l'écran est bas (téléphone couché).
        Column(
            Modifier.weight(1f).fillMaxWidth()
                .onGloballyPositioned { c -> root?.takeIf { it.isAttached }?.let { listArea = it.localBoundingBoxOf(c, clipBounds = false) } }
                .then(if (collapsible) Modifier else Modifier.verticalScroll(listScroll)),
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)
        ) {
            for (i in items.indices) NavRow(
                index = i,
                item = items[i],
                selected = i == activeKey,
                focused = i == focusedKey,
                requester = requesters[i],
                open = open,
                clipLabel = collapsible,
                up = if (i == 0) FocusRequester.Cancel else requesters.getOrNull(i - 1),
                down = requesters.getOrNull(i + 1) ?: if (hasProfileBtn) profileFocus else null,
                onPlaced = { place(i, it) },
                onFocusState = { isFocused ->
                    if (isFocused) focusedKey = i else if (focusedKey == i) focusedKey = -1
                },
                onClick = { onSelect(i) }
            )
        }

        if (viewer != null && onSwitchProfile != null) {
            val profShape = RoundedCornerShape(50)
            val profFocused = focusedKey == profileKey
            Row(
                Modifier
                    .then(if (collapsible) Modifier else Modifier.fillMaxWidth())
                    .onGloballyPositioned { place(profileKey, it) }
                    .focusRequester(profileFocus)
                    .focusProperties {
                        up = requesters.lastOrNull() ?: FocusRequester.Default
                        down = FocusRequester.Cancel
                    }
                    .onFocusChanged {
                        if (it.isFocused) focusedKey = profileKey else if (focusedKey == profileKey) focusedKey = -1
                    }
                    .tvFocus(profShape, cornerRadius = 22.dp, scale = 1f, decorate = false) { onSwitchProfile() }
                    .focusAsIcon(collapsible)
                    .clip(profShape)
                    .padding(start = 8.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ViewerAvatar(viewer, size = 28.dp, cornerRadius = 14.dp)
                Spacer(Modifier.width(13.dp))
                Text(
                    text = viewer.name,
                    softWrap = !collapsible,
                    color = if (profFocused) SXFocus.On else Color.White.copy(alpha = 0.78f),
                    fontSize = 15.sp,
                    fontWeight = if (profFocused) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = if (collapsible) TextOverflow.Clip else TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).graphicsLayer { alpha = labelAlpha(open(), items.size) }
                )
            }
        }
    }
}

/**
 * Barre supérieure façon Netflix Mobile (uniquement sur smartphone compact, jamais sur TV) :
 * logo StreamX à gauche, accès direct en 1 clic à Enfants, Favoris, Téléchargements, Réglages (avec pastille MAJ) et Profil à droite.
 */
@Composable
fun MobileTopBar(
    items: List<NavItem>,
    selected: Int,
    viewer: ViewerProfile?,
    onSelect: (Int) -> Unit,
    onSwitchProfile: () -> Unit
) {
    val ctx = LocalContext.current
    val activeType = items.getOrNull(selected)?.type
    val hasUpdate = UpdateState.info != null
    val dlVer = DownloadStore.version
    val hasActiveDl = remember(dlVer) {
        DownloadStore.loadAll(ctx).any { it.state == "downloading" || it.state == "queued" }
    }
    fun jumpTo(type: NavIconType) {
        val idx = items.indexOfFirst { it.type == type }
        if (idx >= 0) onSelect(idx)
    }

    Row(
        Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(SX.BgTop.copy(alpha = 0.96f), SX.BgTop.copy(alpha = 0.88f))
                )
            )
            .padding(horizontal = 8.dp, vertical = 4.dp), // marges réduites : les boutons font 48 dp au toucher
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier
                .touchTarget48()
                .clip(RoundedCornerShape(10.dp))
                .tvFocus(RoundedCornerShape(10.dp), scale = 1.0f, decorate = false) { jumpTo(NavIconType.HOME) }
                .padding(vertical = 2.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val mobileLogoShape = RoundedCornerShape(7.dp)
            StreamXLogoIcon(
                Modifier
                    .size(30.dp)
                    .clip(mobileLogoShape)
                    .border(0.75.dp, Color(0x38FFFFFF), mobileLogoShape)
            )
            // Écran très étroit : le logotype laisse la place aux cinq cibles tactiles de 48 dp.
            if (LocalConfiguration.current.screenWidthDp >= 400) {
                Spacer(Modifier.width(7.dp))
                androidx.compose.foundation.Image(
                    painterResource(R.drawable.wordmark),
                    contentDescription = "StreamX",
                    modifier = Modifier.height(17.dp)
                )
            }
        }
        Spacer(Modifier.weight(1f))
        Row(
            horizontalArrangement = Arrangement.spacedBy(0.dp), // les zones de 48 dp se touchent ; les pastilles restent à 34 dp
            verticalAlignment = Alignment.CenterVertically
        ) {
            MobileTopIconBtn(
                type = NavIconType.KIDS,
                active = activeType == NavIconType.KIDS,
                dotColor = null,
                description = stringResource(R.string.nav_kids),
                onClick = { jumpTo(NavIconType.KIDS) }
            )
            MobileTopIconBtn(
                type = NavIconType.FAVORITES,
                active = activeType == NavIconType.FAVORITES,
                dotColor = null,
                description = stringResource(R.string.favorites),
                onClick = { jumpTo(NavIconType.FAVORITES) }
            )
            MobileTopIconBtn(
                type = NavIconType.DOWNLOADS,
                active = activeType == NavIconType.DOWNLOADS,
                dotColor = if (hasActiveDl) SX.Turquoise else null,
                description = stringResource(R.string.dl_nav),
                onClick = { jumpTo(NavIconType.DOWNLOADS) }
            )
            MobileTopIconBtn(
                type = NavIconType.SETTINGS,
                active = activeType == NavIconType.SETTINGS,
                dotColor = if (hasUpdate) Color(0xFFF59E0B) else null,
                description = stringResource(R.string.settings),
                onClick = { jumpTo(NavIconType.SETTINGS) }
            )
            if (viewer != null) {
                val profileDesc = stringResource(R.string.a11y_profile_switch, viewer.name)
                Box(
                    Modifier
                        .touchTarget48()
                        .size(32.dp)
                        .semantics { contentDescription = profileDesc; role = Role.Button }
                        .tvFocus(RoundedCornerShape(10.dp), scale = 1.0f, decorate = false) { onSwitchProfile() },
                    contentAlignment = Alignment.Center
                ) {
                    ViewerAvatar(viewer, size = 30.dp, cornerRadius = 9.dp)
                }
            }
        }
    }
}

@Composable
private fun MobileTopIconBtn(
    type: NavIconType,
    active: Boolean,
    dotColor: Color?,
    description: String,
    onClick: () -> Unit
) {
    val shape = CircleShape
    Box(
        Modifier
            .touchTarget48()
            .size(34.dp)
            .semantics {
                contentDescription = description
                role = Role.Button
                this.selected = active
            }
            .tvFocus(shape, scale = 1.0f, decorate = false, onClick = onClick)
            .clip(shape)
            .background(if (active) SXFocus.SelectedFill else SXFocus.RestFill),
        contentAlignment = Alignment.Center
    ) {
        SidebarNavIcon(
            type = type,
            active = active,
            tint = if (active) Color.White else Color(0xFFD5D7DE),
            modifier = Modifier.size(18.dp)
        )
        if (dotColor != null) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
                    .border(1.dp, SX.BgTop, CircleShape)
            )
        }
    }
}

/** Barre de navigation basse fixe à 5 onglets façon Netflix Mobile (aucun défilement caché). */
@Composable
fun MobileBottomBar(
    items: List<NavItem>,
    selected: Int,
    onSelect: (Int) -> Unit
) {
    val activeType = items.getOrNull(selected)?.type
    val primaryTabs = remember {
        listOf(
            NavIconType.HOME to R.string.home,
            NavIconType.LIVE to R.string.nav_live_short,
            NavIconType.MOVIES to R.string.movies,
            NavIconType.SERIES to R.string.series,
            NavIconType.TUBE to R.string.nav_tube
        )
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(SX.BgTop.copy(alpha = 0.96f), SX.BgBottom.copy(alpha = 0.99f))
                )
            )
    ) {
        Box(Modifier.fillMaxWidth().height(0.8.dp).background(Color(0x26FFFFFF)))
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            primaryTabs.forEach { (type, labelRes) ->
                val idx = items.indexOfFirst { it.type == type }
                if (idx >= 0) {
                    val isSel = activeType == type
                    val pill = RoundedCornerShape(14.dp)
                    val tabLabel = stringResource(labelRes)
                    Column(
                        Modifier
                            .weight(1f)
                            .semantics(mergeDescendants = true) {
                                contentDescription = tabLabel
                                role = Role.Tab
                                this.selected = isSel
                            }
                            .tvFocus(pill, scale = 1.0f, decorate = false) { onSelect(idx) }
                            .clip(pill)
                            .padding(vertical = 3.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(if (isSel) SXFocus.SelectedFill else Color.Transparent)
                                .padding(horizontal = 14.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            SidebarNavIcon(
                                type = type,
                                active = isSel,
                                tint = if (isSel) Color.White else SX.Muted,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = stringResource(labelRes),
                            color = if (isSel) Color.White else SX.Muted,
                            fontSize = 10.5.sp,
                            fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/** Logo en haut du menu. */
@Composable
private fun SidebarLogoHeader(open: () -> Float) {
    val logoShape = RoundedCornerShape(9.dp)
    Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        StreamXLogoIcon(Modifier.size(32.dp).clip(logoShape))
        Spacer(Modifier.width(11.dp))
        androidx.compose.foundation.Image(
            painterResource(R.drawable.wordmark),
            contentDescription = "StreamX",
            modifier = Modifier.wrapContentWidth(Alignment.Start, unbounded = true).height(20.dp).graphicsLayer { alpha = labelAlpha(open()) }
        )
    }
}

@Composable
private fun NavRow(
    index: Int,
    item: NavItem,
    selected: Boolean,
    focused: Boolean,
    requester: FocusRequester,
    open: () -> Float,
    clipLabel: Boolean,
    up: FocusRequester? = null,
    down: FocusRequester? = null,
    onPlaced: (LayoutCoordinates) -> Unit,
    onFocusState: (Boolean) -> Unit,
    onClick: () -> Unit
) {
    val hasUpdateBadge = item.type == NavIconType.SETTINGS && UpdateState.info != null
    val shape = RoundedCornerShape(50)
    val lite = LocalLowRamMode.current
    // L'icône « saute » légèrement quand la pastille l'atteint, le libellé s'écarte d'un rien.
    val pop = animateFloatAsState(if (focused) 1f else 0f, if (lite) snap() else spring(dampingRatio = 0.45f, stiffness = 420f), label = "navPop")
    val rowLabel = stringResource(item.label)
    val rowSelected = selected
    val ink by animateColorAsState(
        when {
            focused -> SXFocus.On
            selected -> Color.White
            else -> Color.White.copy(alpha = 0.66f)
        }, tween(if (lite) 0 else 130), label = "navInk"
    )

    Row(
        Modifier
            .then(if (clipLabel) Modifier else Modifier.fillMaxWidth())
            .height(44.dp)
            .onGloballyPositioned(onPlaced)
            .focusRequester(requester)
            .focusProperties {
                if (up != null) this.up = up
                if (down != null) this.down = down
            }
            .onFocusChanged { onFocusState(it.isFocused) }
            // Rubrique exposée comme onglet sélectionnable, avec son libellé.
            .semantics(mergeDescendants = true) {
                contentDescription = rowLabel
                role = Role.Tab
                this.selected = rowSelected
            }
            .tvFocus(shape = shape, cornerRadius = 22.dp, scale = 1f, decorate = false, onClick = onClick)
            .focusAsIcon(clipLabel)
            .clip(shape)
            .padding(start = 11.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(22.dp).graphicsLayer { val s = 1f + 0.12f * pop.value; scaleX = s; scaleY = s }) {
            SidebarNavIcon(item.type, focused || selected, ink, Modifier.matchParentSize())
            if (hasUpdateBadge) {
                Box(Modifier.align(Alignment.TopEnd).size(7.dp).clip(CircleShape).background(Color(0xFFF59E0B)))
            }
        }
        Spacer(Modifier.width(16.dp))
        Text(
            rowLabel,
            color = ink,
            fontSize = 15.sp,
            fontWeight = if (focused || selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = !clipLabel,
            overflow = if (clipLabel) TextOverflow.Clip else TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).graphicsLayer {
                val a = labelAlpha(open(), index)
                alpha = a
                translationX = -10.dp.toPx() * (1f - a) + 3.dp.toPx() * pop.value
            }
        )
    }
}
