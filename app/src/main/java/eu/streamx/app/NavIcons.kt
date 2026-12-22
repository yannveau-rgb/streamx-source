package eu.streamx.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Icônes du menu : trait fin et régulier au repos, dessin plein pour la rubrique active (les détails y sont découpés).
 * Tracés dérivés de Lucide (licence ISC, voir licenses/lucide.txt). La couleur vient de `Icon(tint = …)`.
 */
object NavIcons {
    /** `fill` : silhouette pleine, trous compris (règle pair-impair) ; `keep` : traits encore visibles autour de la silhouette pleine. */
    private class Shape(val strokes: List<String>, val fill: String, val keep: List<String> = emptyList())

    private fun dot(cx: Float, cy: Float, r: Float) = "M${cx - r} ${cy}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"
    private fun box(x: Float, y: Float, w: Float, h: Float, r: Float) =
        "M${x + r} ${y}h${w - 2 * r}a$r $r 0 0 1 $r ${r}v${h - 2 * r}a$r $r 0 0 1 ${-r} ${r}h${-(w - 2 * r)}a$r $r 0 0 1 ${-r} ${-r}v${-(h - 2 * r)}a$r $r 0 0 1 $r ${-r}z"

    private const val HOUSE = "M3 10.2a2 2 0 0 1 .71-1.53l7-6a2 2 0 0 1 2.58 0l7 6A2 2 0 0 1 21 10.2V19a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"
    private const val HEART = "M19 14c1.49-1.46 3-3.21 3-5.5A5.5 5.5 0 0 0 16.5 3c-1.76 0-3 .5-4.5 2-1.5-1.5-2.74-2-4.5-2A5.5 5.5 0 0 0 2 8.5c0 2.3 1.5 4.05 3 5.5l7 7z"
    private const val LAYER = "M12.83 2.18a2 2 0 0 0-1.66 0L2.6 6.08a1 1 0 0 0 0 1.83l8.58 3.91a2 2 0 0 0 1.66 0l8.58-3.9a1 1 0 0 0 0-1.83z"
    private const val LAYER2 = "M2 12a1 1 0 0 0 .58.91l8.6 3.91a2 2 0 0 0 1.65 0l8.58-3.9A1 1 0 0 0 22 12"
    private const val LAYER3 = "M2 17a1 1 0 0 0 .58.91l8.6 3.91a2 2 0 0 0 1.65 0l8.58-3.9A1 1 0 0 0 22 17"
    private const val PLAY = "M10 8.6a.6.6 0 0 1 .92-.5l5 3.4a.6.6 0 0 1 0 1l-5 3.4a.6.6 0 0 1-.92-.5z"
    private const val GEAR = "M12.22 2h-.44a2 2 0 0 0-2 2v.18a2 2 0 0 1-1 1.73l-.43.25a2 2 0 0 1-2 0l-.15-.08a2 2 0 0 0-2.73.73l-.22.38a2 2 0 0 0 .73 2.73l.15.1a2 2 0 0 1 1 1.72v.51a2 2 0 0 1-1 1.74l-.15.09a2 2 0 0 0-.73 2.73l.22.38a2 2 0 0 0 2.73.73l.15-.08a2 2 0 0 1 2 0l.43.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h.44a2 2 0 0 0 2-2v-.18a2 2 0 0 1 1-1.73l.43-.25a2 2 0 0 1 2 0l.15.08a2 2 0 0 0 2.73-.73l.22-.39a2 2 0 0 0-.73-2.73l-.15-.08a2 2 0 0 1-1-1.74v-.5a2 2 0 0 1 1-1.74l.15-.09a2 2 0 0 0 .73-2.73l-.22-.38a2 2 0 0 0-2.73-.73l-.15.08a2 2 0 0 1-2 0l-.43-.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2z"

