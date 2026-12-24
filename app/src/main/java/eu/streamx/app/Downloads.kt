package eu.streamx.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class DownloadItem(
    val key: String,          // "vod:<id>" ou "ep:<id>"
    val kind: String,         // "vod" ou "series"
    val id: String,
    val title: String,
    val seriesTitle: String = "",
    val season: Int = 0,
    val episodeNum: Int = 0,
    val image: String? = null,
    val cat: String = "",
    val remoteUrl: String,    // URL masquée avec /{u}/{p}/
    val fileName: String,
    val state: String,        // "queued", "downloading", "paused", "done", "error"
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val addedAt: Long = System.currentTimeMillis(),
    val owner: String = ""    // abonnement d'origine ([downloadOwner]) ; vide pour les anciens téléchargements
) {
    /** Peut être téléchargé avec cet abonnement (null : aucun abonnement actif). */
    fun belongsTo(tag: String?): Boolean = tag != null && (owner.isEmpty() || owner == tag)

    val progress: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    val progressPercent: Int get() = (progress * 100f).toInt().coerceIn(0, 100)
}

/**
 * Empreinte d'un abonnement, sans écrire l'identifiant en clair. Fondée sur le seul identifiant : elle reste la même après un
 * changement de serveur miroir ou de mot de passe, et après une déconnexion suivie d'une reconnexion (le « ns » change alors).
 */
fun downloadOwner(a: Account): String =
    java.security.MessageDigest.getInstance("SHA-256").digest("streamx-dl|${a.user}".toByteArray(Charsets.UTF_8))
        .take(8).joinToString("") { "%02x".format(it) }

fun formatStorageBytes(bytes: Long): String {
    val b = bytes.coerceAtLeast(0L)
    val gb = b / (1024.0 * 1024.0 * 1024.0)
    if (gb >= 1.0) return String.format(Locale.getDefault(), "%.1f Go", gb)
    val mb = b / (1024.0 * 1024.0)
    return String.format(Locale.getDefault(), "%.0f Mo", mb)
}

object DownloadStore {
    private const val PREFS = "streamx_downloads"
    private const val KEY = "items"
    const val MIN_FREE_BYTES = 500L * 1024L * 1024L // 500 Mo de marge de sécurité
    var version by mutableIntStateOf(0)
    private var cache: List<DownloadItem>? = null

    fun dir(c: Context): File {
        val base = c.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: c.filesDir
        return File(base, "StreamXDownloads").apply { mkdirs() }
    }

    fun fileFor(c: Context, item: DownloadItem): File = File(dir(c), item.fileName)
    fun partFileFor(c: Context, item: DownloadItem): File = File(dir(c), item.fileName + ".part")

