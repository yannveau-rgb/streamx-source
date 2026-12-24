package eu.streamx.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Réglage du User-Agent utilisé pour les requêtes IPTV (API Xtream, M3U, lecteur, aperçu direct et différé).
 * Certains serveurs bloquent les User-Agents inconnus : VLC est utilisé par défaut pour une compatibilité maximale.
 */
object NetPrefs {
    private const val PREFS = "streamx_net"
    private const val KEY_UA = "ua_preset"
    const val PRESET_VLC = "vlc"
    const val PRESET_SMARTERS = "smarters"
    const val PRESET_EXO = "exo"
    const val PRESET_STREAMX = "streamx"

    @Volatile private var currentPreset: String = PRESET_VLC
    var version by mutableIntStateOf(0)

    fun init(c: Context) {
        currentPreset = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_UA, PRESET_VLC) ?: PRESET_VLC
    }

    fun preset(c: Context): String {
        val v = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_UA, PRESET_VLC) ?: PRESET_VLC
        currentPreset = v
        return v
    }

    fun setPreset(c: Context, preset: String) {
        currentPreset = preset
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_UA, preset).apply()
        LivePreviewHost.stop()
        PlaybackHost.closePip()
        version++
    }

    fun userAgent(preset: String = currentPreset): String = when (preset) {
        PRESET_SMARTERS -> "IPTVSmartersPlayer"
        PRESET_EXO -> "ExoPlayerLib/2.19.1 (Linux; Android)"
        PRESET_STREAMX -> "StreamX/" + BuildConfig.VERSION_NAME
        else -> "VLC/3.0.20 LibVLC/3.0.20"
    }
}

/**
 * Client HTTP partagé (OkHttp) pour les appels IPTV (API Xtream & M3U).
 * Suit automatiquement les redirections HTTP <-> HTTPS et applique le User-Agent configuré.
 */
object XtreamHttp {
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private fun client(connectTimeoutMs: Int, readTimeoutMs: Int): OkHttpClient {
        if (connectTimeoutMs == 10_000 && readTimeoutMs == 30_000) return baseClient
        return baseClient.newBuilder()
            .connectTimeout(connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .build()
    }

    private fun request(url: String): Request = Request.Builder()
        .url(url)
        .header("User-Agent", NetPrefs.userAgent())
        .header("Accept", "*/*")
        .build()

    /**
     * Teste une adresse de flux : code HTTP et premiers octets (sans tout télécharger).
     * Renvoie null si le serveur ne répond pas. Sert à choisir une adresse de replay qui marche vraiment.
     */
    fun probe(url: String, timeoutMs: Int = 8_000): Pair<Int, ByteArray>? = runCatching {
        client(timeoutMs, timeoutMs).newCall(request(url)).execute().use { resp ->
            val head = if (resp.isSuccessful) resp.body?.byteStream()?.use { s ->
                val b = ByteArray(2048); var n = 0
                while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }
                b.copyOf(n)
            } ?: ByteArray(0) else ByteArray(0)
            resp.code to head
        }
    }.getOrNull()

    /** Télécharge le corps texte d'une URL (lève IOException si HTTP >= 400 ou erreur réseau). */
    fun getText(url: String, readTimeoutMs: Int = 30_000, connectTimeoutMs: Int = 10_000): String {
        client(connectTimeoutMs, readTimeoutMs).newCall(request(url)).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("Empty body")
        }
    }

    /** Télécharge une URL directement dans un fichier (pour les gros catalogues JSON). */
    fun downloadTo(url: String, to: File, readTimeoutMs: Int = 300_000, connectTimeoutMs: Int = 10_000, onCall: (okhttp3.Call) -> Unit = {}) {
        client(connectTimeoutMs, readTimeoutMs).newCall(request(url)).also(onCall).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Empty body")
            body.byteStream().use { input ->
                to.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
            }
        }
    }

    /** Lit un flux ligne par ligne (utilisé pour le parsing M3U en streaming). */
    fun <T> useStream(url: String, readTimeoutMs: Int = 60_000, connectTimeoutMs: Int = 10_000, block: (InputStream) -> T): T {
        client(connectTimeoutMs, readTimeoutMs).newCall(request(url)).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Empty body")
            return body.byteStream().use(block)
        }
    }
}

