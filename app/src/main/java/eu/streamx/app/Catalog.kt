package eu.streamx.app

import android.util.JsonReader
import android.util.JsonToken
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.text.Normalizer

data class Entry(
    val kind: Kind,
    val id: String,
    val name: String,
    val cat: String,
    val image: String?,
    val ext: String?,
    val added: Long,
    val rating: Float
)

fun Entry.toItem() = Item(id, name, image, ext, cat, rating, kind)

/** Incrémenté à chaque changement de catégories masquées : l'accueil et la recherche se recalculent. */
object HiddenVersion {
    var v by mutableIntStateOf(0)
}

private val prefixRe = Regex("^[A-Z0-9+]{1,6}\\s*[-|]\\s+")
private val yearSuffixRe = Regex("\\s*\\(\\d{4}\\)\\s*(\\([A-Za-z]{2,3}\\))?\\s*$")
private val yearRe = Regex("\\((\\d{4})\\)")

/** « TOP - Verity (2026) » devient « Verity ». */
fun cleanTitle(n: String): String {
    val s = yearSuffixRe.replace(prefixRe.replace(n.trim(), ""), "").trim()
    return s.ifBlank { n.trim() }
}

fun yearOf(n: String): String? = yearRe.find(n)?.groupValues?.get(1)

private val diacriticsRe = Regex("\\p{M}+")

fun normalize(s: String): String {
    if (s.isEmpty()) return ""
    var asciiOnly = true
    var hasUpper = false
    for (i in 0 until s.length) {
        val c = s[i].code
        if (c > 127) { asciiOnly = false; break }
        if (c in 65..90) hasUpper = true
    }
    if (asciiOnly) return if (hasUpper) s.lowercase() else s
    return Normalizer.normalize(s, Normalizer.Form.NFD).replace(diacriticsRe, "").lowercase()
}

/**
 * Copie en mémoire du catalogue (films, séries, chaînes) et des catégories, lue en flux et mise en cache binaire.
 * Sert à l'accueil, aux pages Films/Séries/Direct (affichage instantané sans requête par rangée), aux compteurs et à la recherche.
 */
object Catalog {
    var version by mutableIntStateOf(0)
    var loading by mutableStateOf(false)
    var refreshing by mutableStateOf(false)
    var failed by mutableStateOf(false)
    /** Abonnements dont un chargement est en cours : passer à un autre n'attend pas la fin du précédent. */
    private val running = HashSet<String>()
    private val lists = HashMap<Kind, List<Entry>>()
    private val perCat = HashMap<Kind, Map<String, Int>>()
    private val byCat = HashMap<Kind, Map<String, List<Item>>>()
    // Classements prêts dès le chargement du catalogue : les rangées « Ajoutés récemment » et « Les mieux notés » s'affichent aussitôt.
    private val recentIdx = HashMap<Kind, List<Entry>>()
    private val ratedIdx = HashMap<Kind, List<Entry>>()
    private val cats = HashMap<Kind, List<Category>>()
    /** Abonnement auquel appartiennent les listes en mémoire (null : aucun encore ; vide : déconnecté). */
    private var owner: String? = null
    /** Change avec l'abonnement affiché : les résultats dérivés (univers) d'un autre compte ne resservent pas. */
    @Volatile var epoch = 0
        private set

    private fun keyOf(a: Account) = a.server + "|" + a.user
    @Synchronized private fun owns(key: String) = owner == key
    internal val ownerKey: String? @Synchronized get() = owner
    /** Chaînes telles que reçues, avant de retirer les flux signalés comme erronés (pour pouvoir les rétablir). */
    private var rawLive: List<Entry>? = null

    /** À appeler dès que l'abonnement affiché change : les listes de l'ancien disparaissent et ses chargements en cours ne publient plus rien. */
    fun switchTo(a: Account) = switchTo(keyOf(a))

    internal fun switchTo(key: String) {
        synchronized(this) {
            if (owner == key) return
            reset(key)
            version++
        }
    }

    private fun reset(newOwner: String) {
        lists.clear()
        rawLive = null
        perCat.clear()
        byCat.clear(); recentIdx.clear(); ratedIdx.clear()
        cats.clear()
        owner = newOwner
        epoch++
        loading = false
        refreshing = false
        failed = false
    }

