package eu.streamx.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView

/**
 * Style des sous-titres (taille, fond, position), enregistré localement sur la télé.
 * Les valeurs par défaut ne changent RIEN : [apply] ne touche pas à la SubtitleView tant que rien n'est choisi,
 * donc le rendu reste celui du système (couleurs et styles intégrés aux sous-titres conservés).
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object SubtitleStyle {
    private const val PREFS = "streamx_subtitle_style"
    var version by mutableIntStateOf(0)

    const val SIZE_SMALL = "small"
    const val SIZE_NORMAL = "normal"
    const val SIZE_LARGE = "large"
    const val SIZE_XLARGE = "xlarge"

    /** "none" = style d'origine (système + styles intégrés), "shadow" = ombré, "band" = bandeau sombre. */
    const val BG_NONE = "none"
    const val BG_SHADOW = "shadow"
    const val BG_BAND = "band"

    const val POS_BOTTOM = "bottom"
    const val POS_HIGHER = "higher"

    private fun sp(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun size(c: Context): String = sp(c).getString("size", SIZE_NORMAL) ?: SIZE_NORMAL
    fun background(c: Context): String = sp(c).getString("bg", BG_NONE) ?: BG_NONE
    fun position(c: Context): String = sp(c).getString("pos", POS_BOTTOM) ?: POS_BOTTOM

    fun setSize(c: Context, v: String) { sp(c).edit().putString("size", v).apply(); version++ }
    fun setBackground(c: Context, v: String) { sp(c).edit().putString("bg", v).apply(); version++ }
    fun setPosition(c: Context, v: String) { sp(c).edit().putString("pos", v).apply(); version++ }

    /** Pour le transfert entre télés. */
    fun export(c: Context): Triple<String, String, String> = Triple(size(c), background(c), position(c))

    fun import(c: Context, size: String, bg: String, pos: String) {
        if (size in setOf(SIZE_SMALL, SIZE_NORMAL, SIZE_LARGE, SIZE_XLARGE)) setSize(c, size)
        if (bg in setOf(BG_NONE, BG_SHADOW, BG_BAND)) setBackground(c, bg)
        if (pos in setOf(POS_BOTTOM, POS_HIGHER)) setPosition(c, pos)
    }

    fun apply(c: Context, pv: androidx.media3.ui.PlayerView): Unit = apply(pv.subtitleView, size(c), background(c), position(c))

    /** Applique le style. Chaque réglage resté à sa valeur par défaut laisse la SubtitleView telle que Media3 la configure. */
    fun apply(v: SubtitleView?, size: String, bg: String, pos: String) {
        if (v == null) return
        // Taille : fraction de la hauteur de la vue (0,0533 = valeur par défaut de Media3).
        val frac = when (size) {
            SIZE_SMALL -> 0.042f
            SIZE_LARGE -> 0.068f
            SIZE_XLARGE -> 0.086f
            else -> -1f
        }
        if (frac > 0f) {
            v.setApplyEmbeddedFontSizes(false)
            v.setFractionalTextSize(frac)
        } else {
            v.setApplyEmbeddedFontSizes(true)
            v.setUserDefaultTextSize()
        }
        // Fond : « Aucun » garde le style du système ET les couleurs intégrées aux sous-titres.
        when (bg) {
            BG_SHADOW -> {
                v.setApplyEmbeddedStyles(false)
                v.setStyle(
                    CaptionStyleCompat(
                        Color.WHITE, Color.TRANSPARENT, Color.TRANSPARENT,
                        CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW, Color.BLACK, Typeface.DEFAULT_BOLD
                    )
                )
            }
            BG_BAND -> {
                v.setApplyEmbeddedStyles(false)
                v.setStyle(
                    CaptionStyleCompat(
                        Color.WHITE, 0xCC000000.toInt(), Color.TRANSPARENT,
                        CaptionStyleCompat.EDGE_TYPE_NONE, Color.BLACK, Typeface.DEFAULT
                    )
                )
            }
            else -> {
                v.setApplyEmbeddedStyles(true)
                v.setUserDefaultStyle()
            }
        }
        v.setBottomPaddingFraction(if (pos == POS_HIGHER) 0.17f else SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION)
    }
}
