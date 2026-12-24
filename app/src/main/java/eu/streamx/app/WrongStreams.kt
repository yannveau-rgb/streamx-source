package eu.streamx.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Flux signalés « ce n'est pas la bonne chaîne » : le fournisseur diffuse parfois une autre chaîne sous ce nom (« MTV Hits » qui montre BFM 2).
 * Ils sont retirés du catalogue en mémoire (voir [Catalog.publish]) : la chaîne passe à son autre qualité, ou disparaît s'il n'y en a pas.
 * Seule une empreinte est gardée (l'adresse d'une liste M3U peut contenir des identifiants). Si le fournisseur renomme le flux, il revient.
 */
object WrongStreams {
    private const val PREFS = "streamx_wrong_streams"
    private const val KEY = "ids"
    @Volatile internal var ids: Set<String> = emptySet()
        private set
    private var version by mutableIntStateOf(0)

    /** Carte (rangée + flux) à refocaliser une fois la bonne version affichée ; oubliée après 3 secondes. */
    private var focusUntil = 0L
    var refocus: String? = null
        get() = field.takeIf { android.os.SystemClock.uptimeMillis() < focusUntil }

    fun expectFocus(card: String) {
        focusUntil = android.os.SystemClock.uptimeMillis() + 3_000L
        refocus = card
    }

    /** L'abonnement, sans l'adresse du serveur : un signalement reste valable sur un serveur miroir. */
    private fun ownerMark(owner: String) = Integer.toHexString(owner.substringAfter('|').hashCode()) + ":"

    internal fun mark(owner: String, id: String, name: String): String =
        ownerMark(owner) + Integer.toHexString(LiveStats.key(id).hashCode()) + ":" + Integer.toHexString(name.hashCode())

    /** Nombre de flux signalés sur l'abonnement affiché. */
    fun count(): Int {
        version
        val o = Catalog.ownerKey?.let { ownerMark(it) } ?: return 0
        return ids.count { it.startsWith(o) }
    }

    fun init(c: Context) = set(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY, emptySet())?.toSet() ?: emptySet())

    internal fun set(s: Set<String>) { ids = s; version++ }

    fun filter(owner: String, list: List<Entry>): List<Entry> {
        val w = ids
        return if (w.isEmpty()) list else list.filter { mark(owner, it.id, it.name) !in w }
    }

    @Synchronized
    fun add(c: Context, id: String, name: String) {
        val owner = Catalog.ownerKey ?: return
        save(c, ids + mark(owner, id, name))
    }

    @Synchronized
    fun clear(c: Context) {
        val o = Catalog.ownerKey?.let { ownerMark(it) } ?: return
        save(c, ids.filterNot { it.startsWith(o) }.toSet())
    }

    private fun save(c: Context, s: Set<String>) {
        set(s)
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet(KEY, HashSet(s)).apply()
    }
}
