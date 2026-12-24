package eu.streamx.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

/**
 * Temps passé sur chaque chaîne, jour par jour et par profil, gardé 30 jours : « Mes chaînes les plus regardées ».
 * Rien ne quitte l'appareil et aucune adresse n'est enregistrée (elles peuvent contenir les identifiants de l'abonnement).
 */
object LiveStats {
    private const val PREFS = "streamx_livestats"
    private const val DAY_MS = 86_400_000L
    const val KEEP_DAYS = 30
    private const val MAX_CHANNELS = 80
    /** En dessous, la chaîne a seulement été survolée en zappant. */
    private const val MIN_TOTAL_SEC = 180

    var version by mutableIntStateOf(0)
        private set

    private val livePathRe = Regex("/live/[^/]+/[^/]+/([A-Za-z0-9_-]+)\\.[A-Za-z0-9]+$")

    /** Identifiant stable d'une chaîne, depuis son numéro ou son adresse : le même sur un serveur miroir, sans identifiants. */
    fun key(idOrUrl: String): String {
        if ("://" !in idOrUrl) return idOrUrl
        livePathRe.find(idOrUrl)?.let { return it.groupValues[1] }
        return "h" + Integer.toHexString(idOrUrl.substringAfter("://").substringAfter('/').hashCode())
    }

    private fun sp(c: Context) = c.getSharedPreferences(Profile.prefs(PREFS), Context.MODE_PRIVATE)
    private fun today() = System.currentTimeMillis() / DAY_MS

    private fun read(c: Context): Map<String, Map<Long, Int>> = runCatching {
        val o = JSONObject(sp(c).getString("days", "{}") ?: "{}")
        o.keys().asSequence().associateWith { k ->
            val d = o.getJSONObject(k)
            d.keys().asSequence().associate { it.toLong() to d.getInt(it) }
        }
    }.getOrDefault(emptyMap())

    @Synchronized
    fun add(c: Context, key: String, seconds: Int) {
        if (key.isBlank() || seconds <= 0) return
        val next = plus(read(c), key, today(), seconds)
        val o = JSONObject()
        next.forEach { (k, d) -> o.put(k, JSONObject().also { j -> d.forEach { (day, s) -> j.put(day.toString(), s) } }) }
        sp(c).edit().putString("days", o.toString()).apply()
        version++
    }

    /** Chaînes les plus regardées ces 30 derniers jours, de la plus regardée à la moins regardée. */
    @Synchronized
    fun top(c: Context): List<String> = rank(read(c), today())

    @Synchronized
    fun clear(c: Context) {
        sp(c).edit().clear().apply()
        version++
    }

    internal fun plus(all: Map<String, Map<Long, Int>>, key: String, day: Long, seconds: Int): Map<String, Map<Long, Int>> {
        val out = LinkedHashMap<String, Map<Long, Int>>()
        for ((k, d) in all) {
            val kept = d.filterKeys { day - it < KEEP_DAYS }
            if (kept.isNotEmpty()) out[k] = kept
        }
        val mine = out[key].orEmpty()
        out[key] = mine + (day to (mine[day] ?: 0) + seconds)
        if (out.size <= MAX_CHANNELS) return out
        // On garde les chaînes vues le plus récemment (dont celle qu'on vient d'ajouter).
        return out.entries.sortedByDescending { it.value.keys.max() }.take(MAX_CHANNELS).associate { it.key to it.value }
    }

    internal fun rank(all: Map<String, Map<Long, Int>>, day: Long): List<String> =
        all.mapValues { (_, d) -> d.filterKeys { day - it < KEEP_DAYS }.values.sum() }
            .filterValues { it >= MIN_TOTAL_SEC }.entries.sortedByDescending { it.value }.map { it.key }
}