private val anyUrlRe = Regex("""https?://[^\s<>"'()\[\]{}]+""", RegexOption.IGNORE_CASE)
private val bareHostPortRe = Regex("""\b([a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+(?::\d{2,5})?)\b""", RegexOption.IGNORE_CASE)

/** Extrait l'origine normalisée (`http://hote:port` ou `https://hote`) d'une adresse URL. */
fun extractOrigin(raw: String): String? {
    val trimmed = raw.trim().removePrefix("m3u://").trimEnd('.', ',', ';', ')', ']')
    if (trimmed.isBlank()) return null
    // Un autre protocole explicite (ftp://, rtsp://…) n'est pas un serveur IPTV : on ne le transforme pas en http://.
    if (Regex("^[a-z][a-z0-9+.-]*://", RegexOption.IGNORE_CASE).containsMatchIn(trimmed) &&
        !trimmed.startsWith("http://", true) && !trimmed.startsWith("https://", true)) return null
    val withScheme = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) trimmed else "http://$trimmed"
    return try {
        val uri = URI(withScheme)
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val port = if (uri.port != -1) ":${uri.port}" else ""
        "$scheme://$host$port"
    } catch (_: Exception) {
        null
    }
}

private val originPrefixRe = Regex("""^https?://[^/?#]+""", RegexOption.IGNORE_CASE)

/** Remplace uniquement l'origine (`scheme://host[:port]`) d'une URL tout en conservant chemin et paramètres. */
fun replaceOrigin(fullUrl: String, newOrigin: String): String {
    val cleanOrigin = extractOrigin(newOrigin) ?: return fullUrl
    val raw = fullUrl.trim()
    val hasM3uPrefix = raw.startsWith("m3u://", ignoreCase = true)
    val inner = if (hasM3uPrefix) raw.substring(6) else raw
    val m = originPrefixRe.find(inner) ?: return fullUrl
    val rebuilt = cleanOrigin + inner.substring(m.range.last + 1)
    return if (hasM3uPrefix) "m3u://$rebuilt" else rebuilt
}

/** Extrait toutes les origines serveurs uniques depuis un message texte (liste d'URLs collée depuis le fournisseur). */
fun extractServerOrigins(raw: String): List<String> {
    val out = LinkedHashSet<String>()
    for (m in anyUrlRe.findAll(raw)) {
        extractOrigin(m.value)?.let { out.add(it) }
    }
    if (out.isEmpty()) {
        for (line in raw.lines()) {
            val t = line.trim()
            if (t.isEmpty()) continue
            val direct = extractOrigin(t)
            if (direct != null) {
                out.add(direct)
                continue
            }
            for (m in bareHostPortRe.findAll(t)) {
                extractOrigin(m.groupValues[1])?.let { out.add(it) }
            }
        }
    }
    return out.toList()
}

/** Nom court lisible d'une origine serveur (`exemple.com:8080`). */
fun originDisplay(origin: String): String =
    (extractOrigin(origin) ?: origin).substringAfter("://").substringBefore("/")

private fun hostOf(originOrHost: String): String =
    originOrHost.trim().substringAfter("://").substringBefore('/').substringBefore(':').lowercase()

/**
 * Pool privé de miroirs fourni à la compilation, SCELLÉ (voir sealMirrorPool dans app/build.gradle.kts) :
 * « sel;blob;blob;… », un blob AES-GCM par hôte de la famille, clé = PBKDF2(nom de l'hôte).
 * Un profil ne retrouve la liste que s'il est déjà connecté à l'un de ces hôtes ; l'APK ne révèle aucune adresse.
 */
