package eu.streamx.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer

/**
 * Logos propres des chaînes françaises (base communautaire « tv-logos », PNG transparents).
 * Le nom de la chaîne (nettoyé) est comparé à la liste des fichiers ; sans correspondance on garde l'image du fournisseur.
 * La liste des fichiers est enregistrée sur la télé et rafraîchie toutes les deux semaines.
 */
object ChannelLogos {
    private const val BASE = "https://raw.githubusercontent.com/tv-logo/tv-logos/main/countries/france/"
    private const val LIST = "https://api.github.com/repos/tv-logo/tv-logos/contents/countries/france"
    private const val TTL_MS = 14L * 24 * 3600 * 1000

    var version by mutableIntStateOf(0)

    // nom « écrasé » (lettres et chiffres seulement) -> nom de fichier
    @Volatile private var files: Map<String, String> = emptyMap()
    private val cache = HashMap<String, String?>()
    private val diacritics = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val nonAlnum = Regex("[^a-z0-9]+")

    private fun file(c: Context) = File(c.filesDir, "channel_logos.json")

    private fun squash(s: String): String {
        val d = Normalizer.normalize(s.lowercase().replace("+", " plus "), Normalizer.Form.NFD)
        return nonAlnum.replace(diacritics.replace(d, ""), "")
    }

    private fun build(names: List<String>): Map<String, String> {
        val m = HashMap<String, String>()
        for (n in names) {
            if (!n.endsWith("-fr.png")) continue
            val base = n.removeSuffix("-fr.png")
            m.putIfAbsent(squash(base), n)
            if (base.endsWith("-french")) m.putIfAbsent(squash(base.removeSuffix("-french")), n)
        }
        return m
    }

    suspend fun ensure(c: Context) {
        val f = file(c)
        var fresh = false
        withContext(Dispatchers.IO) {
            try {
                if (f.exists()) {
                    val j = JSONObject(f.readText())
                    val arr = j.getJSONArray("f")
                    files = build(List(arr.length()) { arr.getString(it) })
                    fresh = System.currentTimeMillis() - j.optLong("ts") < TTL_MS
                }
            } catch (_: Exception) { f.delete() }
        }
        if (files.isNotEmpty()) { synchronized(cache) { cache.clear() }; version++ }
        if (fresh) return
        val names = withContext(Dispatchers.IO) {
            runCatching {
                val u = URL(LIST).openConnection() as HttpURLConnection
                u.connectTimeout = 8000
                u.readTimeout = 12000
                u.setRequestProperty("Accept", "application/vnd.github+json")
                val arr = JSONArray(u.inputStream.bufferedReader().use { it.readText() })
                List(arr.length()) { arr.getJSONObject(it).getString("name") }.filter { it.endsWith(".png") }
            }.getOrNull()
        } ?: return
        if (names.size < 20) return
        files = build(names)
        withContext(Dispatchers.IO) {
            runCatching { f.writeText(JSONObject().put("ts", System.currentTimeMillis()).put("f", JSONArray(names)).toString()) }
        }
        synchronized(cache) { cache.clear() }
        version++
    }

    private val aliases = mapOf(
        "canal" to "canalplus",
        "canalpluscinema" to "canalpluscinemas",
        "canalplusboxoffice" to "canalplusboxoffice",
        "canalplusgrandecran" to "canalplusgrandecran",
        "equipe" to "lequipe",
        "equipe21" to "lequipe",
        "equipetv" to "lequipe",
        "lequipe21" to "lequipe",
        "lequipetv" to "lequipe",
        "bfm" to "bfmtv",
        "lcp" to "lcpan",
        "publicsenat" to "lcpan",
        "franceinfo" to "franceinfo",
        "eurosport1" to "eurosport1",
        "eurosport2" to "eurosport2"
    )

    private fun lookup(m: Map<String, String>, name: String): String? {
        val k = squash(name)
        if (k.isEmpty()) return null
        m[k]?.let { return BASE + it }
        aliases[k]?.let { a -> m[a]?.let { return BASE + it } }
        if (k.endsWith("tv") && k.length > 4) m[k.removeSuffix("tv")]?.let { return BASE + it }
        if (k.endsWith("fr") && k.length > 4) m[k.removeSuffix("fr")]?.let { return BASE + it }
        if (k.endsWith("s") && k.length > 4) m[k.removeSuffix("s")]?.let { return BASE + it }
        m[k + "s"]?.let { return BASE + it }
        return null
    }

    /** Logo propre de la chaîne s'il existe, sinon l'image du fournisseur. Lit `version` pour se recomposer à l'arrivée de la liste. */
    fun logo(rawName: String, fallback: String?, canonicalName: String? = null): String? {
        @Suppress("UNUSED_VARIABLE") val v = version
        val m = files
        if (m.isEmpty()) return fallback
        val cacheKey = if (canonicalName != null) "$canonicalName|$rawName" else rawName
        val hit = synchronized(cache) {
            cache.getOrPut(cacheKey) {
                (canonicalName?.let { lookup(m, it) }) ?: lookup(m, cleanChannelName(rawName))
            }
        }
        return hit ?: fallback
    }
}