    @Synchronized
    fun loadAll(c: Context): List<DownloadItem> {
        cache?.let { return it }
        val raw = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        if (raw == null) {
            cache = emptyList()
            return emptyList()
        }
        val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        val list = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val key = o.optString("key").ifBlank { return@mapNotNull null }
            val fileName = o.optString("fileName").ifBlank { return@mapNotNull null }
            val state = o.optString("state", "paused")
            DownloadItem(
                key = key,
                kind = o.optString("kind", "vod"),
                id = o.optString("id"),
                title = o.optString("title"),
                seriesTitle = o.optString("seriesTitle"),
                season = o.optInt("season", 0),
                episodeNum = o.optInt("episodeNum", 0),
                image = o.optString("image").ifBlank { null },
                cat = o.optString("cat"),
                remoteUrl = o.optString("remoteUrl"),
                fileName = fileName,
                // Si l'appli a été coupée en plein téléchargement, on le remet en file d'attente proprement.
                state = if (state == "downloading") "queued" else state,
                downloadedBytes = o.optLong("downloadedBytes", 0L),
                totalBytes = o.optLong("totalBytes", 0L),
                addedAt = o.optLong("addedAt", 0L),
                owner = o.optString("owner")
            )
        }
        cache = list
        return list
    }

    @Synchronized
    fun saveAll(c: Context, list: List<DownloadItem>) {
        cache = list
        val arr = JSONArray()
        list.forEach { d ->
            arr.put(
                JSONObject()
                    .put("key", d.key)
                    .put("kind", d.kind)
                    .put("id", d.id)
                    .put("title", d.title)
                    .put("seriesTitle", d.seriesTitle)
                    .put("season", d.season)
                    .put("episodeNum", d.episodeNum)
                    .put("image", d.image ?: "")
                    .put("cat", d.cat)
                    .put("remoteUrl", d.remoteUrl)
                    .put("fileName", d.fileName)
                    .put("state", d.state)
                    .put("downloadedBytes", d.downloadedBytes)
                    .put("totalBytes", d.totalBytes)
                    .put("addedAt", d.addedAt)
                    .put("owner", d.owner)
            )
        }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
        version++
    }

    @Synchronized
    fun get(c: Context, key: String): DownloadItem? = loadAll(c).firstOrNull { it.key == key }

    @Synchronized
    fun upsert(c: Context, item: DownloadItem) {
        val cur = loadAll(c).toMutableList()
        val idx = cur.indexOfFirst { it.key == item.key }
        if (idx >= 0) cur[idx] = item else cur.add(0, item)
        saveAll(c, cur)
    }

    @Synchronized
    fun remove(c: Context, key: String) {
        val cur = loadAll(c)
        val target = cur.firstOrNull { it.key == key }
        if (target != null) {
            runCatching { fileFor(c, target).delete() }
            runCatching { partFileFor(c, target).delete() }
        }
        saveAll(c, cur.filterNot { it.key == key })
    }

    /** Renvoie le fichier local si le titre est complètement téléchargé et présent sur le stockage. */
    fun localFileFor(c: Context, key: String): File? {
        if (!supportsOfflineDownloads(c)) return null
        val item = get(c, key) ?: return null
        if (item.state != "done") return null
        val f = fileFor(c, item)
        return if (f.exists() && f.length() > 0L) f else null
    }

    /** Utilise automatiquement le fichier local hors connexion s'il existe, sinon l'URL réseau. */
    fun resolvePlaybackUrl(c: Context, key: String, networkUrl: String): String {
        val local = localFileFor(c, key) ?: return networkUrl
        return Uri.fromFile(local).toString()
    }

    fun usedBytes(c: Context): Long =
        runCatching { dir(c).listFiles()?.sumOf { it.length() } ?: 0L }.getOrDefault(0L)

    fun freeBytes(c: Context): Long =
        runCatching { dir(c).usableSpace }.getOrDefault(0L)
}

/**
 * Moteur de téléchargement hors connexion (1 téléchargement à la fois, reprise HTTP Range,
 * pause automatique dès qu'une lecture réseau démarre pour respecter `maxConnections = 1`).
 */
object DownloadEngine {
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
        .build()

    private val running = AtomicBoolean(false)
    @Volatile private var activeCall: Call? = null
    @Volatile private var activeKey: String? = null
    @Volatile private var playbackHold = false
    /** Durée quotidienne permise par Android 15 épuisée (6 h) : la file attend le retour dans l'application. */
    @Volatile private var timeLimitHold = false
    private val held: Boolean get() = playbackHold || timeLimitHold
    @Volatile private var idleCallback: (() -> Unit)? = null
    @Volatile var onProgressNotify: ((DownloadItem?) -> Unit)? = null

    fun enqueueMovie(ctx: Context, account: Account, item: Item): Boolean {
        if (!supportsOfflineDownloads(ctx)) return false
        if (DownloadStore.freeBytes(ctx) < DownloadStore.MIN_FREE_BYTES) {
            Toast.makeText(ctx, ctx.getString(R.string.dl_no_space), Toast.LENGTH_LONG).show()
            return false
        }
        val key = "vod:" + item.id
        val ext = (item.ext ?: "mp4").replace(Regex("[^A-Za-z0-9]"), "").ifBlank { "mp4" }
        val url = streamUrl(account, "movie", item.id, ext)
        val existing = existingFor(ctx, account, key)
        if (existing != null && existing.state == "done" && DownloadStore.fileFor(ctx, existing).exists()) return true
        val dl = DownloadItem(
            key = key,
            kind = "vod",
            id = item.id,
            title = cleanTitle(item.name),
            image = item.image,
            cat = item.cat,
            remoteUrl = maskUrl(account, url),
            fileName = "vod_${item.id.replace(Regex("[^A-Za-z0-9_-]"), "_")}.$ext",
            state = "queued",
            downloadedBytes = existing?.downloadedBytes ?: 0L,
            totalBytes = existing?.totalBytes ?: 0L,
            owner = downloadOwner(account)
        )
        DownloadStore.upsert(ctx, dl)
        startService(ctx)
        return true
    }

