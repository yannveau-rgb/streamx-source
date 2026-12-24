package eu.streamx.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

object HistoryVersion {
    var v by mutableIntStateOf(0)
}

/**
 * Un titre commencé : où reprendre la lecture.
 * [url] est enregistrée avec des marqueurs {u} et {p} à la place de l'identifiant et du mot de passe ([maskUrl]).
 * [kind] et [cat] servent à masquer l'entrée si sa catégorie est masquée.
 */
data class Watch(
    val key: String, val title: String, val image: String?, val url: String, val pos: Long, val dur: Long,
    val kind: String = "", val cat: String = "",
    /** Dernière lecture (0 = inconnue : enregistrée par une version sans date). */
    val at: Long = 0L
)

fun maskUrl(a: Account?, url: String): String {
    if (a == null) return url
    val u = URLEncoder.encode(a.user, "UTF-8")
    val p = URLEncoder.encode(a.pass, "UTF-8")
    return url.replace("/$u/$p/", "/{u}/{p}/")
}

fun unmaskUrl(a: Account, url: String): String {
    val u = URLEncoder.encode(a.user, "UTF-8")
    val p = URLEncoder.encode(a.pass, "UTF-8")
    val unmasked = url.replace("/{u}/{p}/", "/$u/$p/")
    if (!a.isM3u) {
        return replaceOrigin(unmasked, a.activeOrigin)
    }
    val o = extractOrigin(unmasked)
    return if (o != null && o != a.activeOrigin && o in a.allOrigins) replaceOrigin(unmasked, a.activeOrigin) else unmasked
}

object History {
    private const val PREFS = "streamx_history"
    private val listCache = HashMap<String, List<Watch>>()
    private val seenCache = HashMap<String, Set<String>>()
    /** Profils dont l'historique chiffré n'a pas pu être lu (Keystore indisponible) : on n'écrase alors rien sur le disque. */
    private val unreadable = HashSet<String>()

