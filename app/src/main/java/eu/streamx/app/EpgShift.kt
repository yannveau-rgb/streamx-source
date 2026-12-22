package eu.streamx.app

import android.content.Context
import java.util.Calendar
import java.util.TimeZone

private val clockTitleRe = Regex("(?i)\\b(?:jt|journal|le)\\s+(?:de\\s+)?(\\d{1,2})\\s*h(?:eures?)?\\s*(\\d{2})?\\b")

/**
 * Décalage du guide, déduit des journaux qui portent leur heure dans leur titre (« JT 20h », « Journal 08h00 ») :
 * certains fournisseurs envoient tous les horaires avec une ou deux heures d'erreur. Heures entières seulement (3 au plus),
 * et au moins 2 journaux qui s'accordent aux trois quarts ; null si on ne peut pas conclure.
 */
internal fun detectEpgShift(progs: List<Pair<String, Long>>): Long? {
    val cal = Calendar.getInstance(TimeZone.getTimeZone("Europe/Paris"))
    val votes = progs.mapNotNull { (title, start) ->
        val m = clockTitleRe.find(title) ?: return@mapNotNull null
        val said = (m.groupValues[1].toInt().takeIf { it in 0..23 } ?: return@mapNotNull null) * 60 + (m.groupValues[2].toIntOrNull() ?: 0)
        cal.timeInMillis = start
        var diff = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE) - said
        if (diff > 720) diff -= 1440 else if (diff < -720) diff += 1440
        val hours = Math.round(diff / 60f)
        if (kotlin.math.abs(hours) <= 3 && kotlin.math.abs(diff - hours * 60) <= 12) hours else null
    }
    val (hours, n) = votes.groupingBy { it }.eachCount().maxByOrNull { it.value } ?: return null
    return if (n >= 2 && n * 4 >= votes.size * 3) hours * 3600_000L else null
}

/** Décalage appliqué à tous les horaires du guide de l'abonnement ; appris sur TF1, France 2 et France 3, puis gardé sur l'appareil. */
object EpgShift {
    private val byOwner = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    fun owner(a: Account): Int = (a.server.substringAfter("://") + "|" + a.user).hashCode()
    @Volatile private var app: Context? = null

    /** À appeler dans chaque activité de départ (accueil, lecteur) : la valeur gardée sert dès le premier guide affiché. */
    fun init(ctx: Context) { app = ctx.applicationContext }

    private fun prefs() = app?.getSharedPreferences("epg_shift", Context.MODE_PRIVATE)

    private fun find(a: Account): Long? {
        val o = owner(a)
        byOwner[o]?.let { return it }
        val p = prefs() ?: return null
        if (!p.contains(o.toString())) return null
        return p.getLong(o.toString(), 0L).also { byOwner.putIfAbsent(o, it) }
    }

    fun of(a: Account): Long = find(a) ?: 0L
    fun known(a: Account): Boolean = find(a) != null

    /** `raw` : horaires tels que le serveur les donne. Les guides en mémoire retiennent le décalage appliqué : après un changement, ils sont relus. */
    fun learn(a: Account, streamId: String, raw: List<Pair<String, Long>>) {
        if ((LiveTntNumbers.byId[streamId] ?: 0) !in 1..3) return
        val s = detectEpgShift(raw) ?: return
        val before = find(a)
        if (before == s) return
        byOwner[owner(a)] = s
        prefs()?.edit()?.putLong(owner(a).toString(), s)?.apply()
        if (s != (before ?: 0L)) {
            android.util.Log.i("StreamX", "Guide : décalage de ${s / 60_000} min corrigé")
        }
    }
}
