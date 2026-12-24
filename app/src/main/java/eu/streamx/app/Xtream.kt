package eu.streamx.app

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material3.Icon
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

/** `name` = nom du profil, `ns` = espace où sont rangés son historique, ses favoris et ses catégories masquées. */
data class Account(
    val server: String,
    val user: String,
    val pass: String,
    val name: String = "",
    val ns: String = "",
    val mirrors: List<String> = emptyList()
) {
    val label: String get() = name.ifBlank { user }
    val isM3u: Boolean get() = pass.isEmpty() || server.startsWith("m3u://", ignoreCase = true) || server.contains(".m3u", ignoreCase = true) || server.contains("type=m3u", ignoreCase = true)
    val m3uUrl: String get() = if (server.startsWith("m3u://", ignoreCase = true)) server.substring(6) else server
    val activeOrigin: String get() = extractOrigin(if (isM3u) m3uUrl else server) ?: XtreamApi.normalize(server)
    val allOrigins: List<String> get() = buildList {
        val active = extractOrigin(if (isM3u) m3uUrl else server)
        if (active != null) add(active)
        for (m in mirrors) {
            val o = extractOrigin(m) ?: continue
            if (o !in this) add(o)
        }
        if (active != null) {
            for (b in bundledMirrorsFor(active, mirrors)) {
                if (b !in this) add(b)
            }
        }
    }

    /** Bascule ce profil sur un autre serveur miroir en conservant identifiants, historique et anciens miroirs. */
    fun withOrigin(origin: String): Account {
        val clean = extractOrigin(origin) ?: return this
        val newServer = if (isM3u) replaceOrigin(server, clean) else clean
        val merged = (allOrigins + mirrors).mapNotNull { extractOrigin(it) }.distinct().filter { it != clean }
        return copy(server = newServer, mirrors = merged)
    }

    /** Ajoute des URLs miroirs supplémentaires sans modifier le serveur actif. */
    fun withMirrors(extraOrigins: List<String>): Account {
        val active = activeOrigin
        val merged = (mirrors + extraOrigins).mapNotNull { extractOrigin(it) }.distinct().filter { it != active }
        return copy(mirrors = merged)
    }

    /** Retire un miroir de secours (sans toucher au serveur actif). */
    fun withoutMirror(origin: String): Account {
        val clean = extractOrigin(origin) ?: origin
        return copy(mirrors = mirrors.filter { (extractOrigin(it) ?: it) != clean })
    }

    /** Identité stable d'un profil même si son serveur actif bascule sur un miroir. */
    fun sameProfile(other: Account): Boolean =
        if (ns.isNotEmpty() || other.ns.isNotEmpty()) ns == other.ns else (server == other.server && user == other.user)
}

data class AccountInfo(val expMillis: Long?, val status: String, val maxConnections: Int)

enum class LoginResult { OK, BAD_CREDENTIALS, NETWORK }

val LocalAccountInfo = compositionLocalOf<AccountInfo?> { null }
val LocalActiveAccount = compositionLocalOf<Account?> { null }

/** Extrait serveur, identifiant et mot de passe si l'adresse est un lien M3U fourni par un service Xtream. */
fun tryExtractXtream(rawUrl: String): Account? {
    try {
        val trimmed = rawUrl.trim()
        val uri = android.net.Uri.parse(trimmed)
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host ?: return null
        val port = if (uri.port != -1) ":${uri.port}" else ""
        val server = "$scheme://$host$port"
        val user = uri.getQueryParameter("username")
        val pass = uri.getQueryParameter("password")
        if (!user.isNullOrBlank() && !pass.isNullOrBlank()) {
            return Account(server = server, user = user, pass = pass, name = user)
        }
        val segments = uri.pathSegments
        val plIdx = segments.indexOfFirst { it.equals("playlist", true) || it.equals("live", true) || it.equals("movie", true) || it.equals("series", true) }
        if (plIdx >= 0 && segments.size >= plIdx + 3) {
            val u = segments[plIdx + 1]
            val p = segments[plIdx + 2]
            if (u.isNotBlank() && p.isNotBlank() && !u.contains("=") && !p.contains("=")) {
                return Account(server = server, user = u, pass = p, name = u)
            }
        }
    } catch (_: Exception) {}
    return null
}

/** Profil actif : sert à ranger les données de chacun dans des fichiers séparés. */
object Profile {
    @Volatile var ns: String = ""
    fun prefs(base: String): String = if (ns.isEmpty()) base else base + "_" + ns
}

/** Plusieurs profils (abonnements ou personnes) sur la même télé, avec un profil actif. */
object AccountStore {
    private const val PREFS = "streamx_accounts"

