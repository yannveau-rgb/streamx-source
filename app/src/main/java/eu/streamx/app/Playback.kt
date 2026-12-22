package eu.streamx.app

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.util.Rational
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.lang.ref.WeakReference

/** Lecteur plein écran ou en petite fenêtre : il doit savoir s'effacer tout de suite quand un autre démarre. */
interface PlaybackOwner {
    val inPip: Boolean
    fun yieldPlayback()
}

/** Un seul lecteur à la fois : la petite fenêtre laisse l'appli utilisable, une seconde lecture ouvrirait une seconde connexion. */
object PlaybackHost {
    private var owner: WeakReference<PlaybackOwner>? = null

    /** Un film, une série ou une chaîne tient la connexion (Tube n'en utilise pas). */
    val iptvActive: Boolean get() = owner?.get() is PlayerActivity

    val pipActive: Boolean get() = owner?.get()?.inPip == true

    fun claim(o: PlaybackOwner) {
        val old = owner?.get()
        owner = WeakReference(o)
        if (old != null && old !== o) old.yieldPlayback()
    }

    fun release(o: PlaybackOwner) { if (owner?.get() === o) owner = null }

    /** Ferme la petite fenêtre (changement de compte, de serveur…). */
    fun closePip(iptvOnly: Boolean = false) { owner?.get()?.takeIf { it.inPip && (!iptvOnly || it is PlayerActivity) }?.yieldPlayback() }
}

/** Image dans l'image : téléphone et tablette seulement, si l'appareil le permet. */
object Pip {
    fun supported(a: Activity): Boolean =
        detectFormFactor(a) != FormFactor.TV && a.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun params(p: Player?, auto: Boolean): PictureInPictureParams {
        val v = p?.videoSize
        val (w, h) = pipRatio(((v?.width ?: 0) * (v?.pixelWidthHeightRatio ?: 1f)).toInt(), v?.height ?: 0)
        val b = PictureInPictureParams.Builder().setAspectRatio(Rational(w, h))
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(auto).setSeamlessResizeEnabled(true)
        return b.build()
    }

    /** À rappeler quand la lecture démarre, s'arrête ou change de format : Android 12+ réduit alors tout seul au geste Accueil. */
    fun update(a: Activity, p: Player?) {
        if (supported(a)) runCatching { a.setPictureInPictureParams(params(p, p?.isPlaying == true)) }
    }

    /** Android 9 à 11 : à appeler dans onUserLeaveHint. */
    fun enterOnLeave(a: Activity, p: Player?) {
        if (Build.VERSION.SDK_INT < 31 && p?.isPlaying == true && supported(a)) runCatching { a.enterPictureInPictureMode(params(p, false)) }
    }
}

/** Android refuse les fenêtres trop étirées (au-delà de 2,39:1) et lèverait une exception. */
internal fun pipRatio(w: Int, h: Int): Pair<Int, Int> {
    if (w <= 0 || h <= 0) return 16 to 9
    val r = w.toDouble() / h
    return if (r > 2.35) 235 to 100 else if (r < 0.43) 43 to 100 else w to h
}

private const val CMD_NEXT = "eu.streamx.app.NEXT"

/**
 * Commandes système (écran verrouillé, volet de notifications, casque, petite fenêtre) pour un lecteur, sur téléphone et tablette.
 * Sur télé, les touches de la télécommande sont déjà traitées par le lecteur : une session les traiterait deux fois.
 */