    @Synchronized fun list(k: Kind): List<Entry> = lists[k] ?: emptyList()
    @Synchronized fun loaded(k: Kind): Boolean = lists.containsKey(k)
    @Synchronized fun categoriesOf(k: Kind): List<Category>? = cats[k]

    /** Renvoie instantanément les éléments d'une catégorie depuis l'index en mémoire (null si le catalogue n'est pas encore prêt). */
    @Synchronized fun itemsInCategory(k: Kind, catId: String): List<Item>? {
        val m = byCat[k] ?: return null
        return m[catId] ?: emptyList()
    }

    @Synchronized fun clear() {
        reset("")
        version++
    }

    @Synchronized fun visibleCount(k: Kind, hidden: Set<String>): Int? {
        val l = lists[k] ?: return null
        val m = perCat[k] ?: return null
        return l.size - hidden.sumOf { m[it] ?: 0 }
    }

    fun newest(k: Kind, hidden: Set<String>, n: Int): List<Entry> {
        val idx = synchronized(this) { recentIdx[k] }
        return pickNewest(idx ?: list(k).filter { it.image != null }.sortedByDescending { it.added }, hidden, n, System.currentTimeMillis() / 1000L)
    }

    /**
     * Ajouts des 30 derniers jours (du plus récent au plus ancien), une seule affiche par titre même s'il existe en plusieurs qualités.
     * S'il y en a trop peu (catalogue rarement mis à jour), simplement les derniers ajouts.
     */
    internal fun pickNewest(sorted: List<Entry>, hidden: Set<String>, n: Int, nowSec: Long): List<Entry> {
        val l = sorted.asSequence().filter { it.cat !in hidden }.distinctBy { cleanTitle(it.name).lowercase() }.take(n).toList()
        val fresh = l.filter { nowSec - it.added < NEW_MAX_DAYS * 86_400L }
        return if (fresh.size >= 8) fresh else l
    }

    private const val NEW_MAX_DAYS = 30L

    /** Les mieux notés (avec affiche), parmi les catégories visibles ; à note égale, les plus récents d'abord. */
    fun topRated(k: Kind, hidden: Set<String>, n: Int): List<Entry> {
        val idx = synchronized(this) { ratedIdx[k] }
        if (idx != null) return preferFresh(idx.filter { it.cat !in hidden }).take(n)
        return topRatedSlow(k, hidden, n)
    }

    /** Au-dessus, la note vient presque toujours d'un titre confidentiel noté par une ou deux personnes. */
    const val MAX_TRUSTED_RATING = 9.3f

    /** Ancienneté maximale (en années) d'un titre dans les rangées « Les mieux notés » : les vieux classiques les écrasaient. */
    const val TOP_MAX_AGE = 15

    /** Vrai si l'année du titre (lue dans son nom, « (2019) ») est récente ; sans année, le titre est conservé. */
    fun recentEnough(e: Entry): Boolean {
        val y = yearOf(e.name)?.toIntOrNull() ?: return true
        return y >= java.time.Year.now().value - TOP_MAX_AGE
    }

    /** Pages Films et Séries : sorties des 3 dernières années. Avec trop peu de titres datés, la liste reste entière. */
    private const val TOP_FRESH_AGE = 3

    internal fun preferFresh(sorted: List<Entry>, min: Int = 10, year: Int = java.time.Year.now().value): List<Entry> {
        val fresh = sorted.filter { e -> yearOf(e.name)?.toIntOrNull()?.let { it >= year - TOP_FRESH_AGE } == true }
        return if (fresh.size >= min) fresh else sorted
    }

    private fun topRatedSlow(k: Kind, hidden: Set<String>, n: Int): List<Entry> =
        list(k).asSequence().filter { it.cat !in hidden && it.image != null && it.rating > 0f && it.rating <= MAX_TRUSTED_RATING && recentEnough(it) }
            .sortedWith(compareByDescending<Entry> { it.rating }.thenByDescending { it.added })
            .distinctBy { cleanTitle(it.name) }.toList().let { preferFresh(it) }.take(n)

    private fun cacheFile(dir: File, a: Account, k: Kind) =
        File(dir, "catalog_" + k.key + "_" + (a.server + "|" + a.user).hashCode().toString(16) + ".bin")

    private fun catsCacheFile(dir: File, a: Account, k: Kind) =
        File(dir, "cats_" + k.key + "_" + (a.server + "|" + a.user).hashCode().toString(16) + ".bin")