    private fun readAll(c: Context): MutableList<Account> {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!p.contains("list")) {
            // Reprise de l'ancien format (un seul compte) : ses données restent dans l'espace d'origine ("").
            val old = c.getSharedPreferences("streamx_account", Context.MODE_PRIVATE)
            val s = old.getString("server", null)
            val u = old.getString("user", null)
            val w = old.getString("pass", null)
            val l = if (s != null && u != null && w != null) mutableListOf(Account(s, u, w, u, "")) else mutableListOf()
            write(c, l, 0)
            old.edit().clear().apply()
            return l
        }
        val arr = try { JSONArray(p.getString("list", "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until arr.length()).mapNotNull {
            val o = arr.optJSONObject(it) ?: return@mapNotNull null
            val rawPass = o.optString("pass")
            val pass = if (rawPass.isEmpty()) "" else (SecretBox.decrypt(rawPass) ?: return@mapNotNull null)
            val server = SecretBox.decrypt(o.optString("server")) ?: return@mapNotNull null   // adresse M3U : chiffrée (elle contient souvent identifiant et mot de passe)
            val rawMirrors = o.optString("mirrors", "")
            val mirrors = if (rawMirrors.isEmpty()) emptyList() else {
                val dec = SecretBox.decrypt(rawMirrors).orEmpty()
                try {
                    val ma = JSONArray(dec)
                    (0 until ma.length()).mapNotNull { j -> ma.optString(j).takeIf { s -> s.isNotBlank() } }
                } catch (_: Exception) {
                    emptyList()
                }
            }
            Account(server, o.optString("user"), pass, o.optString("name"), o.optString("ns"), mirrors)
        }.toMutableList().also { list ->
            // Ancien format (mot de passe en clair) : on le réécrit chiffré au premier chargement.
            val plain = (0 until arr.length()).any { i ->
                val o = arr.optJSONObject(i)
                val clearPass = o?.optString("pass")?.let { it.isNotEmpty() && !SecretBox.isEncrypted(it) } == true
                val clearM3u = o?.optString("server")?.let { it.startsWith("m3u://", ignoreCase = true) } == true
                clearPass || clearM3u
            }
            if (plain && list.isNotEmpty()) write(c, list, p.getInt("active", 0))
        }
    }

    private fun write(c: Context, l: List<Account>, active: Int) {
        val arr = JSONArray()
        l.forEach {
            val enc = if (it.pass.isEmpty()) "" else (SecretBox.encrypt(it.pass) ?: it.pass)
            val srv = if (it.isM3u) (SecretBox.encrypt(it.server) ?: it.server) else it.server
            val obj = JSONObject().put("server", srv).put("user", it.user).put("pass", enc).put("name", it.name).put("ns", it.ns)
            if (it.mirrors.isNotEmpty()) {
                val ma = JSONArray()
                it.mirrors.forEach { m -> ma.put(m) }
                val raw = ma.toString()
                obj.put("mirrors", SecretBox.encrypt(raw) ?: raw)
            }
            arr.put(obj)
        }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("list", arr.toString()).putInt("active", active).apply()
    }

    fun all(c: Context): List<Account> = readAll(c)

    /** Profil actif (et sélection de son espace de données). */
    fun load(c: Context): Account? {
        val l = readAll(c)
        val i = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("active", 0)
        val a = l.getOrNull(i) ?: l.firstOrNull()
        Profile.ns = a?.let { ViewerProfileStore.active(c, it).ns } ?: ""
        return a
    }

    /** Ajoute le profil (ou met à jour le même abonnement) et l'active. */
    fun save(c: Context, a: Account): Account {
        val l = readAll(c)
        val i = l.indexOfFirst {
            (a.ns.isNotEmpty() && it.ns == a.ns) || (it.server == a.server && it.user == a.user)
        }
        val saved = if (i >= 0) {
            val mergedMirrors = (l[i].mirrors + a.mirrors).mapNotNull { extractOrigin(it) }.distinct().filter { it != a.activeOrigin }
            a.copy(name = l[i].name.ifBlank { a.label }, ns = l[i].ns, mirrors = mergedMirrors)
        } else {
            a.copy(name = a.label, ns = java.lang.Long.toHexString(System.nanoTime()).takeLast(6))
        }
        if (i >= 0) l[i] = saved else l.add(saved)
        write(c, l, l.indexOf(saved))
        Profile.ns = ViewerProfileStore.active(c, saved).ns
        return saved
    }

    /** Met à jour un profil existant sur place (ex. changement de serveur ou ajout de miroirs) sans perdre son `ns`. */
    fun update(c: Context, a: Account): Account {
        val l = readAll(c)
        val curActive = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("active", 0)
        val i = l.indexOfFirst { it.sameProfile(a) }.takeIf { it >= 0 }
            ?: l.indexOfFirst { it.user == a.user && it.pass == a.pass }
        if (i < 0) return save(c, a)
        val updated = a.copy(ns = l[i].ns, name = a.name.ifBlank { l[i].name })
        l[i] = updated
        write(c, l, curActive.coerceIn(0, l.lastIndex))
        Profile.ns = ViewerProfileStore.active(c, updated).ns
        return updated
    }

    fun setActive(c: Context, a: Account) {
        val l = readAll(c)
        val i = l.indexOfFirst { it.sameProfile(a) }
        if (i >= 0) write(c, l, i)
        Profile.ns = ViewerProfileStore.active(c, a).ns
    }

    /** Retire un profil. Renvoie le profil à activer ensuite, s'il en reste. */
    fun remove(c: Context, a: Account): Account? {
        val l = readAll(c)
        l.removeAll { it.sameProfile(a) }
        write(c, l, 0)
        val next = l.firstOrNull()
        Profile.ns = next?.let { ViewerProfileStore.active(c, it).ns } ?: ""
        // La rangée « Continuer à regarder » de Google TV suit le compte restant (ou est vidée s'il n'y en a plus).
        WatchNext.syncNow(c)
        return next
    }
}
object XtreamApi {
    fun normalize(server: String): String {
        var s = server.trim().trimEnd('/')
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://$s"
        return s
    }

