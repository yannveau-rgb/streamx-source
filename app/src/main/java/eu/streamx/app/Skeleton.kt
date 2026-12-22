package eu.streamx.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Cartes fantômes de chargement (même taille que les vraies) avec un léger reflet animé.
 * En mode allégé (`LocalLowRamMode`) : fantômes statiques, aucune animation.
 */

/** Phase du reflet entre 0 et 1 (partagée par toutes les cartes d'une rangée) ; -1 = pas d'animation (mode allégé). */
@Composable
fun rememberShimmerPhase(): State<Float> {
    if (LocalLowRamMode.current) return remember { mutableStateOf(-1f) }
    val t = rememberInfiniteTransition(label = "sx_shimmer")
    return t.animateFloat(0f, 1f, infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart), label = "sx_shimmer_phase")
}

/** Un rectangle fantôme. La phase n'est lue qu'au dessin : aucune recomposition pendant l'animation. */
@Composable
fun SkeletonBox(
    modifier: Modifier,
    phase: State<Float> = rememberShimmerPhase(),
    shape: Shape = RoundedCornerShape(SX.RCard),
    bordered: Boolean = true
) {
    Box(
        modifier
            .clip(shape)
            .background(SX.Placeholder)
            .then(if (bordered) Modifier.border(1.dp, Color(0x14FFFFFF), shape) else Modifier)
            .drawWithContent {
                drawContent()
                val p = phase.value
                if (p >= 0f) {
                    val w = size.width.coerceAtLeast(1f)
                    val x = -w * 0.6f + p * w * 2.2f
                    drawRect(
                        Brush.linearGradient(
                            listOf(Color.Transparent, Color(0x1FFFFFFF), Color.Transparent),
                            start = Offset(x, 0f), end = Offset(x + w * 0.6f, size.height * 0.25f)
                        )
                    )
                }
            }
    )
}

/** Rangée de fausses affiches (119 × 178 dp, comme `ItemCard`). `startPadding` : retrait gauche de la rangée. */
@Composable
fun SkeletonPosterRow(modifier: Modifier = Modifier, startPadding: Dp = 0.dp, count: Int = 9, a11yLabel: String? = null) {
    val phase = rememberShimmerPhase()
    Box(
        modifier
            .fillMaxWidth()
            .clipToBounds()
            .then(if (a11yLabel != null) Modifier.semantics { contentDescription = a11yLabel } else Modifier)
    ) {
        Row(
            Modifier.wrapContentWidth(Alignment.Start, unbounded = true).padding(start = startPadding, top = 10.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            repeat(count) { SkeletonBox(Modifier.width(119.dp).height(178.dp), phase) }
        }
    }
}

/** Fausses lignes de liste (catégories, épisodes) : `rowHeight` ≈ hauteur de la vraie ligne. */
@Composable
fun SkeletonListRows(modifier: Modifier = Modifier, count: Int = 6, rowHeight: Dp = 44.dp, a11yLabel: String? = null) {
    val phase = rememberShimmerPhase()
    Column(
        modifier.then(if (a11yLabel != null) Modifier.semantics { contentDescription = a11yLabel } else Modifier),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        repeat(count) { SkeletonBox(Modifier.fillMaxWidth().height(rowHeight), phase, RoundedCornerShape(SX.RTile), bordered = false) }
    }
}

/** Fausses lignes de texte (bandeau d'accueil pendant le chargement). */
@Composable
fun SkeletonTextLines(modifier: Modifier = Modifier, a11yLabel: String? = null) {
    val phase = rememberShimmerPhase()
    Column(
        modifier.then(if (a11yLabel != null) Modifier.semantics { contentDescription = a11yLabel } else Modifier),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val s = RoundedCornerShape(50)
        SkeletonBox(Modifier.width(70.dp).height(16.dp), phase, s, bordered = false)
        SkeletonBox(Modifier.width(260.dp).height(26.dp), phase, s, bordered = false)
        SkeletonBox(Modifier.width(120.dp).height(12.dp), phase, s, bordered = false)
    }
}

/** Texte accessible « Chargement… » des squelettes (réutilise les ressources existantes). */
@Composable
fun skeletonLabel(catalog: Boolean = false): String = stringResource(if (catalog) R.string.catalog_loading else R.string.cat_loading)

/** Changement de rubrique, recherche ou retour d'une fiche : fondu et léger glissement vers le haut. Sans effet sur le focus ; coupé en mode allégé. */
@Composable
fun Modifier.pageEnter(key: Any): Modifier {
    if (LocalLowRamMode.current) return this
    val progress = remember(key) { Animatable(0f) }
    LaunchedEffect(key) { progress.animateTo(1f, tween(220, easing = FastOutSlowInEasing)) }
    return this.graphicsLayer {
        alpha = progress.value
        // Sans calque intermédiaire : le halo de la page, qui déborde sous le menu, n'est pas coupé pendant le fondu.
        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
        translationY = 14.dp.toPx() * (1f - progress.value)
    }
}

/**
 * Apparition douce d'une fiche (Film ou Série) : fondu + très léger zoom arrière (~260 ms).
 * Aucune restructuration de MainActivity (pas de SharedTransitionLayout). Coupée en mode allégé. Ne touche pas au focus.
 */
@Composable
fun Modifier.detailEnter(key: Any? = null): Modifier {
    if (LocalLowRamMode.current) return this
    val progress = remember(key) { Animatable(0f) }
    LaunchedEffect(key) { progress.animateTo(1f, tween(260, easing = FastOutSlowInEasing)) }
    return this.graphicsLayer {
        val p = progress.value
        alpha = p
        val s = 1.03f - 0.03f * p
        scaleX = s; scaleY = s
        transformOrigin = TransformOrigin(0.5f, 0.4f)
    }
}