    fun enqueueEpisode(ctx: Context, account: Account, seriesItem: Item, season: Int, ep: Episode): Boolean {
        if (!supportsOfflineDownloads(ctx)) return false
        if (DownloadStore.freeBytes(ctx) < DownloadStore.MIN_FREE_BYTES) {
            Toast.makeText(ctx, ctx.getString(R.string.dl_no_space), Toast.LENGTH_LONG).show()
            return false
        }
        val key = "ep:" + ep.id
        val ext = ep.ext.replace(Regex("[^A-Za-z0-9]"), "").ifBlank { "mkv" }
        val url = streamUrl(account, "series", ep.id, ext)
        val existing = existingFor(ctx, account, key)
        if (existing != null && existing.state == "done" && DownloadStore.fileFor(ctx, existing).exists()) return true
        val cleanSeries = cleanTitle(seriesItem.name)
        val dl = DownloadItem(
            key = key,
            kind = "series",
            id = ep.id,
            title = "$cleanSeries · S$season E${ep.num}",
            seriesTitle = cleanSeries,
            season = season,
            episodeNum = ep.num,
            image = seriesItem.image,
            cat = seriesItem.cat,
            remoteUrl = maskUrl(account, url),
            fileName = "ep_${ep.id.replace(Regex("[^A-Za-z0-9_-]"), "_")}.$ext",
            state = "queued",
            downloadedBytes = existing?.downloadedBytes ?: 0L,
            totalBytes = existing?.totalBytes ?: 0L,
            owner = downloadOwner(account)
        )
        DownloadStore.upsert(ctx, dl)
        startService(ctx)
        return true
    }

    fun enqueueSeason(ctx: Context, account: Account, seriesItem: Item, season: Int, episodes: List<Episode>): Int {
        if (!supportsOfflineDownloads(ctx)) return 0
        if (DownloadStore.freeBytes(ctx) < DownloadStore.MIN_FREE_BYTES) {
            Toast.makeText(ctx, ctx.getString(R.string.dl_no_space), Toast.LENGTH_LONG).show()
            return 0
        }
        var count = 0
        for (ep in episodes) {
            val key = "ep:" + ep.id
            val existing = existingFor(ctx, account, key)
            if (existing != null && (existing.state == "done" || existing.state == "downloading" || existing.state == "queued")) continue
            val ext = ep.ext.replace(Regex("[^A-Za-z0-9]"), "").ifBlank { "mkv" }
            val url = streamUrl(account, "series", ep.id, ext)
            val cleanSeries = cleanTitle(seriesItem.name)
            DownloadStore.upsert(
                ctx,
                DownloadItem(
                    key = key,
                    kind = "series",
                    id = ep.id,
                    title = "$cleanSeries · S$season E${ep.num}",
                    seriesTitle = cleanSeries,
                    season = season,
                    episodeNum = ep.num,
                    image = seriesItem.image,
                    cat = seriesItem.cat,
                    remoteUrl = maskUrl(account, url),
                    fileName = "ep_${ep.id.replace(Regex("[^A-Za-z0-9_-]"), "_")}.$ext",
                    state = "queued",
                    owner = downloadOwner(account)
                )
            )
            count++
        }
        if (count > 0) startService(ctx)
        return count
    }

    fun pause(ctx: Context, key: String) {
        val item = DownloadStore.get(ctx, key) ?: return
        if (item.state == "done") return
        DownloadStore.upsert(ctx, item.copy(state = "paused"))
        if (activeKey == key) {
            runCatching { activeCall?.cancel() }
        }
    }

    fun resume(ctx: Context, key: String) {
        if (!supportsOfflineDownloads(ctx)) return
        val item = DownloadStore.get(ctx, key) ?: return
        if (item.state == "done") return
        DownloadStore.upsert(ctx, item.copy(state = "queued"))
        if (!item.belongsTo(AccountStore.load(ctx)?.let { downloadOwner(it) })) {
            Toast.makeText(ctx, ctx.getString(R.string.dl_other_account), Toast.LENGTH_LONG).show()
            return
        }
        startService(ctx)
    }