    /** Efface les copies du catalogue sur la télé (déconnexion). */
    fun wipe(dir: File) {
        dir.listFiles { f -> f.name.startsWith("catalog_") || f.name.startsWith("cats_") }?.forEach { it.delete() }
    }

    /** Publie une liste, sauf si l'abonnement affiché a changé entre-temps. */
    internal fun publish(key: String, k: Kind, received: List<Entry>) {
        // Un flux signalé pendant le calcul : on recommence avec le nouveau filtre.
        while (!tryPublish(key, k, received, null)) Unit
    }

    /** Renvoie false si le résultat n'est plus à jour. [onlyIf] : ne publie que si les chaînes reçues sont toujours celles-ci. */
    private fun tryPublish(key: String, k: Kind, received: List<Entry>, onlyIf: List<Entry>?): Boolean {
        if (!owns(key)) return true
        val wrong = WrongStreams.ids
        val list = if (k == Kind.LIVE) WrongStreams.filter(key, received) else received
        val counts = HashMap<String, Int>(256)
        val grouped = HashMap<String, ArrayList<Item>>(256)
        val seenIds = HashSet<String>(minOf(list.size, 65536))
        // Avant : 80 par catégorie, donc des chaînes injoignables (FRANCE HD en a 132). Les rangées ne composent que ce qui est visible.
        val limit = if (k == Kind.LIVE) 600 else 200
        // Films et séries : les derniers ajouts en tête de chaque catégorie. Sans cela, une catégorie de plus de 200 titres
        // pouvait ne montrer que les plus anciens. Les chaînes gardent l'ordre du fournisseur.
        for (e in if (k == Kind.LIVE) list else list.sortedByDescending { it.added }) {
            counts[e.cat] = (counts[e.cat] ?: 0) + 1
            val bucket = grouped.getOrPut(e.cat) { ArrayList() }
            if (bucket.size < limit && seenIds.add(e.id)) {
                bucket.add(e.toItem())
            }
        }
        val withImage = list.filter { it.image != null }
        val recentSorted = withImage.sortedByDescending { it.added }.distinctBy { it.id }.take(500)
        val byRating = compareByDescending<Entry> { it.rating }.thenByDescending { it.added }
        val rated = withImage.filter { it.rating > 0f && it.rating <= MAX_TRUSTED_RATING && recentEnough(it) }
            .sortedWith(byRating).distinctBy { cleanTitle(it.name) }
        // Les récents et les autres : le choix se fait à l'affichage, une fois les catégories masquées retirées (voir topRated).
        val ratedSorted = (preferFresh(rated, 0).take(500) + rated.take(500)).distinctBy { it.id }.sortedWith(byRating)
        synchronized(this) {
            if (owner != key) return true
            if (k == Kind.LIVE && WrongStreams.ids !== wrong) return false
            if (onlyIf != null && rawLive !== onlyIf) return false
            lists[k] = list
            if (k == Kind.LIVE) rawLive = received
            perCat[k] = counts
            byCat[k] = grouped
            recentIdx[k] = recentSorted
            ratedIdx[k] = ratedSorted
            version++
        }
        return true
    }

    /** À appeler après un changement de [WrongStreams] : les chaînes sont republiées sans nouveau téléchargement. */
    suspend fun refreshLive() = withContext(Dispatchers.Default) {
        while (true) {
            val (key, raw) = synchronized(this@Catalog) { owner to rawLive }
            if (key == null || raw == null || tryPublish(key, Kind.LIVE, raw, raw)) break
        }
    }

    /** Les tris portent sur des dizaines de milliers de titres : jamais sur le fil de l'interface. */
    private suspend fun publishAsync(key: String, k: Kind, list: List<Entry>) = withContext(Dispatchers.Default) { publish(key, k, list) }

    internal fun publishCats(key: String, k: Kind, list: List<Category>) {
        synchronized(this) {
            if (owner != key) return
            cats[k] = list
            version++
        }
    }

