package eu.streamx.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Size
import coil3.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Numéros de chaîne TNT pour le zapping au pavé numérique. Les cartes de « TV en direct » affichent ces numéros
 * (FrenchChannelSpec dans LiveTv.kt, privé) mais ils ne sont pas transmis au lecteur : on les retrouve ici par le nom nettoyé
 * (égalité stricte, sans accents ni espaces), sauf si l'appelant a renseigné [ZapItem.num].
 */
object LiveNumbers {
    private val table: Map<String, Int> = listOf(
        1 to "TF1", 2 to "France 2", 3 to "France 3", 4 to "Canal+", 5 to "France 5", 6 to "M6", 7 to "Arte", 8 to "C8",
        9 to "W9", 10 to "TMC", 11 to "TFX", 12 to "NRJ 12", 13 to "LCP", 14 to "France 4", 15 to "BFM TV", 16 to "CNews",
        17 to "CStar", 18 to "Gulli", 20 to "TF1 Séries Films", 21 to "L'Équipe", 22 to "6ter", 23 to "RMC Story",
        24 to "RMC Découverte", 25 to "Chérie 25", 26 to "LCI", 27 to "franceinfo", 28 to "Canal+ Cinéma",
        29 to "Canal+ Grand Écran", 30 to "Canal+ Sport", 31 to "Canal+ Foot", 32 to "beIN Sports 1", 33 to "RMC Sport 1",
        34 to "Eurosport 1", 35 to "Paris Première", 36 to "Téva", 37 to "RTL9"
    ).associate { (n, name) -> key(name) to n }

    private fun key(s: String): String = normalize(s).filter { it.isLetterOrDigit() }

    /** Numéro TNT de la chaîne, ou 0 si elle n'en a pas. */
    fun of(z: ZapItem): Int = if (z.num > 0) z.num else table[key(z.title)] ?: 0

    /** Numéro à afficher : TNT, sinon la position (1, 2, 3…) uniquement si aucune chaîne de la liste n'a de numéro TNT ; 0 = rien. */
    fun display(list: List<ZapItem>, i: Int): Int {
        val n = of(list[i])
        if (n > 0) return n
        return if (list.none { of(it) > 0 }) i + 1 else 0
    }

    /** Indice de la chaîne à joindre pour le numéro saisi : numéro TNT, sinon position (comme avant) ; -1 si rien. */
    fun target(list: List<ZapItem>, n: Int): Int {
        if (n <= 0) return -1
        val i = list.indexOfFirst { of(it) == n }
        return if (i >= 0) i else if (n in 1..list.size) n - 1 else -1
    }
}

private const val PANEL_BG = 0xE60B0D19.toInt()
private const val DARK_INK = 0xFF0B0D19.toInt()
private const val TEAL = 0xFF3DE0C5.toInt()
private const val TEAL_DARK = 0xFF0B6B5C.toInt()

/**
 * Mini-guide des chaînes par-dessus le direct (côté gauche, environ un tiers de l'écran). L'image continue derrière.
 * Télécommande : Haut/Bas parcourent, OK zappe et ferme, Retour / Gauche / Droite ferment (voir [handleKey]).
 * Toucher : une ligne zappe, toucher en dehors du panneau ferme. Même style de focus que les commandes du lecteur
 * (pastille blanche à texte sombre) ; la chaîne en cours est teintée turquoise (jamais de rouge).
 */
