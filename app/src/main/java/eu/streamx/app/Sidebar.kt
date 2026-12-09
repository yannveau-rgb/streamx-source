package eu.streamx.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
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

// Constantes du dôme, en dp (reprises du composant « Flow Tab Bar » : base d'environ 56, hauteur d'environ 15).
private const val BUMP_H = 12f
private const val BUMP_HALF_W = 34f // dôme plus large et plus doux : un ménisque, pas une bosse
private const val GUTTER_DP = 20f
private const val PAD_TOP_DP = 14f

/**
 * Physique de la goutte, portée de l'exemple « Flow Tab Bar » : un ressort pour la position, et deux ressorts sous-amortis pour la
 * hauteur et la largeur du dôme. Quand la goutte voyage vite, la tension de surface l'aplatit (« melt »), puis elle ressort
 * en arrivant avec un petit rebond. Rien ne s'étire : la goutte fait partie du contour du panneau.
 */
private class Droplet {
    var y by mutableFloatStateOf(-1f)       // centre du dôme (dp, dans la colonne)
    var h by mutableFloatStateOf(BUMP_H)    // hauteur du dôme (dp)
    var w by mutableFloatStateOf(BUMP_HALF_W) // demi-largeur de la base (dp)
    var skew by mutableFloatStateOf(0f)     // inclinaison du sommet dans le sens du mouvement (dp)
    var dash by mutableFloatStateOf(-1f)    // tiret et pastille discrète : leur propre ressort, un peu plus ferme
    var dashStretch by mutableFloatStateOf(1f)
    var ripple by mutableFloatStateOf(1f)   // ondulation : 0 → 1
    var rippleY = 0f
    private var vy = 0f
    private var vh = 0f
    private var vw = 0f
    private var vd = 0f

    fun snap(t: Float) {
        y = t; dash = t; h = BUMP_H; w = BUMP_HALF_W; skew = 0f; dashStretch = 1f
        vy = 0f; vh = 0f; vw = 0f; vd = 0f; ripple = 1f
    }

    /** Impulsion de tension de surface quand la goutte change de rubrique. */
    fun kick(t: Float) {
        vh -= 26f; vw += 22f
        ripple = 0f; rippleY = t
    }

    /** Avance d'un pas ; renvoie false quand tout est au repos. */
    fun step(dt: Float, t: Float): Boolean {
        vy += ((t - y) * 200f - vy * 21f) * dt
        y += vy * dt
        vd += ((t - dash) * 250f - vd * 23f) * dt
        dash += vd * dt
        dashStretch = 1f + min(0.55f, abs(vd) / 900f)

        val melt = min(0.84f, (abs(vy) / 440f).pow(1.15f))
        val targetH = BUMP_H * (1f - melt)
        val targetW = BUMP_HALF_W * (1f + 0.24f * melt)
        vh += ((targetH - h) * 260f - vh * 14.5f) * dt
        h = max(0.5f, h + vh * dt)
        vw += ((targetW - w) * 240f - vw * 15f) * dt
        w = max(16f, w + vw * dt)
        skew = (vy * 0.014f).coerceIn(-5.5f, 5.5f)
        if (ripple < 1f) ripple = min(1f, ripple + dt * 2.1f)

        return abs(t - y) > 0.05f || abs(vy) > 2f || abs(h - BUMP_H) > 0.05f || abs(vh) > 2f ||
            abs(w - BUMP_HALF_W) > 0.05f || abs(vw) > 2f || abs(t - dash) > 0.05f || abs(vd) > 2f || ripple < 1f
    }
}