    /** Charge les catégories depuis la mémoire, le disque ou le réseau. */
    suspend fun ensureCategories(a: Account, dir: File, k: Kind): List<Category>? {
        val key = keyOf(a)
        synchronized(this) { if (owner == null) owner = key }
        if (owns(key)) categoriesOf(k)?.let { return it }
        if (a.isM3u) {
            if (k == Kind.LIVE) {
                loadM3uCatalog(a, dir)
                return categoriesOf(Kind.LIVE)
            }
            return emptyList()
        }
        val cf = catsCacheFile(dir, a, k)
        if (cf.exists()) {
            val disk = withContext(Dispatchers.IO) { try { readCatsBin(cf) } catch (_: Exception) { cf.delete(); null } }
            if (disk != null) {
                publishCats(key, k, disk)
                return disk
            }
        }
        val net = XtreamApi.categories(a, k.action)
        if (net != null) {
            withContext(Dispatchers.IO) { runCatching { writeCatsBin(cf, net) } }
            publishCats(key, k, net)
        }
        return net
    }

    /**
     * Démarrage instantané : on affiche d'abord la copie enregistrée sur la télé, puis on la remplace par une version fraîche
     * (téléchargée au plus une fois toutes les 6 heures).
     */
    /**
     * Charge le catalogue depuis le cache disque puis rafraîchit depuis le réseau si le cache a > 6 h ou `force = true`.
     * Retourne `true` si tous les flux réseau requis ont réussi (ou étaient déjà frais).
     * Si cet abonnement est déjà en cours de chargement : attend son tour avec [waitIfBusy], sinon renvoie `false` aussitôt.
     */
    suspend fun load(a: Account, dir: File, force: Boolean = false, waitIfBusy: Boolean = false): Boolean {
        val key = keyOf(a)
        switchTo(key)
        while (!synchronized(this) { running.add(key) }) {
            if (!waitIfBusy) return false
            // Rien à montrer pendant l'attente : écran de chargement, pas « aucun contenu ».
            if (owns(key) && listOf(Kind.VOD, Kind.SERIES, Kind.LIVE).none { loaded(it) }) loading = true
            delay(150)
        }
        val alone = synchronized(this) { running.size == 1 }
        if (force) {
            ItemCache.clear()
            EpisodesCache.clear()
        }
        var allOk = true
        try {
        val alreadyHasData = listOf(Kind.VOD, Kind.SERIES, Kind.LIVE).any { loaded(it) }
        if (!alreadyHasData) loading = true
        failed = false
        // Fichiers temporaires abandonnés (sauf si un autre abonnement est encore en train d'écrire les siens).
        if (alone) dir.listFiles { x ->
            (x.name.startsWith("catalog_") || x.name.startsWith("cats_")) &&
                (x.name.endsWith(".json") || x.name.endsWith(".tmp") || x.name.endsWith(".part"))
        }?.forEach { it.delete() }
            if (a.isM3u) {
                allOk = loadM3uCatalog(a, dir, force)
                return allOk
            }
            // 1. Chargement immédiat des caches disque (catégories + entrées) pour un affichage instantané
            for (k in listOf(Kind.VOD, Kind.SERIES, Kind.LIVE)) {
                val cf = catsCacheFile(dir, a, k)
                if (categoriesOf(k) == null && cf.exists()) {
                    val cDisk = withContext(Dispatchers.IO) { try { readCatsBin(cf) } catch (_: Exception) { cf.delete(); null } }
                    if (cDisk != null) publishCats(key, k, cDisk)
                }
                val f = cacheFile(dir, a, k)
                if (!loaded(k) && f.exists()) {
                    val cached = withContext(Dispatchers.IO) { try { readBin(f) } catch (_: Exception) { f.delete(); null } }
                    if (cached != null) publishAsync(key, k, cached)
                }
            }
            // 2. Rafraîchissement réseau si nécessaire (plus de 6 heures, premier lancement, ou force = true)
            for (k in listOf(Kind.VOD, Kind.SERIES, Kind.LIVE)) {
                val cf = catsCacheFile(dir, a, k)
                val catsFresh = !force && cf.exists() && System.currentTimeMillis() - cf.lastModified() < 6L * 3600_000L
                val needCats = !catsFresh || categoriesOf(k) == null
                val f = cacheFile(dir, a, k)
                val fresh = !force && f.exists() && System.currentTimeMillis() - f.lastModified() < 6L * 3600_000L
                val needList = !fresh || !loaded(k)
                if (!needCats && !needList) continue
                if (!owns(key)) return false
                refreshing = true
                if (needCats) {
                    val netCats = XtreamApi.categories(a, k.action)
                    if (netCats != null) {
                        withContext(Dispatchers.IO) { runCatching { writeCatsBin(cf, netCats) } }
                        publishCats(key, k, netCats)
                    } else {
                        allOk = false
                    }
                }
                if (needList) {
                    val ok = withContext(Dispatchers.IO) {
                        try {
                            val tmp = File(dir, f.name + ".json.tmp")
                            downloadCancellable(a, k, tmp)
                            // Autre abonnement affiché entre-temps : inutile de garder deux gros catalogues en mémoire.
                            if (!owns(key)) { tmp.delete(); throw java.io.IOException("abonnement changé") }
                            val list = parse(tmp, k)
                            tmp.delete()
                            writeBin(f, list)
                            list
                        } catch (e: Exception) { null }
                    }
                    if (ok != null) publishAsync(key, k, ok) else {
                        allOk = false
                        if (owns(key) && !loaded(k)) failed = true
                    }
                }
            }
        } finally {
            if (owns(key)) {
                loading = false
                refreshing = false
            }
            synchronized(this) { running.remove(key) }
        }
        return allOk
    }