    internal fun url(a: Account, action: String? = null): String {
        val q = "username=" + URLEncoder.encode(a.user, "UTF-8") + "&password=" + URLEncoder.encode(a.pass, "UTF-8")
        return normalize(a.server) + "/player_api.php?" + q + (if (action != null) "&action=$action" else "")
    }

    internal fun open(u: String, readTimeoutMs: Int = 30000): HttpURLConnection {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = readTimeoutMs
        c.setRequestProperty("User-Agent", NetPrefs.userAgent())
        return c
    }

    /** Vérifie le compte. Renvoie les infos d'abonnement, ou la raison de l'échec. */
    suspend fun login(a: Account): Pair<LoginResult, AccountInfo?> = withContext(Dispatchers.IO) {
        runCatching { prewarmBundledMirrors(a.activeOrigin, a.mirrors) }
        if (a.isM3u) {
            return@withContext LoginResult.OK to AccountInfo(null, "Actif (Playlist M3U)", 1)
        }
        try {
            val text = XtreamHttp.getText(url(a), readTimeoutMs = 20_000)
            val ui = JSONObject(text).optJSONObject("user_info") ?: return@withContext LoginResult.BAD_CREDENTIALS to null
            if (ui.optInt("auth", 0) != 1) return@withContext LoginResult.BAD_CREDENTIALS to null
            // exp_date vide, « null » ou 0 = abonnement sans date de fin.
            val exp = ui.optString("exp_date", "").toLongOrNull()?.takeIf { it > 0 }?.let { it * 1000L }
            LoginResult.OK to AccountInfo(exp, ui.optString("status", ""), ui.optString("max_connections", "0").toIntOrNull() ?: 0)
        } catch (e: org.json.JSONException) {
            LoginResult.BAD_CREDENTIALS to null
        } catch (e: Exception) {
            LoginResult.NETWORK to null
        }
    }

    suspend fun categories(a: Account, action: String): List<Category>? = withContext(Dispatchers.IO) {
        try {
            val text = XtreamHttp.getText(url(a, action), readTimeoutMs = 60_000)
            val arr = org.json.JSONArray(text)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Category(o.optString("category_id"), o.optString("category_name").trim())
            }
        } catch (e: Exception) {
            null
        }
    }

    /** Les 60 premiers éléments d'une catégorie (affiche, nom, identifiant). */
    suspend fun items(a: Account, kind: Kind, categoryId: String): List<Item>? = withContext(Dispatchers.IO) {
        try {
            val action = when (kind) { Kind.LIVE -> "get_live_streams"; Kind.VOD -> "get_vod_streams"; Kind.SERIES -> "get_series" }
            val idKey = if (kind == Kind.SERIES) "series_id" else "stream_id"
            val imgKey = if (kind == Kind.SERIES) "cover" else "stream_icon"
            val text = XtreamHttp.getText(url(a, action) + "&category_id=" + URLEncoder.encode(categoryId, "UTF-8"), readTimeoutMs = 60_000)
            val arr = org.json.JSONArray(text)
            (0 until arr.length()).mapNotNull {
                val o = arr.optJSONObject(it) ?: return@mapNotNull null
                val id = o.optString(idKey)
                if (id.isBlank()) return@mapNotNull null
                val img = o.optString(imgKey).trim()
                Item(
                    id, o.optString("name").trim(), if (img.isBlank() || img == "null") null else img,
                    o.optString("container_extension").takeIf { it.isNotBlank() && it != "null" }, categoryId,
                    o.optString("rating").toFloatOrNull() ?: 0f,
                    kind
                )
            }.distinctBy { it.id }.take(60)
        } catch (e: Exception) {
            null
        }
    }
}

fun formatCount(n: Int?): String = if (n == null) "—" else NumberFormat.getIntegerInstance().format(n)

