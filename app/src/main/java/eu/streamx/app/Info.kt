package eu.streamx.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder

/** Résumé, genres, durée et casting d'un titre, tels que les fournit l'abonnement. */
data class Info(val plot: String, val cast: String, val genre: String, val duration: String, val director: String)

object InfoCache {
    private val map = object : LinkedHashMap<String, Info>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Info>?) = size > 60
    }

    @Synchronized fun get(key: String): Info? = map[key]
    @Synchronized fun put(key: String, v: Info) { map[key] = v }
}

private fun clean(s: String?): String = s?.trim()?.takeIf { it.isNotBlank() && it != "null" && it != "N/A" } ?: ""

fun parseInfo(o: JSONObject?): Info? {
    o ?: return null
    val i = Info(
        clean(o.optString("plot").ifBlank { o.optString("description") }), clean(o.optString("cast").ifBlank { o.optString("actors") }),
        clean(o.optString("genre")), clean(o.optString("duration")), clean(o.optString("director"))
    )
    return if (i.plot.isEmpty() && i.cast.isEmpty() && i.genre.isEmpty() && i.duration.isEmpty()) null else i
}

suspend fun XtreamApi.vodInfo(a: Account, id: String): Info? {
    InfoCache.get("vod:$id")?.let { return it }
    return withContext(Dispatchers.IO) {
        try {
            val text = XtreamHttp.getText(url(a, "get_vod_info") + "&vod_id=" + URLEncoder.encode(id, "UTF-8"), 30000)
            parseInfo(JSONObject(text).optJSONObject("info"))?.also { InfoCache.put("vod:$id", it) }
        } catch (e: Exception) {
            null
        }
    }
}

internal fun formatDuration(raw: String): String {
    val s = raw.trim()
    if (s.isEmpty()) return ""
    val parts = s.split(":").mapNotNull { it.trim().toIntOrNull() }
    val totalMin = when (parts.size) {
        3 -> parts[0] * 60 + parts[1] + (if (parts[2] >= 30) 1 else 0)
        2 -> parts[0] + (if (parts[1] >= 30) 1 else 0)
        else -> s.removeSuffix("min").trim().toIntOrNull() ?: return s
    }
    if (totalMin <= 0) return ""
    val h = totalMin / 60
    val m = totalMin % 60
    return when {
        h > 0 && m > 0 -> "${h}h %02d".format(m)
        h > 0 -> "${h}h"
        else -> "$m min"
    }
}