private object SealedMirrorPool {
    private val parts: List<String> by lazy { BuildConfig.MIRROR_POOL_SEALED.split(';').filter { it.isNotBlank() } }
    /** hôte -> liste déchiffrée (liste vide si cet hôte n'ouvre aucun blob). */
    private val cache = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    fun poolFor(host: String): List<String> {
        if (host.isBlank() || parts.size < 2) return emptyList()
        return cache.getOrPut(host) { open(host) }
    }

    private fun open(host: String): List<String> = try {
        val salt = android.util.Base64.decode(parts[0], android.util.Base64.NO_WRAP)
        val spec = javax.crypto.spec.PBEKeySpec(host.toCharArray(), salt, 10_000, 256)
        val raw = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        val key = javax.crypto.spec.SecretKeySpec(raw, "AES")
        var found: List<String> = emptyList()
        for (blob in parts.drop(1)) {
            val b = android.util.Base64.decode(blob, android.util.Base64.NO_WRAP)
            if (b.size <= 28) continue
            val plain = try {
                val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                c.init(javax.crypto.Cipher.DECRYPT_MODE, key, javax.crypto.spec.GCMParameterSpec(128, b, 0, 12))
                c.doFinal(b, 12, b.size - 12)
            } catch (_: Exception) {
                null
            } ?: continue
            found = extractServerOrigins(String(plain, Charsets.UTF_8))
            break
        }
        found
    } catch (_: Exception) {
        emptyList()
    }
}

/** Déchiffre à l'avance (hors fil principal) le pool pour ce profil : la dérivation PBKDF2 prend quelques dizaines de ms. */
fun prewarmBundledMirrors(activeOrigin: String, savedMirrors: List<String>) {
    for (o in listOf(activeOrigin) + savedMirrors) SealedMirrorPool.poolFor(hostOf(o))
}

/** Renvoie les miroirs intégrés applicables à ce profil (uniquement s'il appartient déjà à cette famille de serveurs). */
fun bundledMirrorsFor(activeOrigin: String, savedMirrors: List<String>): List<String> {
    if (BuildConfig.MIRROR_POOL_SEALED.isBlank()) return emptyList()
    val knownHosts = (listOf(activeOrigin) + savedMirrors).map { hostOf(it) }.filter { it.isNotBlank() }.distinct()
    for (h in knownHosts) {
        val pool = SealedMirrorPool.poolFor(h)
        if (pool.isNotEmpty()) return pool.filter { it != activeOrigin }
    }
    return emptyList()
}

/**
 * Ancien domaine d'images mort : remplacé par le serveur de l'abonnement actif. Seule l'empreinte SHA-256
 * de son nom est dans l'APK ; on compare l'empreinte de l'hôte de chaque image (résultat mis en cache par hôte).
 */
object DeadImageHost {
    private val hashCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val originRe = Regex("""^(https?://)([^/:?#]+)(:\d+)?""", RegexOption.IGNORE_CASE)

    private fun isDead(host: String, sha: String): Boolean = hashCache.getOrPut("$sha|$host") {
        val d = java.security.MessageDigest.getInstance("SHA-256").digest("streamx-deadhost-v1|$host".toByteArray(Charsets.UTF_8))
        d.joinToString("") { "%02x".format(it) } == sha
    }

    /** Renvoie l'URL avec l'origine remplacée par [provider] si son hôte est l'ancien domaine mort ; sinon l'URL telle quelle. */
    fun rewrite(url: String, provider: String?, deadSha: String = BuildConfig.DEAD_IMAGE_HOST_SHA256): String {
        if (provider == null || deadSha.isBlank()) return url
        val m = originRe.find(url) ?: return url
        if (!isDead(m.groupValues[2].lowercase(), deadSha)) return url
        return provider.trimEnd('/') + url.substring(m.range.last + 1)
    }
}