@Composable
fun StreamXApp() {
    val ctx = LocalContext.current
    var account by remember { mutableStateOf(AccountStore.load(ctx)) }
    var info by remember { mutableStateOf<AccountInfo?>(null) }
    var resumeTick by remember { mutableStateOf(0) }
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumeTick++
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    var adding by remember { mutableStateOf(false) }
    var profiles by remember { mutableStateOf(AccountStore.all(ctx)) }
    val viewerVer = ViewerProfileStore.version
    var activeViewer by remember(account?.ns, viewerVer) {
        mutableStateOf(account?.let { a -> ViewerProfileStore.active(ctx, a).also { Profile.ns = it.ns } })
    }
    var pickingProfile by remember(account?.ns) {
        val a = account
        val multi = a != null && ViewerProfileStore.loadAll(ctx, a).size > 1
        mutableStateOf(multi)
    }
    // Code parental déjà donné au cadenas du mode enfant : « Qui regarde ? » ne le redemande pas.
    var pickerUnlocked by remember(account?.ns) { mutableStateOf(false) }
    // Plateformes (TMDB) : copie enregistrée, rafraîchie une fois par semaine, en tâche de fond.
    LaunchedEffect(Unit) { ProviderIndex.ensure(ctx) }
    // Logos propres des chaînes françaises (liste enregistrée, rafraîchie toutes les deux semaines).
    LaunchedEffect(Unit) { ChannelLogos.ensure(ctx) }
    var lastAutoCheckMs by remember(account?.server, account?.user) { mutableStateOf(0L) }

    fun updateAccount(updated: Account, newInfo: AccountInfo? = null) {
        val prevServer = account?.server
        val saved = AccountStore.update(ctx, updated)
        if (prevServer != saved.server) {
            ItemCache.clear()
            EpisodesCache.clear()
            info = newInfo
        } else if (newInfo != null) {
            info = newInfo
        }
        account = saved
        profiles = AccountStore.all(ctx)
    }

    LaunchedEffect(account?.server, account?.user) {
        val a = account ?: return@LaunchedEffect
        lastAutoCheckMs = System.currentTimeMillis()
        // Le catalogue (cache disque d'abord) n'attend plus la réponse du serveur : les deux démarrent ensemble.
        ImageHosts.provider = if (a.isM3u) null else XtreamApi.normalize(a.server).trimEnd('/')
        var loginFailedNet = false
        var catalogOk = true
        kotlinx.coroutines.coroutineScope {
            launch {
                val (res, inf) = XtreamApi.login(a)
                if (res == LoginResult.OK) info = inf else if (res == LoginResult.NETWORK) loginFailedNet = true
            }
            launch { catalogOk = Catalog.load(a, ctx.cacheDir, waitIfBusy = true) }
        }
        // Bascule automatique sur un serveur miroir si le serveur actif ne répond plus.
        val currentAcc = account ?: a
        if (currentAcc.allOrigins.size > 1 && (loginFailedNet || (currentAcc.isM3u && !catalogOk))) {
            val best = MirrorManager.findWorking(currentAcc, skipActive = true)
            if (best != null) {
                val switched = currentAcc.withOrigin(best.origin)
                android.widget.Toast.makeText(
                    ctx,
                    ctx.getString(R.string.mirror_switched, originDisplay(best.origin)),
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                updateAccount(switched, best.info)
                return@LaunchedEffect
            }
        }
        // Rafraîchissement automatique toutes les 6 h si l'application reste ouverte en continu.
        while (true) {
            delay(6L * 3600_000L)
            lastAutoCheckMs = System.currentTimeMillis()
            val latest = account ?: break
            kotlinx.coroutines.coroutineScope {
                launch { XtreamApi.login(latest).second?.let { info = it } }
                launch { Catalog.load(latest, ctx.cacheDir, force = false) }
            }
        }
    }
    // Vérification automatique au retour de veille / reprise d'activité (et synchronisation si le lecteur a basculé de miroir).
    LaunchedEffect(resumeTick) {
        if (resumeTick <= 0) return@LaunchedEffect
        val stored = AccountStore.load(ctx)
        if (stored != null && account != null && stored.sameProfile(account!!) && stored.server != account!!.server) {
            account = stored
            profiles = AccountStore.all(ctx)
            return@LaunchedEffect
        }
        val a = account ?: return@LaunchedEffect
        val now = System.currentTimeMillis()
        if (now - lastAutoCheckMs > 30_000L) {
            lastAutoCheckMs = now
            // Cet effet ne s'arrête pas quand on change d'abonnement : une réponse tardive de l'ancien ne doit rien modifier.
            fun stillShown() = account?.let { it.server == a.server && it.user == a.user && it.ns == a.ns } == true
            var loginFailedNet = false
            kotlinx.coroutines.coroutineScope {
                launch {
                    val (res, inf) = XtreamApi.login(a)
                    if (!stillShown()) return@launch
                    if (res == LoginResult.OK && inf != null) info = inf
                    else if (res == LoginResult.NETWORK) loginFailedNet = true
                }
                launch { Catalog.load(a, ctx.cacheDir, force = false) }
            }
            if (loginFailedNet && a.allOrigins.size > 1 && stillShown()) {
                val best = MirrorManager.findWorking(a, skipActive = true)
                if (best != null && stillShown()) {
                    updateAccount(a.withOrigin(best.origin), best.info)
                }
            }
        }
    }
    // Changer de profil : les listes en mémoire sont celles de l'autre abonnement, on les vide.
    fun activate(acc: Account?) {
        PlaybackHost.closePip() // avant le changement : sa position doit rester dans l'historique de l'ancien compte
        ItemCache.clear()
        EpisodesCache.clear()
        info = null
        if (acc != null) { AccountStore.setActive(ctx, acc); Catalog.switchTo(acc); DownloadEngine.resumePending(ctx) } else Profile.ns = ""
        account = acc
        adding = false
        profiles = AccountStore.all(ctx)
    }
    val a = account
    if (a == null || adding) {
        LoginScreen(onCancel = if (a != null) ({ adding = false }) else null) { acc, i ->
            PlaybackHost.closePip()
            val saved = AccountStore.save(ctx, acc)
            ItemCache.clear()
            EpisodesCache.clear()
            info = i
            Catalog.switchTo(saved)
            account = saved
            adding = false
            profiles = AccountStore.all(ctx)
        }
    } else if (pickingProfile) {
        ProfilePickerScreen(
            account = a,
            unlocked = pickerUnlocked,
            onRelock = { pickerUnlocked = false },
            onSelect = { chosen ->
                pickerUnlocked = false
                PlaybackHost.closePip()
                ViewerProfileStore.setActive(ctx, a, chosen)
                activeViewer = chosen
                pickingProfile = false
            },
            onCancel = if (activeViewer != null && ViewerProfileStore.loadAll(ctx, a).size == 1) ({ pickerUnlocked = false; pickingProfile = false }) else null
        )
    } else {
        val viewer = activeViewer ?: ViewerProfileStore.active(ctx, a).also { Profile.ns = it.ns }
        CompositionLocalProvider(
            LocalActiveAccount provides a,
            LocalAccountInfo provides info,
            LocalResumeTick provides resumeTick,
            LocalViewerProfile provides viewer
        ) {
            androidx.compose.runtime.key(a.ns, viewer.id) {
                if ((ParentalStore.version >= 0 && ParentalStore.kidsMode(ctx)) || viewer.kids) {
                    KidsShell(a, onSwitchProfile = { unlocked -> pickerUnlocked = unlocked; pickingProfile = true })
                } else MainShell(
                    account = a,
                    profiles = profiles,
                    onSwitch = { activate(it) },
                    onAddProfile = { adding = true },
                    onUpdateAccount = { updated, newInfo -> updateAccount(updated, newInfo) },
                    onSwitchProfile = { pickingProfile = true }
                ) {
                    // Déconnexion = on retire ce profil et ses données ; s'il en reste un autre, on bascule dessus.
                    PlaybackHost.closePip()
                    ViewerProfileStore.clearAccount(ctx, a)
                    Catalog.wipe(ctx.cacheDir)
                    Catalog.clear()
                    EpisodesCache.clear()
                    val next = AccountStore.remove(ctx, a)
                    activate(next)
                }
            }
        }
    }
}
@Composable
fun LoginField(label: String, value: String, onChange: (String) -> Unit, password: Boolean = false, uri: Boolean = false) {
    Text(label, color = SX.Muted, fontSize = 10.5.sp, modifier = Modifier.padding(bottom = 4.dp))
    GlassInputBox(
        value = value,
        onValueChange = onChange,
        shape = RoundedCornerShape(12.dp),
        password = password,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (password) KeyboardType.Password else if (uri) KeyboardType.Uri else KeyboardType.Ascii,
            imeAction = ImeAction.Next
        ),
        horizontalPadding = 12.dp,
        verticalPadding = 10.dp,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(10.dp))
}

