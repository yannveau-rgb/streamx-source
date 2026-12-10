package eu.streamx.app

import android.content.Context
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper

/**
 * Bande-annonce muette dans le bandeau d'accueil (Hero).
 * Clé YouTube via TMDB (`Tmdb.trailerKey`, comme le bouton « Bande-annonce »), flux image seule ≤ 480p via l'extraction NewPipe de Tube
 * (`Tube.resolve`), lu par un ExoPlayer léger sans piste audio ni focus audio. Tout échec : l'image reste, sans message.
 */
object HeroTrailer {
    private const val PREFS = "streamx_hero_trailer"
    /** Délai de focus sur un titre avant de lancer la bande-annonce. */
    const val DELAY_MS = 4000L

    /** Incrémenté à chaque changement du réglage (recomposition immédiate du bandeau). */
    var version by mutableIntStateOf(0)
        private set

    /** Réglage on/off (par défaut : activé ; sans effet en mode allégé). À relier dans Réglages. */
    fun isEnabled(ctx: Context): Boolean =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled", true)

    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("enabled", on).apply()
        version++
    }

    // Liens googlevideo : valables quelques heures ; on les garde 20 min (y compris les échecs) pour ne pas ré-extraire en parcourant le bandeau.
    private class Cached(val url: String?, val at: Long)
    private val urls = object : LinkedHashMap<String, Cached>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?) = size > 24
    }

    /** Lien d'un flux vidéo seul ≤ 480p pour une clé YouTube, ou null (échec, limitation anti-bot, ou aucun flux image seule). */
    suspend fun lowResUrl(ctx: Context, key: String): String? {
        synchronized(urls) { urls[key]?.takeIf { System.currentTimeMillis() - it.at < 20 * 60_000L }?.let { return it.url } }
        if (Tube.isRateLimited()) return null
        val url = try {
            val p = Tube.resolve(ctx, TVideo(key, "", "", "", 0, 0), maxHeight = 480)
            if (p.video.live) null else p.ladder.firstOrNull { it.first in 1..480 }?.second
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        synchronized(urls) { urls[key] = Cached(url, System.currentTimeMillis()) }
        return url
    }

    @Volatile private var current: ExoPlayer? = null

    /** Crée l'unique lecteur du bandeau (le précédent, s'il existe encore, est libéré d'abord). Muet, en boucle, sans focus audio. */
    @OptIn(UnstableApi::class)
    fun createPlayer(ctx: Context, url: String): ExoPlayer {
        release()
        val ua = runCatching { if (url.contains("c=VISIONOS")) YoutubeParsingHelper.getVisionOsUserAgent(null) else Tube.UA }.getOrDefault(Tube.UA)
        val http = DefaultHttpDataSource.Factory().setUserAgent(ua).setConnectTimeoutMs(10_000).setReadTimeoutMs(15_000)
        val src = ProgressiveMediaSource.Factory(DataSource.Factory { ChunkedDataSource(http) }).createMediaSource(MediaItem.fromUri(url))
        val exo = ExoPlayer.Builder(ctx.applicationContext).build()
        exo.volume = 0f
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .setMaxVideoSize(854, 480)
            .build()
        exo.repeatMode = Player.REPEAT_MODE_ONE
        exo.setMediaSource(src)
        exo.playWhenReady = true
        exo.prepare()
        current = exo
        return exo
    }

    fun release() {
        current?.let { runCatching { it.release() } }
        current = null
    }

    fun releaseIf(p: ExoPlayer) {
        runCatching { p.release() }
        if (current === p) current = null
    }
}

/**
 * Couche vidéo du bandeau pour un titre. À composer dans le fond du Hero, sous les dégradés de lisibilité.
 * `active` : le focus est dans le bandeau. `onVisible(true)` une fois la vidéo entièrement fondue (le Hero masque alors l'image d'ambiance).
 * Aucun effet en mode allégé, si le réglage est coupé, hors accueil/appli en pause, ou si le focus quitte le bandeau.
 */
@Composable
fun HeroTrailerLayer(entry: Entry, active: Boolean, onVisible: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val lowRam = LocalLowRamMode.current
    val enabled = remember(HeroTrailer.version) { HeroTrailer.isEnabled(ctx) }
    var resumed by remember { mutableStateOf(true) }
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, ev ->
            if (ev == Lifecycle.Event.ON_PAUSE) resumed = false else if (ev == Lifecycle.Event.ON_RESUME) resumed = true
        }
        owner.lifecycle.addObserver(obs)
        resumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val go = !lowRam && enabled && active && resumed
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var firstFrame by remember { mutableStateOf(false) }

    LaunchedEffect(entry.id, go) {
        firstFrame = false
        if (!go) return@LaunchedEffect
        delay(HeroTrailer.DELAY_MS)
        val key = try { Tmdb.trailerKey(entry.kind, entry.name) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: return@LaunchedEffect
        val url = HeroTrailer.lowResUrl(ctx, key) ?: return@LaunchedEffect
        val failed = CompletableDeferred<Unit>()
        val exo = HeroTrailer.createPlayer(ctx, url)
        exo.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() { firstFrame = true }
            override fun onPlayerError(error: PlaybackException) { failed.complete(Unit) }
        })
        player = exo
        try {
            failed.await()
        } finally {
            player = null
            firstFrame = false
            HeroTrailer.releaseIf(exo)
        }
    }
    // Sécurité : quoi qu'il arrive à la composition, le lecteur est libéré.
    DisposableEffect(Unit) { onDispose { onVisible(false); player?.let { HeroTrailer.releaseIf(it) } } }

    val exo = player
    val alpha by animateFloatAsState(
        if (exo != null && firstFrame) 1f else 0f, tween(600), label = "heroTrailerAlpha",
        finishedListener = { onVisible(it > 0.99f) }
    )
    if (exo != null) {
        Box(Modifier.fillMaxSize().clipToBounds().graphicsLayer { this.alpha = alpha }) {
            AndroidView(
                factory = { TextureView(it) },
                update = { tv -> exo.setVideoTextureView(tv) },
                onRelease = { tv -> runCatching { exo.clearVideoTextureView(tv) } },
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight(Alignment.CenterVertically, unbounded = true)
                    .aspectRatio(16f / 9f)
                    .align(Alignment.Center)
            )
        }
    }
}
