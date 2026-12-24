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
    enum class Step { WAIT, REWIND, RECONNECT, NEXT_VERSION, BACK, GIVE_UP }

    var current = start
        private set
    /** Pannes de suite, sans lecture correcte entre elles. */
    var failures = 0
        private set
    private val stalls = ArrayDeque<Long>()
    private val holes = ArrayDeque<Long>()
    /** Changements dus à une mauvaise lecture (trous ou accrocs), pas à une coupure. */
    private var tried = 0
    private val seen = HashSet<Int>()
    /** Temps moyen entre deux ennuis récents, par version : plus il est grand, mieux elle tient. */
    private val score = HashMap<Int, Long>()
    private var target: Int? = null
    private var settling = false
    private var settledUntil = Long.MIN_VALUE
    private var lastRewind = -REWIND_GAP_MS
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
        return when {
            stalls.size >= MAX_STALLS && mayLeave(now) -> Step.NEXT_VERSION
            holes.isNotEmpty() && mayLeave(now) -> Step.NEXT_VERSION
            // Deuxième accroc : on joue trop près du direct, reculer un peu une fois évite de s'arrêter sans cesse.
            stalls.size >= MAX_STALLS - 1 && now - lastRewind >= REWIND_GAP_MS -> Step.REWIND
            else -> Step.WAIT
        }
    }

    /**
     * Il manque un morceau d'image dans le flux lui-même : chaque trou entame la réserve.
     * Au deuxième, on change de version tant qu'il reste de l'avance, donc sans coupure visible.
     */
    fun onHole(now: Long): Step {
        prune(now)
        holes.addLast(now)
        return if (holes.size >= MAX_HOLES && mayLeave(now)) Step.NEXT_VERSION else Step.WAIT
    }

    /** Le recul demandé a bien eu lieu. */
    fun rewound(now: Long) { lastRewind = now }

    /**
     * Faut-il quitter une version qui se lit mal ? Chacune est essayée une fois ; si toutes vont mal, la cause est commune
     * (source, Wi-Fi) : on garde celle qui accroche le moins et on n'en bouge plus pendant une demi-heure.
     */
    private fun mayLeave(now: Long): Boolean {
        if (pinned || versions < 2 || now < settledUntil) return false
        val incidents = (stalls + holes).sorted()
        score[current] = if (incidents.size < 2) 0L else (now - incidents.first()) / (incidents.size - 1)
        seen.add(current)
        target = if (tried < MAX_SWITCHES) nextVersion(now, seen) else null
        if (target != null) return true
        val best = score.entries.sortedBy { it.key }.maxByOrNull { it.value }?.key
        // Une version jamais vue est écartée pour quelques minutes, ou rien à comparer : on ne se fixe pas encore, on réessaiera.
        if ((tried < MAX_SWITCHES && seen.size < versions) || score.size < 2) {
            if (seen.size >= versions) seen.clear()
            return false
        }
        if (best == null || best == current) { settled(now); return false }
        target = best
        settling = true
        return true
    }

    private fun settled(now: Long) {
        settledUntil = now + SETTLE_MS
        settling = false
        tried = 0
        score.clear()
        // Celles qu'on n'a pas encore vues passeront en premier la prochaine fois.
        if (seen.size >= versions) seen.clear()
    }

    /** Le flux est coupé. [serverDown] : le serveur ne répond pas du tout, changer de version n'y ferait rien. */
    fun onFailure(now: Long, serverDown: Boolean): Step {
        failures++
        target = null
        settling = false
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
        val n = target ?: nextVersion(now) ?: return current
        badUntil[current] = now + BAD_MS
        // Changement dû à une vraie coupure : la nouvelle version doit pouvoir être quittée si elle accroche.
        if (target != null) tried++ else settledUntil = Long.MIN_VALUE
        if (settling) settled(now)
        target = null
        if (!untested) home = current
        untested = true
        tries++
        stalls.clear()
        holes.clear()
        current = n
        return n
    }

    private fun nextVersion(now: Long, except: Set<Int> = emptySet()): Int? {
        if (pinned || current !in 0 until versions) return null
        return (1 until versions).map { (current + it) % versions }.firstOrNull { it !in except && (badUntil[it] ?: 0L) <= now }
    }

    /** Attente avant de se reconnecter : tout de suite la première fois, puis de plus en plus espacé. */
    fun backoffMs(): Long = if (failures <= 1) 0L else (1_000L shl (failures - 2).coerceAtMost(3)).coerceAtMost(8_000L)

    /** Réserve à constituer avant de relancer l'image : plus la chaîne accroche, plus elle est grande. */
    fun resumeBufferMs(now: Long): Long {
        prune(now)
        return when (stalls.size) { 0, 1 -> 4_000L; 2 -> 6_000L; else -> 9_000L }
    }

    private fun prune(now: Long) {
        while (stalls.isNotEmpty() && now - stalls.first() > STALL_WINDOW_MS) stalls.removeFirst()
        while (holes.isNotEmpty() && now - holes.first() > HOLE_WINDOW_MS) holes.removeFirst()
    }

    companion object {
        const val MAX_STALLS = 3
        const val STALL_WINDOW_MS = 300_000L
        const val REWIND_GAP_MS = 600_000L
        const val MAX_HOLES = 2
        const val HOLE_WINDOW_MS = 180_000L
        const val MAX_SWITCHES = 4
        const val SETTLE_MS = 1_800_000L
        /** Délai avant de pouvoir revoir à nouveau quelques secondes sur la même version. */
        const val REPLAY_GAP_MS = 120_000L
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
 * Toujours avec deux segments d'avance, quitte à revoir quelques secondes : collé au direct, le moindre retard du serveur bloque l'image.
 * (La norme HLS, hls.js et Media3 démarrent à trois ; deux limite ce qu'on revoit, et un second accroc en redonne un.)
 * [replay] faux : on vient déjà de le faire sur cette version, attendre la suite plutôt que repasser les mêmes images.
 */
@UnstableApi
internal fun resumePositionMs(spot: LiveSpot, p: HlsMediaPlaylist, url: String, now: Long, replay: Boolean = true): Long? {
    if (p.hasEndTag || p.segments.size < 2) return null
    val i = spot.segment - p.mediaSequence
    val last = p.segments.size - 1
    val us = if (spot.url == url && i in 1..(last + 1L)) {
        if (i > last) p.durationUs else p.segments[i.toInt()].relativeStartTimeUs + spot.offsetUs
    } else {
        p.durationUs - spot.behindEdgeUs - (now - spot.atMs) * 1000L
    }.coerceAtMost(if (replay) p.segments[last - 1].relativeStartTimeUs else if (spot.url == url) p.durationUs - 1_000_000L else p.segments[last].relativeStartTimeUs)
    // Déjà sorti de la liste : on garde le départ habituel.
    if (us < p.segments[1].relativeStartTimeUs) return null
    return us / 1000L
}

/** Un segment plus tôt que [positionMs] ; null si ce serait déjà sorti de la liste, ou si l'avance ne manque pas (connexion lente). */
@UnstableApi
internal fun rewindPositionMs(p: HlsMediaPlaylist, positionMs: Long): Long? {
    if (p.hasEndTag || p.segments.size < 3) return null
    if (p.durationUs - positionMs * 1000L >= 2 * p.targetDurationUs) return null
    val us = positionMs * 1000L - p.targetDurationUs
    return if (us < p.segments[1].relativeStartTimeUs) null else us / 1000L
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
