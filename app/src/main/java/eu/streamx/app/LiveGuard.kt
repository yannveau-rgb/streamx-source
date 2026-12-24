package eu.streamx.app

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy

/**
 * Décide quoi faire quand un direct accroche : attendre, se reconnecter, ou passer à une autre version de la chaîne.
 * Les temps sont en millisecondes (horloge qui ne recule jamais). [versions] : nombre de versions disponibles, de la meilleure à la moins bonne.
 */
internal class LiveGuard(private val versions: Int, start: Int = 0, private val pinned: Boolean = false) {
    enum class Step { WAIT, RECONNECT, NEXT_VERSION, BACK, GIVE_UP }

    var current = start
        private set
    /** Pannes de suite, sans lecture correcte entre elles. */
    var failures = 0
        private set
    private val stalls = ArrayDeque<Long>()
    private val badUntil = HashMap<Int, Long>()
    /** Dernière version qui a marché, tant que la nouvelle n'a rien montré. */
    private var home = start
    private var untested = false
    private var tries = 0
    /** Toutes les versions sont tombées ensemble : la connexion est en cause, on n'en change plus. */
    private var allDown = false

    /** L'image s'est arrêtée faute de données ; le lecteur continue de charger. */
    fun onStall(now: Long): Step {
        prune(now)
        stalls.addLast(now)
        return if (stalls.size >= MAX_STALLS && nextVersion(now) != null) Step.NEXT_VERSION else Step.WAIT
    }

    /** Le flux est coupé. [serverDown] : le serveur ne répond pas du tout, changer de version n'y ferait rien. */
    fun onFailure(now: Long, serverDown: Boolean): Step {
        failures++
        if (untested && (serverDown || tries >= MAX_TRIES || nextVersion(now) == null)) {
            // La nouvelle version ne vient pas non plus : ce n'était pas la faute de la première, on y revient.
            current = home
            untested = false
            tries = 0
            allDown = true
            badUntil.clear()
            return Step.BACK
        }
        return when {
            failures > (if (serverDown) MAX_FAILURES_DOWN else MAX_FAILURES) -> Step.GIVE_UP
            failures >= 2 && !serverDown && !allDown && nextVersion(now) != null -> Step.NEXT_VERSION
            else -> Step.RECONNECT
        }
    }

    /** À appeler tant que la lecture est bonne depuis un moment. */
    fun onStable() { failures = 0 }

    /** L'image est là. */
    fun onPlaying() { untested = false; allDown = false; tries = 0 }

    /** Au lancement, la version en cours ne démarre pas et le lecteur en a pris une autre. */
    fun startedOn(index: Int, now: Long) {
        if (index !in 0 until versions || index == current) return
        badUntil[current] = now + BAD_MS
        current = index
        home = index
    }

    /** Écarte la version en cours pour quelques minutes et passe à la suivante. */
    fun switchVersion(now: Long): Int {
        val n = nextVersion(now) ?: return current
        badUntil[current] = now + BAD_MS
        if (!untested) home = current
        untested = true
        tries++
        stalls.clear()
        current = n
        return n
    }

    private fun nextVersion(now: Long): Int? {
        if (pinned || current !in 0 until versions) return null
        return (1 until versions).map { (current + it) % versions }.firstOrNull { (badUntil[it] ?: 0L) <= now }
    }

    /** Attente avant de se reconnecter : tout de suite la première fois, puis de plus en plus espacé. */
    fun backoffMs(): Long = if (failures <= 1) 0L else (1_000L shl (failures - 2).coerceAtMost(3)).coerceAtMost(8_000L)

    /** Réserve à constituer avant de relancer l'image : plus la chaîne accroche, plus elle est grande. */
    fun resumeBufferMs(now: Long): Long {
        prune(now)
        return when (stalls.size) { 0, 1 -> 4_000L; 2 -> 6_000L; else -> 9_000L }
    }

    private fun prune(now: Long) { while (stalls.isNotEmpty() && now - stalls.first() > STALL_WINDOW_MS) stalls.removeFirst() }

    companion object {
        const val MAX_STALLS = 3
        const val STALL_WINDOW_MS = 120_000L
        /** Versions essayées de suite sans image avant de conclure que ce n'est pas la chaîne. */
        const val MAX_TRIES = 3
        const val MAX_FAILURES = 9
        /** Serveur ou box injoignable : environ deux minutes et demie, le temps qu'une box redémarre. */
        const val MAX_FAILURES_DOWN = 22
        /** À partir de là, un serveur injoignable fait essayer les serveurs de secours. */
        const val MIRROR_AFTER = 5
        const val BAD_MS = 300_000L
        /** Lecture sans accroc au bout de laquelle les pannes passées sont oubliées. */
        const val STABLE_MS = 30_000L
    }
}