    @Synchronized
    fun load(c: Context): List<Watch> {
        val ns = Profile.ns
        // Watch Next : si le profil actif a changé depuis la dernière synchro, la rangée de l'accueil Google TV est refaite.
        WatchNext.noteProfile(c, ns)
        listCache[ns]?.let { return it }
        val loaded = try {
            // Liste chiffrée d'un bloc (une seule opération Keystore) : les adresses M3U contiennent souvent des identifiants
            // que maskUrl ne sait pas reconnaître. Une ancienne liste en clair est lue telle quelle puis rechiffrée au prochain enregistrement.
            val raw = c.getSharedPreferences(Profile.prefs(PREFS), Context.MODE_PRIVATE).getString("list", "[]") ?: "[]"
            val plain = SecretBox.decrypt(raw)
            if (plain == null) unreadable.add(ns) else unreadable.remove(ns)
            val arr = JSONArray(plain ?: "[]")
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Watch(
                    o.getString("key"), o.getString("title"), o.optString("image").takeIf { s -> s.isNotBlank() },
                    o.getString("url"), o.optLong("pos"), o.optLong("dur"), o.optString("kind"), o.optString("cat"), o.optLong("at")
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
        val dated = dateOldEntries(c, ns, loaded)
        listCache[ns] = dated
        return dated
    }

    /** Les titres sans date (versions avant 0.14) : on ne garde comme récents que les tout derniers, une seule fois. */
    private fun dateOldEntries(c: Context, ns: String, l: List<Watch>): List<Watch> {
        val sp = c.getSharedPreferences(Profile.prefs(PREFS), Context.MODE_PRIVATE)
        if (l.isEmpty() || ns in unreadable || sp.getBoolean("dated", false)) return l
        val out = dateUndated(l, System.currentTimeMillis())
        sp.edit().putString("list", encode(out)).putBoolean("dated", true).apply()
        return out
    }

    /** Liste venant d'une version sans date (la plus récente d'abord) : seuls les tout premiers titres sont datés. */
    internal fun dateUndated(l: List<Watch>, now: Long): List<Watch> =
        if (l.any { it.at > 0L }) l else l.mapIndexed { i, w -> if (i < OLD_KEPT) w.copy(at = now) else w }

    /** Transfert entre télés : le plus récent d'abord ; un titre présent des deux côtés garde sa dernière lecture. */
    internal fun merge(incoming: List<Watch>, existing: List<Watch>): List<Watch> =
        (incoming + existing).sortedByDescending { it.at }.distinctBy { it.key }.take(MAX_KEPT)

    private const val OLD_KEPT = 4
    /** Titres gardés (pour retrouver la position dans leur fiche), y compris ceux qui ne sont plus proposés. */
    const val MAX_KEPT = 40
    const val RECENT_MS = 30L * 24 * 3600 * 1000

    internal fun isRecent(w: Watch, now: Long): Boolean = w.at > 0L && now - w.at < RECENT_MS

    /**
     * Titres commencés ces 30 derniers jours, du plus récent au plus ancien : « Reprendre la lecture » et ce qui en découle.
     * Un titre plus ancien n'est plus proposé, mais sa fiche garde la position.
     */
    fun recent(c: Context): List<Watch> {
        val now = System.currentTimeMillis()
        return load(c).filter { isRecent(it, now) }
    }

    internal fun toJson(w: Watch): JSONObject =
        JSONObject().put("key", w.key).put("title", w.title).put("image", w.image ?: "")
            .put("url", w.url).put("pos", w.pos).put("dur", w.dur).put("kind", w.kind).put("cat", w.cat).put("at", w.at)

    private fun encode(l: List<Watch>): String {
        val json = JSONArray().also { a -> l.forEach { a.put(toJson(it)) } }.toString()
        return SecretBox.encrypt(json) ?: json
    }

    @Synchronized
    private fun save(c: Context, l: List<Watch>) {
        listCache[Profile.ns] = l
        if (Profile.ns in unreadable) {
            HistoryVersion.v++
            return
        }
        c.getSharedPreferences(Profile.prefs(PREFS), Context.MODE_PRIVATE).edit().putString("list", encode(l)).putBoolean("dated", true).apply()
        HistoryVersion.v++
        WatchNext.sync(c)   // ajout, mise à jour de position, suppression, fin de visionnage
    }

    /** Titres vus en entier (plus de 95 %) : ils quittent « Reprendre » mais restent cochés dans la fiche. */
    @Synchronized
    fun seen(c: Context): Set<String> {
        val ns = Profile.ns
        seenCache[ns]?.let { return it }
        val loaded = c.getSharedPreferences(Profile.prefs("streamx_seen"), Context.MODE_PRIVATE).getStringSet("keys", emptySet())?.toSet() ?: emptySet()
        seenCache[ns] = loaded
        return loaded
    }

    @Synchronized
    fun markSeen(c: Context, key: String) {
        val next = HashSet(seen(c) + key)
        seenCache[Profile.ns] = next
        c.getSharedPreferences(Profile.prefs("streamx_seen"), Context.MODE_PRIVATE).edit().putStringSet("keys", next).apply()
    }

    @Synchronized
    fun upsert(c: Context, w: Watch) = save(c, (listOf(w.copy(at = System.currentTimeMillis())) + load(c).filter { it.key != w.key }).take(MAX_KEPT))

    @Synchronized
    fun remove(c: Context, key: String) = save(c, load(c).filter { it.key != key })

    @Synchronized
    fun posFor(c: Context, key: String): Long = load(c).firstOrNull { it.key == key }?.pos ?: 0L

    @Synchronized
    fun clear(c: Context) {
        val ns = Profile.ns
        listCache.remove(ns)
        seenCache.remove(ns)
        c.getSharedPreferences(Profile.prefs(PREFS), Context.MODE_PRIVATE).edit().clear().apply()
        c.getSharedPreferences(Profile.prefs("streamx_seen"), Context.MODE_PRIVATE).edit().clear().apply()
        LiveStats.clear(c)
        HistoryVersion.v++
        WatchNext.sync(c)
    }
}
