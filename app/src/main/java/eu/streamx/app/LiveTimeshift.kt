package eu.streamx.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.URI
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * Contrôle du direct (« Timeshift ») déclenché UNIQUEMENT à la mise en pause :
 * - En lecture normale du direct (comme pour les Films et Séries), ExoPlayer lit le flux 100 % en direct sans aucun intermédiaire.
 * - Dès que l’utilisateur appuie sur Pause : ExoPlayer libère sa connexion et cet enregistreur prend le relais via OkHttp
 *   (`Call.cancel()` coupe instantanément le socket TCP à la milliseconde près, garantissant zéro connexion fantôme sur `maxConnections = 1`).
 * - Écriture sur disque par blocs de 256 Ko dans des tranches tournantes de 4 Mo (plafonné à 20 min / ~360 Mo max, < 0,1 % CPU).
 */
@UnstableApi
class LiveTimeshift(
    cacheRoot: File,
    private val upstreamUrl: String,
    private val userAgent: String
) {
    companion object {
        const val MAX_SECONDS = 20 * 60 // 20 minutes
        private const val CHUNK_BYTES = 4L * 1024L * 1024L // 4 Mo par tranche
        private const val HARD_MAX_BYTES = 360L * 1024L * 1024L
        private const val MIN_BUDGET_BYTES = 48L * 1024L * 1024L
        private const val DIR_NAME = "live_timeshift"

        // Client OkHttp sans pool persistant : dès qu'un appel est fermé ou annulé, le socket TCP est immédiatement rendu au serveur IPTV.
        private val httpClient: OkHttpClient = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
            .build()

        fun cleanupStale(cacheRoot: File) {
            Thread {
                runCatching { File(cacheRoot, DIR_NAME).listFiles()?.forEach { it.delete() } }
            }.start()
        }
    }

    private val dir = File(cacheRoot, DIR_NAME).apply {
        mkdirs()
        listFiles()?.forEach { it.delete() }
    }

    private val maxBytes: Long = runCatching {
        min(HARD_MAX_BYTES, max(MIN_BUDGET_BYTES, (dir.usableSpace * 2L) / 5L))
    }.getOrDefault(160L * 1024L * 1024L)

    private val closed = AtomicBoolean(false)
    @Volatile private var recorderDone = false
    @Volatile private var activeCall: Call? = null
    @Volatile var failed: Boolean = false
        private set

    private class ChunkFile(val index: Int, val file: File) {
        @Volatile var size: Long = 0L
        @Volatile var sealed: Boolean = false
    }

    private val lock = Object()
    private val chunks = ArrayDeque<ChunkFile>(128)
    private var totalDiskBytes = 0L
    private var nextChunkIdx = 0

    // Index temporel seconde par seconde (jusqu'à 2 heures d'index glissant = 56 Ko de RAM) -> (chunkIdx, byteOffsetAligné188)
    private val maxTrackSec = 7200
    private val secChunk = IntArray(maxTrackSec) { -1 }
    private val secOffset = LongArray(maxTrackSec)
    @Volatile var oldestSec: Int = 0
        private set
    @Volatile var recordedSec: Int = 0
        private set
    @Volatile var totalWrittenBytes: Long = 0L
        private set

    @Volatile private var cookies: String? = null
    private val worker: Thread

    init {
        worker = Thread({ runRecorder() }, "sx-pause-rec").apply {
            isDaemon = true
            start()
        }
    }

    /** Coupe immédiatement le socket réseau (en < 1 ms) et supprime les fichiers temporaires. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { activeCall?.cancel() }
        activeCall = null
        worker.interrupt()
        synchronized(lock) { lock.notifyAll() }
        Thread {
            runCatching { dir.listFiles()?.forEach { it.delete() } }
        }.start()
    }

    fun availableDurationMs(): Long = ((recordedSec - oldestSec).coerceAtLeast(0)) * 1000L

    fun dataSourceFactoryForSecond(targetSec: Int): DataSource.Factory {
        val clamped = targetSec.coerceIn(oldestSec, recordedSec)
        val slot = clamped % maxTrackSec
        var cIdx: Int
        var cOff: Long
        synchronized(lock) {
            cIdx = secChunk[slot]
            cOff = secOffset[slot]
            if (cIdx < 0 || chunks.none { it.index == cIdx }) {
                val first = chunks.firstOrNull()
                cIdx = first?.index ?: 0
                cOff = 0L
            }
        }
        return DataSource.Factory { RecorderDataSource(cIdx, cOff) }
    }

    private fun newRequest(url: String): Request {
        val b = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Connection", "close")
        cookies?.let { b.header("Cookie", it) }
        return b.build()
    }

    private fun resolveUrl(base: String, ref: String): String {
        val t = ref.trim()
        if (t.startsWith("http://", true) || t.startsWith("https://", true)) return t
        return try {
            URI(base).resolve(t).toString()
        } catch (_: Exception) {
            if (t.startsWith("/")) {
                val u = URL(base)
                val port = if (u.port != -1) ":${u.port}" else ""
                "${u.protocol}://${u.host}$port$t"
            } else {
                base.substringBeforeLast('/') + "/" + t
            }
        }
    }

    private inner class ChunkSink {
        private var currentChunk: ChunkFile? = null
        private var out: FileOutputStream? = null
        private val startWallMs = System.currentTimeMillis()
        private var lastIndexedSec = -1
        private var tsCarry = 0 // octets restants avant la prochaine frontière de paquet MPEG-TS (188 octets)

        private fun rollChunkLocked(): ChunkFile {
            currentChunk?.let { prev ->
                runCatching { out?.close() }
                out = null
                prev.sealed = true
            }
            val c = ChunkFile(nextChunkIdx++, File(dir, "chunk_${nextChunkIdx - 1}.ts"))
            chunks.addLast(c)
            currentChunk = c
            out = FileOutputStream(c.file)
            evictIfNeededLocked()
            return c
        }

        fun writeBytes(buf: ByteArray, off: Int, len: Int) {
            if (len <= 0 || closed.get()) return
            var pos = off
            var rem = len
            while (rem > 0 && !closed.get()) {
                val chunk: ChunkFile
                val stream: FileOutputStream
                synchronized(lock) {
                    val cur = currentChunk
                    chunk = if (cur == null || cur.size >= CHUNK_BYTES) rollChunkLocked() else cur
                    stream = out!!
                    val nowSec = ((System.currentTimeMillis() - startWallMs) / 1000L).toInt().coerceAtLeast(0)
                    if (nowSec > lastIndexedSec) {
                        // Aligne l'index de recherche sur le début d'un paquet MPEG-TS (188 octets) quand c'est possible
                        var syncOff = 0
                        while (syncOff + 188 < rem && buf[pos + syncOff] != 0x47.toByte()) syncOff++
                        val aligned = if (syncOff + 188 < rem && buf[pos + syncOff] == 0x47.toByte()) chunk.size + syncOff else chunk.size
                        for (s in (lastIndexedSec + 1)..nowSec) {
                            val ring = s % maxTrackSec
                            secChunk[ring] = chunk.index
                            secOffset[ring] = aligned
                        }
                        lastIndexedSec = nowSec
                        recordedSec = nowSec
                    }
                }
                val step = min(rem.toLong(), (CHUNK_BYTES - chunk.size).coerceAtLeast(1L)).toInt()
                // Écriture directe dans le cache OS (aucun tampon Java intermédiaire : RandomAccessFile voit les octets aussitôt).
                stream.write(buf, pos, step)
                synchronized(lock) {
                    chunk.size += step
                    totalDiskBytes += step
                    totalWrittenBytes += step
                    tsCarry = (tsCarry + step) % 188
                    val nowSec = ((System.currentTimeMillis() - startWallMs) / 1000L).toInt().coerceAtLeast(0)
                    if (nowSec > recordedSec) recordedSec = nowSec
                    lock.notifyAll()
                }
                pos += step
                rem -= step
            }
        }

        fun flushNow() {
            synchronized(lock) {
                lock.notifyAll()
            }
        }

        fun closeSink() {
            synchronized(lock) {
                runCatching { out?.close() }
                out = null
                currentChunk?.sealed = true
                lock.notifyAll()
            }
        }

        private fun evictIfNeededLocked() {
            val maxWindowSec = MAX_SECONDS
            while (chunks.size > 2 && (totalDiskBytes > maxBytes || (recordedSec - oldestSec) > maxWindowSec)) {
                val removed = chunks.removeFirst()
                totalDiskBytes = (totalDiskBytes - removed.size).coerceAtLeast(0L)
                removed.file.delete()
                // Avance `oldestSec` jusqu'à la première seconde pointant encore vers une tranche existante
                val minChunkIdx = chunks.first().index
                while (oldestSec < recordedSec && secChunk[oldestSec % maxTrackSec] in 0 until minChunkIdx) {
                    oldestSec++
                }
            }
        }
    }

    private fun runRecorder() {
        val sink = ChunkSink()
        try {
            // Petit délai de sécurité (120 ms) pour laisser ExoPlayer fermer proprement son socket amont (maxConnections = 1)
            Thread.sleep(120)
            if (closed.get()) return

            val call = httpClient.newCall(newRequest(upstreamUrl))
            activeCall = call
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val setCookies = resp.headers("Set-Cookie")
                if (setCookies.isNotEmpty()) {
                    cookies = setCookies.joinToString("; ") { it.substringBefore(';') }
                }
                val finalUrl = resp.request.url.toString()
                val body = resp.body ?: throw IOException("Empty body")
                val input = body.byteStream()
                val probe = ByteArray(1024)
                var probeLen = 0
                while (probeLen < probe.size && !closed.get()) {
                    val n = input.read(probe, probeLen, probe.size - probeLen)
                    if (n < 0) break
                    probeLen += n
                    if (probeLen >= 7 && looksLikeM3u(probe, probeLen)) break
                }
                if (probeLen <= 0 || closed.get()) return

                if (looksLikeM3u(probe, probeLen)) {
                    val rest = input.readBytes()
                    val fullText = String(probe, 0, probeLen, Charsets.UTF_8) + String(rest, Charsets.UTF_8)
                    activeCall = null
                    recordHlsLoop(finalUrl, fullText, sink)
                } else {
                    // Flux MPEG-TS continu : on écrit les octets déjà lus puis on poursuit sur cette même connexion unique
                    sink.writeBytes(probe, 0, probeLen)
                    streamToSink(input, sink)
                }
            }
        } catch (_: InterruptedException) {
        } catch (_: Exception) {
            if (!closed.get() && totalWrittenBytes == 0L) failed = true
        } finally {
            activeCall = null
            recorderDone = true
            sink.closeSink()
        }
    }

    private fun looksLikeM3u(buf: ByteArray, len: Int): Boolean {
        var i = 0
        if (len >= 3 && buf[0] == 0xEF.toByte() && buf[1] == 0xBB.toByte() && buf[2] == 0xBF.toByte()) i = 3
        while (i < len && (buf[i] == ' '.code.toByte() || buf[i] == '\n'.code.toByte() || buf[i] == '\r'.code.toByte() || buf[i] == '\t'.code.toByte())) i++
        val sig = "#EXTM3U"
        if (len - i < sig.length) return false
        for (k in sig.indices) {
            if (buf[i + k].toInt().toChar().uppercaseChar() != sig[k]) return false
        }
        return true
    }

    private fun streamToSink(input: InputStream, sink: ChunkSink) {
        val buf = ByteArray(64 * 1024)
        while (!closed.get()) {
            val n = input.read(buf)
            if (n < 0) break
            if (n > 0) sink.writeBytes(buf, 0, n)
        }
        sink.flushNow()
    }

    private fun fetchString(url: String): Pair<String, String> {
        val call = httpClient.newCall(newRequest(url))
        activeCall = call
        call.execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val setCookies = resp.headers("Set-Cookie")
            if (setCookies.isNotEmpty()) {
                cookies = setCookies.joinToString("; ") { it.substringBefore(';') }
            }
            val finalUrl = resp.request.url.toString()
            val text = resp.body?.string() ?: ""
            activeCall = null
            return finalUrl to text
        }
    }

    private fun recordHlsLoop(initialBaseUrl: String, initialPlaylist: String, sink: ChunkSink) {
        var mediaUrl = initialBaseUrl
        var text = initialPlaylist
        if (text.contains("#EXT-X-STREAM-INF", true)) {
            mediaUrl = pickBestVariant(mediaUrl, text)
            val pair = fetchString(mediaUrl)
            mediaUrl = pair.first
            text = pair.second
        }

        val seenSegments = LinkedHashSet<String>(512)
        var firstPass = true
        while (!closed.get()) {
            var targetSec = 4.0
            var mediaSeq = 0L
            var idx = 0L
            val segUrls = ArrayList<Pair<String, String>>()
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                when {
                    line.startsWith("#EXT-X-TARGETDURATION:", true) -> {
                        targetSec = line.substringAfter(':').trim().toDoubleOrNull() ?: targetSec
                    }
                    line.startsWith("#EXT-X-MEDIA-SEQUENCE:", true) -> {
                        mediaSeq = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                    }
                    !line.startsWith("#") -> {
                        val abs = resolveUrl(mediaUrl, line)
                        val key = if (mediaSeq > 0L) "seq:${mediaSeq + idx}" else "u:$abs"
                        idx++
                        segUrls.add(key to abs)
                    }
                }
            }
            // Au tout premier passage, on ne prend que les 2 derniers segments du direct (là où le spectateur vient de mettre en pause)
            val toFetch = if (firstPass && segUrls.size > 2) {
                segUrls.dropLast(2).forEach { seenSegments.add(it.first) }
                segUrls.takeLast(2)
            } else {
                segUrls
            }
            firstPass = false

            var downloadedAny = false
            for ((key, segUrl) in toFetch) {
                if (closed.get()) return
                if (!seenSegments.add(key)) continue
                while (seenSegments.size > 1024) {
                    val it = seenSegments.iterator()
                    if (it.hasNext()) { it.next(); it.remove() }
                }
                val segCall = httpClient.newCall(newRequest(segUrl))
                activeCall = segCall
                runCatching {
                    segCall.execute().use { resp ->
                        if (resp.isSuccessful) {
                            resp.body?.byteStream()?.let { streamToSink(it, sink) }
                            downloadedAny = true
                        }
                    }
                }
                activeCall = null
            }

            val sleepMs = if (downloadedAny) (targetSec * 450.0).toLong().coerceIn(900L, 2_500L) else 1_000L
            Thread.sleep(sleepMs)
            if (closed.get()) return
            val next = runCatching { fetchString(mediaUrl) }.getOrNull() ?: continue
            mediaUrl = next.first
            text = next.second
        }
    }

    private fun pickBestVariant(baseUrl: String, master: String): String {
        var bestUrl: String? = null
        var bestScore = Long.MIN_VALUE
        var pendingScore = 0L
        var waiting = false
        for (raw in master.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-STREAM-INF:", true)) {
                val bw = Regex("BANDWIDTH=(\\d+)", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 1_000_000L
                val h = Regex("RESOLUTION=\\d+x(\\d+)", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 720
                pendingScore = (if (h <= 2160) h * 10_000_000L else 0L) + bw
                waiting = true
            } else if (!line.startsWith("#") && waiting) {
                waiting = false
                if (pendingScore > bestScore) {
                    bestScore = pendingScore
                    bestUrl = resolveUrl(baseUrl, line)
                }
            }
        }
        return bestUrl ?: baseUrl
    }

    /** Lecture continue à travers les tranches de 4 Mo pendant que l'enregistreur écrit en tête. */
    private inner class RecorderDataSource(
        private val initialChunkIdx: Int,
        private val initialOffset: Long
    ) : BaseDataSource(/* isNetwork = */ false) {
        private var uri: Uri? = null
        private var curChunkIdx = initialChunkIdx
        private var curPos = initialOffset
        private var raf: RandomAccessFile? = null
        private var openedChunkIdx = -1
        private var opened = false

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            uri = dataSpec.uri
            curChunkIdx = initialChunkIdx
            curPos = initialOffset + dataSpec.position
            opened = true
            transferStarted(dataSpec)
            return C.LENGTH_UNSET.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            while (!closed.get()) {
                var targetChunk: ChunkFile? = null
                var avail = 0L
                var moveNext = false
                synchronized(lock) {
                    val c = chunks.firstOrNull { it.index == curChunkIdx }
                    if (c == null) {
                        val first = chunks.firstOrNull()
                        if (first != null && first.index > curChunkIdx) {
                            curChunkIdx = first.index
                            curPos = 0L
                            targetChunk = first
                            avail = first.size
                        } else if (closed.get() || recorderDone) {
                            return C.RESULT_END_OF_INPUT
                        } else {
                            lock.wait(80)
                        }
                    } else {
                        avail = c.size - curPos
                        if (avail > 0L) {
                            targetChunk = c
                        } else if (c.sealed) {
                            moveNext = true
                        } else if (recorderDone) {
                            return C.RESULT_END_OF_INPUT
                        } else {
                            lock.wait(80)
                        }
                    }
                }
                if (moveNext) {
                    closeFile()
                    curChunkIdx++
                    curPos = 0L
                    continue
                }
                val chunk = targetChunk ?: continue
                if (openedChunkIdx != chunk.index || raf == null) {
                    closeFile()
                    if (!chunk.file.exists()) continue
                    raf = RandomAccessFile(chunk.file, "r")
                    openedChunkIdx = chunk.index
                }
                val file = raf ?: continue
                if (file.filePointer != curPos) file.seek(curPos)
                val toRead = min(length.toLong(), avail).toInt()
                val n = file.read(buffer, offset, toRead)
                if (n > 0) {
                    curPos += n
                    bytesTransferred(n)
                    return n
                }
                if (recorderDone) return C.RESULT_END_OF_INPUT
                synchronized(lock) { lock.wait(30) }
            }
            return C.RESULT_END_OF_INPUT
        }

        override fun getUri(): Uri? = uri

        private fun closeFile() {
            try { raf?.close() } catch (_: Exception) {}
            raf = null
            openedChunkIdx = -1
        }

        override fun close() {
            closeFile()
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }
}
