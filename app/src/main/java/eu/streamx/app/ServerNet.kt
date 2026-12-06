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

    /** Télécharge le corps texte d'une URL (lève IOException si HTTP >= 400 ou erreur réseau). */
    fun getText(url: String, readTimeoutMs: Int = 30_000, connectTimeoutMs: Int = 10_000): String {
        client(connectTimeoutMs, readTimeoutMs).newCall(request(url)).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("Empty body")
        }
    }

    /** Télécharge une URL directement dans un fichier (pour les gros catalogues JSON). */
    fun downloadTo(url: String, to: File, readTimeoutMs: Int = 300_000, connectTimeoutMs: Int = 10_000) {
        client(connectTimeoutMs, readTimeoutMs).newCall(request(url)).execute().use { resp ->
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

/** Pool privé de miroirs fourni à la compilation (vide dans le code source public). */
val bundledMirrorPool: List<String> by lazy {
    extractServerOrigins(BuildConfig.MIRROR_POOL)
}

private val bundledLegacyHosts: Set<String> by lazy {
    buildSet {
        bundledMirrorPool.forEach { add(hostOf(it)) }
        val dead = hostOf(BuildConfig.DEAD_IMAGE_HOST)
        if (dead.isNotBlank()) add(dead)
    }
}

/** Renvoie les miroirs intégrés applicables à ce profil (uniquement s'il appartient déjà à cette famille de serveurs). */
fun bundledMirrorsFor(activeOrigin: String, savedMirrors: List<String>): List<String> {
    if (bundledMirrorPool.isEmpty()) return emptyList()
    val knownHosts = (listOf(activeOrigin) + savedMirrors).map { hostOf(it) }.filter { it.isNotBlank() }
    if (knownHosts.none { it in bundledLegacyHosts }) return emptyList()
    return bundledMirrorPool.filter { it != activeOrigin }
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
