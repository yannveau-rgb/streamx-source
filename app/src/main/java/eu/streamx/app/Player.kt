package eu.streamx.app

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * Protège le décodeur vidéo matériel (en particulier MediaTek Codec2 sur Google TV Streamer) contre deux défauts
 * fréquents des flux TV en direct MPEG-TS/HLS :
 * 1. Doublons de timestamp PTS : un doublon déclenche « work already in workStash ».
 * 2. Paquets non-VCL isolés (SPS/PPS/AUD/SEI sans image vidéo) marqués avec flags=0 : le décodeur ne produit aucune
 *    image pour ces paquets et ne libère jamais leur entrée dans `workStash`, ce qui fige l'image au bout de ~18 s
 *    pendant que le son continue.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class UniquePtsMediaCodecAdapter(
    private val delegate: MediaCodecAdapter,
    private val isHevc: Boolean
) : MediaCodecAdapter by delegate {
    private val recentPts = ArrayDeque<Long>(64)
    private val recentSet = HashSet<Long>(96)

    private fun dedupPts(ptsUs: Long): Long {
        var p = ptsUs
        while (!recentSet.add(p)) p++
        recentPts.addLast(p)
        if (recentPts.size > 64) recentSet.remove(recentPts.removeFirst())
        return p
    }

    /** Retourne : 0 = contient une image vidéo (VCL), 1 = SPS/PPS uniquement (CSD), 2 = AUD/SEI/filler uniquement. */
    private fun classifyAnnexB(buf: java.nio.ByteBuffer, offset: Int, size: Int): Int {
        val end = (offset + size).coerceAtMost(buf.capacity())
        if (end - offset < 4) return 0
        // Un paquet Annex-B (MPEG-TS/HLS) commence toujours par 00 00 01 ou 00 00 00 01 ; on ne touche jamais aux flux AVCC/MP4.
        val startsAnnexB = buf.get(offset).toInt() == 0 && buf.get(offset + 1).toInt() == 0 && (
            buf.get(offset + 2).toInt() == 1 ||
                (buf.get(offset + 2).toInt() == 0 && offset + 3 < end && buf.get(offset + 3).toInt() == 1)
            )
        if (!startsAnnexB) return 0
        var hasNal = false
        var hasCsd = false
        var i = offset
        while (i + 3 < end) {
            val b0 = buf.get(i).toInt()
            if (b0 == 0 && buf.get(i + 1).toInt() == 0) {
                val b2 = buf.get(i + 2).toInt()
                val hdrIdx = when {
                    b2 == 1 -> i + 3
                    b2 == 0 && i + 4 < end && buf.get(i + 3).toInt() == 1 -> i + 4
                    else -> -1
                }
                if (hdrIdx in offset until end) {
                    hasNal = true
                    val hdr = buf.get(hdrIdx).toInt() and 0xFF
                    if (isHevc) {
                        val nalType = (hdr ushr 1) and 0x3F
                        if (nalType <= 31) return 0
                        if (nalType in 32..34) hasCsd = true
                    } else {
                        val nalType = hdr and 0x1F
                        if (nalType in 1..5) return 0
                        if (nalType == 7 || nalType == 8) hasCsd = true
                    }
                    i = hdrIdx + 1
                    continue
                }
            }
            i++
        }
        if (!hasNal) return 0
        return if (hasCsd) 1 else 2
    }

    override fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int) {
        val isControl = (flags and (android.media.MediaCodec.BUFFER_FLAG_CODEC_CONFIG or android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM)) != 0
        if (size > 0 && !isControl) {
            val buf = runCatching { delegate.getInputBuffer(index) }.getOrNull()
            if (buf != null) {
                when (classifyAnnexB(buf, offset, size)) {
                    1 -> {
                        delegate.queueInputBuffer(
                            index, offset, size, dedupPts(presentationTimeUs),
                            flags or android.media.MediaCodec.BUFFER_FLAG_CODEC_CONFIG
                        )
                        return
                    }
                    2 -> {
                        // Paquet AUD/SEI/filler seul sans image ni SPS/PPS : on le rend vide en CSD pour ne pas fuiter dans workStash.
                        delegate.queueInputBuffer(
                            index, offset, 0, dedupPts(presentationTimeUs),
                            flags or android.media.MediaCodec.BUFFER_FLAG_CODEC_CONFIG
                        )
                        return
                    }
                }
            }
        }
        val safePts = if (size > 0) dedupPts(presentationTimeUs) else presentationTimeUs
        delegate.queueInputBuffer(index, offset, size, safePts, flags)
    }

    override fun queueSecureInputBuffer(
        index: Int, offset: Int, info: androidx.media3.decoder.CryptoInfo, presentationTimeUs: Long, flags: Int
    ) {
        delegate.queueSecureInputBuffer(index, offset, info, dedupPts(presentationTimeUs), flags)
    }

    override fun flush() {
        recentPts.clear()
        recentSet.clear()
        delegate.flush()
    }

    override fun release() {
        recentPts.clear()
        recentSet.clear()
        delegate.release()
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun streamXRenderersFactory(ctx: Context): DefaultRenderersFactory = object : DefaultRenderersFactory(ctx) {
    private val baseFactory = DefaultMediaCodecAdapterFactory(ctx)
    private val wrappedFactory = MediaCodecAdapter.Factory { config ->
        val adapter = baseFactory.createAdapter(config)
        val mime = config.format.sampleMimeType
        if (mime == MimeTypes.VIDEO_H264 || mime == MimeTypes.VIDEO_H265) {
            UniquePtsMediaCodecAdapter(adapter, isHevc = (mime == MimeTypes.VIDEO_H265))
        } else {
            adapter
        }
    }

    init {
        setEnableDecoderFallback(true)
    }

    override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory = wrappedFactory
}

/** Réglages de langue du lecteur, enregistrés sur la télé. */
object PlayerPrefs {
    private const val PREFS = "streamx_player"
    var version by mutableIntStateOf(0)

    /** Voix préférée : "fr", "en" ou "orig" (laisser la piste par défaut du flux). */
    /** Format du direct : false = HLS (.m3u8, par défaut), true = flux continu TS. */
    fun liveTs(c: Context): Boolean = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("live_ts", false)
    fun setLiveTs(c: Context, on: Boolean) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("live_ts", on).apply()
        version++
    }

    /** Adapter la fréquence de l'écran à la cadence du programme (50 Hz pour la TV française). Activé par défaut. */
    fun matchFrameRate(c: Context): Boolean = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("match_fps", true)
    fun setMatchFrameRate(c: Context, on: Boolean) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("match_fps", on).apply()
        version++
    }

    fun audio(c: Context): String = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("audio", "fr") ?: "fr"

    /** Sous-titres : "auto" (dans la langue de la voix préférée, seulement si la voix n'existe pas), "off", "fr" ou "en". */
    fun subs(c: Context): String = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("subs", "auto") ?: "auto"

    fun setAudio(c: Context, v: String) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("audio", v).apply()
        version++
    }
    fun setSubs(c: Context, v: String) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("subs", v).apply()
        version++
    }

    /** Prévisualisation vidéo dans la vignette survolée en TV en direct (désactivée par défaut en mode faible RAM). */
    fun livePreview(c: Context, lowRam: Boolean): Boolean {
        val sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return if (sp.contains("live_preview")) sp.getBoolean("live_preview", !lowRam) else !lowRam
    }

    fun setLivePreview(c: Context, enabled: Boolean) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("live_preview", enabled).apply()
        if (!enabled) LivePreviewHost.stop()
        version++
    }
}

fun streamUrl(a: Account, kindPath: String, id: String, ext: String): String {
    if (a.isM3u || id.startsWith("http://", ignoreCase = true) || id.startsWith("https://", ignoreCase = true)) {
        val origin = extractOrigin(id)
        if (origin != null && origin != a.activeOrigin && origin in a.allOrigins) {
            return replaceOrigin(id, a.activeOrigin)
        }
        return id
    }
    val u = java.net.URLEncoder.encode(a.user, "UTF-8")
    val p = java.net.URLEncoder.encode(a.pass, "UTF-8")
    return XtreamApi.normalize(a.server) + "/$kindPath/$u/$p/$id.$ext"
}

/** Épisode à enchaîner : adresse, titre affiché, clé d'historique. */
data class QueueItem(val url: String, val title: String, val key: String)

/** Chaîne de la liste de zapping : titre, adresse, autres qualités, et variantes nommées (url -> libellé). */
data class ZapItem(
    val title: String,
    val url: String,
    val alts: List<String> = emptyList(),
    val variants: List<Pair<String, String>> = emptyList(),
    /** Numéro TNT de la chaîne (0 = inconnu : le lecteur le déduit du nom, voir LiveNumbers). */
    val num: Int = 0
)