    fun remove(ctx: Context, key: String) {
        if (activeKey == key) {
            runCatching { activeCall?.cancel() }
        }
        DownloadStore.remove(ctx, key)
    }

    /** Met en pause instantanément le téléchargement quand une lecture réseau démarre (`maxConnections = 1`). */
    fun pauseForPlayback() {
        playbackHold = true
        runCatching { activeCall?.cancel() }
    }

    /** Reprend automatiquement la file de téléchargement dès la fin d'une lecture réseau. */
    fun resumeAfterPlayback(ctx: Context) {
        playbackHold = false
        if (!supportsOfflineDownloads(ctx)) return
        if (hasPending(ctx)) startService(ctx)
    }

    /** Prochain téléchargement en attente de l'abonnement actif : ceux d'un autre abonnement attendent qu'on y revienne. */
    private fun nextPending(ctx: Context): DownloadItem? {
        val tag = AccountStore.load(ctx)?.let { downloadOwner(it) } ?: return null
        return DownloadStore.loadAll(ctx).lastOrNull { (it.state == "queued" || it.state == "downloading") && it.belongsTo(tag) }
    }
    private fun hasPending(ctx: Context) = nextPending(ctx) != null

    /** Téléchargement déjà connu ; un fichier partiel venant d'un autre abonnement est supprimé (même numéro, autre film). */
    private fun existingFor(ctx: Context, account: Account, key: String): DownloadItem? {
        val e = DownloadStore.get(ctx, key) ?: return null
        if (e.state == "done" || e.belongsTo(downloadOwner(account))) return e
        remove(ctx, key)
        return null
    }

    /** Android arrête le service (limite de durée) : le téléchargement en cours garde ses octets et repasse « en attente ». */
    fun holdForTimeLimit() {
        timeLimitHold = true
        runCatching { activeCall?.cancel() }
    }

    /** Retour dans l'application : reprend ce qui était resté en attente (limite de durée, processus arrêté). */
    fun resumePending(ctx: Context) {
        if (!supportsOfflineDownloads(ctx) || running.get()) return
        if (hasPending(ctx)) startService(ctx)
    }