    private suspend fun loadM3uCatalog(a: Account, dir: File, force: Boolean = false): Boolean {
        val key = keyOf(a)
        val cf = cacheFile(dir, a, Kind.LIVE)
        val catsF = catsCacheFile(dir, a, Kind.LIVE)
        if (categoriesOf(Kind.LIVE) == null && catsF.exists()) {
            val cDisk = withContext(Dispatchers.IO) { try { readCatsBin(catsF) } catch (_: Exception) { catsF.delete(); null } }
            if (cDisk != null) publishCats(key, Kind.LIVE, cDisk)
        }
        if (!loaded(Kind.LIVE) && cf.exists()) {
            val cached = withContext(Dispatchers.IO) { try { readBin(cf) } catch (_: Exception) { cf.delete(); null } }
            if (cached != null) publishAsync(key, Kind.LIVE, cached)
        }
        val fresh = !force && cf.exists() && System.currentTimeMillis() - cf.lastModified() < 6L * 3600_000L
        if (fresh && loaded(Kind.LIVE)) return true

        if (owns(key)) refreshing = true
        try {
            val channels = parseM3u(a.m3uUrl)
            if (channels != null && channels.isNotEmpty()) {
                val liveGroups = channels.map { it.group.ifBlank { "Général" } }.distinct()
                val catList = liveGroups.map { Category(it, it) }
                val entries = channels.mapIndexed { idx, ch ->
                    Entry(
                        kind = Kind.LIVE,
                        id = ch.url,
                        name = ch.name,
                        cat = ch.group.ifBlank { "Général" },
                        image = ch.logo,
                        ext = "m3u8",
                        added = System.currentTimeMillis() - idx,
                        rating = 0f
                    )
                }
                withContext(Dispatchers.IO) {
                    runCatching { writeCatsBin(catsF, catList) }
                    runCatching { writeBin(cf, entries) }
                }
                publishCats(key, Kind.LIVE, catList)
                publishAsync(key, Kind.LIVE, entries)
                publishCats(key, Kind.VOD, emptyList())
                publishCats(key, Kind.SERIES, emptyList())
                publishAsync(key, Kind.VOD, emptyList())
                publishAsync(key, Kind.SERIES, emptyList())
                return true
            } else {
                if (owns(key) && !loaded(Kind.LIVE)) failed = true
                return false
            }
        } finally {
            if (owns(key)) refreshing = false
        }
    }

    private fun str(r: JsonReader): String = when (r.peek()) {
        JsonToken.STRING, JsonToken.NUMBER -> r.nextString()
        JsonToken.BOOLEAN -> r.nextBoolean().toString()
        JsonToken.NULL -> { r.nextNull(); "" }
        else -> { r.skipValue(); "" }
    }

    private fun writeCatsBin(f: File, list: List<Category>) {
        val tmp = File(f.parentFile, f.name + ".part")
        java.io.DataOutputStream(java.io.BufferedOutputStream(tmp.outputStream(), 16 * 1024)).use { o ->
            o.writeInt(0x53584343)
            o.writeInt(list.size)
            for (c in list) {
                o.writeUTF(c.id)
                o.writeUTF(c.name)
            }
        }
        f.delete()
        tmp.renameTo(f)
    }

    private fun readCatsBin(f: File): List<Category> {
        java.io.DataInputStream(java.io.BufferedInputStream(f.inputStream(), 16 * 1024)).use { i ->
            if (i.readInt() != 0x53584343) throw java.io.IOException("format")
            val n = i.readInt()
            val out = ArrayList<Category>(n)
            repeat(n) {
                out.add(Category(i.readUTF().intern(), i.readUTF()))
            }
            return out
        }
    }