    private fun shape(t: NavIconType): Shape? = when (t) {
        NavIconType.HOME -> Shape(
            listOf(HOUSE, "M9 21v-6.5a1 1 0 0 1 1-1h4a1 1 0 0 1 1 1V21"),
            HOUSE + "M9.5 21v-5.5a1 1 0 0 1 1-1h3a1 1 0 0 1 1 1V21z"
        )
        NavIconType.LIVE -> Shape(listOf(box(2f, 4f, 20f, 13f, 2.5f), "M8 21h8"), box(2f, 4f, 20f, 13f, 2.5f), listOf("M8 21h8"))
        // Pellicule.
        NavIconType.MOVIES -> Shape(
            listOf(box(3f, 3f, 18f, 18f, 3f), "M7.5 3v18M16.5 3v18M7.5 12h9M3 7.5h4.5M3 12h4.5M3 16.5h4.5M16.5 7.5H21M16.5 12H21M16.5 16.5H21"),
            box(3f, 3f, 18f, 18f, 3f) + listOf(6.2f, 10.9f, 15.6f).joinToString("") { y -> box(5f, y, 2.2f, 2.2f, 0.6f) + box(16.8f, y, 2.2f, 2.2f, 0.6f) }
        )
        NavIconType.SERIES -> Shape(listOf(LAYER, LAYER2, LAYER3), LAYER, listOf(LAYER2, LAYER3))
        NavIconType.KIDS -> Shape(
            listOf(dot(12f, 12f, 10f), "M8 14s1.5 2.2 4 2.2 4-2.2 4-2.2", "M9 9.2h.01M15 9.2h.01"),
            dot(12f, 12f, 10f) + dot(8.8f, 9.4f, 1.3f) + dot(15.2f, 9.4f, 1.3f) + "M7.6 13.6h8.8a4.4 4.4 0 0 1-8.8 0z"
        )
        NavIconType.MUSIC -> Shape(
            listOf("M9 18V5l12-2v13", dot(6f, 18f, 3f), dot(18f, 16f, 3f)),
            dot(6f, 18f, 3f) + dot(18f, 16f, 3f), listOf("M9 18V5l12-2v13")
        )
        NavIconType.TUBE -> Shape(listOf(box(2.5f, 4f, 19f, 16f, 4.5f), PLAY), box(2.5f, 4f, 19f, 16f, 4.5f) + PLAY)
        NavIconType.FAVORITES -> Shape(listOf(HEART), HEART)
        NavIconType.DOWNLOADS -> ("M12 3v12M7 10l5 5 5-5M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4").let { Shape(listOf(it), "", listOf(it)) }
        NavIconType.SETTINGS -> Shape(listOf(GEAR, dot(12f, 12f, 3f)), GEAR + dot(12f, 12f, 3.2f))
        else -> null
    }

    private val cache = HashMap<Pair<NavIconType, Boolean>, ImageVector?>()

    /** Le dessin de la rubrique ; `active` = version pleine. Renvoie null si la rubrique n'a pas d'icône dessinée. */
    @Synchronized
    fun get(type: NavIconType, active: Boolean): ImageVector? = cache.getOrPut(type to active) {
        val s = shape(type) ?: return@getOrPut null
        ImageVector.Builder("nav_$type", 24.dp, 24.dp, 24f, 24f).apply {
            if (active && s.fill.isNotEmpty()) addPath(addPathNodes(s.fill), pathFillType = PathFillType.EvenOdd, fill = SolidColor(Color.White))
            for (d in if (active) s.keep else s.strokes) addPath(
                addPathNodes(d), stroke = SolidColor(Color.White), strokeLineWidth = if (active) 2.1f else 1.8f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
            )
        }.build()
    }
}

/**
 * Tuile d'en-tête de page : la même icône que dans la barre latérale (état actif), sur le dégradé de la rubrique,
 * assombri d'un voile léger pour que le blanc reste lisible même sur le jaune (Films) ou le turquoise (Tube).
 */
@Composable
fun PageIconTile(type: NavIconType, size: Dp = 36.dp, corner: Dp = 11.dp) {
    val th = navThemeOf(type)
    Box(
        Modifier.size(size).clip(RoundedCornerShape(corner)).background(Brush.linearGradient(listOf(th.c1, th.c2))),
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.matchParentSize().background(Color(0x2E000000)))
        SidebarNavIcon(type, true, Color.White, Modifier.size(size * 0.6f))
    }
}

/** En-tête de page commun : tuile de rubrique, titre 24 sp, sous-titre 12 sp et action facultative à droite. */
@Composable
fun PageHeader(
    type: NavIconType,
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    tileSize: Dp = 36.dp,
    tileCorner: Dp = 11.dp,
    trailing: (@Composable () -> Unit)? = null
) {
    val isCompact = LocalIsCompact.current
    val actualTile = if (isCompact && tileSize == 36.dp) 32.dp else tileSize
    androidx.compose.foundation.layout.Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        PageIconTile(type, actualTile, tileCorner)
        androidx.compose.foundation.layout.Spacer(Modifier.size(if (isCompact) 10.dp else 12.dp, 0.dp))
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            androidx.compose.material3.Text(
                text = title, color = Color.White, fontSize = if (isCompact) 20.sp else 24.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                androidx.compose.material3.Text(
                    text = subtitle, color = SX.Muted, fontSize = if (isCompact) 11.sp else 12.sp, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
        }
        if (trailing != null) {
            androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp, 0.dp))
            trailing()
        }
    }
}