    fun startService(ctx: Context) {
        if (!supportsOfflineDownloads(ctx) || playbackHold) return
        timeLimitHold = false
        val appCtx = ctx.applicationContext
        val i = Intent(appCtx, DownloadService::class.java)
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) appCtx.startForegroundService(i) else appCtx.startService(i)
        }.onFailure {
            // Repli en tâche de fond si le démarrage en service premier plan est refusé par le système.
            ensureWorker(appCtx)
        }
    }

    internal fun ensureWorker(ctx: Context, onIdle: (() -> Unit)? = null) {
        if (onIdle != null) idleCallback = onIdle
        if (!running.compareAndSet(false, true)) return
        val appCtx = ctx.applicationContext
        Thread({
            try {
                while (!held) {
                    val next = nextPending(appCtx) ?: break
                    downloadOne(appCtx, next)
                }
            } finally {
                activeCall = null
                activeKey = null
                running.set(false)
                if (!held && hasPending(appCtx)) {
                    // Demande arrivée pendant l'arrêt : on repart, sinon elle resterait « en attente ».
                    ensureWorker(appCtx)
                } else {
                    onProgressNotify?.invoke(null)
                    idleCallback?.also { idleCallback = null }?.invoke()
                }
            }
        }, "sx-offline-dl").apply {
            isDaemon = true
            start()
        }
    }

    private fun downloadOne(ctx: Context, initial: DownloadItem) {
        val acc = AccountStore.load(ctx) ?: run {
            DownloadStore.upsert(ctx, initial.copy(state = "error"))
            return
        }
        if (DownloadStore.freeBytes(ctx) < DownloadStore.MIN_FREE_BYTES) {
            DownloadStore.upsert(ctx, initial.copy(state = "paused"))
            return
        }
        val tag = downloadOwner(acc)
        if (!initial.belongsTo(tag)) return   // abonnement changé à l'instant
        val partFile = DownloadStore.partFileFor(ctx, initial)
        val finalFile = DownloadStore.fileFor(ctx, initial)
        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        val realUrl = unmaskUrl(acc, initial.remoteUrl)
        activeKey = initial.key

        var cur = initial.copy(state = "downloading", downloadedBytes = existingBytes, owner = tag)
        DownloadStore.upsert(ctx, cur)
        onProgressNotify?.invoke(cur)

        try {
            val reqBuilder = Request.Builder()
                .url(realUrl)
                .header("User-Agent", NetPrefs.userAgent())
                .header("Connection", "close")
            if (existingBytes > 0L) {
                reqBuilder.header("Range", "bytes=$existingBytes-")
            }
            val call = httpClient.newCall(reqBuilder.build())
            activeCall = call
            call.execute().use { resp ->
                if (resp.code == 416 && existingBytes > 0L) {
                    // Déjà complet.
                    finalFile.delete()
                    if (partFile.renameTo(finalFile)) {
                        DownloadStore.upsert(ctx, cur.copy(state = "done", downloadedBytes = existingBytes, totalBytes = existingBytes))
                    }
                    return
                }
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val isPartial = resp.code == 206
                val contentLen = resp.body?.contentLength() ?: -1L
                val startOffset = if (isPartial) existingBytes else 0L
                val total = if (contentLen > 0L) startOffset + contentLen else cur.totalBytes
                cur = cur.copy(downloadedBytes = startOffset, totalBytes = total)
                DownloadStore.upsert(ctx, cur)
                onProgressNotify?.invoke(cur)

                val input = resp.body?.byteStream() ?: throw IOException("Empty body")
                var written = startOffset
                var lastUpdateMs = 0L
                FileOutputStream(partFile, isPartial).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val latest = DownloadStore.get(ctx, initial.key)
                        if (latest == null || latest.state == "paused" || held) {
                            // Pause utilisateur, lecture réseau démarrée ou limite de durée : on sauvegarde la progression proprement.
                            if (latest != null) {
                                val nextState = if (held && latest.state != "paused") "queued" else latest.state
                                DownloadStore.upsert(ctx, cur.copy(state = nextState, downloadedBytes = written, totalBytes = total))
                            }
                            return
                        }
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n > 0) {
                            out.write(buf, 0, n)
                            written += n
                            val now = System.currentTimeMillis()
                            if (now - lastUpdateMs >= 450L) {
                                lastUpdateMs = now
                                if (DownloadStore.freeBytes(ctx) < DownloadStore.MIN_FREE_BYTES) {
                                    DownloadStore.upsert(ctx, cur.copy(state = "paused", downloadedBytes = written, totalBytes = total))
                                    return
                                }
                                cur = cur.copy(downloadedBytes = written, totalBytes = total)
                                DownloadStore.upsert(ctx, cur)
                                onProgressNotify?.invoke(cur)
                            }
                        }
                    }
                }
                val latest = DownloadStore.get(ctx, initial.key)
                if (latest == null || latest.state == "paused" || held) return
                finalFile.delete()
                if (!partFile.renameTo(finalFile)) throw IOException("Rename failed")
                val doneItem = cur.copy(state = "done", downloadedBytes = written, totalBytes = maxOf(total, written))
                DownloadStore.upsert(ctx, doneItem)
                onProgressNotify?.invoke(doneItem)
            }
        } catch (_: Exception) {
            val latest = DownloadStore.get(ctx, initial.key) ?: return
            val partLen = if (partFile.exists()) partFile.length() else latest.downloadedBytes
            if (held && latest.state != "paused") {
                DownloadStore.upsert(ctx, latest.copy(state = "queued", downloadedBytes = partLen))
            } else if (latest.state != "paused") {
                DownloadStore.upsert(ctx, latest.copy(state = "error", downloadedBytes = partLen))
            }
        } finally {
            activeCall = null
            activeKey = null
        }
    }
}

