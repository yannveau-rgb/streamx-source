package eu.streamx.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Transfert d'une télé à l'autre (profils, favoris, historique, catégories masquées, réglages, compte IPTV en option).
 *
 * Sens retenu : la télé DESTINATION lance un mini-serveur HTTP (lié à son adresse Wi-Fi/Ethernet, comme QrLogin.kt) et affiche
 * son adresse + un code à 6 chiffres. La SOURCE n'a qu'à choisir la télé (découverte NSD) ou taper l'adresse, puis le code.
 * La charge est chiffrée en AES-256-GCM avec une clé issue d'un échange J-PAKE authentifié par le code (voir TransferPake.kt) :
 * écouter le réseau, ou se faire passer pour l'autre télé, ne permet pas de retrouver le code ni les données.
 * La destination refuse après 5 essais de code, n'accepte qu'un seul envoi, expire au bout de 10 minutes, puis affiche un
 * récapitulatif : rien n'est écrit avant la validation à la télécommande.
 */

private const val XFER_PORT = 38477
private const val XFER_MAX_TRIES = 5
private const val XFER_MAX_BODY = 6 * 1024 * 1024
private const val XFER_MAX_ROUND = 16 * 1024
private const val XFER_AAD = "streamx-transfer-v2"
private const val XFER_TTL_MS = 10 * 60 * 1000L
private const val XFER_SERVICE_TYPE = "_streamx-xfer._tcp."
/** Format des données transférées. */
private const val XFER_VERSION = 1
/** Protocole d'échange : 2 = J-PAKE (la v1, clé dérivée du code, n'est plus acceptée). */
private const val XFER_PROTO = 2
private const val XFER_MAX_FAVS = 3000
private const val XFER_MAX_HIDDEN = 5000

private fun xferDeviceName(): String {
    val mfg = Build.MANUFACTURER.trim().replaceFirstChar { it.uppercase() }
    val model = Build.MODEL.trim()
    return if (mfg.isEmpty() || model.startsWith(mfg, ignoreCase = true)) model else "$mfg $model"
}

// ---------------------------------------------------------------------------------------------------------------------
// Chiffrement
// ---------------------------------------------------------------------------------------------------------------------

internal object TransferCrypto {
    private val rnd = SecureRandom()

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { rnd.nextBytes(it) }

    /** Renvoie l'enveloppe JSON {"v":2,"iv":…,"ct":…}. */
    fun seal(plain: ByteArray, key: SecretKeySpec): String {
        val iv = randomBytes(12)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        c.updateAAD(XFER_AAD.toByteArray(Charsets.UTF_8))
        val ct = c.doFinal(plain)
        return JSONObject().put("v", XFER_PROTO)
            .put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
            .put("ct", Base64.encodeToString(ct, Base64.NO_WRAP)).toString()
    }