@UnstableApi
class PlayerSession private constructor(
    private val ctx: Context, private val nextLabel: String, player: Player,
    private val hasNext: () -> Boolean, private val onNext: () -> Unit, onPlay: (() -> Unit)?
) {
    private val next = SessionCommand(CMD_NEXT, Bundle.EMPTY)
    private var shownNext: Boolean? = null
    val session: MediaSession

    init {
        val target = object : ForwardingPlayer(player) {
            override fun play() { if (onPlay != null) onPlay() else super.play() }
            override fun setPlayWhenReady(playWhenReady: Boolean) { if (playWhenReady) play() else super.setPlayWhenReady(false) }
        }
        val open = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        session = MediaSession.Builder(ctx, target)
            .setId("streamx-" + System.nanoTime())
            .setSessionActivity(PendingIntent.getActivity(ctx, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
                    MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(next).build())
                        .build()

                override fun onCustomCommand(
                    session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle
                ): ListenableFuture<SessionResult> {
                    if (customCommand.customAction == CMD_NEXT && hasNext()) onNext()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            })
            .build()
        refresh()
    }

    /** Bouton « Suivant » : seulement s'il y a une suite. */
    fun refresh() {
        val n = hasNext()
        if (n == shownNext) return
        shownNext = n
        session.setMediaButtonPreferences(
            if (n) listOf(
                CommandButton.Builder(CommandButton.ICON_NEXT).setSessionCommand(next)
                    .setDisplayName(nextLabel).setSlots(CommandButton.SLOT_FORWARD).build()
            ) else emptyList()
        )
    }

    fun release() {
        if (current === this) current = null
        PlaybackService.detach(session)
        session.release()
    }

    companion object {
        var current: PlayerSession? = null
            private set

        fun start(a: Activity, player: Player, hasNext: () -> Boolean, onNext: () -> Unit, onPlay: (() -> Unit)? = null): PlayerSession? {
            if (detectFormFactor(a) == FormFactor.TV) return null
            val app = a.applicationContext
            val s = runCatching { PlayerSession(app, a.getString(R.string.a11y_player_next), player, hasNext, onNext, onPlay) }
                .onFailure { android.util.Log.w("StreamX", "Session média : ${it.javaClass.simpleName}") }.getOrNull() ?: return null
            current = s
            runCatching { app.startService(Intent(app, PlaybackService::class.java)) }
            return s
        }
    }
}

/** Porte la notification de lecture et garde le son de Tube actif quand l'écran est verrouillé. Media3 gère la notification. */
@UnstableApi
class PlaybackService : MediaSessionService() {
    override fun onCreate() {
        super.onCreate()
        running = this
        attach()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        attach()
        super.onStartCommand(intent, flags, startId)
        return START_NOT_STICKY // sans l'écran du lecteur, il n'y a rien à relancer
    }

    private fun attach() {
        val s = PlayerSession.current?.session
        if (s == null) stopSelf() else if (!isSessionAdded(s)) addSession(s)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = PlayerSession.current?.session

    override fun onDestroy() {
        if (running === this) running = null
        super.onDestroy()
    }

    companion object {
        private var running: PlaybackService? = null

        fun detach(s: MediaSession) {
            val r = running ?: return
            if (r.isSessionAdded(s)) r.removeSession(s)
            if (PlayerSession.current == null) r.stopSelf()
        }
    }
}

/** Téléphone et tablette : la lecture se met en pause pour un appel, une autre appli ou un casque débranché, et tient écran éteint. */
@UnstableApi
fun touchAudio(ctx: Context, exo: ExoPlayer) {
    if (detectFormFactor(ctx) == FormFactor.TV) return
    exo.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
    exo.setHandleAudioBecomingNoisy(true)
    exo.setWakeMode(C.WAKE_MODE_NETWORK)
}

/** Écran éteint (et non appli quittée). */
fun screenLocked(ctx: Context): Boolean = !(ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive

/** Plein écran réel sur téléphone et tablette : barres système masquées (un glissement les rappelle), encoche évitée par les commandes. */
fun immersive(a: Activity, controls: android.view.View) {
    if (detectFormFactor(a) == FormFactor.TV) return
    val w = a.window
    WindowCompat.setDecorFitsSystemWindows(w, false)
    w.attributes = w.attributes.apply { layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
    WindowInsetsControllerCompat(w, w.decorView).apply {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.systemBars())
    }
    ViewCompat.setOnApplyWindowInsetsListener(controls) { v, i ->
        val c = i.getInsets(WindowInsetsCompat.Type.displayCutout())
        v.setPadding(c.left, c.top, c.right, c.bottom)
        i
    }
}

/** Fondu à l'ouverture et à la fermeture des lecteurs, au lieu du glissement d'Android. */
fun fadeTransition(a: Activity, closing: Boolean) {
    if (Build.VERSION.SDK_INT >= 34) {
        if (closing) return
        a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, android.R.anim.fade_in, android.R.anim.fade_out)
        a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, android.R.anim.fade_in, android.R.anim.fade_out)
    } else {
        @Suppress("DEPRECATION")
        a.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }
}

/** Police de l'appli dans les lecteurs (vues Android classiques). */
fun TextView.figtree(weight: Int) {
    typeface = runCatching { ResourcesCompat.getFont(context, R.font.figtree) }.getOrNull() ?: return
    runCatching { fontVariationSettings = "'wght' $weight" }
}