enum class MirrorState { OK, BAD_CREDENTIALS, UNREACHABLE }

data class MirrorProbe(
    val origin: String,
    val state: MirrorState,
    val latencyMs: Long = 0L,
    val info: AccountInfo? = null
)

object MirrorManager {
    /** Teste un serveur miroir pour le compte donné (Xtream ou M3U) avec des délais courts. */
    suspend fun probe(account: Account, origin: String): MirrorProbe = withContext(Dispatchers.IO) {
        val clean = extractOrigin(origin) ?: return@withContext MirrorProbe(origin, MirrorState.UNREACHABLE)
        val start = System.currentTimeMillis()
        val candidate = account.withOrigin(clean)
        if (!candidate.isM3u) {
            try {
                val text = XtreamHttp.getText(XtreamApi.url(candidate), readTimeoutMs = 7_000, connectTimeoutMs = 5_000)
                val ui = JSONObject(text).optJSONObject("user_info")
                    ?: return@withContext MirrorProbe(clean, MirrorState.BAD_CREDENTIALS, System.currentTimeMillis() - start)
                if (ui.optInt("auth", 0) != 1) {
                    return@withContext MirrorProbe(clean, MirrorState.BAD_CREDENTIALS, System.currentTimeMillis() - start)
                }
                val exp = ui.optString("exp_date", "").toLongOrNull()?.takeIf { it > 0 }?.let { it * 1000L }
                val info = AccountInfo(exp, ui.optString("status", ""), ui.optString("max_connections", "0").toIntOrNull() ?: 0)
                MirrorProbe(clean, MirrorState.OK, System.currentTimeMillis() - start, info)
            } catch (_: org.json.JSONException) {
                MirrorProbe(clean, MirrorState.BAD_CREDENTIALS, System.currentTimeMillis() - start)
            } catch (_: Exception) {
                MirrorProbe(clean, MirrorState.UNREACHABLE, System.currentTimeMillis() - start)
            }
        } else {
            // Pour un lien M3U : on lit uniquement le début de la réponse pour vérifier l'en-tête #EXTM3U / #EXTINF.
            try {
                val ok = XtreamHttp.useStream(candidate.m3uUrl, readTimeoutMs = 9_000, connectTimeoutMs = 5_000) { stream ->
                    val reader = BufferedReader(InputStreamReader(stream, Charsets.UTF_8))
                    var found = false
                    for (i in 0 until 25) {
                        val line = reader.readLine()?.trim() ?: break
                        if (line.startsWith("#EXTM3U", true) || line.startsWith("#EXTINF", true)) {
                            found = true
                            break
                        }
                    }
                    found
                }
                val lat = System.currentTimeMillis() - start
                if (ok) MirrorProbe(clean, MirrorState.OK, lat, AccountInfo(null, "Actif (Playlist M3U)", 1))
                else MirrorProbe(clean, MirrorState.UNREACHABLE, lat)
            } catch (_: Exception) {
                MirrorProbe(clean, MirrorState.UNREACHABLE, System.currentTimeMillis() - start)
            }
        }
    }

    /** Teste tous les serveurs du compte (ou une liste donnée) en parallèle. */
    suspend fun probeAll(account: Account, origins: List<String> = account.allOrigins): List<MirrorProbe> = coroutineScope {
        origins.mapNotNull { extractOrigin(it) }.distinct().map { o ->
            async { probe(account, o) }
        }.awaitAll()
    }

    /** Trouve le miroir fonctionnel le plus rapide (hors serveur courant si `skipActive` est vrai). */
    suspend fun findWorking(account: Account, skipActive: Boolean = false): MirrorProbe? {
        val active = account.activeOrigin
        val targets = account.allOrigins.filter { !skipActive || it != active }
        if (targets.isEmpty()) return null
        return probeAll(account, targets)
            .filter { it.state == MirrorState.OK }
            .minByOrNull { it.latencyMs }
    }
}