fun playIntent(
    c: Context, url: String, title: String, live: Boolean,
    image: String? = null, hkey: String? = null, pos: Long = 0L, hkind: String = "", hcat: String = "",
    queue: List<QueueItem> = emptyList(),
    alts: List<String> = emptyList(), zap: List<ZapItem> = emptyList(), zapIdx: Int = -1,
    variants: List<Pair<String, String>> = emptyList()
): Intent =
    Intent(c, PlayerActivity::class.java).putExtra("url", url).putExtra("title", title).putExtra("live", live)
        .putExtra("image", image).putExtra("hkey", hkey).putExtra("pos", pos).putExtra("hkind", hkind).putExtra("hcat", hcat)
        .putStringArrayListExtra("qUrl", ArrayList(queue.map { it.url }))
        .putStringArrayListExtra("qTitle", ArrayList(queue.map { it.title }))
        .putStringArrayListExtra("qKey", ArrayList(queue.map { it.key }))
        .putStringArrayListExtra("alts", ArrayList(alts))
        .putStringArrayListExtra("vUrls", ArrayList(variants.map { it.first }))
        .putStringArrayListExtra("vLabels", ArrayList(variants.map { it.second }))
        .putStringArrayListExtra("zTitles", ArrayList(zap.map { it.title }))
        .putStringArrayListExtra("zUrls", ArrayList(zap.map { it.url }))
        .putStringArrayListExtra("zAlts", ArrayList(zap.map { it.alts.joinToString("\n") }))
        .putStringArrayListExtra("zVarUrls", ArrayList(zap.map { z -> z.variants.joinToString("\n") { it.first } }))
        .putStringArrayListExtra("zVarLabels", ArrayList(zap.map { z -> z.variants.joinToString("\n") { it.second } }))
        .putExtra("zNums", zap.map { it.num }.toIntArray())
        .putExtra("zIdx", zapIdx)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlayerActivity : ComponentActivity(), PlaybackOwner {
    /** Mesure la cadence réelle du flux (les flux TV n'annoncent souvent rien) à partir des horodatages des images. */
    @Volatile private var lastFramePtsUs = Long.MIN_VALUE
    private var playingTs = false
    private var lastLiveEndMs = 0L

    /**
     * Un direct ne doit jamais « finir » : le serveur a fermé la connexion (certains fournisseurs coupent le flux TS
     * au bout d'une trentaine de secondes). On se reconnecte ; si le TS est en cause, on revient au HLS pour de bon.
     */
    private fun onLiveEnded() {
        val now = android.os.SystemClock.elapsedRealtime()
        android.util.Log.i("StreamX", "Lecture : le direct s'est terminé, reconnexion")
        if (playingTs && PlayerPrefs.liveTs(this)) {
            PlayerPrefs.setLiveTs(this, false)
            // Le HLS n'a pas encore fait ses preuves sur cette chaîne : s'il ne vient pas, on reprendra le TS.
            goodFormat.remove(LiveStable.path(url))
            triedTs = false
            versionPlayed = false
            flashMessage(getString(R.string.live_ts_dropped))
        } else if (everPlayed) {
            // Un serveur qui coupe régulièrement un flux continu n'est pas en panne : reconnexion immédiate, sans limite.
            if (player?.currentManifest !is androidx.media3.exoplayer.hls.HlsManifest && readyAtMs > 0L && now - readyAtMs >= 10_000L) liveGuard.onStable()
            recoverLive("fin du flux", null)
            return
        } else if (now - lastLiveEndMs < 4_000L) {
            // Deux fins coup sur coup : la chaîne est vraiment arrêtée, on n'insiste pas en boucle.
            showErrorDialog()
            return
        }
        lastLiveEndMs = now
        tracksApplied = false
        startDirectStream()
    }
    private val frameRateProbe = FrameRateProbe { fps -> runOnUiThread { onContentFrameRate(fps) } }
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(AppLang.wrap(newBase))

    private var player: ExoPlayer? = null
    private var view: PlayerView? = null
    private var timeshift: LiveTimeshift? = null
    private var pauseHolding = false      // en pause sur l'image figée pendant que LiveTimeshift enregistre le direct
    private var playingRecorded = false   // en lecture différée depuis les tranches disque de LiveTimeshift
    private var pauseFrozenAtSec = 0
    private var playbackBaseSec = 0
    private var needsLiveReconnectOnStart = false
    private var tracksApplied = false
    private var triedTs = false
    @Volatile private var lastVideoFrameMs = 0L
    private var lastFreezeRecoverMs = 0L
    private companion object { const val HLS_RETRY_MS = 120_000L }
    private var hasVideoTrack = false
    private var mirrorOrigins: List<String> = emptyList()
    private val triedMirrors = HashSet<String>()
    private var pendingMirrorOrigin: String? = null
    private lateinit var url: String
    private var curKey: String? = null
    private var curTitle = ""
    private var live = false
    private val queue = ArrayList<QueueItem>()
    private lateinit var nextHint: TextView
    private lateinit var skipHint: TextView
    private var segments: Segments? = null
    private var segmentsJob: kotlinx.coroutines.Job? = null
    private var skipRange: LongRange? = null
    private var skipSinceMs = 0L
    private lateinit var flash: TextView
    private lateinit var info: TextView
    private lateinit var controls: PlayerControls
    private val hideControls = object : Runnable {
        override fun run() {
            if (controls.menuOpen) return
            if (!pauseHolding && player?.isPlaying == true) controls.hide() else ui.postDelayed(this, 2000)
        }
    }
    private fun showControls() {
        controls.show(curTitle)
        scheduleHide()
    }
    private fun scheduleHide() {
        ui.removeCallbacks(hideControls)
        ui.postDelayed(hideControls, 5000)
    }
    // Qualités de secours de la chaîne en cours, variantes manuelles et liste de zapping.
    private val altUrls = ArrayList<String>()

    // Direct qui accroche : voir LiveGuard. Toutes les versions de la chaîne, de la meilleure à la moins bonne.
    private val versionUrls = ArrayList<String>()
    private var liveGuard = LiveGuard(0)
    private var liveBuffer: LiveLoadControl? = null
    /** Vrai dès que la chaîne en cours a montré une image : ses pannes suivantes sont des coupures, pas une chaîne absente. */
    @Volatile private var everPlayed = false
    private var liveSpot: LiveSpot? = null
    private var resumeSpot: LiveSpot? = null
    /** Par version : fin de la liste et heure de la dernière reprise avec de l'avance. */
    private val replayed = HashMap<String, Pair<Long, Long>>()
    private var playingSinceMs = 0L
    private var bufferingSinceMs = 0L
    private var lastBufferedMs = 0L
    /** Erreur du dernier chargement, tant qu'aucun autre n'a réussi. */
    private var lastLoadError: java.io.IOException? = null
    private var lastReserveLogMs = 0L
    private var reconnectPending = false
    private val reconnect = Runnable { reconnectPending = false; restartLive() }
    private fun scheduleReconnect(ms: Long) {
        ui.removeCallbacks(reconnect)
        reconnectPending = true
        ui.postDelayed(reconnect, ms)
    }
    private fun cancelReconnect() { ui.removeCallbacks(reconnect); reconnectPending = false }
    /** La version en cours a montré une image dans le format essayé ; sinon une erreur fait d'abord essayer l'autre format. */
    private var versionPlayed = false
    private var readyAtMs = 0L
    /** Format qui a donné une image pour chaque version (vrai : TS), et dernier échec du HLS. */
    private val goodFormat = HashMap<String, Boolean>()
    private val hlsFailedAt = HashMap<String, Long>()

    /** Nouvelle chaîne : repart de la version qui marchait il y a peu, sauf si une qualité a été choisie à la main. */
    private fun resetLiveGuard(pinned: Boolean) {
        cancelReconnect()
        everPlayed = false
        versionPlayed = false
        goodFormat.clear()
        hlsFailedAt.clear()
        replayed.clear()
        liveSpot = null
        resumeSpot = null
        playingSinceMs = 0L
        bufferingSinceMs = 0L
        liveBuffer?.recovering = false
        versionUrls.clear()
        versionUrls.add(url)
        versionUrls.addAll(altUrls)
        val now = android.os.SystemClock.elapsedRealtime()
        val start = if (pinned) 0 else LiveStable.startIndex(versionUrls, now)
        if (start > 0) {
            url = versionUrls[start]
            altUrls.clear()
            altUrls.addAll(versionUrls.filterIndexed { i, _ -> i != start })
        }
        liveGuard = LiveGuard(versionUrls.size, start, pinned)
    }

    /** Coupure en cours de lecture : reconnexion au même endroit, ou autre version si celle-ci ne tient pas. */
    private fun recoverLive(why: String, cause: Throwable?) {
        val exo = player ?: return
        if (isFinishing || reconnectPending) return
        // Appli quittée ou télé en veille : rien ne repart tout seul, on se reconnecte au retour.
        if (!exo.playWhenReady) { needsLiveReconnectOnStart = true; return }
        val serverDown = isServerDown(cause)
        val now = android.os.SystemClock.elapsedRealtime()
        if (!online()) {
            // Wi-Fi coupé : ni la chaîne ni le serveur ne sont en cause, on attend simplement son retour.
            android.util.Log.i("StreamX", "Lecture : pas de réseau, nouvel essai dans 2 s")
            flashMessage(getString(R.string.live_offline), 2_500)
            scheduleReconnect(2_000)
            return
        }
        val step = liveGuard.onFailure(now, serverDown)
        android.util.Log.i("StreamX", "Lecture : $why, panne ${liveGuard.failures} -> $step")
        when (step) {
            LiveGuard.Step.NEXT_VERSION -> changeVersion(now, cause is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException || cause?.cause is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)
            LiveGuard.Step.GIVE_UP -> {
                everPlayed = false
                if (!isMirrorWorthyError(cause) || !tryNextMirror()) {
                    exo.stop()
                    showErrorDialog()
                }
            }
            LiveGuard.Step.BACK -> {
                backToUsualServer()
                LiveStable.forget(versionUrls[0])
                scheduleReconnect(liveGuard.backoffMs())
            }
            else -> {
                if (serverDown && liveGuard.failures >= LiveGuard.MIRROR_AFTER) {
                    if (tryNextMirror()) return
                    // Aucun serveur de secours ne répond : la panne vient sans doute de la box.
                    backToUsualServer()
                } else if (pendingMirrorOrigin != null) backToUsualServer()
                scheduleReconnect(liveGuard.backoffMs())
            }
        }
    }

    /** Version et serveur habituels ; l'ancien flux est arrêté pour ne pas revenir pendant l'attente. */
    private fun backToUsualServer() {
        player?.stop()
        versionUrls.getOrNull(liveGuard.current)?.let { url = it }
        pendingMirrorOrigin = null
    }

    /**
     * La version en cours n'a jamais donné d'image dans ce format : essaie l'autre (HLS ou flux continu TS).
     * Faux s'il n'y a rien d'autre à essayer.
     */
    private fun tryOtherFormat(): Boolean {
        if (!live || versionPlayed || triedTs || !url.endsWith(".m3u8")) return false
        if (everPlayed && player?.playWhenReady == false) { needsLiveReconnectOnStart = true; return true }
        triedTs = true
        // Format TS choisi et en échec : on revient à la liste HLS ; sinon, l'inverse.
        if (!PlayerPrefs.liveTs(this)) {
            hlsFailedAt[LiveStable.path(url)] = android.os.SystemClock.elapsedRealtime()
            url = url.removeSuffix(".m3u8") + ".ts"
        }
        tracksApplied = false
        startDirectStream()
        if (everPlayed) resumeSpot = liveSpot
        return true
    }

    /** Avant de relancer : reprend le format qui a marché pour cette version. */
    private fun chooseFormat() {
        val path = LiveStable.path(url)
        if (versionUrls.none { it.endsWith(".m3u8") && LiveStable.path(it) == path }) return
        val prefTs = PlayerPrefs.liveTs(this)
        val good = goodFormat[path]
        val base = url.removeSuffix(".ts").removeSuffix(".m3u8")
        url = "$base.m3u8"
        triedTs = false
        versionPlayed = good != null
        if (good == null || good == prefTs) return
        // Repli en TS : on retente de temps en temps le HLS, qui seul permet de reprendre au même endroit.
        val now = android.os.SystemClock.elapsedRealtime()
        if (good && now - (hlsFailedAt[path] ?: 0L) >= HLS_RETRY_MS) { versionPlayed = false; return }
        triedTs = true
        if (good) url = "$base.ts"
    }

    /** Trou dans l'image, venu du flux lui-même. */
    private fun onLiveHole() {
        val exo = player ?: return
        if (!live || !everPlayed || reconnectPending || pauseHolding || playingRecorded || !exo.playWhenReady) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (liveGuard.onHole(now) == LiveGuard.Step.NEXT_VERSION) changeVersion(now, remember = true)
    }

    /** [remember] : cette version accroche vraiment, on y évitera de revenir pendant une demi-heure. */
    private fun changeVersion(now: Long, remember: Boolean) {
        val i = liveGuard.switchVersion(now)
        url = versionUrls.getOrNull(i) ?: return
        pendingMirrorOrigin = null
        if (remember) LiveStable.remember(versionUrls[0], url, now)
        val label = curVariants.firstOrNull { LiveStable.path(it.first) == LiveStable.path(url) }?.second
        android.util.Log.i("StreamX", "Lecture : passage à la version ${i + 1}/${versionUrls.size}")
        restartLive()
        flashMessage(if (label != null) getString(R.string.live_auto_quality, label) else getString(R.string.live_auto_version), 3_500)
        controls.refresh()
    }

    private fun restartLive() {
        cancelReconnect()
        val exo = player ?: return
        if (pauseHolding || playingRecorded) return
        // Appli quittée ou télé en veille : rien ne repart tout seul, on se reconnecte au retour.
        if (!exo.playWhenReady) { needsLiveReconnectOnStart = true; return }
        chooseFormat()
        tracksApplied = false
        val spot = liveSpot
        startDirectStream()
        resumeSpot = spot
        liveBuffer?.let {
            it.resumeBufferMs = liveGuard.resumeBufferMs(android.os.SystemClock.elapsedRealtime())
            it.recovering = true
        }
    }

    /** Deux fois par seconde : note l'endroit affiché et relance un direct bloqué sans erreur. */
    private fun watchLive() {
        val exo = player ?: return
        if (!live || !everPlayed || reconnectPending || pauseHolding || playingRecorded || !exo.playWhenReady) return
        val now = android.os.SystemClock.elapsedRealtime()
        when (exo.playbackState) {
            Player.STATE_READY -> {
                bufferingSinceMs = 0L
                if (!exo.isPlaying) return
                if (playingSinceMs == 0L) playingSinceMs = now
                if (now - playingSinceMs >= LiveGuard.STABLE_MS && liveGuard.failures > 0) {
                    liveGuard.onStable()
                    triedMirrors.clear()
                    extractOrigin(url)?.let { triedMirrors.add(it) }
                }
                (exo.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest)?.let { m ->
                    liveSpot = liveSpot(m.mediaPlaylist, exo.currentPosition, url, now)
                    // Diagnostic (aucune adresse) : l'avance qui fond annonce le prochain accroc.
                    if (now - lastReserveLogMs >= 20_000L) {
                        lastReserveLogMs = now
                        android.util.Log.i("StreamX", "Lecture : avance ${exo.totalBufferedDuration / 1000} s, à ${(liveSpot?.behindEdgeUs ?: 0L) / 1_000_000L} s du bord, version ${liveGuard.current + 1}/${versionUrls.size}")
                    }
                }
            }
            Player.STATE_BUFFERING -> {
                playingSinceMs = 0L
                val b = exo.bufferedPosition
                // Tant que la réserve se remplit, on patiente ; une fois suffisante, l'image doit repartir.
                val filling = b != lastBufferedMs && exo.totalBufferedDuration < (liveBuffer?.resumeBufferMs ?: 0L) + 2_000L
                if (bufferingSinceMs == 0L || filling) { bufferingSinceMs = now; lastBufferedMs = b }
                val segMs = (exo.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest)?.mediaPlaylist?.targetDurationUs?.div(1000L) ?: 0L
                // Le serveur refuse franchement (et non : est lent) : inutile d'attendre aussi longtemps.
                val limit = if (lastLoadError is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) 3_000L
                    else (segMs + 5_000L).coerceIn(10_000L, 18_000L)
                if (now - bufferingSinceMs > limit && (isServerDown(lastLoadError) || !tryOtherFormat())) recoverLive("plus de données", lastLoadError)
            }
            else -> Unit
        }
    }
    private val curVariants = ArrayList<Pair<String, String>>()
    private val zap = ArrayList<ZapItem>()
    private var zapIdx = -1
    private var lastZapIdx = -1
    private val numBuf = StringBuilder()
    private lateinit var numBanner: TextView
    private var guide: LiveGuideOverlay? = null
    /** Valide le numéro saisi : chaîne au numéro TNT, sinon à cette position dans la liste. */
    private val applyNumber = Runnable {
        val n = numBuf.toString().toIntOrNull()
        numBuf.setLength(0)
        numBanner.visibility = View.GONE
        val i = if (n != null) LiveNumbers.target(zap, n) else -1
        if (i >= 0 && i != zapIdx) zapTo(i) else if (i >= 0) showChannelInfo()
    }
    private fun showNumberEntry() {
        val buf = numBuf.toString()
        val i = LiveNumbers.target(zap, buf.toIntOrNull() ?: 0)
        val sp = android.text.SpannableStringBuilder(buf)
        if (i >= 0) {
            val start = sp.length
            sp.append("\n").append(zap[i].title)
            sp.setSpan(android.text.style.RelativeSizeSpan(0.42f), start, sp.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        numBanner.text = sp
        numBanner.contentDescription = getString(R.string.live_number_entry_a11y, buf)
        numBanner.visibility = View.VISIBLE
    }
    private fun openGuide() {
        val g = guide ?: return
        if (!live || zap.size < 2) return
        ui.removeCallbacks(applyNumber)
        numBuf.setLength(0)
        numBanner.visibility = View.GONE
        controls.hide()
        info.visibility = View.GONE
        g.open()
    }
    private fun closeGuide() {
        guide?.close()
        view?.requestFocus()
    }
    private val hideInfo = Runnable { info.visibility = View.GONE }
    private val ui = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            updateNextHint()
            updateSkipHint()
            if (controls.visible) controls.refresh()
            checkLiveVideoFreeze()
            watchLive()
            ui.postDelayed(this, 500)
        }
    }

    /** Filet de sécurité : si le direct joue le son mais que plus aucune image vidéo n'est rendue depuis > 6 s, relance proprement. */
    private fun checkLiveVideoFreeze() {
        val exo = player ?: return
        if (!live || pauseHolding || playingRecorded || !hasVideoTrack) return
        if (!exo.isPlaying || exo.playbackState != Player.STATE_READY) return
        val last = lastVideoFrameMs
        if (last <= 0L) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - last > 6_000L && now - lastFreezeRecoverMs > 15_000L) {
            lastFreezeRecoverMs = now
            android.util.Log.i("StreamX", "Lecture : image figée depuis ${(now - last) / 1000} s, relance du direct")
            lastVideoFrameMs = 0L
            recoverLive("image figée", null)
        }
    }

    private fun lang2(l: String?): String? = when (l?.lowercase()) {
        null, "", "und" -> null
        "fr", "fra", "fre" -> "fr"
        "en", "eng" -> "en"
        else -> Langs.codeOf(l.lowercase())
    }

    private fun bubble(gravity: Int, mb: Int, mt: Int): TextView = TextView(this).apply {
        visibility = View.GONE
        setTextColor(Color.WHITE)
        textSize = 15f
        figtree(600)
        setPadding(44, 22, 44, 22)
        background = GradientDrawable().apply { setColor(0xE61C1C1F.toInt()); cornerRadius = 80f }
        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, gravity)
            .apply { setMargins(0, mt, 64, mb) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fadeTransition(this, closing = false)
        EpgShift.init(this)
        PlaybackHost.claim(this) // ferme d'abord une éventuelle petite fenêtre : jamais deux connexions
        TubeAudioHost.stop()
        LivePreviewHost.stop()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        url = intent.getStringExtra("url") ?: return finish()
        mirrorOrigins = AccountStore.load(this)?.allOrigins ?: emptyList()
        extractOrigin(url)?.let { triedMirrors.add(it) }
        live = intent.getBooleanExtra("live", false)
        curKey = intent.getStringExtra("hkey")
        curTitle = intent.getStringExtra("title") ?: ""
        val qu = intent.getStringArrayListExtra("qUrl") ?: arrayListOf()
        val qt = intent.getStringArrayListExtra("qTitle") ?: arrayListOf()
        val qk = intent.getStringArrayListExtra("qKey") ?: arrayListOf()
        for (i in qu.indices) queue.add(QueueItem(qu[i], qt.getOrElse(i) { "" }, qk.getOrElse(i) { "" }))
        altUrls.addAll(intent.getStringArrayListExtra("alts") ?: arrayListOf())
        if (live) resetLiveGuard(pinned = intent.getBooleanExtra("pinned", false))
        val vu = intent.getStringArrayListExtra("vUrls") ?: arrayListOf()
        val vl = intent.getStringArrayListExtra("vLabels") ?: arrayListOf()
        for (i in vu.indices) curVariants.add(vu[i] to vl.getOrElse(i) { "Flux" })
        val zt = intent.getStringArrayListExtra("zTitles") ?: arrayListOf()
        val zu = intent.getStringArrayListExtra("zUrls") ?: arrayListOf()
        val za = intent.getStringArrayListExtra("zAlts") ?: arrayListOf()
        val zvu = intent.getStringArrayListExtra("zVarUrls") ?: arrayListOf()
        val zvl = intent.getStringArrayListExtra("zVarLabels") ?: arrayListOf()
        val zn = intent.getIntArrayExtra("zNums") ?: IntArray(0)
        for (i in zu.indices) {
            val uList = zvu.getOrElse(i) { "" }.split("\n").filter { it.isNotBlank() }
            val lList = zvl.getOrElse(i) { "" }.split("\n")
            val vars = uList.mapIndexed { idx, u -> u to lList.getOrElse(idx) { "Flux" }.ifBlank { "Flux" } }
            zap.add(ZapItem(zt.getOrElse(i) { "" }, zu[i], za.getOrElse(i) { "" }.split("\n").filter { it.isNotBlank() }, vars, zn.getOrElse(i) { 0 }))
        }
        zapIdx = if (zap.isEmpty()) -1 else intent.getIntExtra("zIdx", -1)
        // Fond noir partout : les bandes autour d'une vidéo 16/9 ne doivent pas être grises.
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        val pv = PlayerView(this).apply {
            setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
            useController = false
            setBackgroundColor(Color.BLACK)
            setShutterBackgroundColor(Color.BLACK)
            setKeepContentOnPlayerReset(true)
        }
        view = pv
        SubtitleStyle.apply(this, pv)
        // Blanc comme tout ce qui est sous la télécommande : OK l'active directement.
        nextHint = bubble(Gravity.BOTTOM or Gravity.END, 140, 0).apply {
            setTextColor(0xFF14151A.toInt())
            background = GradientDrawable().apply { setColor(0xFFF5F6FA.toInt()); cornerRadius = 80f }
        }
        flash = bubble(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 80).apply {
            (layoutParams as FrameLayout.LayoutParams).setMargins(0, 80, 0, 0)
        }
        // Bandeau de chaîne (numéro, nom, programme en cours) : en bas à gauche, quelques secondes.
        info = bubble(Gravity.BOTTOM or Gravity.START, 90, 0).apply {
            (layoutParams as FrameLayout.LayoutParams).setMargins(64, 0, 0, 90)
            textSize = 16f
        }
        numBanner = bubble(Gravity.TOP or Gravity.END, 0, 60).apply {
            textSize = 38f
            figtree(700)
            gravity = Gravity.CENTER
            minWidth = 150
            setPadding(48, 18, 48, 18)
        }
        val ctl = PlayerControls(this, { player }, live, { queue.isNotEmpty() }, { playNext() }, { flashMessage(it) })
        ctl.enableBack { finish() }
        ctl.setOnBackgroundTap { if (controls.visible) controls.hide() }
        pv.setOnClickListener {
            when {
                controls.menuOpen -> controls.closeMenu()
                controls.visible -> controls.hide()
                else -> showControls()
            }
        }
        nextHint.setOnClickListener { playNext() }
        // Bouton blanc, comme tout ce qui est sous la télécommande : OK l'active directement.
        skipHint = bubble(Gravity.BOTTOM or Gravity.END, 140, 0).apply {
            setTextColor(0xFF14151A.toInt())
            background = GradientDrawable().apply { setColor(0xFFF5F6FA.toInt()); cornerRadius = 80f }
            setOnClickListener { skipSegment() }
        }
        if (live) {
            if (zap.size > 1) ctl.enableChannels { openGuide() }
            ctl.enableQuality({ curVariants }, { url }) { newUrl, label -> switchQuality(newUrl, label) }
            ctl.enableTimeshift(object : PlayerControls.TimeshiftHooks {
                override fun isActive(): Boolean = timeshift != null && (pauseHolding || playingRecorded)
                override fun isPaused(): Boolean = pauseHolding || (playingRecorded && player?.playWhenReady == false)
                override fun windowDurationMs(): Long = timeshift?.availableDurationMs() ?: 0L
                override fun currentWindowPosMs(): Long {
                    val ts = timeshift ?: return 0L
                    val dur = ts.availableDurationMs()
                    return if (pauseHolding) {
                        ((pauseFrozenAtSec - ts.oldestSec).coerceAtLeast(0) * 1000L).coerceAtMost(dur)
                    } else {
                        ((playbackBaseSec - ts.oldestSec).coerceAtLeast(0) * 1000L + (player?.currentPosition ?: 0L).coerceAtLeast(0L)).coerceIn(0L, dur)
                    }
                }
                override fun togglePlayPause() = toggleLivePause()
                override fun seekByMs(deltaMs: Long) = seekLiveTimeshiftBy(deltaMs)
                override fun seekToWindowPosMs(posMs: Long) = seekLiveTimeshiftToWindow(posMs)
                override fun goLive() = goToLiveEdge(silent = false)
            })
        }
        controls = ctl
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(pv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(ctl, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(nextHint)
            addView(skipHint)
            addView(flash)
            addView(info)
            addView(numBanner)
            if (live && zap.size > 1) {
                val g = LiveGuideOverlay(
                    this@PlayerActivity, { zap }, { zapIdx }, { lastZapIdx },
                    { i -> closeGuide(); if (i != zapIdx) zapTo(i) },
                    { closeGuide() }
                )
                guide = g
                addView(g, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }
        setContentView(root)
        immersive(this, ctl)
        pv.requestFocus()

        val audioPref = PlayerPrefs.audio(this)
        val subsMode = PlayerPrefs.subs(this)
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(NetPrefs.userAgent())
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(if (live) 8_000 else 12_000)
        // Replay Xtream (timeshift) : certains serveurs laissent des octets vidéo sur une connexion réutilisée,
        // ce qui casse la requête suivante (« Unexpected status line »). On n'y réutilise donc pas les connexions.
        if (intent.getStringExtra("url").orEmpty().contains("timeshift", ignoreCase = true)) {
            http.setDefaultRequestProperties(mapOf("Connection" to "close"))
        }
        val dataSourceFactory = androidx.media3.datasource.DefaultDataSource.Factory(this, http)
        val sources = DefaultMediaSourceFactory(dataSourceFactory)
        val builder = ExoPlayer.Builder(this, streamXRenderersFactory(this))
        if (live) {
            sources.setLoadErrorHandlingPolicy(LiveRetryPolicy { everPlayed })
            LiveLoadControl().let { liveBuffer = it; builder.setLoadControl(it) }
        }
        val exo = builder.setMediaSourceFactory(sources).build()
        exo.setVideoFrameMetadataListener { presentationTimeUs, _, _, _ ->
            lastVideoFrameMs = android.os.SystemClock.elapsedRealtime()
            frameRateProbe.onFrame(presentationTimeUs)
            // Diagnostic des boucles : l'horodatage des images doit avancer régulièrement.
            val prev = lastFramePtsUs
            lastFramePtsUs = presentationTimeUs
            if (prev != Long.MIN_VALUE) {
                val d = presentationTimeUs - prev
                if (d < -40_000L || d > 1_000_000L) android.util.Log.i("StreamX", "Lecture : saut d'image ${d / 1000} ms")
                if (live && d > 1_000_000L) ui.post { onLiveHole() }
            }
        }
        touchAudio(this, exo)
        player = exo
        pv.player = exo
        // Diagnostic discret (aucune adresse) : format vidéo réel et images perdues, pour comprendre les flux saccadés.
        exo.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onVideoInputFormatChanged(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                format: androidx.media3.common.Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?
            ) {
                android.util.Log.i("StreamX", "Vidéo : ${format.width}x${format.height} ${format.frameRate} i/s ${format.codecs ?: format.sampleMimeType}")
            }
            override fun onPositionDiscontinuity(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
            ) {
                android.util.Log.i("StreamX", "Lecture : saut de position (raison $reason) ${oldPosition.positionMs} -> ${newPosition.positionMs} ms")
            }
            override fun onPlaybackStateChanged(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, state: Int) {
                val n = when (state) { Player.STATE_BUFFERING -> "chargement"; Player.STATE_READY -> "prêt"; Player.STATE_ENDED -> "fin"; else -> "arrêt" }
                android.util.Log.i("StreamX", "Lecture : état $n")
            }
            override fun onLoadError(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                error: java.io.IOException, wasCanceled: Boolean
            ) {
                if (!wasCanceled) lastLoadError = error
                android.util.Log.i("StreamX", "Lecture : coupure réseau (${error.javaClass.simpleName})")
            }
            override fun onLoadCompleted(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData
            ) { lastLoadError = null }
            override fun onAudioUnderrun(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
                android.util.Log.i("StreamX", "Lecture : son en manque de données")
            }
            override fun onDroppedVideoFrames(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                android.util.Log.i("StreamX", "Vidéo : $droppedFrames images perdues en $elapsedMs ms")
            }
            override fun onVideoDecoderInitialized(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                android.util.Log.i("StreamX", "Vidéo : décodeur $decoderName")
            }
        })

        var params = exo.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        if (audioPref != "orig") params = params.setPreferredAudioLanguages(*Langs.tags(audioPref))
        exo.trackSelectionParameters = params.build()

        exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { liveClock(isPlaying); Pip.update(this@PlayerActivity, exo) }
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) { Pip.update(this@PlayerActivity, exo) }

            override fun onTracksChanged(tracks: Tracks) {
                hasVideoTrack = tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                if (tracksApplied) return
                val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                if (audioGroups.isEmpty()) return
                tracksApplied = true
                var playing: String? = null
                for (g in audioGroups) for (i in 0 until g.length) if (g.isTrackSelected(i)) playing = lang2(g.getTrackFormat(i).language)
                val base = if (audioPref == "orig") "fr" else audioPref
                val wanted: String? = when (subsMode) {
                    "off" -> null
                    "auto" -> if (playing != null && playing == base) null else base
                    else -> subsMode
                }
                val hasText = tracks.groups.any { it.type == C.TRACK_TYPE_TEXT }
                val b = exo.trackSelectionParameters.buildUpon()
                if (wanted == null || !hasText) {
                    b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                } else {
                    b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    b.setPreferredTextLanguages(*Langs.tags(wanted))
                }
                exo.trackSelectionParameters = b.build()
            }

            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                val spot = resumeSpot ?: return
                val list = (exo.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest)?.mediaPlaylist ?: return
                resumeSpot = null
                val now = android.os.SystemClock.elapsedRealtime()
                val edge = list.mediaSequence + list.segments.size
                val before = replayed[LiveStable.path(url)]
                val replay = before == null || (before.first != edge && now - before.second >= LiveGuard.REPLAY_GAP_MS)
                if (replay) replayed[LiveStable.path(url)] = edge to now
                val to = resumePositionMs(spot, list, url, now, replay)
                android.util.Log.i("StreamX", "Lecture : reprise à ${to ?: -1} ms (départ prévu ${exo.currentPosition} ms, liste ${list.segments.size} x ${list.targetDurationUs / 1_000_000} s)")
                if (to != null) exo.seekTo(to)
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (live && !pauseHolding && !playingRecorded) {
                    if (state == Player.STATE_READY) {
                        // L'image est revenue d'elle-même : la reconnexion prévue ne ferait que la couper.
                        cancelReconnect()
                        liveBuffer?.recovering = false
                        liveGuard.onPlaying()
                        versionPlayed = true
                        if (readyAtMs == 0L) readyAtMs = android.os.SystemClock.elapsedRealtime()
                        goodFormat[LiveStable.path(url)] = playingTs
                        if (!everPlayed) (exo.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest)?.mediaPlaylist?.let {
                            android.util.Log.i("StreamX", "Lecture : liste ${it.segments.size} x ${it.targetDurationUs / 1_000_000} s, horodatée ${it.hasProgramDateTime}, réserve ${exo.totalBufferedDuration} ms")
                        }
                        everPlayed = true
                    } else if (state == Player.STATE_BUFFERING && everPlayed && playingSinceMs > 0L && liveBuffer?.recovering == false) {
                        // L'image jouait et s'arrête faute de données : le lecteur reprendra seul, avec plus de réserve.
                        val now = android.os.SystemClock.elapsedRealtime()
                        playingSinceMs = 0L
                        val step = liveGuard.onStall(now)
                        liveBuffer?.resumeBufferMs = liveGuard.resumeBufferMs(now)
                        android.util.Log.i("StreamX", "Lecture : accroc -> $step")
                        if (step == LiveGuard.Step.NEXT_VERSION) ui.post { if (live && everPlayed) changeVersion(now, remember = true) }
                        else if (step == LiveGuard.Step.REWIND) (exo.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest)?.mediaPlaylist
                            ?.let { rewindPositionMs(it, exo.currentPosition) }?.let { liveGuard.rewound(now); liveBuffer?.recovering = true; exo.seekTo(it) }
                    }
                }
                if (state == Player.STATE_READY) {
                    val switched = pendingMirrorOrigin
                    if (switched != null && extractOrigin(url) == switched) {
                        pendingMirrorOrigin = null
                        AccountStore.load(this@PlayerActivity)?.let { acc ->
                            if (acc.activeOrigin != switched) {
                                AccountStore.update(this@PlayerActivity, acc.withOrigin(switched))
                            }
                        }
                        // Aligne la liste de zapping et la file d'épisodes sur le miroir actif.
                        for (idx in zap.indices) {
                            val z = zap[idx]
                            zap[idx] = z.copy(
                                url = rewriteIfKnown(z.url, switched),
                                alts = z.alts.map { rewriteIfKnown(it, switched) },
                                variants = z.variants.map { (u, l) -> rewriteIfKnown(u, switched) to l }
                            )
                        }
                        for (idx in queue.indices) {
                            val q = queue[idx]
                            queue[idx] = q.copy(url = rewriteIfKnown(q.url, switched))
                        }
                        for (idx in curVariants.indices) {
                            val (u, l) = curVariants[idx]
                            curVariants[idx] = rewriteIfKnown(u, switched) to l
                        }
                        for (idx in versionUrls.indices) versionUrls[idx] = rewriteIfKnown(versionUrls[idx], switched)
                        flashMessage(getString(R.string.mirror_switched, originDisplay(switched)))
                    }
                }
                // Fin du tampon différé : retour automatique au direct.
                if (state == Player.STATE_ENDED && live && playingRecorded) {
                    goToLiveEdge(silent = false)
                    return
                }
                // Direct coupé par le serveur : reconnexion automatique (sinon l'image reste figée).
                if (state == Player.STATE_ENDED && live && !pauseHolding) {
                    onLiveEnded()
                    return
                }
                // Fin d'un épisode : on enchaîne sur le suivant.
                if (state == Player.STATE_ENDED && queue.isNotEmpty()) playNext()
            }

            override fun onPlayerError(error: PlaybackException) {
                android.util.Log.i("StreamX", "Lecture : erreur ${error.errorCodeName}")
                if (live && playingRecorded) {
                    // Si le tampon différé rencontre une erreur de lecture locale, on revient proprement au direct.
                    goToLiveEdge(silent = false)
                    return
                }
                if (live && everPlayed) {
                    if (isServerDown(error) || !tryOtherFormat()) recoverLive("coupure", error)
                } else if (tryOtherFormat()) {
                    return
                } else if (live && altUrls.isNotEmpty()) {
                    // Cette qualité ne démarre pas : on passe à la suivante (par ordre de qualité).
                    url = altUrls.removeAt(0)
                    pendingMirrorOrigin = null
                    liveGuard.startedOn(versionUrls.indexOfFirst { LiveStable.path(it) == LiveStable.path(url) }, android.os.SystemClock.elapsedRealtime())
                    triedTs = false
                    tracksApplied = false
                    startDirectStream()
                } else if (isMirrorWorthyError(error) && tryNextMirror()) {
                    return
                } else {
                    showErrorDialog()
                }
            }
        })
        startDirectStream(intent.getLongExtra("pos", 0L))
        session = PlayerSession.start(this, exo, { queue.isNotEmpty() }, { playNext() }, if (live) ({ resumeLive() }) else null)
        loadSegments()
        ui.post(ticker)
        if (live) showChannelInfo() else showControls()
    }

    private var session: PlayerSession? = null
    private var yielded = false
    override var inPip = false
        private set

    /** Lecture demandée depuis l'écran verrouillé ou la petite fenêtre : un direct en pause repart à l'instant présent. */
    private fun resumeLive() {
        val exo = player ?: return
        if (pauseHolding) toggleLivePause()
        else if (playingRecorded) exo.playWhenReady = true
        else if (!exo.playWhenReady || exo.playbackState == Player.STATE_IDLE) { tracksApplied = false; startDirectStream() }
    }

    /** Une autre lecture démarre : la position est gardée et la connexion libérée tout de suite, sans attendre onDestroy. */
    override fun yieldPlayback() {
        if (yielded) return
        yielded = true
        saveProgress()
        releasePlayer()
        finish()
    }

    // Temps réellement passé sur la chaîne en cours (« Mes chaînes les plus regardées »).
    private var liveSinceMs = 0L
    private var liveWatchedMs = 0L

    private fun liveClock(playing: Boolean) {
        if (!live) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (liveSinceMs > 0L) liveWatchedMs += now - liveSinceMs
        liveSinceMs = if (playing) now else 0L
    }

    /** Enregistre le temps passé ; [leaving] : on quitte cette chaîne, un simple passage est oublié. */
    private fun saveLiveStats(leaving: Boolean) {
        if (!live) return
        liveClock(liveSinceMs > 0L)
        if (liveWatchedMs >= 30_000L) {
            LiveStats.add(this, LiveStats.key(zap.getOrNull(zapIdx)?.url ?: url), (liveWatchedMs / 1000L).toInt())
            liveWatchedMs = 0L
        } else if (leaving) liveWatchedMs = 0L
    }

    private fun releasePlayer() {
        saveLiveStats(leaving = true)
        liveSinceMs = 0L
        ui.removeCallbacksAndMessages(null)
        segmentsJob?.cancel()
        session?.release()
        session = null
        stopTimeshift()
        view?.player = null
        player?.release()
        player = null
    }

    override fun finish() {
        super.finish()
        fadeTransition(this, closing = true)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!isFinishing) Pip.enterOnLeave(this, player)
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        if (inPip) {
            guide?.close()
            controls.hideNow()
            listOf(nextHint, skipHint, flash, info, numBanner).forEach { it.visibility = View.GONE }
        }
    }

    /** Titre et affiche pour l'écran verrouillé et le volet de notifications. */
    private fun mediaItem(uri: String): MediaItem = MediaItem.Builder().setUri(uri).setMediaMetadata(
        androidx.media3.common.MediaMetadata.Builder().setTitle(curTitle)
            .setArtworkUri(intent.getStringExtra("image")?.takeIf { !live && it.startsWith("http") }?.let { android.net.Uri.parse(it) })
            .build()
    ).build()

    private fun stopTimeshift() {
        timeshift?.close()
        timeshift = null
        pauseHolding = false
        playingRecorded = false
        pauseFrozenAtSec = 0
        playbackBaseSec = 0
    }

    /** Lecture 100 % native directe ExoPlayer (aucun proxy ni thread en tâche de fond). */
    private fun startDirectStream(startPosMs: Long = 0L) {
        val exo = player ?: return
        stopTimeshift()
        cancelReconnect()
        resumeSpot = null
        lastLoadError = null
        readyAtMs = 0L
        playingSinceMs = 0L
        bufferingSinceMs = 0L
        lastVideoFrameMs = 0L
        frameRateProbe.reset(); lastFramePtsUs = Long.MIN_VALUE
        needsLiveReconnectOnStart = false
        if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
            DownloadEngine.pauseForPlayback()
        }
        // Format du direct choisi dans les réglages : flux continu (TS) au lieu de la liste HLS.
        val playUrl = if (live && !triedTs && PlayerPrefs.liveTs(this) && url.endsWith(".m3u8") && !url.contains("timeshift", true))
            url.removeSuffix(".m3u8") + ".ts" else url
        playingTs = playUrl.endsWith(".ts")
        android.util.Log.i("StreamX", "Lecture : format " + (if (playingTs) "TS" else if (playUrl.endsWith(".m3u8")) "HLS" else "autre"))
        exo.setMediaItem(mediaItem(playUrl))
        if (startPosMs > 0L) exo.seekTo(startPosMs)
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun toggleLivePause() {
        val exo = player ?: return
        if (!live) {
            exo.playWhenReady = !exo.playWhenReady
            return
        }
        when {
            timeshift == null -> {
                // On n'autorise la mise en pause du direct que lorsque la chaîne est réellement prête à l'écran.
                if (exo.playbackState != Player.STATE_READY) {
                    // Arrêté par une panne pendant qu'on était ailleurs : Lecture relance la chaîne.
                    if (exo.playbackState == Player.STATE_IDLE && errorDialog?.isShowing != true) startDirectStream()
                    return
                }
                // Passage du direct à la pause : fige l'image à l'écran, libère la connexion ExoPlayer et lance l'enregistrement disque
                exo.stop()
                exo.clearMediaItems()
                pauseHolding = true
                playingRecorded = false
                pauseFrozenAtSec = 0
                timeshift = LiveTimeshift(cacheDir, url, NetPrefs.userAgent())
                controls.refresh()
            }
            pauseHolding -> {
                // Reprise après la pause : si la pause a duré < 1 s (tampon quasi vide), retour transparent au direct
                val ts = timeshift
                if (ts == null || ts.failed || ts.totalWrittenBytes < 24 * 1024L) {
                    goToLiveEdge(silent = true)
                } else {
                    pauseHolding = false
                    playingRecorded = true
                    startRecordedPlayback(maxOf(ts.oldestSec, pauseFrozenAtSec))
                }
            }
            playingRecorded -> {
                exo.playWhenReady = !exo.playWhenReady
                controls.refresh()
            }
        }
    }

    private fun startRecordedPlayback(targetSec: Int) {
        val exo = player ?: return
        val ts = timeshift ?: return
        val clamped = targetSec.coerceIn(ts.oldestSec, ts.recordedSec)
        playbackBaseSec = clamped
        tracksApplied = false
        val item = MediaItem.Builder()
            .setUri("file:///timeshift/pause.ts")
            .setMimeType(MimeTypes.VIDEO_MP2T)
            .build()
        exo.setMediaSource(ProgressiveMediaSource.Factory(ts.dataSourceFactoryForSecond(clamped)).createMediaSource(item))
        exo.prepare()
        exo.playWhenReady = true
        controls.refresh()
    }

    private fun seekLiveTimeshiftBy(deltaMs: Long) {
        val ts = timeshift ?: return
        val curPosMs = if (pauseHolding) {
            (pauseFrozenAtSec - ts.oldestSec).coerceAtLeast(0) * 1000L
        } else {
            (playbackBaseSec - ts.oldestSec).coerceAtLeast(0) * 1000L + (player?.currentPosition ?: 0L).coerceAtLeast(0L)
        }
        val durMs = ts.availableDurationMs()
        val nextMs = (curPosMs + deltaMs).coerceIn(0L, durMs)
        if (deltaMs > 0 && durMs - nextMs < 2_500L) {
            goToLiveEdge(silent = false)
        } else {
            seekLiveTimeshiftToWindow(nextMs)
            flashMessage(if (deltaMs < 0) "−10 s" else "+10 s")
        }
    }

    private fun seekLiveTimeshiftToWindow(windowPosMs: Long) {
        val ts = timeshift ?: return
        val durMs = ts.availableDurationMs()
        if (durMs - windowPosMs < 2_500L && !pauseHolding) {
            goToLiveEdge(silent = false)
            return
        }
        val targetSec = (ts.oldestSec + (windowPosMs.coerceIn(0L, durMs) / 1000L).toInt()).coerceIn(ts.oldestSec, ts.recordedSec)
        if (pauseHolding) {
            pauseFrozenAtSec = targetSec
            controls.refresh()
        } else if (playingRecorded) {
            startRecordedPlayback(targetSec)
        }
    }

    private fun goToLiveEdge(silent: Boolean = false) {
        tracksApplied = false
        startDirectStream()
        controls.refresh()
        if (!silent) flashMessage(getString(R.string.player_live))
    }

    private var errorDialog: android.app.Dialog? = null

    private fun rewriteIfKnown(u: String, targetOrigin: String): String {
        val o = extractOrigin(u) ?: return u
        return if (o in mirrorOrigins && o != targetOrigin) replaceOrigin(u, targetOrigin) else u
    }

    /** Ne bascule sur un miroir de secours que si le serveur est injoignable (pas sur une chaîne isolée en HTTP 404/503). */
    private fun isMirrorWorthyError(error: Throwable?): Boolean {
        var c: Throwable? = error
        while (c != null) {
            if (c is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                return c.responseCode in 520..526
            }
            c = c.cause
        }
        return true
    }

    private fun online(): Boolean = runCatching {
        (getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).activeNetwork != null
    }.getOrDefault(true)

    /** Le serveur (ou la box) ne répond pas du tout : aucune version de la chaîne ne passerait. */
    private fun isServerDown(error: Throwable?): Boolean {
        var c: Throwable? = error
        while (c != null) {
            if (c is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) return c.responseCode in 520..526
            if (c is java.net.UnknownHostException || c is java.net.ConnectException || c is java.net.NoRouteToHostException) return true
            // Délai dépassé avant même la connexion (et non : flux lent).
            if (c is java.net.SocketTimeoutException && c.message?.contains("connect", ignoreCase = true) == true) return true
            c = c.cause
        }
        return false
    }

    /** Tente le serveur miroir suivant si le flux en cours échoue sur l'origine actuelle. */
    private fun tryNextMirror(): Boolean {
        val curOrigin = extractOrigin(url) ?: return false
        if (curOrigin !in mirrorOrigins) return false
        triedMirrors.add(curOrigin)
        val next = mirrorOrigins.firstOrNull { it !in triedMirrors } ?: return false
        triedMirrors.add(next)
        pendingMirrorOrigin = next
        url = replaceOrigin(url, next)
        if (live) chooseFormat() else triedTs = false
        tracksApplied = false
        startDirectStream()
        return true
    }

    /** Flux en erreur : proposer de réessayer, de redémarrer l'application (sans débrancher la box) ou de revenir. */
    private fun showErrorDialog() {
        if (isFinishing || errorDialog?.isShowing == true) return
        errorDialog = showPlayerDialog(
            this, getString(R.string.player_error),
            listOf(
                getString(R.string.retry) to {
                    triedMirrors.clear()
                    extractOrigin(url)?.let { triedMirrors.add(it) }
                    if (live && pendingMirrorOrigin != null) { backToUsualServer(); chooseFormat() }
                    pendingMirrorOrigin = null
                    tracksApplied = false
                    liveGuard.onStable()
                    startDirectStream()
                },
                getString(R.string.restart_app) to { AppRestart.restart(this) },
                getString(R.string.back) to { finish() }
            )
        )
    }

    /** Change manuellement de qualité pour la chaîne en cours. */
    private fun switchQuality(newUrl: String, label: String) {
        if (newUrl == url) return
        versionUrls.firstOrNull()?.let { LiveStable.forget(it) }
        url = newUrl
        // Qualité choisie à la main : on s'y tient, une coupure ne fait que reconnecter.
        resetLiveGuard(pinned = true)
        triedMirrors.clear()
        extractOrigin(url)?.let { triedMirrors.add(it) }
        pendingMirrorOrigin = null
        tracksApplied = false
        triedTs = false
        view?.setKeepContentOnPlayerReset(false)
        startDirectStream()
        view?.setKeepContentOnPlayerReset(true)
        flashMessage(getString(R.string.live_quality_changed, label))
    }

    /** Change de chaîne dans la liste de zapping et affiche le bandeau. */
    private fun zapTo(i: Int) {
        if (i !in zap.indices) return
        saveLiveStats(leaving = true)
        frameRateProbe.reset(); lastFramePtsUs = Long.MIN_VALUE
        lastZapIdx = zapIdx
        zapIdx = i
        val z = zap[i]
        curTitle = z.title
        url = z.url
        triedMirrors.clear()
        extractOrigin(url)?.let { triedMirrors.add(it) }
        pendingMirrorOrigin = null
        altUrls.clear()
        altUrls.addAll(z.alts)
        resetLiveGuard(pinned = false)
        curVariants.clear()
        curVariants.addAll(z.variants)
        controls.setTitle(curTitle)
        controls.refresh()
        tracksApplied = false
        triedTs = false
        view?.setKeepContentOnPlayerReset(false)
        startDirectStream()
        view?.setKeepContentOnPlayerReset(true)
        showChannelInfo()
    }

    /** « 4 · Canal+ » puis, si l'abonnement fournit un guide, « Maintenant : … · Ensuite : … ». */
    private fun showChannelInfo() {
        val num = if (zapIdx in zap.indices) LiveNumbers.display(zap, zapIdx) else 0
        val n = if (num > 0) "$num · " else ""
        info.text = n + curTitle
        info.visibility = if (inPip) View.GONE else View.VISIBLE
        ui.removeCallbacks(hideInfo)
        ui.postDelayed(hideInfo, 5000)
        val acc = AccountStore.load(this) ?: return
        if (acc.isM3u) return
        val id = url.substringAfterLast('/').substringBefore('.')
        val forUrl = url
        val title = curTitle
        Thread {
            val now = System.currentTimeMillis()
            var epg = runCatching { kotlinx.coroutines.runBlocking { XtreamApi.shortEpg(acc, id) } }.getOrNull()
            if (epg == null || epg.none { it.startMs <= now && now < it.endMs }) {
                val full = runCatching { kotlinx.coroutines.runBlocking { XtreamApi.shortEpg(acc, id, full = true) } }.getOrNull()
                if (!full.isNullOrEmpty()) epg = full
            }
            val cur = epg?.firstOrNull { it.startMs <= now && now < it.endMs }
            val next = epg?.firstOrNull { it.startMs >= (cur?.endMs ?: now) }
            if (cur != null || next != null) ui.post {
                if (url == forUrl) {
                    val l2 = buildString {
                        if (cur != null) append(getString(R.string.epg_now)).append(" : ").append(cur.title)
                        if (next != null) { if (isNotEmpty()) append("   ·   "); append(getString(R.string.epg_next)).append(" : ").append(next.title) }
                    }
                    info.text = n + title + "\n" + l2
                }
            }
        }.start()
    }

    /** Cherche l'intro, le résumé et le générique de fin de l'épisode en cours ; sans réponse, rien ne change dans le lecteur. */
    private fun loadSegments() {
        segmentsJob?.cancel()
        segments = null
        skipRange = null
        skipHint.visibility = View.GONE
        if (live) return
        val m = watchEpisodeRe.find(curTitle) ?: return
        val season = m.groupValues[2].toIntOrNull() ?: return
        val episode = m.groupValues[3].toIntOrNull() ?: return
        // Nom du catalogue si on l'a : il porte souvent l'année, ce qui évite de confondre deux séries du même nom.
        val name = intent.getStringExtra("series") ?: m.groupValues[1]
        val app = applicationContext
        segmentsJob = lifecycleScope.launch {
            val id = TmdbArt.load(app, Kind.SERIES, name)?.id ?: return@launch
            if (TmdbArt.isShifted(app, id, season)) return@launch
            segments = TmdbArt.segments(app, id, season, episode)
        }
    }

    /** « Passer l'intro » / « Passer le résumé » : proposé 15 secondes, puis OK redonne les commandes habituelles. */
    private fun updateSkipHint() {
        val r = player?.let { segments?.at(it.currentPosition) }
        if (r != skipRange) { skipRange = r; skipSinceMs = 0L }
        if (r == null || controls.visible || inPip) { skipHint.visibility = View.GONE; return }
        val now = android.os.SystemClock.elapsedRealtime()
        if (skipSinceMs == 0L) skipSinceMs = now
        if (now - skipSinceMs > 15_000) { skipHint.visibility = View.GONE; return }
        skipHint.text = getString(if (r == segments?.recap) R.string.skip_recap else R.string.skip_intro)
        skipHint.visibility = View.VISIBLE
    }

    private fun skipSegment() {
        val r = skipRange ?: return
        skipHint.visibility = View.GONE
        player?.seekTo(r.last)
    }

    /** Au générique de fin (ou dans les 40 dernières secondes) : proposition « Épisode suivant » (OK pour y aller). */
    private fun updateNextHint() {
        val p = player ?: return
        if (live || queue.isEmpty() || controls.visible || inPip) { nextHint.visibility = View.GONE; return }
        val d = p.duration
        if (d <= 0) return
        if (p.currentPosition >= nextEpisodeFrom(d, segments?.creditsAt)) {
            nextHint.text = getString(R.string.player_next, queue[0].title)
            nextHint.visibility = View.VISIBLE
        } else {
            nextHint.visibility = View.GONE
        }
    }

    private fun playNext() {
        if (queue.isEmpty()) return
        saveProgress(ended = true)
        val n = queue.removeAt(0)
        curKey = n.key
        curTitle = n.title
        url = n.url
        triedMirrors.clear()
        extractOrigin(url)?.let { triedMirrors.add(it) }
        pendingMirrorOrigin = null
        tracksApplied = false
        triedTs = false
        nextHint.visibility = View.GONE
        controls.setTitle(curTitle)
        session?.refresh()
        loadSegments()
        if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
            DownloadEngine.pauseForPlayback()
        }
        player?.apply {
            setMediaItem(mediaItem(url))
            prepare()
            playWhenReady = true
        }
    }

    private fun flashMessage(text: String, ms: Long = 900) {
        if (inPip) return
        flash.text = text
        flash.visibility = View.VISIBLE
        ui.removeCallbacks(hideFlash)
        ui.postDelayed(hideFlash, ms)
    }

    private val hideFlash = Runnable { flash.visibility = View.GONE }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val p = player
        val v = view
        val down = e.action == KeyEvent.ACTION_DOWN
        // Mini-guide des chaînes ouvert : il gère ses touches (Haut/Bas, OK, Retour/Gauche/Droite).
        val g = guide
        if (g != null && g.isOpen) return if (g.handleKey(e)) true else super.dispatchKeyEvent(e)
        // Panneau Vitesse / Voix / Sous-titres ouvert : Retour le ferme, le reste navigue dedans.
        if (controls.menuOpen) {
            if (down && (e.keyCode == KeyEvent.KEYCODE_BACK || e.keyCode == KeyEvent.KEYCODE_ESCAPE)) { controls.closeMenu(); return true }
            if (down) scheduleHide()
            return super.dispatchKeyEvent(e)
        }
        // Commandes visibles : la navigation se fait entre les boutons ; Retour les masque.
        if (controls.visible) {
            if (down) {
                if (e.keyCode == KeyEvent.KEYCODE_BACK || e.keyCode == KeyEvent.KEYCODE_ESCAPE) { controls.hide(); return true }
                scheduleHide()
            }
            if (down && p != null) when (e.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (live) toggleLivePause() else { p.playWhenReady = !p.playWhenReady; controls.refresh() }
                    return true
                }
            }
            return super.dispatchKeyEvent(e)
        }
        if (p != null && down) when (e.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (live) toggleLivePause() else p.playWhenReady = !p.playWhenReady
                showControls()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                if (live && (pauseHolding || (playingRecorded && !p.playWhenReady))) toggleLivePause() else p.playWhenReady = true
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (live) {
                    if (!pauseHolding && !(playingRecorded && !p.playWhenReady)) toggleLivePause()
                } else {
                    p.playWhenReady = false
                }
                showControls()
                return true
            }
        }
        if (p != null && v != null && live && zap.size > 1 && down) {
            // Zapping : CH+/CH− ou haut/bas, numéro au pavé, « dernière chaîne ».
            val code = e.keyCode
            when {
                (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) && numBuf.isNotEmpty() -> {
                    ui.removeCallbacks(applyNumber); applyNumber.run(); return true
                }
                code == KeyEvent.KEYCODE_GUIDE || code == KeyEvent.KEYCODE_TV -> { if (e.repeatCount == 0) openGuide(); return true }
                code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_DPAD_UP -> { zapTo((zapIdx + 1) % zap.size); return true }
                code == KeyEvent.KEYCODE_CHANNEL_DOWN || code == KeyEvent.KEYCODE_DPAD_DOWN -> { zapTo((zapIdx - 1 + zap.size) % zap.size); return true }
                code == KeyEvent.KEYCODE_LAST_CHANNEL -> { if (lastZapIdx >= 0) zapTo(lastZapIdx); return true }
                (code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 || code in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9) && numBuf.length < 3 -> {
                    numBuf.append(if (code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) code - KeyEvent.KEYCODE_0 else code - KeyEvent.KEYCODE_NUMPAD_0)
                    showNumberEntry()
                    ui.removeCallbacks(applyNumber)
                    ui.postDelayed(applyNumber, 1500)
                    return true
                }
            }
        }
        if (p != null && v != null && down) {
            when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (skipHint.visibility == View.VISIBLE) skipSegment() else if (nextHint.visibility == View.VISIBLE) playNext() else showControls()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> { showControls(); return true }
                // Gauche / droite = reculer ou avancer de 10 secondes (aussi pendant la lecture différée du direct).
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (!live) {
                        p.seekTo((p.currentPosition - 10_000).coerceAtLeast(0))
                        flashMessage("−10 s")
                        return true
                    } else if (timeshift != null && (pauseHolding || playingRecorded)) {
                        seekLiveTimeshiftBy(-10_000L)
                        return true
                    } else if (guide != null && zap.size > 1) {
                        // Direct normal (pas de différé) : Gauche était sans effet, il ouvre maintenant le mini-guide.
                        // Touche maintenue : on n'ouvre qu'une fois (sinon le guide s'ouvrirait et se fermerait en boucle).
                        if (e.repeatCount == 0) openGuide()
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (!live) {
                        val target = p.currentPosition + 10_000
                        p.seekTo(if (p.duration > 0) target.coerceAtMost(p.duration) else target)
                        flashMessage("+10 s")
                        return true
                    } else if (timeshift != null && (pauseHolding || playingRecorded)) {
                        seekLiveTimeshiftBy(10_000L)
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(e)
    }

    /** Mémorise où en est la lecture pour « Reprendre la lecture » (pas pour le direct). */
    private fun saveProgress(ended: Boolean = false) {
        val p = player ?: return
        val key = curKey ?: return
        if (live) return
        val dur = p.duration
        val pos = if (ended && dur > 0) dur else p.currentPosition
        if (dur <= 0 || pos < 20_000) return
        if (pos > dur * 0.95) {
            History.markSeen(this, key)
            History.remove(this, key)
            // Épisode terminé : « Reprendre » propose l'épisode suivant de la même saison (rien si la saison est finie).
            val nx = queue.firstOrNull()
            val seasonRx = Regex("S(\\d+) E\\d+")
            if (nx != null && key.startsWith("ep:") && seasonRx.find(curTitle)?.groupValues?.get(1) == seasonRx.find(nx.title)?.groupValues?.get(1)) {
                val nxHistoryUrl = if (nx.url.startsWith("file://")) DownloadStore.get(this, nx.key)?.remoteUrl ?: nx.url else maskUrl(AccountStore.load(this), nx.url)
                History.upsert(
                    this,
                    Watch(nx.key, nx.title, intent.getStringExtra("image"), nxHistoryUrl, 0L, 0L,
                        intent.getStringExtra("hkind") ?: "", intent.getStringExtra("hcat") ?: "")
                )
            }
        }
        else {
            val historyUrl = if (url.startsWith("file://")) DownloadStore.get(this, key)?.remoteUrl ?: url else maskUrl(AccountStore.load(this), url)
            History.upsert(
                this,
                Watch(
                    key, curTitle, intent.getStringExtra("image"), historyUrl, pos, dur,
                    intent.getStringExtra("hkind") ?: "", intent.getStringExtra("hcat") ?: ""
                )
            )
        }
    }

    override fun onStart() {
        super.onStart()
        if (live && (needsLiveReconnectOnStart || reconnectPending)) {
            needsLiveReconnectOnStart = false
            startDirectStream()
        }
    }

    override fun onStop() {
        super.onStop()
        saveProgress()
        saveLiveStats(leaving = false)
        if (live && timeshift != null) {
            // Coupe immédiatement le socket OkHttp si la télé passe en veille ou qu'on quitte l'écran
            stopTimeshift()
            needsLiveReconnectOnStart = !isFinishing
        }
        player?.pause()
    }

    /**
     * Cadence du flux mesurée : on demande à l'écran de s'y caler (50 Hz pour la TV française au lieu de 60 Hz),
     * ce qui supprime la saccade régulière d'un flux 50 i/s affiché en 60 Hz. Sans effet si le réglage système
     * « Faire correspondre la fréquence d'images » de la télé est sur « Jamais », ou si StreamX le désactive.
     */
    private fun onContentFrameRate(fps: Float) {
        android.util.Log.i("StreamX", "Vidéo : cadence mesurée $fps i/s")
        if (android.os.Build.VERSION.SDK_INT < 31 || !PlayerPrefs.matchFrameRate(this)) return
        val sv = view?.videoSurfaceView as? android.view.SurfaceView ?: return
        runCatching {
            sv.holder.surface.setFrameRate(
                fps,
                android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                android.view.Surface.CHANGE_FRAME_RATE_ALWAYS
            )
        }
    }

    override fun onDestroy() {
        errorDialog?.dismiss()
        guide?.close()
        releasePlayer()
        PlaybackHost.release(this)
        // Remplacé par un autre film ou une autre chaîne : c'est lui qui relancera les téléchargements.
        if (!PlaybackHost.iptvActive) DownloadEngine.resumeAfterPlayback(this)
        super.onDestroy()
    }
}

/**
 * Estime la cadence d'un flux vidéo (25, 50, 23,976…) sur ~90 images, puis la signale une fois.
 * Appelée depuis le fil de lecture : aucun accès à l'interface ici.
 */
class FrameRateProbe(private val onDetected: (Float) -> Unit) {
    private val deltas = ArrayList<Long>(96)
    private var last = Long.MIN_VALUE
    @Volatile private var reported = false

    fun reset() { synchronized(this) { deltas.clear(); last = Long.MIN_VALUE; reported = false } }

    fun onFrame(ptsUs: Long) {
        if (reported) return
        val fps: Float
        synchronized(this) {
            if (last != Long.MIN_VALUE) {
                val d = ptsUs - last
                if (d in 5_000L..100_000L) deltas.add(d)
            }
            last = ptsUs
            if (deltas.size < 90) return
            val median = deltas.sorted()[deltas.size / 2]
            fps = 1_000_000f / median
            reported = true
        }
        onDetected(snapFrameRate(fps))
    }
}

/** Ramène une mesure à la cadence normalisée la plus proche (23,976 / 24 / 25 / 29,97 / 30 / 50 / 59,94 / 60). */
fun snapFrameRate(fps: Float): Float =
    listOf(23.976f, 24f, 25f, 29.97f, 30f, 50f, 59.94f, 60f).minByOrNull { kotlin.math.abs(it - fps) } ?: fps