class DownloadService : Service() {
    companion object {
        private const val CHANNEL_ID = "streamx_downloads"
        private const val NOTIF_ID = 4201
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.dl_title),
                NotificationManager.IMPORTANCE_LOW
            )
            nm?.createNotificationChannel(ch)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notif = buildNotification(null)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: IllegalStateException) {
            // Android 12+ : premier plan refusé (application en arrière-plan, ou 6 h de téléchargement déjà atteintes sous Android 15).
            // La file reste en attente et repart au prochain retour dans l'application.
            DownloadEngine.holdForTimeLimit()
            stopSelf()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        DownloadEngine.onProgressNotify = { item ->
            if (item != null) nm?.notify(NOTIF_ID, buildNotification(item))
        }
        DownloadEngine.ensureWorker(this) {
            DownloadEngine.onProgressNotify = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15 : 6 h de service « dataSync » au plus par 24 h. Le service doit s'arrêter dans les secondes qui suivent,
     * sinon le système ferme l'application.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        DownloadEngine.holdForTimeLimit()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(item: DownloadItem?): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        val title = item?.title ?: getString(R.string.dl_title)
        val sub = when {
            item == null -> getString(R.string.dl_preparing)
            item.totalBytes > 0L -> "${item.progressPercent} % · ${formatStorageBytes(item.downloadedBytes)} / ${formatStorageBytes(item.totalBytes)}"
            else -> formatStorageBytes(item.downloadedBytes)
        }
        b.setSmallIcon(R.drawable.logo)
            .setContentTitle(title)
            .setContentText(sub)
            .setOngoing(true)
            .setContentIntent(pi)
        if (item != null && item.totalBytes > 0L) {
            b.setProgress(100, item.progressPercent, false)
        } else {
            b.setProgress(0, 0, true)
        }
        return b.build()
    }
}

/** Bouton de téléchargement pour une fiche Film (affiché uniquement sur smartphone & tablette). */
@Composable
fun MovieDownloadButton(account: Account, item: Item, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    if (!LocalIsTouch.current) return
    val dv = DownloadStore.version
    val key = "vod:" + item.id
    val dl = remember(key, dv) { DownloadStore.get(ctx, key) }
    val (label, icon) = when (dl?.state) {
        "done" -> stringResource(R.string.dl_offline_ready) to Icons.Outlined.CloudDone
        "downloading" -> stringResource(R.string.dl_progress, dl.progressPercent) to Icons.Outlined.Pause
        "queued" -> stringResource(R.string.dl_queued) to Icons.Outlined.Pause
        "paused" -> stringResource(R.string.dl_paused_pct, dl.progressPercent) to Icons.Outlined.Download
        "error" -> stringResource(R.string.dl_retry) to Icons.Outlined.Download
        else -> stringResource(R.string.dl_button) to Icons.Outlined.Download
    }
    PillButton(label, icon, false, modifier) {
        when (dl?.state) {
            "done" -> {
                DownloadEngine.remove(ctx, key)
                Toast.makeText(ctx, ctx.getString(R.string.dl_deleted), Toast.LENGTH_SHORT).show()
            }
            "downloading", "queued" -> DownloadEngine.pause(ctx, key)
            "paused", "error" -> DownloadEngine.resume(ctx, key)
            else -> DownloadEngine.enqueueMovie(ctx, account, item)
        }
    }
}