@Composable
fun LoginScreen(onCancel: (() -> Unit)? = null, onSuccess: (Account, AccountInfo?) -> Unit) {
    var showReceive by remember { mutableStateOf(false) }
    if (onCancel != null) androidx.activity.compose.BackHandler(onBack = onCancel)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val savedLists = remember { M3uStore.findAllAcrossProfiles(ctx) }
    var tab by remember { mutableIntStateOf(if (savedLists.isNotEmpty()) 1 else 0) }

    var server by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }

    var m3uName by remember { mutableStateOf(savedLists.firstOrNull()?.name ?: "") }
    var m3uUrl by remember { mutableStateOf(savedLists.firstOrNull()?.url ?: "") }

    var busy by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    var qrUrl by remember { mutableStateOf<String?>(null) }
    var qrReady by remember { mutableStateOf(false) }
    var qrConsumed by remember { mutableStateOf(false) }
    var qrGen by remember { mutableIntStateOf(0) }
    // Identifiants reçus par QR : affichés dans le formulaire, appliqués SEULEMENT quand on valide sur la télé
    // (sinon un appareil du même Wi-Fi qui aurait vu le lien pourrait imposer son propre abonnement).
    var qrPending by remember { mutableStateOf(false) }
    var qrMirrors by remember { mutableStateOf<List<String>>(emptyList()) }
    val submitFocus = remember { androidx.compose.ui.focus.FocusRequester() }

    fun submitXtream(srv: String, usr: String, pwd: String, extraMirrors: List<String> = emptyList()) {
        if (busy || srv.isBlank() || usr.isBlank() || pwd.isBlank()) return
        busy = true
        errorText = null
        val norm = XtreamApi.normalize(srv)
        val mirrors = extraMirrors.mapNotNull { extractOrigin(it) }.distinct().filter { it != extractOrigin(norm) }
        val acc = Account(norm, usr.trim(), pwd, mirrors = mirrors)
        scope.launch {
            val (res, i) = XtreamApi.login(acc)
            if (res == LoginResult.OK) {
                busy = false
                onSuccess(acc, i)
                return@launch
            }
            if (res == LoginResult.NETWORK && acc.mirrors.isNotEmpty()) {
                val best = MirrorManager.findWorking(acc, skipActive = true)
                if (best != null) {
                    busy = false
                    onSuccess(acc.withOrigin(best.origin), best.info)
                    return@launch
                }
            }
            busy = false
            errorText = if (res == LoginResult.NETWORK) ctx.getString(R.string.login_error_net)
            else ctx.getString(R.string.login_error_auth)
            if (qrConsumed) qrGen++
        }
    }

    fun submitM3u(nameRaw: String, urlRaw: String, extraMirrors: List<String> = emptyList()) {
        if (busy || urlRaw.isBlank()) return
        busy = true
        errorText = null
        scope.launch {
            val url = urlRaw.trim()
            val extracted = tryExtractXtream(url)?.withMirrors(extraMirrors)
            if (extracted != null) {
                val (res, i) = XtreamApi.login(extracted)
                if (res == LoginResult.OK) {
                    M3uStore.add(ctx, M3uList(nameRaw.ifBlank { extracted.user }, url))
                    busy = false
                    onSuccess(extracted, i)
                    return@launch
                }
                if (res == LoginResult.NETWORK && extracted.mirrors.isNotEmpty()) {
                    val best = MirrorManager.findWorking(extracted, skipActive = true)
                    if (best != null) {
                        val switched = extracted.withOrigin(best.origin)
                        M3uStore.add(ctx, M3uList(nameRaw.ifBlank { switched.user }, replaceOrigin(url, best.origin)))
                        busy = false
                        onSuccess(switched, best.info)
                        return@launch
                    }
                }
            }
            val displayName = nameRaw.trim().ifBlank { ctx.getString(R.string.login_m3u_default) }
            val m3uOrigin = extractOrigin(url)
            val mirrors = extraMirrors.mapNotNull { extractOrigin(it) }.distinct().filter { it != m3uOrigin }
            val chs = parseM3u(url)
            if (chs != null && chs.isNotEmpty()) {
                val acc = Account(
                    server = "m3u://" + url.removePrefix("m3u://"),
                    user = displayName,
                    pass = "",
                    name = displayName,
                    mirrors = mirrors
                )
                M3uStore.add(ctx, M3uList(displayName, url))
                busy = false
                onSuccess(acc, AccountInfo(null, "Actif (Playlist M3U)", 1))
            } else if (mirrors.isNotEmpty()) {
                val baseAcc = Account("m3u://" + url.removePrefix("m3u://"), displayName, "", displayName, mirrors = mirrors)
                val best = MirrorManager.findWorking(baseAcc, skipActive = true)
                if (best != null) {
                    val switched = baseAcc.withOrigin(best.origin)
                    M3uStore.add(ctx, M3uList(displayName, switched.m3uUrl))
                    busy = false
                    onSuccess(switched, best.info)
                } else {
                    busy = false
                    errorText = ctx.getString(R.string.m3u_error)
                    if (qrConsumed) qrGen++
                }
            } else {
                busy = false
                errorText = ctx.getString(R.string.m3u_error)
                if (qrConsumed) qrGen++
            }
        }
    }

    val isCompact = LocalIsCompact.current
    val showQr = !isCompact

    DisposableEffect(qrGen, showQr) {
        if (!showQr) return@DisposableEffect onDispose {}
        qrReady = false
        qrConsumed = false
        qrPending = false
        qrMirrors = emptyList()
        val srv = QrLoginServer(
            onReady = { u -> qrUrl = u; qrReady = true },
            onReceived = { payload ->
                qrConsumed = true
                when (payload) {
                    is QrPayload.Xtream -> {
                        tab = 0
                        server = payload.server
                        user = payload.user
                        pass = payload.pass
                        qrMirrors = payload.mirrors.filterNot { isLocalOrigin(it) }
                        qrPending = true
                        errorText = null
                    }
                    is QrPayload.M3u -> {
                        tab = 1
                        m3uName = payload.name
                        m3uUrl = payload.url
                        qrMirrors = payload.mirrors.filterNot { isLocalOrigin(it) }
                        qrPending = true
                        errorText = null
                    }
                    is QrPayload.Mirrors -> Unit
                }
            },
            onExpired = { qrGen++ }
        )
        srv.start()
        onDispose { srv.close() }
    }

    // Toute modification à la main annule ce qui est venu du QR (en particulier ses serveurs de secours).
    fun dropQr() {
        qrPending = false
        qrMirrors = emptyList()
    }

    LaunchedEffect(qrPending) {
        if (qrPending) {
            delay(80)
            runCatching { submitFocus.requestFocus() }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .cachedDraw(essential = true) {
                drawRect(Brush.verticalGradient(listOf(SX.BgTop, SX.BgBottom)))
                drawRect(Brush.radialGradient(listOf(Color(0x308B5CF6), Color.Transparent), center = androidx.compose.ui.geometry.Offset(size.width * 0.25f, size.height * 0.25f), radius = size.width * 0.55f))
                drawRect(Brush.radialGradient(listOf(Color(0x2206B6D4), Color.Transparent), center = androidx.compose.ui.geometry.Offset(size.width * 0.80f, size.height * 0.78f), radius = size.width * 0.48f))
            }
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
        contentAlignment = Alignment.Center
    ) {
        Row(
            Modifier.padding(horizontal = if (isCompact) 16.dp else 28.dp, vertical = if (isCompact) 12.dp else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
        Column(
            Modifier
                .then(if (isCompact) Modifier.fillMaxWidth().widthIn(max = 460.dp) else Modifier.width(420.dp))
                .glass(RoundedCornerShape(20.dp), 0.9f)
                .verticalScroll(rememberScrollState())
                .padding(if (isCompact) 20.dp else 24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StreamXLogoIcon(Modifier.size(36.dp))
                Spacer(Modifier.width(10.dp))
                androidx.compose.foundation.Image(painterResource(R.drawable.wordmark), contentDescription = "StreamX", modifier = Modifier.height(26.dp))
            }
            Text(stringResource(R.string.login_subtitle), color = SX.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp, bottom = 14.dp))

            // Deux onglets : Xtream ou Playlist M3U
            Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectChip(stringResource(R.string.login_tab_xtream), tab == 0) { tab = 0; errorText = null }
                SelectChip(stringResource(R.string.login_tab_m3u), tab == 1) { tab = 1; errorText = null }
                // Télé neuve : récupérer compte, profils et favoris depuis une autre télé StreamX du même réseau.
                if (!isCompact) SelectChip(stringResource(R.string.set_receive), false) { showReceive = true }
            }
            if (showReceive) TransferReceiveDialog(null) { showReceive = false }

            if (tab == 0) {
                LoginField(stringResource(R.string.login_server), server, { server = it; errorText = null; dropQr() }, uri = true)
                LoginField(stringResource(R.string.login_user), user, { user = it; errorText = null; dropQr() })
                LoginField(stringResource(R.string.login_pass), pass, { pass = it; errorText = null; dropQr() }, password = true)

                if (qrPending) QrReceivedHint(qrMirrors)
                PillButton(
                    if (busy) stringResource(R.string.logging_in) else stringResource(R.string.login_button),
                    true, Modifier.fillMaxWidth().focusRequester(submitFocus)
                ) { submitXtream(server, user, pass, if (qrPending) qrMirrors else emptyList()) }
            } else {
                if (savedLists.isNotEmpty()) {
                    Text(stringResource(R.string.login_saved_playlist), color = SX.Text2, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 6.dp))
                    savedLists.take(2).forEach { saved ->
                        val cardShape = RoundedCornerShape(12.dp)
                        Row(
                            Modifier.fillMaxWidth()
                                .tvFocus(cardShape) {
                                    if (!busy) {
                                        busy = true
                                        errorText = null
                                        scope.launch {
                                            val url = saved.url.trim()
                                            val extracted = tryExtractXtream(url)
                                            if (extracted != null) {
                                                val (res, i) = XtreamApi.login(extracted)
                                                if (res == LoginResult.OK) {
                                                    busy = false
                                                    onSuccess(extracted, i)
                                                    return@launch
                                                }
                                            }
                                            val acc = Account(
                                                server = "m3u://" + url.removePrefix("m3u://"),
                                                user = saved.name.ifBlank { "Playlist M3U" },
                                                pass = "",
                                                name = saved.name.ifBlank { "Playlist M3U" }
                                            )
                                            busy = false
                                            onSuccess(acc, AccountInfo(null, "Actif (Playlist M3U)", 1))
                                        }
                                    }
                                }
                                .glass(cardShape, 0.95f)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(androidx.compose.material.icons.Icons.Filled.PlayArrow, null, tint = SX.Text2, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(saved.name.ifBlank { stringResource(R.string.login_m3u_default) }, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(runCatching { java.net.URI(saved.url).host }.getOrNull() ?: "playlist", color = SX.Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)   // l'hôte seulement : l'adresse complète contient souvent des identifiants
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(R.string.login_other_m3u), color = SX.Muted, fontSize = 10.5.sp, modifier = Modifier.padding(bottom = 6.dp))
                }

                LoginField(stringResource(R.string.login_m3u_name), m3uName, { m3uName = it; errorText = null; dropQr() })
                LoginField(stringResource(R.string.login_m3u_url), m3uUrl, { m3uUrl = it; errorText = null; dropQr() }, uri = true)

                if (qrPending) QrReceivedHint(qrMirrors)
                PillButton(
                    if (busy) stringResource(R.string.login_m3u_loading) else stringResource(R.string.login_m3u_button),
                    true, Modifier.fillMaxWidth().focusRequester(submitFocus)
                ) { submitM3u(m3uName, m3uUrl, if (qrPending) qrMirrors else emptyList()) }
            }

            if (onCancel != null) {
                Spacer(Modifier.height(8.dp))
                PillButton(stringResource(R.string.cancel), false, Modifier.fillMaxWidth()) { onCancel() }
            }

            if (errorText != null) {
                Text(errorText!!, color = SX.Danger, fontSize = 11.sp, modifier = Modifier.padding(top = 10.dp))
            }
        }

        if (showQr) Column(
            Modifier
                .width(280.dp)
                .glass(RoundedCornerShape(20.dp), 0.9f)
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.QrCode2, null, tint = SX.Turquoise, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.qr_title), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.qr_sub),
                color = SX.Muted, fontSize = 11.5.sp, textAlign = TextAlign.Center, lineHeight = 16.sp
            )
            Spacer(Modifier.height(14.dp))
            val u = qrUrl
            when {
                qrConsumed && qrPending && !busy -> {
                    Column(Modifier.size(156.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text(
                            stringResource(R.string.qr_received_check),
                            color = SX.Turquoise, fontSize = 12.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(10.dp))
                        ActionChip(stringResource(R.string.qr_new_code)) {
                            // Efface aussi ce que le téléphone avait rempli.
                            if (tab == 0) { server = ""; user = ""; pass = "" } else { m3uName = ""; m3uUrl = "" }
                            qrPending = false
                            qrMirrors = emptyList()
                            qrGen++
                        }
                    }
                }
                qrConsumed && busy -> {
                    Box(Modifier.size(156.dp), contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(R.string.qr_received),
                            color = SX.Turquoise, fontSize = 12.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center
                        )
                    }
                }
                u != null -> {
                    QrCodeImage(u, size = 156.dp)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        u,
                        color = SX.Muted, fontSize = 10.5.sp, textAlign = TextAlign.Center,
                        maxLines = 3, overflow = TextOverflow.Ellipsis
                    )
                }
                qrReady -> {
                    Text(
                        stringResource(R.string.qr_no_wifi),
                        color = SX.Muted, fontSize = 11.5.sp, textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(10.dp))
                    ActionChip(stringResource(R.string.retry)) { qrGen++ }
                }
            }
        }
        }
    }
}