/** Version qui marche pour une chaîne dont la meilleure accroche : reprise directement si on y revient dans la demi-heure. */
internal object LiveStable {
    private const val KEEP_MS = 1_800_000L
    private val byChannel = HashMap<String, Pair<String, Long>>()

    /** Adresse sans serveur ni format : reste la même si on change de miroir. */
    fun path(url: String): String {
        val o = extractOrigin(url)
        return (if (o != null && url.startsWith(o)) url.substring(o.length) else url).removeSuffix(".m3u8").removeSuffix(".ts")
    }
    fun remember(channel: String, url: String, now: Long) { byChannel[path(channel)] = path(url) to now + KEEP_MS }
    fun forget(channel: String) { byChannel.remove(path(channel)) }
    /** Rang de la version à lancer, 0 (la meilleure) par défaut. */
    fun startIndex(urls: List<String>, now: Long): Int {
        val (p, until) = byChannel[path(urls.firstOrNull() ?: return 0)] ?: return 0
        return if (now >= until) 0 else urls.indexOfFirst { path(it) == p }.coerceAtLeast(0)
    }
}

/** Endroit exact du direct affiché à l'écran, pour y revenir après une reconnexion au lieu de repartir plus tôt. */
internal data class LiveSpot(val url: String, val segment: Long, val offsetUs: Long, val behindEdgeUs: Long, val atMs: Long)

@UnstableApi
internal fun liveSpot(p: HlsMediaPlaylist, positionMs: Long, url: String, now: Long): LiveSpot? {
    val pos = positionMs * 1000L
    if (pos < 0 || p.segments.isEmpty()) return null
    val i = p.segments.indexOfLast { it.relativeStartTimeUs <= pos }.coerceAtLeast(0)
    return LiveSpot(url, p.mediaSequence + i, pos - p.segments[i].relativeStartTimeUs, p.durationUs - pos, now)
}

/**
 * Position (ms) où reprendre dans la liste reçue après reconnexion ; null : laisser le lecteur choisir.
 * Même version : le segment qu'on regardait. Autre version (ou numérotation repartie de zéro) : le même retard sur le direct.
 */
@UnstableApi
internal fun resumePositionMs(spot: LiveSpot, p: HlsMediaPlaylist, url: String, now: Long): Long? {
    if (p.hasEndTag || p.segments.size < 2) return null
    val i = spot.segment - p.mediaSequence
    val last = p.segments.size - 1
    // Jamais tout au bout : il faut au moins un segment d'avance pour repartir.
    val latest = p.segments[last].relativeStartTimeUs
    val us = if (spot.url == url && i in 1..(last + 1L)) {
        if (i > last) p.durationUs - 1_000_000L else p.segments[i.toInt()].relativeStartTimeUs + spot.offsetUs
    } else {
        (p.durationUs - spot.behindEdgeUs - (now - spot.atMs) * 1000L).coerceAtMost(latest)
    }
    // Déjà sorti de la liste : on garde le départ habituel.
    if (us < p.segments[1].relativeStartTimeUs) return null
    return us.coerceAtMost(p.durationUs - 1_000_000L) / 1000L
}

/** Réserve d'images : comme d'habitude au lancement, plus prudente après une coupure pour ne pas s'arrêter à nouveau aussitôt. */
@UnstableApi
internal class LiveLoadControl : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), DEFAULT_MIN_BUFFER_MS, DEFAULT_MAX_BUFFER_MS,
    DEFAULT_BUFFER_FOR_PLAYBACK_MS, DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
    DEFAULT_TARGET_BUFFER_BYTES, false, DEFAULT_BACK_BUFFER_DURATION_MS, false
) {
    @Volatile var resumeBufferMs = 4_000L
    /** Vrai entre une reconnexion et le retour de l'image. */
    @Volatile var recovering = false

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean =
        super.shouldStartPlayback(parameters) &&
            (!(parameters.rebuffering || recovering) || parameters.bufferedDurationUs >= resumeBufferMs * 1000L)
}

/** Un direct insiste plus longtemps sur une coupure réseau : la réserve d'images continue de jouer pendant ce temps. */
@UnstableApi
internal class LiveRetryPolicy(private val started: () -> Boolean) : DefaultLoadErrorHandlingPolicy() {
    override fun getMinimumLoadableRetryCount(dataType: Int): Int =
        if (started()) maxOf(8, super.getMinimumLoadableRetryCount(dataType)) else super.getMinimumLoadableRetryCount(dataType)
}