/** Écran dédié « Téléchargements » (smartphone & tablette uniquement, utilisable 100 % hors connexion). */
@Composable
fun DownloadsScreen(onBack: (() -> Unit)? = null) {
    if (onBack != null) BackHandler(onBack = onBack)
    val ctx = LocalContext.current
    val isCompact = LocalIsCompact.current
    val dv = DownloadStore.version
    val items = remember(dv) { DownloadStore.loadAll(ctx) }
    val used = remember(dv) { DownloadStore.usedBytes(ctx) }
    val free = remember(dv) { DownloadStore.freeBytes(ctx) }
    val histVer = HistoryVersion.v
    val theme = navThemeOf(NavIconType.DOWNLOADS)
    val padH = if (isCompact) 16.dp else 28.dp

    fun playOffline(d: DownloadItem) {
        val local = DownloadStore.localFileFor(ctx, d.key) ?: return
        val pos = History.posFor(ctx, d.key)
        ctx.startActivity(
            playIntent(
                ctx,
                Uri.fromFile(local).toString(),
                d.title,
                false,
                d.image,
                d.key,
                pos,
                d.kind,
                d.cat
            )
        )
    }

    Box(
        Modifier
            .fillMaxSize()
            .pageGlow {
                drawRect(
                    Brush.radialGradient(
                        listOf(theme.c1.copy(alpha = 0.24f), Color.Transparent),
                        center = Offset(size.width * 0.78f, size.height * 0.14f),
                        radius = size.width * 0.50f
                    )
                )
            }
    ) {
        Column(Modifier.fillMaxSize().padding(top = if (isCompact) 14.dp else 22.dp)) {
            PageHeader(
                NavIconType.DOWNLOADS,
                stringResource(R.string.dl_title),
                stringResource(R.string.dl_storage, formatStorageBytes(used), formatStorageBytes(free)),
                modifier = Modifier.padding(horizontal = padH),
                trailing = if (onBack != null) ({ ActionChip(stringResource(R.string.back)) { onBack() } }) else null
            )
            Spacer(Modifier.height(12.dp))

            if (items.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(horizontal = padH), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Outlined.Download, null, tint = SX.Muted, modifier = Modifier.size(44.dp))
                        Spacer(Modifier.height(10.dp))
                        Text(stringResource(R.string.dl_empty), color = SX.Muted, fontSize = 13.sp)
                    }
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = padH, end = padH, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(items, key = { it.key }) { d ->
                        val shape = RoundedCornerShape(SX.RTile)
                        val isDone = d.state == "done" && DownloadStore.fileFor(ctx, d).exists()
                        val pos = remember(d.key, histVer) { History.posFor(ctx, d.key) }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .tvFocus(shape, scale = 1.01f) {
                                    if (isDone) playOffline(d)
                                    else if (d.state == "downloading" || d.state == "queued") DownloadEngine.pause(ctx, d.key)
                                    else DownloadEngine.resume(ctx, d.key)
                                }
                                .glass(shape, 0.9f)
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier
                                    .width(56.dp)
                                    .height(78.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(SX.Placeholder)
                            ) {
                                NetImage(d.image, 56.dp, 78.dp, ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    d.title,
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(4.dp))
                                val status = when {
                                    isDone -> buildString {
                                        append(stringResource(R.string.dl_offline_ready))
                                        append(" · ")
                                        append(formatStorageBytes(d.totalBytes.coerceAtLeast(d.downloadedBytes)))
                                        if (pos > 20_000L) append(" · ").append(stringResource(R.string.resume_at, (pos / 60_000L).toInt()))
                                    }
                                    d.state == "downloading" -> "${d.progressPercent} % · ${formatStorageBytes(d.downloadedBytes)}" +
                                        (if (d.totalBytes > 0L) " / ${formatStorageBytes(d.totalBytes)}" else "")
                                    d.state == "queued" -> stringResource(R.string.dl_queued)
                                    d.state == "paused" -> stringResource(R.string.dl_paused_pct, d.progressPercent)
                                    else -> stringResource(R.string.dl_error)
                                }
                                Text(
                                    status,
                                    color = if (isDone) SX.Turquoise else if (d.state == "error") SX.Danger else SX.Muted,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (!isDone && d.totalBytes > 0L) {
                                    Spacer(Modifier.height(6.dp))
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .clip(CircleShape)
                                            .background(Color(0x33FFFFFF))
                                    ) {
                                        Box(
                                            Modifier
                                                .fillMaxWidth(d.progress.coerceAtLeast(0.02f))
                                                .fillMaxHeight()
                                                .background(Color.White)
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (isDone) {
                                    RoundGlassButton(Icons.Filled.PlayArrow, false, { playOffline(d) }, description = stringResource(R.string.play))
                                } else if (d.state == "downloading" || d.state == "queued") {
                                    RoundGlassButton(Icons.Outlined.Pause, false, { DownloadEngine.pause(ctx, d.key) }, description = stringResource(R.string.a11y_dl_pause))
                                } else {
                                    RoundGlassButton(Icons.Outlined.PlayArrow, false, { DownloadEngine.resume(ctx, d.key) }, description = stringResource(R.string.a11y_dl_resume))
                                }
                                RoundGlassButton(Icons.Outlined.DeleteOutline, false, { DownloadEngine.remove(ctx, d.key) }, description = stringResource(R.string.a11y_dl_delete))
                            }
                        }
                    }
                }
            }
        }
    }
}