class LiveGuideOverlay(
    private val ctx: Context,
    private val channels: () -> List<ZapItem>,
    private val currentIdx: () -> Int,
    private val previousIdx: () -> Int,
    private val onPick: (Int) -> Unit,
    private val onClose: () -> Unit,
) : FrameLayout(ctx) {

    private class Row(
        val chIdx: Int,
        val isPrev: Boolean,
        val isCurrent: Boolean,
        val zap: ZapItem,
        val number: Int,
        val view: LinearLayout,
        val num: TextView,
        val logo: ImageView,
        val name: TextView,
        val prog: TextView,
        val mark: TextView,
    ) {
        var loaded = false
        var program: String? = null
    }

    val isOpen: Boolean get() = visibility == View.VISIBLE

    private val d = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private val isTouch = detectFormFactor(ctx) != FormFactor.TV
    private val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(ctx)
    private val rows = ArrayList<Row>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var account: Account? = null

    init {
        visibility = View.GONE
        isClickable = true
        setOnClickListener { onClose() }
        val sw = ctx.resources.displayMetrics.widthPixels
        val pw = if (isTouch) minOf((sw * 0.8f).toInt(), dp(420)) else maxOf(sw / 3, dp(380))
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(PANEL_BG)
            isClickable = true // le toucher dans le panneau ne ferme pas
            contentDescription = ctx.getString(R.string.live_guide_panel_a11y)
        }
        panel.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.live_guide_button)
            setTextColor(0xFFBDBDBD.toInt())
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(28), dp(26), dp(20), dp(10))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        list.setPadding(dp(12), dp(4), dp(12), dp(24))
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(panel, LayoutParams(pw, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START))
    }

    private fun applyColors(r: Row) {
        val f = r.view.isFocused
        r.num.setTextColor(if (f) DARK_INK else if (r.isCurrent) TEAL else 0xFFE8E8E8.toInt())
        r.name.setTextColor(if (f) DARK_INK else Color.WHITE)
        r.prog.setTextColor(if (f) 0xFF4A4A4A.toInt() else 0xFFBDBDBD.toInt())
        r.mark.setTextColor(if (f) TEAL_DARK else TEAL)
    }

    private fun describe(r: Row) {
        val title = r.zap.title
        r.view.contentDescription = when {
            r.isPrev -> ctx.getString(R.string.live_guide_previous_a11y, title)
            else -> {
                val n = if (r.number > 0) r.number else r.chIdx + 1
                val base = if (r.program != null) ctx.getString(R.string.live_guide_item_now, n, title, r.program)
                else ctx.getString(R.string.live_guide_item, n, title)
                if (r.isCurrent) base + ", " + ctx.getString(R.string.live_guide_current) else base
            }
        }
    }

    private fun buildRow(chIdx: Int, z: ZapItem, number: Int, isPrev: Boolean, isCurrent: Boolean): Row {
        val num = TextView(ctx).apply {
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            text = if (isPrev) "←" else if (number > 0) number.toString() else ""
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val logo = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val name = TextView(ctx).apply {
            text = if (isPrev) ctx.getString(R.string.live_guide_previous) else z.title
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val prog = TextView(ctx).apply {
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            if (isPrev) { text = z.title; visibility = View.VISIBLE }
        }
        val mark = TextView(ctx).apply {
            text = "●"
            textSize = 12f
            visibility = if (isCurrent) View.VISIBLE else View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(name)
            addView(prog)
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(if (isTouch) 56 else 60)
            setPadding(dp(10), dp(6), dp(14), dp(6))
            isFocusable = true
            isClickable = true
            isSelected = isCurrent
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(14).toFloat() })
                addState(intArrayOf(android.R.attr.state_selected), GradientDrawable().apply { setColor(0x2E3DE0C5); cornerRadius = dp(14).toFloat() })
                addState(intArrayOf(), GradientDrawable().apply { setColor(0x00000000) })
            }
            addView(num, LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(logo, LinearLayout.LayoutParams(dp(52), dp(34)).apply { setMargins(dp(6), 0, dp(14), 0) })
            addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(mark, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(8), 0, 0, 0) })
        }
        val r = Row(chIdx, isPrev, isCurrent, z, number, row, num, logo, name, prog, mark)
        applyColors(r)
        describe(r)
        row.setOnClickListener { pick(r) }
        row.setOnFocusChangeListener { _, f ->
            applyColors(r)
            if (f) ensureLoadedAround(rows.indexOf(r))
        }
        return r
    }

    private fun pick(r: Row) {
        onPick(if (r.isPrev) previousIdx() else r.chIdx)
    }

    /** Charge le logo et le programme en cours des lignes proches de celle qui a le focus (pas des 300 chaînes d'un coup). */
    private fun ensureLoadedAround(pos: Int) {
        if (pos < 0) return
        for (i in (pos - 4).coerceAtLeast(0)..(pos + 8).coerceAtMost(rows.size - 1)) load(rows[i])
    }

    private fun load(r: Row) {
        if (r.loaded) return
        r.loaded = true
        val logoUrl = sanitizeImageUrl(ChannelLogos.logo(r.zap.title, null))
        if (logoUrl != null) {
            val app = ctx.applicationContext
            scope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    runCatching {
                        val req = ImageRequest.Builder(app).data(logoUrl).size(Size(160, 100)).allowHardware(false).build()
                        SingletonImageLoader.get(app).execute(req).image?.toBitmap()
                    }.getOrNull()
                }
                if (bmp != null) r.logo.setImageBitmap(bmp)
            }
        }
        val acc = account
        if (acc != null && !acc.isM3u && !r.isPrev) {
            val id = r.zap.url.substringAfterLast('/').substringBefore('.')
            scope.launch {
                val e = withContext(Dispatchers.IO) { runCatching { EpgNow.current(acc, id) }.getOrNull() }
                if (e != null) {
                    r.program = e.title
                    r.prog.text = e.title
                    r.prog.visibility = View.VISIBLE
                    describe(r)
                }
            }
        }
    }

    /** Ouvre le guide : liste reconstruite depuis la liste de zapping courante, focus sur la chaîne en cours. */
    fun open() {
        val chs = channels()
        if (chs.size < 2) return
        val cur = currentIdx()
        val prev = previousIdx()
        list.removeAllViews()
        rows.clear()
        account = AccountStore.load(ctx)
        val anyTnt = chs.any { LiveNumbers.of(it) > 0 }
        fun numOf(i: Int): Int { val n = LiveNumbers.of(chs[i]); return if (n > 0) n else if (anyTnt) 0 else i + 1 }
        if (prev in chs.indices && prev != cur) rows.add(buildRow(prev, chs[prev], 0, isPrev = true, isCurrent = false))
        chs.forEachIndexed { i, z -> rows.add(buildRow(i, z, numOf(i), isPrev = false, isCurrent = i == cur)) }
        val lp = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(2), 0, dp(2)) } }
        rows.forEach { list.addView(it.view, lp()) }
        visibility = View.VISIBLE
        val target = rows.firstOrNull { !it.isPrev && it.chIdx == cur } ?: rows.first()
        ensureLoadedAround(rows.indexOf(target))
        target.view.requestFocus()
        scroll.post { scroll.scrollTo(0, (target.view.top - scroll.height / 3).coerceAtLeast(0)) }
    }

    fun close() {
        if (!isOpen) return
        visibility = View.GONE
        list.removeAllViews()
        rows.clear()
    }

    private fun focusedPos(): Int = rows.indexOfFirst { it.view.isFocused }

    private fun move(delta: Int) {
        if (rows.isEmpty()) return
        val cur = focusedPos()
        val next = if (cur < 0) 0 else (cur + delta).coerceIn(0, rows.size - 1)
        rows[next].view.requestFocus()
    }

    /**
     * Touches télécommande quand le guide est ouvert. Retourne false pour les touches ignorées (le lecteur ne doit alors
     * rien faire non plus : voir PlayerActivity.dispatchKeyEvent).
     */
    fun handleKey(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        when (e.keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_TV -> { if (down && e.repeatCount == 0) onClose(); return true }
            KeyEvent.KEYCODE_DPAD_UP -> { if (down) move(-1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) move(1); return true }
            KeyEvent.KEYCODE_CHANNEL_UP -> { if (down) move(1); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN -> { if (down) move(-1); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (down && e.repeatCount == 0) rows.getOrNull(focusedPos())?.view?.performClick()
                return true
            }
        }
        return false
    }

    override fun onDetachedFromWindow() {
        scope.cancel()
        super.onDetachedFromWindow()
    }
}