/** Version courte pour la carte Abonnement de la barre latérale (« Jusqu'au 08/11/2026 »). */
@Composable
fun expiryShort(info: AccountInfo?): String {
    if (info == null) return stringResource(R.string.not_connected)
    if (info.status.contains("M3U", ignoreCase = true)) return stringResource(R.string.playlist_active_short)
    val exp = info.expMillis ?: return stringResource(R.string.unlimited)
    val date = DateFormat.getDateInstance(DateFormat.SHORT).format(Date(exp))
    return stringResource(if (exp < System.currentTimeMillis()) R.string.expired_short else R.string.active_short, date)
}

@Composable
fun expiryText(info: AccountInfo?): String {
    if (info == null) return stringResource(R.string.not_connected)
    if (info.status.contains("M3U", ignoreCase = true)) return stringResource(R.string.playlist_active_long)
    val exp = info.expMillis ?: return stringResource(R.string.unlimited)
    val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(exp))
    return stringResource(if (exp < System.currentTimeMillis()) R.string.expired_on else R.string.active_until, date)
}

/** Rappel affiché quand des identifiants viennent d'arriver par QR : rien n'est appliqué sans validation sur la télé. */
@Composable
private fun QrReceivedHint(mirrors: List<String>) {
    Text(
        stringResource(R.string.qr_received_check),
        color = SX.Turquoise, fontSize = 11.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(bottom = if (mirrors.isEmpty()) 8.dp else 2.dp)
    )
    // Les serveurs de secours reçus sont montrés : ils recevront les identifiants si le serveur principal ne répond pas.
    if (mirrors.isNotEmpty()) {
        Text(
            stringResource(R.string.qr_received_mirrors, mirrors.joinToString(", ") { originDisplay(it) }),
            color = SX.Muted, fontSize = 10.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(bottom = 8.dp)
        )
    }
}