/**
 * Barre latérale « verre liquide ». Le contour droit du panneau se déforme en goutte d'eau (dôme de ménisque) à la hauteur de la
 * rubrique survolée ; la goutte glisse avec un ressort, s'aplatit en voyageant puis ressort en rebondissant. Elle est faite du même
 * verre que le panneau : la couleur ne vient que de la lumière (liseré brillant au sommet, lueur interne, croissant, ondulation).
 * Quand le focus est dans le contenu, elle reste sur la rubrique affichée.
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
    onSwitchProfile: (() -> Unit)? = null
) {
    val lowRam = LocalLowRamMode.current
    val density = LocalDensity.current.density
    val profileKey = -2
    var focusedKey by remember { mutableIntStateOf(-1) }
    val activeKey = selected.coerceIn(items.indices)
    val targetKey = if (focusedKey != -1) focusedKey else activeKey
    val activeIdx = if (!lowRam && focusedKey in items.indices) focusedKey else activeKey
    val ambientTheme = navThemeOf(items[activeIdx].type)
    // Focus dans le contenu : la goutte prend la couleur de l'affiche à l'écran (bandeau d'accueil, fiche).
    val accent = Accent.color
    val baseTint = if (targetKey == profileKey && viewer != null) {
        viewerPalette(viewer.colorIdx).first
    } else {
        navThemeOf(items[targetKey.coerceIn(items.indices)].type).c1
    }
    val tintState = animateColorAsState(if (focusedKey == -1 && accent != null && !lowRam) lerp(baseTint, accent, 0.6f) else baseTint, tween(400), label = "dropTint")
    val profileFocus = remember { FocusRequester() }
    val hasProfileBtn = viewer != null && onSwitchProfile != null

    // Position de chaque ligne (dans la colonne) et mouvement de la goutte.
    val rects = remember { mutableStateMapOf<Int, Rect>() }
    val dr = remember { Droplet() }
    val rowH = rects[targetKey]?.height ?: 0f
    val targetDp: Float? = rects[targetKey]?.let { it.center.y / density + PAD_TOP_DP }
    LaunchedEffect(targetDp, lowRam) {
        val t = targetDp ?: return@LaunchedEffect
        if (dr.y < 0f || lowRam) { dr.snap(t); return@LaunchedEffect }
        if (abs(t - dr.y) > 6f) dr.kick(t) // pas d'ondulation pour un simple ajustement de mise en page
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = ((now - last) / 1_000_000_000f).coerceAtMost(0.033f)
            last = now
            if (!dr.step(dt, t)) break
        }
    }

    Column(
        // Largeur = celle du panneau visible : plus de marge à droite (elle laissait voir un bord de fond, le « second trait »).
        // Le dôme et l'ombre débordent sur le contenu ; zIndex garde la barre au-dessus du contenu pour qu'ils restent visibles.
        Modifier.width(146.dp).fillMaxHeight().zIndex(1f)
            .drawBehind {
                val edgeX = size.width
                val tint = tintState.value
                val peak = lerp(tint, Color.White, 0.72f)
                val ready = dr.y >= 0f && rowH > 0f

                // Géométrie du dôme (le contour droit du panneau), pivotée depuis l'exemple : pieds, poignées de pied et de couronne.
                val cy = dr.y * density
                val hPx = dr.h * density
                val halfPx = dr.w * density
                val footTop = max(2f, cy - halfPx)
                val footBot = min(size.height - 2f, cy + halfPx)
                val half = (footBot - footTop) / 2f
                val crestY = ((footTop + footBot) / 2f + dr.skew * density).coerceIn(footTop + 5.dp.toPx(), footBot - 5.dp.toPx())
                val footHandle = half * 0.54f
                val crownHandle = half * 0.44f
                fun Path.dome() {
                    lineTo(edgeX, footTop)
                    cubicTo(edgeX, footTop + footHandle, edgeX + hPx, crestY - crownHandle, edgeX + hPx, crestY)
                    cubicTo(edgeX + hPx, crestY + crownHandle, edgeX, footBot - footHandle, edgeX, footBot)
                }
                val panel = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(edgeX, 0f)
                    if (ready) dome()
                    lineTo(edgeX, size.height)
                    lineTo(0f, size.height)
                    close()
                }

                // Ombre portée sur le contenu : le même contour, décalé et très doux (remplace l'ancien bandeau, qui faisait un second trait).
                clipPath(panel, ClipOp.Difference) {
                    // Beaucoup de copies très transparentes : un dégradé doux, sans paliers visibles.
                    for (i in 1..4) {
                        translate(left = (i * 4.6f).dp.toPx()) { drawPath(panel, Color(0xFF04050B).copy(alpha = 0.065f)) }
                    }
                }
                // Lueur diffuse derrière le dôme (la lumière traverse le verre), discrète pour ne pas baver sur le contenu.
                if (!lowRam && ready) {
                    drawCircle(
                        Brush.radialGradient(listOf(tint.copy(alpha = 0.16f), Color.Transparent), center = Offset(edgeX + hPx * 0.5f, crestY), radius = 48.dp.toPx()),
                        radius = 48.dp.toPx(), center = Offset(edgeX + hPx * 0.5f, crestY)
                    )
                }

                // Le panneau : un seul verre, dôme compris. Une base opaque dessous : sans elle, le verre translucide se compose avec le fond
                // de l'écran à gauche du bord et avec le contenu (plus sombre) dans le dôme, ce qui dessinait une ligne verticale à travers la goutte.
                drawPath(panel, SX.BgTop)
                drawPath(panel, Brush.verticalGradient(0f to SX.SideTop.copy(alpha = 0.80f), 0.5f to SX.SideMid.copy(alpha = 0.76f), 1f to SX.SideBottom.copy(alpha = 0.84f)))
                clipPath(panel) {
                    if (!lowRam) {
                        // Halo d'ambiance dynamique teinté selon la rubrique survolée ou active
                        // Le rectangle déborde du bord (jusque sous le dôme) : sinon le halo s'arrêtait net à x = edgeX, une ligne dans la goutte.
                        drawRect(
                            Brush.radialGradient(
                                listOf(ambientTheme.c1.copy(alpha = 0.26f), ambientTheme.c2.copy(alpha = 0.09f), Color.Transparent),
                                center = Offset(edgeX * 0.45f, size.height * 0.30f), radius = 165.dp.toPx()
                            ),
                            size = Size(edgeX + BUMP_H.dp.toPx() * 2f, size.height)
                        )
                    }
                    if (ready) {
                        if (!lowRam) {
                            // Caustique : la lumière réfractée dans la goutte.
                            drawCircle(
                                Brush.radialGradient(
                                    listOf(tint.copy(alpha = 0.38f), tint.copy(alpha = 0.12f), Color.Transparent),
                                    center = Offset(edgeX - 8.dp.toPx(), crestY), radius = 62.dp.toPx()
                                ),
                                radius = 62.dp.toPx(), center = Offset(edgeX - 8.dp.toPx(), crestY)
                            )
                            // Ondulation à chaque changement de rubrique.
                            if (dr.ripple < 1f) {
                                val e = 1f - (1f - dr.ripple).pow(3)
                                drawCircle(
                                    peak.copy(alpha = (1f - dr.ripple) * 0.42f), radius = (3f + e * 28f).dp.toPx(),
                                    center = Offset(edgeX - 4.dp.toPx(), dr.rippleY * density), style = Stroke(1.2.dp.toPx())
                                )
                            }
                        }
                    }
                }

                // Liseré brillant du bord droit, au sommet de la goutte : le seul trait, et il suit le contour.
                val edge = Path().apply {
                    moveTo(edgeX, 0f)
                    if (ready) dome()
                    lineTo(edgeX, size.height)
                }
                drawPath(
                    edge,
                    Brush.radialGradient(
                        // La couleur ne se concentre qu'au sommet de la goutte ; ailleurs, le bord est neutre et à peine visible.
                        0f to peak.copy(alpha = 0.90f), 0.30f to tint.copy(alpha = 0.40f), 0.60f to Color.White.copy(alpha = 0.10f), 1f to Color.White.copy(alpha = 0.06f),
                        center = Offset(edgeX + hPx, crestY), radius = 60.dp.toPx()
                    ),
                    style = Stroke(1.25.dp.toPx())
                )
            }
            .padding(start = 12.dp, end = 12.dp, top = PAD_TOP_DP.dp, bottom = 14.dp)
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
        SidebarLogoHeader(lowRam = lowRam)

        @Composable
        fun ColumnScope.row(i: Int) = NavRow(
            item = items[i],
            selected = i == activeKey,
            focused = i == focusedKey,
            highlight = i == targetKey,
            requester = requesters[i],
            up = if (i == 0) FocusRequester.Cancel else requesters.getOrNull(i - 1),
            down = requesters.getOrNull(i + 1) ?: if (hasProfileBtn) profileFocus else null,
            onPlaced = { rects[i] = it },
            onFocusState = { isFocused ->
                if (isFocused) focusedKey = i else if (focusedKey == i) focusedKey = -1
            },
            onClick = { onSelect(i) }
        )

        // Accueil
        row(0)

        // Catalogue (TV en direct, Films, Séries) : un simple espace le sépare, sans légende (légèrement compacté sur tablette 9 onglets)
        val groupGap = if (items.size > 8) 6.dp else 14.dp
        Spacer(Modifier.height(groupGap))
        row(1)
        row(2)
        row(3)

        // Univers (Enfants, Tube)
        Spacer(Modifier.height(groupGap))
        row(4)
        row(5)

        Spacer(Modifier.weight(1f))

        // Espace personnel (Favoris, Téléchargements sur tablette, Réglages), en bas
        for (i in 6 until items.size) {
            row(i)
        }

        if (viewer != null && onSwitchProfile != null) {
            Spacer(Modifier.height(6.dp))
            val profShape = RoundedCornerShape(13.dp)
            val profFocused = focusedKey == profileKey
            val profFp = rememberFocusProgress(profFocused)
            val profTint = viewerPalette(viewer.colorIdx).first
            Row(
                Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { rects[profileKey] = it.boundsInParent() }
                    .focusRequester(profileFocus)
                    .focusProperties {
                        up = requesters.lastOrNull() ?: FocusRequester.Default
                        down = FocusRequester.Cancel
                    }
                    .onFocusChanged {
                        if (it.isFocused) focusedKey = profileKey else if (focusedKey == profileKey) focusedKey = -1
                    }
                    .tvFocus(profShape, cornerRadius = 13.dp, scale = if (profFocused) 1.04f else 1f, decorate = false) { onSwitchProfile() }
                    .clip(profShape)
                    .drawBehind {
                        val fp = profFp.value
                        val cr = CornerRadius(13.dp.toPx())
                        if (fp > 0.01f) {
                            drawRoundRect(
                                Brush.horizontalGradient(
                                    listOf(
                                        Color.White.copy(alpha = 0.16f * fp),
                                        profTint.copy(alpha = 0.24f * fp)
                                    )
                                ),
                                cornerRadius = cr
                            )
                            drawRoundRect(
                                Brush.horizontalGradient(
                                    listOf(
                                        Color.White.copy(alpha = 0.88f * fp),
                                        lerp(profTint, Color.White, 0.35f).copy(alpha = 0.92f * fp)
                                    )
                                ),
                                cornerRadius = cr,
                                style = Stroke(1.35.dp.toPx())
                            )
                        } else {
                            drawRoundRect(Color(0x14FFFFFF), cornerRadius = cr)
                            drawRoundRect(Color(0x28FFFFFF), cornerRadius = cr, style = Stroke(0.6.dp.toPx()))
                        }
                    }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ViewerAvatar(viewer, size = 24.dp, cornerRadius = 7.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = viewer.name,
                    color = if (profFocused) Color.White else SX.Text2,
                    fontSize = 11.5.sp,
                    fontWeight = if (profFocused) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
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
                    listOf(SX.SideTop.copy(alpha = 0.96f), SX.BgTop.copy(alpha = 0.88f))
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
            StreamXLogoIcon(Modifier.size(26.dp))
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
    val th = navThemeOf(type)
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
            .background(if (active) th.c1.copy(alpha = 0.28f) else Color(0x14FFFFFF))
            .border(
                width = if (active) 1.dp else 0.6.dp,
                color = if (active) th.ring.copy(alpha = 0.75f) else Color(0x24FFFFFF),
                shape = shape
            ),
        contentAlignment = Alignment.Center
    ) {
        SidebarNavIcon(
            type = type,
            active = active,
            tint = if (active) th.ring else Color(0xFFDCE2F7),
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
                    listOf(SX.SideTop.copy(alpha = 0.96f), SX.BgBottom.copy(alpha = 0.99f))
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
                    val th = navThemeOf(type)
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
                                .background(if (isSel) th.c1.copy(alpha = 0.28f) else Color.Transparent)
                                .border(
                                    width = if (isSel) 0.9.dp else 0.dp,
                                    color = if (isSel) th.ring.copy(alpha = 0.65f) else Color.Transparent,
                                    shape = RoundedCornerShape(50)
                                )
                                .padding(horizontal = 14.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            SidebarNavIcon(
                                type = type,
                                active = isSel,
                                tint = if (isSel) th.ring else SX.Muted,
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

/** En-tête du logo en haut à gauche, habillé d'un petit bonnet de Noël et de flocons scintillants pendant les fêtes. */
@Composable
private fun SidebarLogoHeader(lowRam: Boolean) {
    val xmas = remember { isChristmasSeason() }

    Box(Modifier.fillMaxWidth().padding(start = 6.dp, bottom = 12.dp)) {
        if (xmas) {
            // Halo hivernal discret + petits flocons / étoiles statiques autour du logo (0 animation continue = 0 charge GPU)
            Canvas(Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height
                if (!lowRam) {
                    drawCircle(
                        Brush.radialGradient(
                            listOf(Color(0x28FDE68A), Color(0x1438BDF8), Color.Transparent),
                            center = Offset(w * 0.22f, h * 0.45f),
                            radius = h * 1.45f
                        ),
                        radius = h * 1.45f,
                        center = Offset(w * 0.22f, h * 0.45f)
                    )
                }
                val stars = listOf(
                    Triple(Offset(w * 0.86f, h * 0.10f), 3.0.dp.toPx(), 0.86f to true),
                    Triple(Offset(w * 0.96f, h * 0.68f), 2.2.dp.toPx(), 0.72f to false),
                    Triple(Offset(w * 0.56f, h * 0.02f), 2.1.dp.toPx(), 0.68f to false),
                    Triple(Offset(w * 0.34f, h * 0.92f), 1.8.dp.toPx(), 0.80f to true),
                    Triple(Offset(w * 0.72f, h * 0.88f), 1.7.dp.toPx(), 0.64f to false)
                )
                for ((pos, r, meta) in stars) {
                    val (alpha, gold) = meta
                    val col = (if (gold) Color(0xFFFDE68A) else Color(0xFFE0F2FE)).copy(alpha = alpha)
                    drawLine(col, Offset(pos.x - r, pos.y), Offset(pos.x + r, pos.y), strokeWidth = 1.0.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(col, Offset(pos.x, pos.y - r), Offset(pos.x, pos.y + r), strokeWidth = 1.0.dp.toPx(), cap = StrokeCap.Round)
                    val d = r * 0.55f
                    drawLine(col.copy(alpha = alpha * 0.75f), Offset(pos.x - d, pos.y - d), Offset(pos.x + d, pos.y + d), strokeWidth = 0.75.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(col.copy(alpha = alpha * 0.75f), Offset(pos.x - d, pos.y + d), Offset(pos.x + d, pos.y - d), strokeWidth = 0.75.dp.toPx(), cap = StrokeCap.Round)
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(26.dp)) {
                StreamXLogoIcon(Modifier.size(26.dp))
                if (xmas) {
                    // Petit bonnet de Père Noël ajusté exactement sur le contour supérieur du cercle (sans déborder sur les côtés)
                    Canvas(Modifier.size(26.dp)) {
                        val s = size.width
                        // Cône rouge du bonnet, posé juste dans la largeur du cercle
                        val hat = Path().apply {
                            moveTo(s * 0.17f, s * 0.20f)
                            quadraticTo(s * 0.42f, -s * 0.28f, s * 0.74f, -s * 0.12f)
                            quadraticTo(s * 0.86f, -s * 0.05f, s * 0.86f, s * 0.07f)
                            quadraticTo(s * 0.78f, s * 0.08f, s * 0.82f, s * 0.20f)
                            close()
                        }
                        drawPath(
                            hat,
                            Brush.linearGradient(
                                listOf(Color(0xFFEF4444), Color(0xFFB91C1C)),
                                start = Offset(s * 0.30f, -s * 0.22f),
                                end = Offset(s * 0.80f, s * 0.20f)
                            )
                        )
                        // Revers blanc neige doux épousant exactement l'arc supérieur du logo
                        val brim = Path().apply {
                            moveTo(s * 0.17f, s * 0.20f)
                            quadraticTo(s * 0.50f, s * 0.09f, s * 0.83f, s * 0.20f)
                        }
                        drawPath(
                            brim,
                            color = Color(0xFFF8FAFC),
                            style = Stroke(width = s * 0.13f, cap = StrokeCap.Round)
                        )
                        // Pompon blanc posé contre le bord droit du bonnet
                        drawCircle(
                            color = Color(0xFFF8FAFC),
                            radius = s * 0.095f,
                            center = Offset(s * 0.87f, s * 0.07f)
                        )
                    }
                }
            }
            Spacer(Modifier.width(9.dp))
            androidx.compose.foundation.Image(painterResource(R.drawable.wordmark), contentDescription = "StreamX", modifier = Modifier.height(18.dp))
        }
    }
}

@Composable
private fun NavRow(
    item: NavItem,
    selected: Boolean,
    focused: Boolean,
    highlight: Boolean,
    requester: FocusRequester,
    up: FocusRequester? = null,
    down: FocusRequester? = null,
    onPlaced: (Rect) -> Unit,
    onFocusState: (Boolean) -> Unit,
    onClick: () -> Unit
) {
    val hasUpdateBadge = item.type == NavIconType.SETTINGS && UpdateState.info != null
    val shape = RoundedCornerShape(13.dp)
    val tile = RoundedCornerShape(9.dp)
    val theme = remember(item.type) { navThemeOf(item.type) }
    val tint = theme.c1
    val fpState = rememberFocusProgress(focused)
    // L'icône se soulève et rayonne dans le verre liquide ; au focus clavier, un halo vitré + liseré lumineux encadrent la ligne (sans carré blanc opaque).
    val liftState = animateFloatAsState(if (highlight) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = 300f), label = "iconLift")

    val rowLabel = stringResource(item.label)
    val rowSelected = selected

    val rowTextColor = when {
        focused -> Color.White
        highlight -> Color(0xEDFFFFFF)
        selected -> theme.ring
        else -> Color(0xFFBFC6DF)
    }
    val rowIconTint = when {
        focused || highlight -> Color.White
        selected -> theme.ring
        else -> Color(0xFFA9B0CC)
    }

    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 1.5.dp)
            .onGloballyPositioned { onPlaced(it.boundsInParent()) }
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
            .tvFocus(shape = shape, cornerRadius = 13.dp, scale = if (focused) 1.04f else 1f, decorate = false, onClick = onClick)
            .clip(shape)
            .drawBehind {
                val fp = fpState.value
                val cr = CornerRadius(13.dp.toPx())
                if (fp > 0.01f) {
                    drawRoundRect(
                        Brush.horizontalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.16f * fp),
                                theme.c1.copy(alpha = 0.24f * fp)
                            )
                        ),
                        cornerRadius = cr
                    )
                    drawRoundRect(
                        Brush.horizontalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.88f * fp),
                                theme.ring.copy(alpha = 0.90f * fp)
                            )
                        ),
                        cornerRadius = cr,
                        style = Stroke(1.4.dp.toPx())
                    )
                } else if (selected && !highlight) {
                    drawRoundRect(
                        Brush.horizontalGradient(listOf(theme.c1.copy(alpha = 0.14f), theme.c1.copy(alpha = 0.05f))),
                        cornerRadius = cr
                    )
                }
            }
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(27.dp)
                .graphicsLayer {
                    val lift = liftState.value
                    translationX = 3.dp.toPx() * lift
                    val s = 1f + 0.08f * lift
                    scaleX = s; scaleY = s
                }
                .drawBehind {
                    val lift = liftState.value
                    if (lift > 0.02f) {
                        drawCircle(
                            Brush.radialGradient(listOf(tint.copy(alpha = 0.55f * lift), Color.Transparent), radius = size.maxDimension * 0.95f),
                            radius = size.maxDimension * 0.95f
                        )
                    }
                }
        ) {
            Box(
                Modifier.matchParentSize().then(if (highlight) Modifier.glass(tile, 1.0f) else Modifier),
                contentAlignment = Alignment.Center
            ) {
                SidebarNavIcon(item.type, highlight || selected, rowIconTint, Modifier.size(18.dp))
            }
            if (hasUpdateBadge) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFF59E0B))
                )
            }
        }
        Spacer(Modifier.width(9.dp))
        Text(
            stringResource(item.label),
            color = rowTextColor,
            fontSize = 12.5.sp,
            fontWeight = if (focused || highlight || selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}
