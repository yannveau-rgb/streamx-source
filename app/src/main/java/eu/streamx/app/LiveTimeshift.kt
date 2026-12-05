package eu.streamx.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.HlsDataSourceFactory
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * Moteur de contrôle du direct (« Timeshift ») sur cache disque local (jusqu’à 20 minutes / ~380 Mo max) :
 * - Compatible avec les flux HLS (.m3u8) comme avec les flux continus MPEG-TS (.ts).
 * - N’utilise qu’UNE SEULE connexion réseau vers le fournisseur IPTV (respecte `maxConnections = 1`).
 * - Zéro latence supplémentaire au démarrage : l’octet reçu du réseau est transmis aussitôt au décodeur tout en étant écrit sur disque.
 * - Pendant une pause (jusqu’à 20 min), l’enregistrement continue en arrière-plan sur disque (zéro saturation de la RAM).
 * - Purgé automatiquement à chaque changement de chaîne, mise en veille ou fermeture du lecteur.
 */
@UnstableApi
class LiveTimeshift(
    cacheRoot: File,
    private val upstreamUrl: String,
    private val userAgent: String
) {
    companion object {
        const val MAX_WINDOW_MS = 20L * 60_000L // 20 minutes
        private const val HARD_MAX_BYTES = 380L * 1024L * 1024L // ~380 Mo max
        private const val MIN_BUDGET_BYTES = 48L * 1024L * 1024L
        private const val DIR_NAME = "live_timeshift"

        /** Nettoyage de sécurité au lancement de l’application (au cas où la télé a été débranchée en pleine lecture). */
        fun cleanupStale(cacheRoot: File) {
            Thread {
                runCatching {
                    File(cacheRoot, DIR_NAME).listFiles()?.forEach { it.delete() }
                }
            }.start()
        }
    }

    class UnsupportedStreamException : IOException("Non-HLS/TS live stream")

    private val dir = File(cacheRoot, DIR_NAME).apply {
        mkdirs()
        listFiles()?.forEach { it.delete() }
    }

    private val maxBytes: Long = runCatching {
        min(HARD_MAX_BYTES, max(MIN_BUDGET_BYTES, (dir.usableSpace * 2L) / 5L))
    }.getOrDefault(180L * 1024L * 1024L)

    private val closed = AtomicBoolean(false)
    private val pausedByLifecycle = AtomicBoolean(false)

    private class SegmentSlot(
        val seq: Long,
        val remoteUrl: String,
        var durationSec: Double,
        val discontinuity: Boolean,
        val mapAuxId: String?,
        val keyLine: String?,
        val file: File
    ) {
        val lock = Object()
        var state = 0 // 0 = attente, 1 = téléchargement en cours, 2 = terminé, 3 = erreur, 4 = purgé
        var written = 0L
        var error: IOException? = null
    }

    private val stateLock = Object()
    private var initialized = false
    private var initError: IOException? = null
    private var isRawTs = false
    private var mediaPlaylistUrl = upstreamUrl
    private var targetDurationSec = 6
    private var nextLocalSeq = 0L
    private var upstreamBaseSeq = -1L
    private val seenUpstreamKeys = LinkedHashMap<String, Long>(512, 0.75f, false)
    private val segments = ArrayDeque<SegmentSlot>(512)
    private val bySeq = ConcurrentHashMap<Long, SegmentSlot>(512)
    private var totalDiskBytes = 0L
    private var totalDurationMs = 0L

    // Petites ressources auxiliaires HLS (#EXT-X-MAP fMP4, #EXT-X-KEY AES-128) mises en cache en RAM.
    private val auxUrlById = ConcurrentHashMap<String, String>()
    private val auxIdByUrl = ConcurrentHashMap<String, String>()
    private val auxBytes = ConcurrentHashMap<String, ByteArray>()

    @Volatile private var cookies: String? = null
    @Volatile private var prioritySeq: Long = -1L

    private val downloader = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sx-timeshift-dl").apply { isDaemon = true }
    }
    private var pollerThread: Thread? = null
    private var rawTsConn: HttpURLConnection? = null

    val playlistUri: Uri = Uri.parse("timeshift://live/index.m3u8")

    val hlsDataSourceFactory: HlsDataSourceFactory = HlsDataSourceFactory {
        TimeshiftDataSource()
    }

    fun setLifecyclePaused(paused: Boolean) {
        pausedByLifecycle.set(paused)
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { rawTsConn?.disconnect() }
        pollerThread?.interrupt()
        downloader.shutdownNow()
        synchronized(stateLock) {
            stateLock.notifyAll()
            for (s in segments) {
                synchronized(s.lock) {
                    s.state = 4
                    s.lock.notifyAll()
                }
            }
        }
        Thread {
            runCatching {
                dir.listFiles()?.forEach { it.delete() }
            }
        }.start()
    }

    private fun openHttp(rawUrl: String, connectMs: Int = 10_000, readMs: Int = 15_000): Pair<HttpURLConnection, String> {
        var current = rawUrl
        repeat(6) {
            if (closed.get()) throw IOException("Closed")
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = connectMs
                readTimeout = readMs
                setRequestProperty("User-Agent", userAgent)
                cookies?.let { setRequestProperty("Cookie", it) }
            }
            val code = try {
                conn.responseCode
            } catch (e: IOException) {
                conn.disconnect()
                throw e
            }
            val setCookies = conn.headerFields["Set-Cookie"]
            if (!setCookies.isNullOrEmpty()) {
                cookies = setCookies.joinToString("; ") { it.substringBefore(';') }
            }
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IOException("Empty redirect")
                current = resolveUrl(current, loc)
            } else if (code in 200..299) {
                return conn to current
            } else {
                conn.disconnect()
                throw IOException("HTTP $code")
            }
        }
        throw IOException("Too many redirects")
    }

    private fun resolveUrl(base: String, ref: String): String {
        val trimmed = ref.trim()
        if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) return trimmed
        return try {
            URI(base).resolve(trimmed).toString()
        } catch (_: Exception) {
            if (trimmed.startsWith("/")) {
                val u = URL(base)
                val port = if (u.port != -1) ":${u.port}" else ""
                "${u.protocol}://${u.host}$port$trimmed"
            } else {
                base.substringBeforeLast('/') + "/" + trimmed
            }
        }
    }

    private fun registerAux(url: String): String =
        auxIdByUrl.getOrPut(url) {
            val id = "aux_" + auxIdByUrl.size
            auxUrlById[id] = url
            id
        }

    private fun ensureInitialized() {
        synchronized(stateLock) {
            if (initialized) {
                initError?.let { throw it }
                return
            }
        }
        try {
            bootstrap()
            synchronized(stateLock) {
                initialized = true
                stateLock.notifyAll()
            }
        } catch (e: IOException) {
            synchronized(stateLock) {
                initError = e
                initialized = true
                stateLock.notifyAll()
            }
            throw e
        }
    }

    private fun bootstrap() {
        val (conn, finalUrl) = openHttp(upstreamUrl, connectMs = 10_000, readMs = 15_000)
        val input = BufferedInputStream(conn.inputStream, 64 * 1024)
        input.mark(1024)
        val probe = ByteArray(512)
        var probeLen = 0
        while (probeLen < probe.size) {
            val n = input.read(probe, probeLen, probe.size - probeLen)
            if (n <= 0) break
            probeLen += n
            if (probeLen >= 7 && isM3uHeader(probe, probeLen)) break
        }
        if (probeLen <= 0) {
            conn.disconnect()
            throw IOException("Empty stream")
        }

        if (isM3uHeader(probe, probeLen)) {
            input.reset()
            val text = input.bufferedReader(Charsets.UTF_8).use { it.readText() }
            conn.disconnect()
            initHls(finalUrl, text)
        } else {
            val syncOffset = findTsSync(probe, probeLen)
            if (syncOffset >= 0) {
                input.reset()
                if (syncOffset > 0) input.skip(syncOffset.toLong())
                isRawTs = true
                rawTsConn = conn
                startRawTsSlicer(input)
                // Attendre le tout premier court segment (~0.9 s) pour que HlsMediaSource dispose d’une playlist valide.
                val deadline = System.currentTimeMillis() + 12_000L
                synchronized(stateLock) {
                    while (!closed.get() && segments.isEmpty() && initError == null && System.currentTimeMillis() < deadline) {
                        stateLock.wait(100)
                    }
                    initError?.let { throw it }
                    if (segments.isEmpty()) throw IOException("TS bootstrap timeout")
                }
            } else {
                conn.disconnect()
                throw UnsupportedStreamException()
            }
        }
    }

    private fun isM3uHeader(buf: ByteArray, len: Int): Boolean {
        var i = 0
        // Ignorer un éventuel BOM UTF-8 ou espaces initiaux
        if (len >= 3 && buf[0] == 0xEF.toByte() && buf[1] == 0xBB.toByte() && buf[2] == 0xBF.toByte()) i = 3
        while (i < len && (buf[i] == ' '.code.toByte() || buf[i] == '\n'.code.toByte() || buf[i] == '\r'.code.toByte() || buf[i] == '\t'.code.toByte())) i++
        val sig = "#EXTM3U"
        if (len - i < sig.length) return false
        for (k in sig.indices) {
            if (buf[i + k].toInt().toChar().uppercaseChar() != sig[k]) return false
        }
        return true
    }

    private fun findTsSync(buf: ByteArray, len: Int): Int {
        if (len < 189) return if (len > 0 && buf[0] == 0x47.toByte()) 0 else -1
        val maxStart = min(188, len - 189)
        for (i in 0..maxStart) {
            if (buf[i] == 0x47.toByte() && buf[i + 188] == 0x47.toByte()) return i
        }
        return -1
    }

    // --- Mode 1 : Flux HLS (.m3u8) avec extension de fenêtre DVR sur disque ---

    private fun initHls(baseUrl: String, initialText: String) {
        var mediaUrl = baseUrl
        var mediaText = initialText
        if (mediaText.contains("#EXT-X-STREAM-INF")) {
            mediaUrl = pickBestVariantUrl(baseUrl, mediaText)
            val (c2, finalMediaUrl) = openHttp(mediaUrl)
            mediaUrl = finalMediaUrl
            mediaText = c2.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            c2.disconnect()
        }
        mediaPlaylistUrl = mediaUrl
        ingestHlsPlaylist(mediaUrl, mediaText)
        startHlsPoller()
    }

    private fun pickBestVariantUrl(baseUrl: String, master: String): String {
        var bestUrl: String? = null
        var bestScore = Long.MIN_VALUE
        var pendingScore = 0L
        var awaitingUri = false
        for (rawLine in master.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
                val bw = Regex("BANDWIDTH=(\\d+)", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 1_000_000L
                val resH = Regex("RESOLUTION=\\d+x(\\d+)", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 720
                // Favorise 1080p ou meilleure bande passante raisonnable
                pendingScore = (if (resH <= 2160) resH * 10_000_000L else 0L) + bw
                awaitingUri = true
            } else if (!line.startsWith("#") && awaitingUri) {
                awaitingUri = false
                if (pendingScore > bestScore) {
                    bestScore = pendingScore
                    bestUrl = resolveUrl(baseUrl, line)
                }
            }
        }
        return bestUrl ?: throw IOException("No variant in master m3u8")
    }

    private fun ingestHlsPlaylist(baseUrl: String, playlist: String): List<SegmentSlot> {
        val newlyAdded = ArrayList<SegmentSlot>()
        var targetDur = targetDurationSec
        var mediaSeq = 0L
        var curDur = 4.0
        var curDisc = false
        var curMapAux: String? = null
        var curKeyLine: String? = null
        var segIndexInPlaylist = 0L

        for (rawLine in playlist.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-TARGETDURATION:", true) -> {
                    val v = line.substringAfter(':').trim().toDoubleOrNull()?.toInt()
                    if (v != null && v > 0) targetDur = max(targetDur, v)
                }
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:", true) -> {
                    mediaSeq = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-DISCONTINUITY", true) && !line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE", true) -> {
                    curDisc = true
                }
                line.startsWith("#EXT-X-MAP:", true) -> {
                    val m = Regex("URI=\"([^\"]+)\"").find(line)
                    if (m != null) {
                        val abs = resolveUrl(baseUrl, m.groupValues[1])
                        curMapAux = registerAux(abs)
                    }
                }
                line.startsWith("#EXT-X-KEY:", true) -> {
                    curKeyLine = if (line.contains("METHOD=NONE", true)) {
                        null
                    } else {
                        Regex("URI=\"([^\"]+)\"").replace(line) { mr ->
                            val abs = resolveUrl(baseUrl, mr.groupValues[1])
                            val id = registerAux(abs)
                            "URI=\"timeshift://live/aux/$id\""
                        }
                    }
                }
                line.startsWith("#EXTINF:", true) -> {
                    val num = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull()
                    if (num != null && num > 0.0) curDur = num
                }
                !line.startsWith("#") -> {
                    val absUrl = resolveUrl(baseUrl, line)
                    val upSeq = mediaSeq + segIndexInPlaylist
                    segIndexInPlaylist++
                    // Clé stable anti-doublon (numéro de séquence amont + chemin relatif)
                    val dedupKey = if (mediaSeq > 0L || segIndexInPlaylist > 1L) "s:$upSeq:${absUrl.substringAfterLast('/')}" else "u:$absUrl"
                    synchronized(stateLock) {
                        targetDurationSec = max(targetDurationSec, max(targetDur, curDur.toInt() + 1))
                        if (upstreamBaseSeq < 0L) upstreamBaseSeq = upSeq
                        if (!seenUpstreamKeys.containsKey(dedupKey)) {
                            val localSeq = nextLocalSeq++
                            seenUpstreamKeys[dedupKey] = localSeq
                            while (seenUpstreamKeys.size > 2048) {
                                val firstKey = seenUpstreamKeys.keys.iterator().next()
                                seenUpstreamKeys.remove(firstKey)
                            }
                            val slot = SegmentSlot(
                                seq = localSeq,
                                remoteUrl = absUrl,
                                durationSec = curDur,
                                discontinuity = curDisc,
                                mapAuxId = curMapAux,
                                keyLine = curKeyLine,
                                file = File(dir, "seg_$localSeq.bin")
                            )
                            segments.addLast(slot)
                            bySeq[localSeq] = slot
                            totalDurationMs += (curDur * 1000.0).toLong()
                            evictOldLocked()
                            newlyAdded.add(slot)
                        }
                    }
                    curDisc = false
                }
            }
        }
        return newlyAdded
    }

    private fun startHlsPoller() {
        val t = Thread({
            while (!closed.get()) {
                try {
                    val sleepMs = (targetDurationSec * 450L).coerceIn(1_200L, 3_000L)
                    Thread.sleep(sleepMs)
                    if (closed.get() || pausedByLifecycle.get()) continue
                    val (conn, finalUrl) = openHttp(mediaPlaylistUrl, connectMs = 8_000, readMs = 10_000)
                    mediaPlaylistUrl = finalUrl
                    val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    conn.disconnect()
                    val added = ingestHlsPlaylist(finalUrl, text)
                    // Pré-télécharge en tâche de fond (1 flux à la fois) pour conserver le direct pendant une pause.
                    for (slot in added) {
                        if (closed.get() || pausedByLifecycle.get()) break
                        scheduleDownload(slot, highPriority = false)
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (_: Exception) {
                    // Coupure brève : on réessaie au cycle suivant
                }
            }
        }, "sx-timeshift-poll").apply { isDaemon = true }
        pollerThread = t
        t.start()
    }

    private fun scheduleDownload(slot: SegmentSlot, highPriority: Boolean) {
        synchronized(slot.lock) {
            if (slot.state != 0) return
        }
        if (highPriority) prioritySeq = slot.seq
        try {
            downloader.execute {
                // Si ExoPlayer attend un segment précis en priorité, on le sert immédiatement avant le pré-chargement.
                val prio = prioritySeq
                if (prio >= 0 && prio != slot.seq) {
                    bySeq[prio]?.let { urgent -> downloadSlotNow(urgent) }
                }
                downloadSlotNow(slot)
            }
        } catch (_: Exception) {
        }
    }

    private fun downloadSlotNow(slot: SegmentSlot) {
        if (closed.get()) return
        synchronized(slot.lock) {
            if (slot.state != 0) return
            slot.state = 1
        }
        var conn: HttpURLConnection? = null
        try {
            val (c, _) = openHttp(slot.remoteUrl, connectMs = 10_000, readMs = 15_000)
            conn = c
            val buf = ByteArray(32 * 1024)
            FileOutputStream(slot.file).use { out ->
                val input = c.inputStream
                while (!closed.get()) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        out.write(buf, 0, n)
                        val evicted = synchronized(slot.lock) {
                            if (slot.state == 4) {
                                true
                            } else {
                                slot.written += n
                                slot.lock.notifyAll()
                                false
                            }
                        }
                        if (evicted) break
                    }
                }
            }
            val bytes = synchronized(slot.lock) {
                if (slot.state == 1) slot.state = 2
                slot.lock.notifyAll()
                slot.written
            }
            synchronized(stateLock) {
                if (slot.state == 2) {
                    totalDiskBytes += bytes
                    evictOldLocked()
                } else {
                    slot.file.delete()
                }
            }
        } catch (e: Exception) {
            val io = e as? IOException ?: IOException(e)
            synchronized(slot.lock) {
                slot.error = io
                if (slot.state == 1) slot.state = 3
                slot.lock.notifyAll()
            }
            slot.file.delete()
        } finally {
            conn?.disconnect()
            if (prioritySeq == slot.seq) prioritySeq = -1L
        }
    }

    // --- Mode 2 : Flux MPEG-TS continu (.ts) découpé proprement en segments HLS de ~2.5 s sur frontière 188 octets / PAT ---

    private fun startRawTsSlicer(initialStream: InputStream) {
        val t = Thread({
            var stream: InputStream? = initialStream
            val pkt = ByteArray(188)
            val ioBuf = ByteArray(64 * 1024)
            var carryLen = 0
            val carry = ByteArray(376)

            var curSlot: SegmentSlot? = null
            var curOut: FileOutputStream? = null
            var segStartMs = System.currentTimeMillis()

            fun openNewSegment(): SegmentSlot {
                val seq = synchronized(stateLock) { nextLocalSeq++ }
                val slot = SegmentSlot(
                    seq = seq,
                    remoteUrl = "",
                    durationSec = 2.5,
                    discontinuity = false,
                    mapAuxId = null,
                    keyLine = null,
                    file = File(dir, "seg_$seq.ts")
                )
                slot.state = 1
                curOut = FileOutputStream(slot.file)
                segStartMs = System.currentTimeMillis()
                curSlot = slot
                return slot
            }

            fun finalizeSegment(slot: SegmentSlot, durMs: Long) {
                runCatching { curOut?.flush(); curOut?.close() }
                curOut = null
                val durSec = (durMs.coerceIn(500L, 8_000L)) / 1000.0
                val bytes = synchronized(slot.lock) {
                    slot.durationSec = durSec
                    slot.state = 2
                    slot.lock.notifyAll()
                    slot.written
                }
                synchronized(stateLock) {
                    targetDurationSec = max(targetDurationSec, durSec.toInt() + 1)
                    segments.addLast(slot)
                    bySeq[slot.seq] = slot
                    totalDiskBytes += bytes
                    totalDurationMs += (durSec * 1000.0).toLong()
                    evictOldLocked()
                    stateLock.notifyAll()
                }
            }

            try {
                var slot = openNewSegment()
                while (!closed.get()) {
                    if (pausedByLifecycle.get()) {
                        runCatching { stream?.close() }
                        runCatching { rawTsConn?.disconnect() }
                        stream = null
                        rawTsConn = null
                        Thread.sleep(300)
                        continue
                    }
                    if (stream == null) {
                        val (c, _) = openHttp(upstreamUrl, connectMs = 10_000, readMs = 15_000)
                        rawTsConn = c
                        stream = BufferedInputStream(c.inputStream, 64 * 1024)
                        carryLen = 0
                    }
                    val n = stream.read(ioBuf)
                    if (n < 0) throw IOException("TS EOF")
                    if (n == 0) continue

                    var offset = 0
                    if (carryLen > 0) {
                        val needed = 188 - carryLen
                        if (n < needed) {
                            System.arraycopy(ioBuf, 0, carry, carryLen, n)
                            carryLen += n
                            continue
                        }
                        System.arraycopy(ioBuf, 0, carry, carryLen, needed)
                        offset = needed
                        carryLen = 0
                        System.arraycopy(carry, 0, pkt, 0, 188)
                        val elapsed = System.currentTimeMillis() - segStartMs
                        val minMs = if (slot.seq == 0L) 900L else 2_200L
                        val maxMs = if (slot.seq == 0L) 1_400L else 3_600L
                        if (slot.written > 0 && (elapsed >= maxMs || (elapsed >= minMs && isPatStart(pkt, 0)))) {
                            finalizeSegment(slot, elapsed)
                            slot = openNewSegment()
                        }
                        curOut?.write(pkt, 0, 188)
                        synchronized(slot.lock) { slot.written += 188; slot.lock.notifyAll() }
                    }

                    // Traitement rapide par paquets de 188 octets alignés
                    while (offset + 188 <= n) {
                        if (ioBuf[offset] != 0x47.toByte()) {
                            // Resynchronisation sur 0x47 si perte d’octet
                            var sync = offset + 1
                            while (sync < n && ioBuf[sync] != 0x47.toByte()) sync++
                            offset = sync
                            continue
                        }
                        val elapsed = System.currentTimeMillis() - segStartMs
                        val minMs = if (slot.seq == 0L) 900L else 2_200L
                        val maxMs = if (slot.seq == 0L) 1_400L else 3_600L
                        if (slot.written > 0 && (elapsed >= maxMs || (elapsed >= minMs && isPatStart(ioBuf, offset)))) {
                            finalizeSegment(slot, elapsed)
                            slot = openNewSegment()
                        }
                        curOut?.write(ioBuf, offset, 188)
                        synchronized(slot.lock) { slot.written += 188; slot.lock.notifyAll() }
                        offset += 188
                    }

                    if (offset < n) {
                        carryLen = n - offset
                        System.arraycopy(ioBuf, offset, carry, 0, carryLen)
                    }
                }
            } catch (e: Exception) {
                synchronized(stateLock) {
                    if (segments.isEmpty() && initError == null) {
                        initError = e as? IOException ?: IOException(e)
                    }
                    stateLock.notifyAll()
                }
            } finally {
                runCatching { curOut?.close() }
                curSlot?.takeIf { it.state != 2 }?.file?.delete()
                runCatching { stream?.close() }
                runCatching { rawTsConn?.disconnect() }
            }
        }, "sx-timeshift-ts").apply { isDaemon = true }
        pollerThread = t
        t.start()
    }

    /** Vrai si le paquet MPEG-TS débute une table PAT (PID 0x0000 + PUSI), juste avant PMT/Keyframe. */
    private fun isPatStart(buf: ByteArray, off: Int): Boolean {
        if (buf[off] != 0x47.toByte()) return false
        val b1 = buf[off + 1].toInt() and 0xFF
        val b2 = buf[off + 2].toInt() and 0xFF
        val pusi = (b1 and 0x40) != 0
        val pid = ((b1 and 0x1F) shl 8) or b2
        return pusi && pid == 0
    }

    private fun evictOldLocked() {
        while (segments.size > 4 && (totalDurationMs > MAX_WINDOW_MS || totalDiskBytes > maxBytes)) {
            val old = segments.removeFirst()
            bySeq.remove(old.seq)
            totalDurationMs = (totalDurationMs - (old.durationSec * 1000.0).toLong()).coerceAtLeast(0L)
            val bytes = synchronized(old.lock) {
                val w = if (old.state == 2) old.written else 0L
                old.state = 4
                old.lock.notifyAll()
                w
            }
            totalDiskBytes = (totalDiskBytes - bytes).coerceAtLeast(0L)
            old.file.delete()
        }
    }

    private fun buildDvrPlaylistBytes(): ByteArray {
        ensureInitialized()
        val sb = StringBuilder(4096)
        synchronized(stateLock) {
            val firstSeq = segments.firstOrNull()?.seq ?: 0L
            sb.append("#EXTM3U\n")
            sb.append("#EXT-X-VERSION:6\n")
            sb.append("#EXT-X-TARGETDURATION:").append(max(2, targetDurationSec)).append('\n')
            sb.append("#EXT-X-MEDIA-SEQUENCE:").append(firstSeq).append('\n')
            var lastMap: String? = null
            var lastKey: String? = null
            for (s in segments) {
                if (s.discontinuity) sb.append("#EXT-X-DISCONTINUITY\n")
                if (s.mapAuxId != null && s.mapAuxId != lastMap) {
                    lastMap = s.mapAuxId
                    sb.append("#EXT-X-MAP:URI=\"timeshift://live/aux/").append(s.mapAuxId).append("\"\n")
                }
                if (s.keyLine != lastKey) {
                    lastKey = s.keyLine
                    if (lastKey != null) sb.append(lastKey).append('\n')
                    else sb.append("#EXT-X-KEY:METHOD=NONE\n")
                }
                sb.append("#EXTINF:").append(String.format(Locale.US, "%.3f", s.durationSec)).append(",\n")
                sb.append("timeshift://live/seg/").append(s.seq).append('\n')
            }
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun fetchAuxBytes(id: String): ByteArray {
        auxBytes[id]?.let { return it }
        val url = auxUrlById[id] ?: throw IOException("Unknown aux $id")
        val (conn, _) = openHttp(url, connectMs = 8_000, readMs = 10_000)
        val bytes = try {
            val out = ByteArrayOutputStream()
            conn.inputStream.copyTo(out, 16 * 1024)
            out.toByteArray()
        } finally {
            conn.disconnect()
        }
        auxBytes[id] = bytes
        return bytes
    }

    private inner class TimeshiftDataSource : BaseDataSource(/* isNetwork = */ true) {
        private var currentUri: Uri? = null
        private var memBytes: ByteArray? = null
        private var memPos = 0
        private var memRemaining = 0

        private var activeSlot: SegmentSlot? = null
        private var raf: RandomAccessFile? = null
        private var filePos = 0L
        private var fileLimit = C.LENGTH_UNSET.toLong()
        private var opened = false

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            val uri = dataSpec.uri
            currentUri = uri
            val path = uri.path.orEmpty()
            when {
                path.endsWith(".m3u8") -> {
                    val full = buildDvrPlaylistBytes()
                    val start = dataSpec.position.toInt().coerceIn(0, full.size)
                    val len = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                        min(dataSpec.length.toInt(), full.size - start)
                    } else {
                        full.size - start
                    }
                    memBytes = full
                    memPos = start
                    memRemaining = len
                    opened = true
                    transferStarted(dataSpec)
                    return len.toLong()
                }
                path.startsWith("/aux/") -> {
                    val id = path.removePrefix("/aux/")
                    val full = fetchAuxBytes(id)
                    val start = dataSpec.position.toInt().coerceIn(0, full.size)
                    val len = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                        min(dataSpec.length.toInt(), full.size - start)
                    } else {
                        full.size - start
                    }
                    memBytes = full
                    memPos = start
                    memRemaining = len
                    opened = true
                    transferStarted(dataSpec)
                    return len.toLong()
                }
                path.startsWith("/seg/") -> {
                    val seq = path.removePrefix("/seg/").toLongOrNull() ?: throw IOException("Bad seg")
                    val slot = bySeq[seq] ?: throw androidx.media3.exoplayer.source.BehindLiveWindowException()
                    if (!isRawTs) {
                        scheduleDownload(slot, highPriority = true)
                    }
                    // Attend que le fichier soit créé par le téléchargeur
                    val deadline = System.currentTimeMillis() + 15_000L
                    synchronized(slot.lock) {
                        while (!closed.get() && slot.state in 0..1 && !slot.file.exists() && System.currentTimeMillis() < deadline) {
                            slot.lock.wait(50)
                        }
                        if (slot.state == 4) throw androidx.media3.exoplayer.source.BehindLiveWindowException()
                        if (slot.state == 3) throw (slot.error ?: IOException("Segment failed"))
                    }
                    if (!slot.file.exists()) throw IOException("Segment file missing")
                    raf = RandomAccessFile(slot.file, "r").apply {
                        if (dataSpec.position > 0) seek(dataSpec.position)
                    }
                    activeSlot = slot
                    filePos = dataSpec.position
                    fileLimit = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.position + dataSpec.length else C.LENGTH_UNSET.toLong()
                    opened = true
                    transferStarted(dataSpec)
                    return if (slot.state == 2 && dataSpec.length == C.LENGTH_UNSET.toLong()) {
                        (slot.written - dataSpec.position).coerceAtLeast(0L)
                    } else {
                        dataSpec.length
                    }
                }
                else -> throw IOException("Unsupported timeshift URI: $uri")
            }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            memBytes?.let { bytes ->
                if (memRemaining <= 0) return C.RESULT_END_OF_INPUT
                val toCopy = min(length, memRemaining)
                System.arraycopy(bytes, memPos, buffer, offset, toCopy)
                memPos += toCopy
                memRemaining -= toCopy
                bytesTransferred(toCopy)
                return toCopy
            }
            val slot = activeSlot ?: return C.RESULT_END_OF_INPUT
            val file = raf ?: return C.RESULT_END_OF_INPUT
            if (fileLimit != C.LENGTH_UNSET.toLong() && filePos >= fileLimit) return C.RESULT_END_OF_INPUT

            var avail: Long
            synchronized(slot.lock) {
                val deadline = System.currentTimeMillis() + 18_000L
                while (!closed.get() && filePos >= slot.written && slot.state in 0..1 && System.currentTimeMillis() < deadline) {
                    slot.lock.wait(80)
                }
                if (slot.state == 4) throw androidx.media3.exoplayer.source.BehindLiveWindowException()
                if (slot.state == 3 && filePos >= slot.written) throw (slot.error ?: IOException("Segment read failed"))
                avail = slot.written - filePos
                if (avail <= 0L && slot.state == 2) return C.RESULT_END_OF_INPUT
            }
            if (avail <= 0L) throw IOException("Segment read timeout")

            var maxRead = min(length.toLong(), avail).toInt()
            if (fileLimit != C.LENGTH_UNSET.toLong()) {
                maxRead = min(maxRead.toLong(), fileLimit - filePos).toInt()
            }
            val n = file.read(buffer, offset, maxRead)
            if (n <= 0) return C.RESULT_END_OF_INPUT
            filePos += n
            bytesTransferred(n)
            return n
        }

        override fun getUri(): Uri? = currentUri

        override fun close() {
            memBytes = null
            activeSlot = null
            try {
                raf?.close()
            } catch (_: Exception) {
            } finally {
                raf = null
                if (opened) {
                    opened = false
                    transferEnded()
                }
            }
        }
    }
}