    private fun writeBin(f: File, list: List<Entry>) {
        val tmp = File(f.parentFile, f.name + ".part")
        java.io.DataOutputStream(java.io.BufferedOutputStream(tmp.outputStream(), 64 * 1024)).use { o ->
            o.writeInt(0x53584332)
            o.writeInt(list.size)
            for (e in list) {
                o.writeUTF(e.id); o.writeUTF(e.name); o.writeUTF(e.cat)
                o.writeUTF(e.image ?: ""); o.writeUTF(e.ext ?: "")
                o.writeLong(e.added); o.writeFloat(e.rating)
            }
        }
        f.delete()
        tmp.renameTo(f)
    }

    private fun readBin(f: File): List<Entry> {
        java.io.DataInputStream(java.io.BufferedInputStream(f.inputStream(), 64 * 1024)).use { i ->
            if (i.readInt() != 0x53584332) throw java.io.IOException("format")
            val n = i.readInt()
            val kind = Kind.entries.firstOrNull { f.name.startsWith("catalog_" + it.key + "_") } ?: throw java.io.IOException("kind")
            val out = ArrayList<Entry>(n)
            repeat(n) {
                val id = i.readUTF(); val name = i.readUTF(); val cat = i.readUTF().intern()
                val img = i.readUTF().ifEmpty { null }; val ext = i.readUTF().ifEmpty { null }?.intern()
                out.add(Entry(kind, id, name, cat, img, ext, i.readLong(), i.readFloat()))
            }
            return out
        }
    }

    /** Comme [download], mais la connexion est coupée si le chargement est annulé (changement d'abonnement, déconnexion). */
    private suspend fun downloadCancellable(a: Account, kind: Kind, to: File) = coroutineScope {
        val call = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>(null)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.get()?.cancel() }
        }
        try { download(a, kind, to) { call.set(it); if (watcher.isCancelled) it.cancel() } } finally { watcher.cancel() }
    }

    private fun download(a: Account, kind: Kind, to: File, onCall: (okhttp3.Call) -> Unit) {
        val action = when (kind) { Kind.LIVE -> "get_live_streams"; Kind.VOD -> "get_vod_streams"; Kind.SERIES -> "get_series" }
        XtreamHttp.downloadTo(XtreamApi.url(a, action), to, readTimeoutMs = 300_000, onCall = onCall)
    }

    private fun parse(file: File, kind: Kind): List<Entry> {
        val idKey = if (kind == Kind.SERIES) "series_id" else "stream_id"
        val out = ArrayList<Entry>(if (kind == Kind.VOD) 170000 else 60000)
        JsonReader(BufferedReader(InputStreamReader(file.inputStream(), Charsets.UTF_8), 64 * 1024)).use { r ->
            r.beginArray()
            while (r.hasNext()) {
                r.beginObject()
                var id = ""; var name = ""; var cat = ""; var img: String? = null; var ext: String? = null
                var added = 0L; var rating = 0f
                while (r.hasNext()) {
                    when (r.nextName()) {
                        idKey -> id = str(r)
                        "name" -> name = str(r)
                        "category_id" -> cat = str(r)
                        "stream_icon", "cover", "cover_big", "movie_image", "poster" -> {
                            val v = str(r).trim()
                            if (v.isNotBlank() && v != "null") {
                                if (img.isNullOrBlank()) {
                                    img = v
                                } else if (TMDB_HASH_REGEX.containsMatchIn(v) && !TMDB_HASH_REGEX.containsMatchIn(img ?: "")) {
                                    img = v
                                }
                            }
                        }
                        "container_extension" -> ext = str(r).takeIf { it.isNotBlank() && it != "null" }
                        "added", "last_modified" -> added = maxOf(added, str(r).toLongOrNull() ?: 0L)
                        "rating" -> rating = str(r).toFloatOrNull() ?: 0f
                        else -> r.skipValue()
                    }
                }
                r.endObject()
                if (id.isNotEmpty() && name.isNotBlank()) out.add(Entry(kind, id, name.trim(), cat.intern(), img, ext?.intern(), added, rating))
            }
            r.endArray()
        }
        out.trimToSize()
        return out
    }
}
