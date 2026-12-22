package eu.streamx.app

import org.json.JSONObject

/** Passages repérés dans un épisode : intro et résumé à passer, début du générique de fin (en millisecondes). */
internal class Segments(val intro: LongRange?, val recap: LongRange?, val creditsAt: Long?) {
    /** Passage en cours à cet instant ; on n'en propose plus le saut dans ses 3 dernières secondes. */
    fun at(pos: Long): LongRange? = listOfNotNull(recap, intro).firstOrNull { pos >= it.first && pos < it.last - 3_000 }
}

/** Réponse de TheIntroDB ; les valeurs incohérentes sont ignorées (un mauvais saut vaut moins que pas de saut). */
internal fun parseSegments(o: JSONObject): Segments {
    fun first(k: String): JSONObject? = o.optJSONArray(k)?.optJSONObject(0)
    fun range(k: String): LongRange? {
        val s = first(k) ?: return null
        val a = s.optLong("start_ms", 0L).coerceAtLeast(0L)
        val b = s.optLong("end_ms", 0L)
        return if (b - a in 8_000L..300_000L) a..b else null
    }
    val credits = first("credits")?.optLong("start_ms", 0L)?.takeIf { it > 0L }
    return Segments(range("intro"), range("recap"), credits)
}

/** Moment où proposer l'épisode suivant : au générique de fin s'il est connu et plausible, sinon 40 secondes avant la fin. */
internal fun nextEpisodeFrom(durationMs: Long, creditsAt: Long?): Long =
    creditsAt?.takeIf { it > durationMs * 0.8 && it < durationMs - 10_000 } ?: (durationMs - 40_000)

internal val watchEpisodeRe = Regex("^(.*?)\\s*·\\s*S(\\d+)\\s*E(\\d+).*$")