    /** Null si l'enveloppe est illisible ou si le code (donc la clé) est faux : le tag GCM ne correspond pas. */
    fun open(envelope: String, key: SecretKeySpec): ByteArray? = try {
        val o = JSONObject(envelope)
        val iv = Base64.decode(o.getString("iv"), Base64.NO_WRAP)
        val ct = Base64.decode(o.getString("ct"), Base64.NO_WRAP)
        if (iv.size != 12) null else {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            c.updateAAD(XFER_AAD.toByteArray(Charsets.UTF_8))
            c.doFinal(ct)
        }
    } catch (_: Exception) {
        null
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// Données : export, lecture du récapitulatif, application
// ---------------------------------------------------------------------------------------------------------------------

class TransferSummary(
    val device: String,
    val viewers: Int,
    val favs: Int,
    val history: Int,
    val hidden: Int,
    val hasSettings: Boolean,
    val accountHost: String?,
    val accountUser: String?
)

class TransferParsed(val json: JSONObject, val summary: TransferSummary)

class TransferOutcome(val ok: Boolean, val errorRes: Int = 0, val skippedViewers: Int = 0)

internal object TransferData {
    private fun pn(base: String, ns: String) = if (ns.isEmpty()) base else base + "_" + ns

    private fun favToJson(f: Fav) = JSONObject().put("kind", f.kind).put("id", f.id).put("name", f.name)
        .put("image", f.image ?: "").put("ext", f.ext ?: "").put("cat", f.cat).put("rating", f.rating.toDouble()).put("hub", f.hub)

    private fun jsonToFav(o: JSONObject) = Fav(
        kind = o.optString("kind"), id = o.optString("id"), name = o.optString("name"),
        image = o.optString("image").ifEmpty { null }, ext = o.optString("ext").ifEmpty { null },
        cat = o.optString("cat"), rating = o.optDouble("rating", 0.0).toFloat(), hub = o.optString("hub")
    )

    private fun watchToJson(w: Watch) = History.toJson(w)

    private fun jsonToWatch(o: JSONObject): Watch? {
        val key = o.optString("key"); val title = o.optString("title"); val url = o.optString("url")
        if (key.isBlank() || url.isBlank()) return null
        return Watch(key, title, o.optString("image").takeIf { it.isNotBlank() }, url, o.optLong("pos"), o.optLong("dur"), o.optString("kind"), o.optString("cat"), o.optLong("at"))
    }

    private fun readFavsRaw(c: Context, ns: String): List<Fav> {
        val raw = c.getSharedPreferences(pn("streamx_favs", ns), Context.MODE_PRIVATE).getString("items", null) ?: return emptyList()
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::jsonToFav) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Null = historique chiffré illisible (Keystore indisponible) : on ne touche à rien. */
    private fun readHistoryRaw(c: Context, ns: String): List<Watch>? {
        val raw = c.getSharedPreferences(pn("streamx_history", ns), Context.MODE_PRIVATE).getString("list", "[]") ?: "[]"
        val plain = SecretBox.decrypt(raw) ?: return null
        return try {
            val a = JSONArray(plain)
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::jsonToWatch) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun readSeenRaw(c: Context, ns: String): Set<String> =
        c.getSharedPreferences(pn("streamx_seen", ns), Context.MODE_PRIVATE).getStringSet("keys", emptySet())?.toSet() ?: emptySet()

    private fun readHiddenRaw(c: Context, ns: String, k: Kind): Set<String> =
        c.getSharedPreferences(pn("streamx_hidden", ns), Context.MODE_PRIVATE).getStringSet(k.key, emptySet())?.toSet() ?: emptySet()

    /** Fuite possible d'identifiants dans une adresse d'historique (compte M3U, ou marqueurs {u}/{p} non appliqués). */
    private fun leaks(a: Account, url: String): Boolean {
        if (a.pass.length < 3) return false
        return url.contains(a.pass) || url.contains(URLEncoder.encode(a.pass, "UTF-8"))
    }

    private fun exportViewer(c: Context, account: Account, v: ViewerProfile, includeAccount: Boolean): JSONObject {
        val active = v.ns == Profile.ns
        // Profil actif : on passe par les magasins (caches à jour) ; les autres sont lus tels qu'enregistrés.
        val favs = (if (active) Favorites.load(c) else readFavsRaw(c, v.ns))
            // Playlist M3U : l'identifiant d'une chaîne favorite est son adresse, qui contient souvent les identifiants.
            .filter { includeAccount || !(account.isM3u && it.id.contains("://")) }
            .filter { includeAccount || !leaks(account, it.id) }
        val hist = (if (active) History.load(c) else readHistoryRaw(c, v.ns) ?: emptyList())
            // Une playlist M3U garde l'identifiant dans l'adresse : son historique ne part qu'avec le compte coché.
            .filter { includeAccount || !account.isM3u }
            .map { it.copy(url = maskUrl(account, it.url)) }
            .filter { includeAccount || !leaks(account, it.url) }
        val seen = if (active) History.seen(c) else readSeenRaw(c, v.ns)
        val hidden = JSONObject()
        for (k in Kind.entries) {
            val ids = if (active) HiddenStore.load(c, k) else readHiddenRaw(c, v.ns, k)
            hidden.put(k.key, JSONArray(ids.take(XFER_MAX_HIDDEN)))
        }
        return JSONObject()
            .put("name", v.name).put("color", v.colorIdx).put("kids", v.kids).put("avatar", v.avatarId)
            .put("favs", JSONArray().also { a -> favs.take(XFER_MAX_FAVS).forEach { a.put(favToJson(it)) } })
            .put("history", JSONArray().also { a -> hist.forEach { a.put(watchToJson(it)) } })
            .put("seen", JSONArray(seen.take(XFER_MAX_HIDDEN)))
            .put("hidden", hidden)
    }

    /** Construit la charge JSON (version 1). Le compte IPTV n'y figure que si [includeAccount] est vrai. */
    fun build(c: Context, account: Account?, includeAccount: Boolean): JSONObject {
        val root = JSONObject().put("app", "streamx").put("v", XFER_VERSION)
            .put("ver", BuildConfig.VERSION_NAME).put("device", xferDeviceName()).put("created", System.currentTimeMillis())
        val viewers = JSONArray()
        if (account != null) {
            for (v in ViewerProfileStore.loadAll(c, account)) viewers.put(exportViewer(c, account, v, includeAccount))
        }
        root.put("viewers", viewers)
        if (includeAccount && account != null) {
            root.put(
                "account",
                JSONObject().put("server", account.server).put("user", account.user).put("pass", account.pass)
                    .put("name", account.name).put("mirrors", JSONArray(account.mirrors))
            )
        }
        val st = SubtitleStyle.export(c)
        val player = c.getSharedPreferences("streamx_player", Context.MODE_PRIVATE)
        val settings = JSONObject()
            .put("audio", PlayerPrefs.audio(c)).put("subs", PlayerPrefs.subs(c))
            .put("subSize", st.first).put("subBg", st.second).put("subPos", st.third)
        if (player.contains("live_preview")) settings.put("livePreview", player.getBoolean("live_preview", true))
        root.put("settings", settings)
        return root
    }

    private fun len(o: JSONObject, name: String) = o.optJSONArray(name)?.length() ?: 0

    /** Valide la charge reçue et prépare le récapitulatif. Null si elle n'est pas au format attendu. */
    fun parse(text: String): TransferParsed? = try {
        val root = JSONObject(text)
        if (root.optString("app") != "streamx" || root.optInt("v", 0) != XFER_VERSION) null else {
            val viewers = root.optJSONArray("viewers") ?: JSONArray()
            if (viewers.length() > 12) null else {
                var favs = 0; var hist = 0; var hidden = 0
                for (i in 0 until viewers.length()) {
                    val v = viewers.optJSONObject(i) ?: continue
                    favs += len(v, "favs").coerceAtMost(XFER_MAX_FAVS)
                    hist += len(v, "history").coerceAtMost(12)
                    val h = v.optJSONObject("hidden")
                    if (h != null) for (k in Kind.entries) hidden += len(h, k.key).coerceAtMost(XFER_MAX_HIDDEN)
                }
                val acc = root.optJSONObject("account")
                val accHost = acc?.optString("server")?.takeIf { it.isNotBlank() }?.let { s ->
                    if (s.startsWith("m3u://", ignoreCase = true)) "M3U" else s.substringAfter("://").substringBefore("/")
                }
                TransferParsed(
                    root,
                    TransferSummary(
                        device = root.optString("device").take(60), viewers = viewers.length(), favs = favs, history = hist, hidden = hidden,
                        hasSettings = root.optJSONObject("settings") != null,
                        accountHost = accHost, accountUser = acc?.optString("user")?.take(80)
                    )
                )
            }
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Écrit les données reçues. Fusion sans suppression : un profil du même nom reçoit les données en plus des siennes,
     * les autres profils sont ajoutés. Tout est écrit avec commit() car l'application redémarre juste après.
     */
    fun apply(c: Context, current: Account?, root: JSONObject): TransferOutcome {
        try {
            var target = current
            val acc = root.optJSONObject("account")
            if (acc != null) {
                val server = acc.optString("server").trim()
                if (server.isBlank()) return TransferOutcome(false, R.string.xfer_recv_invalid)
                val mirrors = acc.optJSONArray("mirrors")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } } ?: emptyList()
                target = AccountStore.save(
                    c, Account(server = server, user = acc.optString("user"), pass = acc.optString("pass"), name = acc.optString("name"), ns = "", mirrors = mirrors)
                )
            }
            val account = target ?: return TransferOutcome(false, R.string.xfer_err_noacc)

            val viewers = root.optJSONArray("viewers") ?: JSONArray()
            val known = ViewerProfileStore.loadAll(c, account).toMutableList()
            val previouslyActive = ViewerProfileStore.active(c, account)
            var skipped = 0
            for (i in 0 until viewers.length()) {
                val vj = viewers.optJSONObject(i) ?: continue
                val name = vj.optString("name").trim().take(24).ifBlank { c.getString(R.string.viewer_default_name) }
                var dest = known.firstOrNull { it.name.equals(name, ignoreCase = true) }
                if (dest == null) {
                    if (known.size >= ViewerProfileStore.MAX_PROFILES) { skipped++; continue }
                    dest = ViewerProfileStore.add(c, account, name, vj.optInt("color", 0), vj.optBoolean("kids", false), vj.optInt("avatar", 0))
                    known.add(dest)
                }
                mergeViewerData(c, dest.ns, vj)
            }
            ViewerProfileStore.setActive(c, account, previouslyActive)

            root.optJSONObject("settings")?.let { applySettings(c, it) }
            return TransferOutcome(true, 0, skipped)
        } catch (_: Exception) {
            return TransferOutcome(false, R.string.xfer_apply_fail)
        }
    }

    private fun mergeViewerData(c: Context, ns: String, v: JSONObject) {
        // Favoris : les reçus d'abord, sans doublon.
        v.optJSONArray("favs")?.let { a ->
            val incoming = (0 until minOf(a.length(), XFER_MAX_FAVS)).mapNotNull { a.optJSONObject(it)?.let(::jsonToFav) }.filter { it.id.isNotBlank() && it.kind.isNotBlank() }
            if (incoming.isNotEmpty()) {
                val merged = (incoming + readFavsRaw(c, ns)).distinctBy { it.kind + ":" + it.id }.take(XFER_MAX_FAVS)
                val arr = JSONArray().also { j -> merged.forEach { j.put(favToJson(it)) } }
                c.getSharedPreferences(pn("streamx_favs", ns), Context.MODE_PRIVATE).edit().putString("items", arr.toString()).commit()
            }
        }
        // Historique (chiffré au repos comme History.save).
        v.optJSONArray("history")?.let { a ->
            val incoming = (0 until minOf(a.length(), History.MAX_KEPT)).mapNotNull { a.optJSONObject(it)?.let(::jsonToWatch) }
            val existing = readHistoryRaw(c, ns)
            if (incoming.isNotEmpty() && existing != null) {
                // Listes d'une version sans date, ou d'un profil pas encore rouvert depuis la mise à jour : datées comme au chargement.
                val sp = c.getSharedPreferences(pn("streamx_history", ns), Context.MODE_PRIVATE)
                val now = System.currentTimeMillis()
                val merged = History.merge(History.dateUndated(incoming, now), if (sp.getBoolean("dated", false)) existing else History.dateUndated(existing, now))
                val arr = JSONArray().also { j -> merged.forEach { j.put(watchToJson(it)) } }
                val json = arr.toString()
                sp.edit().putString("list", SecretBox.encrypt(json) ?: json).putBoolean("dated", true).commit()
            }
        }
        v.optJSONArray("seen")?.let { a ->
            val incoming = (0 until minOf(a.length(), XFER_MAX_HIDDEN)).map { a.optString(it) }.filter { it.isNotBlank() }
            if (incoming.isNotEmpty()) {
                val merged = HashSet(readSeenRaw(c, ns)).also { it.addAll(incoming) }
                c.getSharedPreferences(pn("streamx_seen", ns), Context.MODE_PRIVATE).edit().putStringSet("keys", merged).commit()
            }
        }
        v.optJSONObject("hidden")?.let { h ->
            for (k in Kind.entries) {
                val a = h.optJSONArray(k.key) ?: continue
                val incoming = (0 until minOf(a.length(), XFER_MAX_HIDDEN)).map { a.optString(it) }.filter { it.isNotBlank() }
                if (incoming.isEmpty()) continue
                val merged = HashSet(readHiddenRaw(c, ns, k)).also { it.addAll(incoming) }
                c.getSharedPreferences(pn("streamx_hidden", ns), Context.MODE_PRIVATE).edit().putStringSet(k.key, merged).commit()
            }
        }
    }

    /**
     * Réglages d'affichage et de lecture. Le mode de performance n'est volontairement pas transféré :
     * il dépend de la puissance de chaque télé.
     */
    private fun applySettings(c: Context, s: JSONObject) {
        s.optString("audio").takeIf { it.isNotBlank() && it.length <= 8 }?.let { PlayerPrefs.setAudio(c, it) }
        s.optString("subs").takeIf { it.isNotBlank() && it.length <= 8 }?.let { PlayerPrefs.setSubs(c, it) }
        if (s.has("livePreview")) PlayerPrefs.setLivePreview(c, s.optBoolean("livePreview", true))
        SubtitleStyle.import(c, s.optString("subSize"), s.optString("subBg"), s.optString("subPos"))
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// Serveur (destination) et client (source)
// ---------------------------------------------------------------------------------------------------------------------

internal class TransferServer(
    private val code: String,
    /** (adresse « ip » ou « ip:port », port) ; adresse nulle si aucun réseau local. */
    private val onReady: (String?, Int) -> Unit,
    private val onLocked: () -> Unit,
    private val onReceived: (String) -> Unit,
    private val onExpired: () -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private val done = AtomicBoolean(false)
    private val locked = AtomicBoolean(false)
    private val tries = AtomicInteger(0)
    /** Échanges en cours (1er tour fait), puis clés des échanges réussis, par identifiant. */
    private val pending = LinkedHashMap<String, TransferPake>()
    private val keys = LinkedHashMap<String, SecretKeySpec>()
    private val slots = Semaphore(4)
    @Volatile private var server: ServerSocket? = null

    fun start() {
        Thread({
            val ip = findLocalIpv4()
            if (ip == null) {
                if (!closed.get()) main.post { if (!closed.get()) onReady(null, 0) }
                return@Thread
            }
            val addr = InetAddress.getByName(ip)
            fun bind(port: Int): ServerSocket? = runCatching {
                ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(addr, port), 8) }
            }.getOrNull()
            val ss = bind(XFER_PORT) ?: bind(0)
            if (ss == null || closed.get()) {
                runCatching { ss?.close() }
                if (!closed.get()) main.post { if (!closed.get()) onReady(null, 0) }
                return@Thread
            }
            server = ss
            val label = if (ss.localPort == XFER_PORT) ip else "$ip:${ss.localPort}"
            main.post { if (!closed.get()) onReady(label, ss.localPort) }
            main.postDelayed({ if (!done.get() && !closed.get()) { close(); onExpired() } }, XFER_TTL_MS)
            while (!closed.get() && !ss.isClosed) {
                val sock = try { ss.accept() } catch (_: Exception) { break }
                if (!slots.tryAcquire()) { runCatching { sock.close() }; continue }
                Thread({ try { handle(sock) } finally { slots.release() } }, "StreamX-Xfer-Client").apply { isDaemon = true }.start()
            }
        }, "StreamX-Xfer-Server").apply { isDaemon = true }.start()
    }

    fun close() {
        if (closed.compareAndSet(false, true)) {
            main.removeCallbacksAndMessages(null)
            runCatching { server?.close() }
        }
    }

    private fun readHead(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        var n = 0
        // Durée totale bornée : un client très lent ne peut pas occuper indéfiniment une place de connexion.
        val deadline = android.os.SystemClock.elapsedRealtime() + 10_000L
        while (n < 8192) {
            if (android.os.SystemClock.elapsedRealtime() > deadline) return null
            val b = input.read()
            if (b < 0) return null
            out.write(b); n++
            val a = out.toByteArray()
            if (a.size >= 4 && a[a.size - 4] == 13.toByte() && a[a.size - 3] == 10.toByte() && a[a.size - 2] == 13.toByte() && a[a.size - 1] == 10.toByte()) {
                return String(a, Charsets.ISO_8859_1)
            }
        }
        return null
    }

    private fun reply(s: Socket, status: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $status\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        val os = s.getOutputStream()
        os.write(head.toByteArray(Charsets.ISO_8859_1))
        os.write(bytes)
        os.flush()
    }

    private fun handle(sock: Socket) {
        sock.use { s ->
            runCatching {
                s.soTimeout = 8_000
                val input = BufferedInputStream(s.getInputStream())
                val head = readHead(input) ?: return
                val lines = head.split("\r\n")
                val first = lines.firstOrNull()?.split(' ') ?: return
                if (first.size < 2) return
                val method = first[0].uppercase()
                val path = first[1].substringBefore('?')
                when {
                    method == "GET" && path == "/xfer/hello" -> reply(
                        s, "200 OK",
                        JSONObject().put("app", "streamx").put("v", XFER_PROTO).put("name", xferDeviceName()).toString()
                    )
                    method == "POST" && (path == "/xfer/r1" || path == "/xfer/r2" || path.startsWith("/xfer/data/")) -> {
                        var len = 0
                        for (l in lines.drop(1)) {
                            val i = l.indexOf(':')
                            if (i > 0 && l.substring(0, i).trim().equals("Content-Length", true)) len = l.substring(i + 1).trim().toIntOrNull() ?: 0
                        }
                        if (refused(s)) return
                        val max = if (path.startsWith("/xfer/data/")) XFER_MAX_BODY else XFER_MAX_ROUND
                        if (len <= 0 || len > max) { reply(s, "413 Payload Too Large", """{"ok":false,"err":"size"}"""); return }
                        val body = readBody(input, len) ?: return
                        when (path) {
                            "/xfer/r1" -> handleRound1(s, body)
                            "/xfer/r2" -> handleRound2(s, body)
                            else -> handleData(s, path.removePrefix("/xfer/data/"), body)
                        }
                    }
                    else -> reply(s, "404 Not Found", """{"ok":false}""")
                }
            }
        }
    }

    private fun readBody(input: InputStream, len: Int): String? {
        val body = ByteArrayOutputStream(len)
        val buf = ByteArray(8192)
        while (body.size() < len) {
            val r = input.read(buf, 0, minOf(buf.size, len - body.size()))
            if (r <= 0) return null
            body.write(buf, 0, r)
        }
        return body.toString(Charsets.UTF_8.name())
    }

    /** Vrai (et réponse déjà envoyée) si la télé n'accepte plus rien : envoi déjà reçu ou code verrouillé. */
    private fun refused(s: Socket): Boolean {
        if (done.get()) { reply(s, "409 Conflict", """{"ok":false,"err":"used"}"""); return true }
        if (locked.get()) { reply(s, "429 Too Many Requests", """{"ok":false,"err":"locked"}"""); return true }
        return false
    }

    private fun badRequest(s: Socket) = reply(s, "400 Bad Request", """{"ok":false}""")

    /** 1er tour : la source se présente. Rien ici ne permet de tester un code, donc rien n'est compté. */
    private fun handleRound1(s: Socket, body: String) {
        val answer = runCatching {
            val pake = TransferPake(source = false, code = code)
            val r1 = pake.round1()
            pake.acceptRound1(JSONObject(body).getString("r1"))
            val r2 = pake.round2()
            val id = TransferCrypto.randomBytes(16).joinToString("") { "%02x".format(it) }
            synchronized(pending) {
                // Quelques échanges ouverts au plus : le plus ancien cède la place.
                while (pending.size >= 4) pending.remove(pending.keys.first())
                pending[id] = pake
            }
            JSONObject().put("ok", true).put("id", id).put("r1", r1).put("r2", r2).toString()
        }.getOrNull()
        if (answer == null) badRequest(s) else reply(s, "200 OK", answer)
    }

    /** 2e tour : la source prouve qu'elle connaît le code. C'est le seul endroit où un code peut être essayé, une fois par échange. */
    private fun handleRound2(s: Socket, body: String) {
        val o = runCatching { JSONObject(body) }.getOrNull()
        val id = o?.optString("id").orEmpty()
        val pake = synchronized(pending) { pending.remove(id) }
        if (o == null || pake == null) { badRequest(s); return }
        // Chaque tentative compte dès qu'elle commence : des envois parallèles ne contournent pas la limite.
        val n = tries.incrementAndGet()
        if (n > XFER_MAX_TRIES) { lock(); reply(s, "429 Too Many Requests", """{"ok":false,"err":"locked"}"""); return }
        val proof = runCatching {
            pake.acceptRound2(o.getString("r2"))
            // Preuve préparée avant la vérification (ordre imposé par J-PAKE), mais envoyée seulement si le code est bon.
            val mine = pake.proof()
            pake.acceptProof(o.getString("r3"))
            mine
        }.getOrNull()
        if (proof == null) {
            val left = (XFER_MAX_TRIES - n).coerceAtLeast(0)
            if (left == 0) lock()
            reply(s, "403 Forbidden", JSONObject().put("ok", false).put("err", if (left == 0) "locked" else "code").put("left", left).toString())
            return
        }
        tries.decrementAndGet()
        synchronized(keys) {
            while (keys.size >= 4) keys.remove(keys.keys.first())
            keys[id] = pake.key()
        }
        reply(s, "200 OK", JSONObject().put("ok", true).put("r3", proof).toString())
    }

    private fun handleData(s: Socket, id: String, body: String) {
        val k = synchronized(keys) { keys[id] }
        val plain = if (k != null) TransferCrypto.open(body, k) else null
        if (plain == null) { badRequest(s); return }
        if (!done.compareAndSet(false, true)) { reply(s, "409 Conflict", """{"ok":false,"err":"used"}"""); return }
        reply(s, "200 OK", """{"ok":true}""")
        close()
        val text = String(plain, Charsets.UTF_8)
        main.post { onReceived(text) }
    }

    private fun lock() {
        if (locked.compareAndSet(false, true)) {
            close()
            main.post { onLocked() }
        }
    }
}

internal sealed interface TransferSendResult {
    data object Ok : TransferSendResult
    data class BadCode(val left: Int) : TransferSendResult
    data object Locked : TransferSendResult
    data object Used : TransferSendResult
    data object BadAddress : TransferSendResult
    data object Unreachable : TransferSendResult
    data object VersionMismatch : TransferSendResult
    data object TooBig : TransferSendResult
    data object Failed : TransferSendResult
}

internal object TransferClient {
    /** « 192.168.1.28 » ou « 192.168.1.28:38477 » (un http:// éventuel est toléré). Seules les adresses du réseau local sont acceptées. */
    fun parseAddress(input: String): Pair<String, Int>? {
        val s = input.trim().removePrefix("http://").trimEnd('/')
        if (s.isEmpty() || s.contains('/') || s.contains(' ')) return null
        val host = s.substringBefore(':')
        val port = if (s.contains(':')) s.substringAfter(':').toIntOrNull() ?: return null else XFER_PORT
        if (port !in 1..65535 || host.isBlank()) return null
        if (!isLocalOrigin("http://$host") || host.equals("localhost", true) || host.startsWith("127.")) return null
        return host to port
    }

    private fun call(url: String, body: String?): Pair<Int, String> {
        val c = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 4_000; readTimeout = 20_000 }
        try {
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                c.requestMethod = "POST"
                c.doOutput = true
                c.setFixedLengthStreamingMode(bytes.size)
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(bytes) }
            }
            val status = c.responseCode
            val st = if (status == 200) c.inputStream else c.errorStream
            return status to runCatching { st?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull().orEmpty()
        } finally {
            c.disconnect()
        }
    }

    private fun failure(status: Int, text: String): TransferSendResult = when (status) {
        403 -> {
            val left = runCatching { JSONObject(text).optInt("left", 0) }.getOrDefault(0)
            if (left <= 0) TransferSendResult.Locked else TransferSendResult.BadCode(left)
        }
        409 -> TransferSendResult.Used
        413 -> TransferSendResult.TooBig
        429 -> TransferSendResult.Locked
        else -> TransferSendResult.Failed
    }

    /** Appel bloquant : à lancer hors du fil principal. */
    fun send(address: String, code: String, payload: String): TransferSendResult {
        val (host, port) = parseAddress(address) ?: return TransferSendResult.BadAddress
        val base = "http://$host:$port"
        try {
            val (st0, hello) = call("$base/xfer/hello", null)
            if (st0 != 200) return TransferSendResult.Unreachable
            val h = JSONObject(hello)
            if (h.optString("app") != "streamx") return TransferSendResult.Unreachable
            // Jamais de repli vers l'ancien échange (v1), dont le code se retrouvait hors ligne.
            if (h.optInt("v", 0) != XFER_PROTO) return TransferSendResult.VersionMismatch

            val pake = TransferPake(source = true, code = code)
            val (st1, a1) = call("$base/xfer/r1", JSONObject().put("r1", pake.round1()).toString())
            if (st1 != 200) return failure(st1, a1)
            val o1 = JSONObject(a1)
            val id = o1.getString("id")
            if (!id.matches(Regex("[0-9a-f]{32}"))) return TransferSendResult.Failed
            pake.acceptRound1(o1.getString("r1"))
            val r2 = pake.round2()
            pake.acceptRound2(o1.getString("r2"))
            val (st2, a2) = call("$base/xfer/r2", JSONObject().put("id", id).put("r2", r2).put("r3", pake.proof()).toString())
            if (st2 != 200) return failure(st2, a2)
            // L'autre côté doit prouver à son tour qu'il connaît le code : rien ne part vers une fausse télé.
            pake.acceptProof(JSONObject(a2).getString("r3"))

            val sealed = TransferCrypto.seal(payload.toByteArray(Charsets.UTF_8), pake.key())
            if (sealed.length > XFER_MAX_BODY) return TransferSendResult.TooBig
            val (st3, a3) = call("$base/xfer/data/$id", sealed)
            return if (st3 == 200) TransferSendResult.Ok else failure(st3, a3)
        } catch (_: java.io.IOException) {
            return TransferSendResult.Unreachable
        } catch (_: Exception) {
            return TransferSendResult.Failed
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// Découverte facultative (NSD) : si elle échoue, la saisie de l'adresse reste possible.
// ---------------------------------------------------------------------------------------------------------------------

internal class TransferPeer(val name: String, val host: String, val port: Int) {
    val address: String get() = if (port == XFER_PORT) host else "$host:$port"
}

internal class TransferAdvertiser(ctx: Context, private val port: Int) {
    private val nsd = ctx.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var listener: NsdManager.RegistrationListener? = null

    fun start() {
        val l = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
        }
        val info = NsdServiceInfo().apply {
            serviceName = "StreamX " + xferDeviceName().take(40)
            serviceType = XFER_SERVICE_TYPE
            setPort(port)
        }
        runCatching { nsd?.registerService(info, NsdManager.PROTOCOL_DNS_SD, l); listener = l }
    }

    fun stop() {
        val l = listener ?: return
        listener = null
        runCatching { nsd?.unregisterService(l) }
    }
}

internal class TransferFinder(ctx: Context, private val onChange: (List<TransferPeer>) -> Unit) {
    private val nsd = ctx.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val main = Handler(Looper.getMainLooper())
    private val peers = LinkedHashMap<String, TransferPeer>()
    private val queue = java.util.ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var listener: NsdManager.DiscoveryListener? = null
    @Volatile private var stopped = false

    private fun publish() {
        val snapshot = synchronized(peers) { peers.values.toList() }
        main.post { if (!stopped) onChange(snapshot) }
    }

    @Synchronized
    private fun pump() {
        if (resolving || stopped) return
        val si = queue.poll() ?: return
        resolving = true
        val ok = runCatching {
            nsd?.resolveService(si, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = finished()
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val h = serviceInfo.host
                    if (h is Inet4Address && !h.isLoopbackAddress && serviceInfo.port > 0) {
                        val ip = h.hostAddress
                        if (ip != null && ip != findLocalIpv4()) {
                            synchronized(peers) { peers[serviceInfo.serviceName] = TransferPeer(serviceInfo.serviceName.removePrefix("StreamX ").trim(), ip, serviceInfo.port) }
                            publish()
                        }
                    }
                    finished()
                }
            })
        }.isSuccess
        if (!ok) resolving = false
    }

    private fun finished() {
        synchronized(this) { resolving = false }
        pump()
    }

    fun start() {
        val l = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                synchronized(this@TransferFinder) { queue.add(serviceInfo) }
                pump()
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                synchronized(peers) { peers.remove(serviceInfo.serviceName) }
                publish()
            }
        }
        runCatching { nsd?.discoverServices(XFER_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l); listener = l }
    }

    fun stop() {
        stopped = true
        main.removeCallbacksAndMessages(null)
        val l = listener ?: return
        listener = null
        runCatching { nsd?.stopServiceDiscovery(l) }
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// Écrans
// ---------------------------------------------------------------------------------------------------------------------

/** Télé SOURCE : choisir la télé (ou taper son adresse), saisir le code affiché par la destination, envoyer. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TransferSendDialog(account: Account?, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var addr by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var includeAccount by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var peers by remember { mutableStateOf<List<TransferPeer>>(emptyList()) }
    val firstFocus = remember { FocusRequester() }

    DisposableEffect(Unit) {
        val finder = TransferFinder(ctx) { peers = it }
        finder.start()
        onDispose { finder.stop() }
    }
    LaunchedEffect(Unit) { delay(80); runCatching { firstFocus.requestFocus() } }

    val errAddr = stringResource(R.string.xfer_err_addr)
    val errCode = stringResource(R.string.xfer_err_code)
    val errUnreach = stringResource(R.string.xfer_err_unreach)
    val errVersion = stringResource(R.string.xfer_err_version)
    val errLocked = stringResource(R.string.xfer_err_locked)
    val errUsed = stringResource(R.string.xfer_err_used)
    val errBig = stringResource(R.string.xfer_err_toobig)
    val errGeneric = stringResource(R.string.xfer_err_generic)
    val okMsg = stringResource(R.string.xfer_sent)
    val sendingMsg = stringResource(R.string.xfer_sending)

    fun doSend() {
        if (busy || sent) return
        if (TransferClient.parseAddress(addr) == null) { status = errAddr; return }
        if (code.length != 6) { status = errCode; return }
        busy = true
        status = sendingMsg
        val app = ctx.applicationContext
        val a = addr
        val c = code
        val withAccount = includeAccount && account != null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val payload = TransferData.build(app, account, withAccount).toString()
                TransferClient.send(a, c, payload)
            }
            busy = false
            when (result) {
                TransferSendResult.Ok -> { sent = true; status = okMsg }
                is TransferSendResult.BadCode -> status = app.getString(R.string.xfer_err_bad, result.left)
                TransferSendResult.Locked -> status = errLocked
                TransferSendResult.Used -> status = errUsed
                TransferSendResult.BadAddress -> status = errAddr
                TransferSendResult.Unreachable -> status = errUnreach
                TransferSendResult.VersionMismatch -> status = errVersion
                TransferSendResult.TooBig -> status = errBig
                TransferSendResult.Failed -> status = errGeneric
            }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color(0xD805060F)).imePadding(), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth(0.92f)
                    .heightIn(max = 520.dp)
                    .glass(RoundedCornerShape(SX.RPanel), 1.1f)
                    .background(Color(0xF51C1D21))
                    .padding(22.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(stringResource(R.string.xfer_send_title), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.xfer_send_sub), color = SX.Muted, fontSize = 11.sp)
                    }
                    ActionChip(stringResource(R.string.back), Modifier.focusRequester(firstFocus)) { onDismiss() }
                }
                Spacer(Modifier.height(12.dp))

                Text(
                    stringResource(if (peers.isEmpty()) R.string.xfer_searching else R.string.xfer_found),
                    color = SX.Muted, fontSize = 10.5.sp, modifier = Modifier.padding(bottom = 6.dp)
                )
                if (peers.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        peers.forEach { p ->
                            SelectChip(p.name + " · " + p.host, addr == p.address) { addr = p.address }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }
                LoginField(stringResource(R.string.xfer_addr_label), addr, { addr = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ':' }.take(21) }, uri = true)
                LoginField(stringResource(R.string.xfer_code_label), code, { code = it.filter { ch -> ch.isDigit() }.take(6) })

                Text(stringResource(R.string.xfer_include_acc), color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.xfer_include_acc_sub), color = SX.Muted, fontSize = 10.5.sp, modifier = Modifier.padding(top = 2.dp, bottom = 7.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    SelectChip(stringResource(R.string.xfer_no), !includeAccount) { includeAccount = false }
                    if (account != null) SelectChip(stringResource(R.string.xfer_yes), includeAccount) { includeAccount = true }
                }
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.xfer_what), color = SX.Muted, fontSize = 10.5.sp)

                if (status != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(status.orEmpty(), color = if (sent) SX.Turquoise else SX.Text2, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!sent) PillButton(stringResource(if (busy) R.string.xfer_sending_btn else R.string.xfer_send_btn), true) { doSend() }
                    PillButton(stringResource(if (sent) R.string.xfer_close else R.string.cancel), sent) { onDismiss() }
                }
            }
        }
    }
}

/**
 * Télé DESTINATION : affiche son adresse et un code à 6 chiffres, attend l'envoi, montre un récapitulatif et n'écrit
 * qu'après validation. Utilisable aussi depuis l'écran de connexion (account = null) : le compte IPTV doit alors être inclus.
 */
@Composable
fun TransferReceiveDialog(account: Account?, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var gen by remember { mutableIntStateOf(0) }
    val code = remember(gen) { String.format(java.util.Locale.ROOT, "%06d", SecureRandom().nextInt(1_000_000)) }
    var address by remember(gen) { mutableStateOf<String?>(null) }
    var ready by remember(gen) { mutableStateOf(false) }
    var locked by remember(gen) { mutableStateOf(false) }
    var parsed by remember { mutableStateOf<TransferParsed?>(null) }
    var invalid by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val actionFocus = remember { FocusRequester() }

    DisposableEffect(gen) {
        var adv: TransferAdvertiser? = null
        val srv = TransferServer(
            code,
            onReady = { a, port ->
                address = a
                ready = true
                if (a != null) adv = TransferAdvertiser(ctx, port).also { it.start() }
            },
            onLocked = { locked = true },
            onReceived = { text ->
                // Jusqu'à 6 Mo de JSON : analysé hors du fil de l'interface.
                scope.launch {
                    val p = withContext(Dispatchers.Default) { TransferData.parse(text) }
                    if (p == null) { invalid = true; gen++ } else { parsed = p; invalid = false }
                }
            },
            onExpired = { gen++ }
        )
        srv.start()
        onDispose { srv.close(); adv?.stop() }
    }
    LaunchedEffect(parsed, locked, ready) { delay(80); runCatching { actionFocus.requestFocus() } }

    val doneMsg = stringResource(R.string.xfer_done)

    Dialog(onDismissRequest = { if (!applying) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color(0xD805060F)), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth(0.92f)
                    .heightIn(max = 520.dp)
                    .glass(RoundedCornerShape(SX.RPanel), 1.1f)
                    .background(Color(0xF51C1D21))
                    .padding(22.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                val p = parsed
                if (p != null) {
                    val s = p.summary
                    Text(stringResource(R.string.xfer_recap_title), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    if (s.device.isNotBlank()) Text(stringResource(R.string.xfer_recap_from, s.device), color = SX.Muted, fontSize = 11.sp)
                    Spacer(Modifier.height(10.dp))
                    Text(stringResource(R.string.xfer_recap_profiles, s.viewers), color = SX.Text2, fontSize = 12.5.sp)
                    Text(stringResource(R.string.xfer_recap_favs, s.favs), color = SX.Text2, fontSize = 12.5.sp)
                    Text(stringResource(R.string.xfer_recap_hist, s.history), color = SX.Text2, fontSize = 12.5.sp)
                    Text(stringResource(R.string.xfer_recap_hidden, s.hidden), color = SX.Text2, fontSize = 12.5.sp)
                    if (s.hasSettings) Text(stringResource(R.string.xfer_recap_settings), color = SX.Text2, fontSize = 12.5.sp)
                    Spacer(Modifier.height(6.dp))
                    if (s.accountHost != null) {
                        Text(
                            stringResource(R.string.xfer_recap_account, s.accountHost, maskLabel(s.accountUser.orEmpty())),
                            color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold
                        )
                        Text(stringResource(R.string.xfer_recap_account_warn), color = SX.Gold, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
                    } else {
                        Text(stringResource(R.string.xfer_recap_noacc), color = SX.Muted, fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.xfer_recap_merge), color = SX.Muted, fontSize = 10.5.sp)
                    if (result != null) {
                        Spacer(Modifier.height(10.dp))
                        Text(result.orEmpty(), color = SX.Turquoise, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                        // Le focus démarre sur « Refuser » : valider demande un geste volontaire.
                        PillButton(stringResource(R.string.xfer_refuse), false, Modifier.focusRequester(actionFocus)) {
                            if (!applying) { parsed = null; gen++ }
                        }
                        PillButton(stringResource(if (applying) R.string.xfer_applying else R.string.xfer_apply), true) {
                            if (applying) return@PillButton
                            applying = true
                            val app = ctx.applicationContext
                            val json = p.json
                            scope.launch {
                                val out = withContext(Dispatchers.IO) { TransferData.apply(app, account, json) }
                                if (out.ok) {
                                    result = doneMsg + if (out.skippedViewers > 0) " " + app.getString(R.string.xfer_done_skipped, out.skippedViewers) else ""
                                    delay(1800)
                                    AppRestart.restart(app)
                                } else {
                                    result = app.getString(if (out.errorRes != 0) out.errorRes else R.string.xfer_apply_fail)
                                    applying = false
                                }
                            }
                        }
                    }
                } else {
                    Text(stringResource(R.string.xfer_recv_title), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.xfer_recv_sub), color = SX.Muted, fontSize = 11.sp)
                    Spacer(Modifier.height(14.dp))
                    when {
                        locked -> {
                            Text(stringResource(R.string.xfer_recv_locked), color = SX.Danger, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                PillButton(stringResource(R.string.xfer_new_code), true, Modifier.focusRequester(actionFocus)) { gen++ }
                                PillButton(stringResource(R.string.cancel), false) { onDismiss() }
                            }
                        }
                        ready && address == null -> {
                            Text(stringResource(R.string.xfer_recv_nonet), color = SX.Text2, fontSize = 12.5.sp)
                            Spacer(Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                PillButton(stringResource(R.string.retry), true, Modifier.focusRequester(actionFocus)) { gen++ }
                                PillButton(stringResource(R.string.cancel), false) { onDismiss() }
                            }
                        }
                        else -> {
                            Text(stringResource(R.string.xfer_recv_addr), color = SX.Muted, fontSize = 10.5.sp)
                            Text(address ?: "…", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.xfer_recv_code), color = SX.Muted, fontSize = 10.5.sp)
                            Text(
                                code.substring(0, 3) + "\u00A0" + code.substring(3),
                                color = SX.Turquoise, fontSize = 40.sp, fontWeight = FontWeight.Bold, letterSpacing = 6.sp, textAlign = TextAlign.Start
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(stringResource(R.string.xfer_recv_wait), color = SX.Text2, fontSize = 11.5.sp)
                            if (invalid) {
                                Spacer(Modifier.height(8.dp))
                                Text(stringResource(R.string.xfer_recv_invalid), color = SX.Danger, fontSize = 11.5.sp)
                            }
                            Spacer(Modifier.height(14.dp))
                            PillButton(stringResource(R.string.cancel), false, Modifier.focusRequester(actionFocus)) { onDismiss() }
                        }
                    }
                }
            }
        }
    }
}
