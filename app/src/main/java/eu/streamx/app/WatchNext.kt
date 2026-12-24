package eu.streamx.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Rangée « Continuer à regarder » (Watch Next) de l'accueil Google TV / Android TV.
 * Elle reflète l'historique de reprise du profil ACTIF ([History]) : un programme par titre commencé.
 *
 * Confidentialité : le fournisseur système ne reçoit que titre, affiche (http/https), durée, position et un lien
 * streamx://watchnext/<clé>. Jamais d'adresse de lecture ni d'identifiant. Le lien est résolu par [WatchNextActivity]
 * à partir de l'historique local.
 *
 * Tout se passe hors du fil principal et toutes les erreurs sont avalées (beaucoup de boîtiers n'ont pas TvProvider).
 * Appels : [History] appelle [sync] à chaque changement ; [syncNow] à appeler au changement de profil / de mode enfant.
 */
object WatchNext {
    private const val MAX = 10
    private const val SCHEME = "streamx"
    private const val HOST = "watchnext"

    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "watchnext").apply { isDaemon = true } }
    private val pending = AtomicBoolean(false)
    @Volatile private var lastNs: String? = null

    /** Lien de lancement d'un programme : seule la clé StreamX y figure. */
    fun uriFor(key: String): Uri = Uri.Builder().scheme(SCHEME).authority(HOST).appendPath(key).build()

    /** Synchronisation asynchrone (les demandes rapprochées sont regroupées). Sans effet si TvProvider est absent. */
    fun sync(ctx: Context) {
        runCatching {
            val app = ctx.applicationContext ?: return
            if (!pending.compareAndSet(false, true)) return
            exec.execute {
                pending.set(false)
                runCatching { doSync(app) }.onFailure { android.util.Log.w("StreamX", "Watch Next : synchro impossible (" + it.javaClass.simpleName + ")") }
            }
        }
    }

    /** À appeler quand le profil actif ou le mode enfant change (voir le rapport : après ViewerProfileStore.setActive). */
    fun syncNow(ctx: Context) = sync(ctx)

    /** Appelée par History.load : si l'espace du profil a changé depuis la dernière synchro, la rangée est refaite. */
    internal fun noteProfile(ctx: Context, ns: String) {
        if (lastNs != ns) {
            lastNs = ns
            sync(ctx)
        }
    }

    private fun hasProvider(ctx: Context): Boolean =
        runCatching { ctx.packageManager.resolveContentProvider(TvContractCompat.AUTHORITY, 0) != null }.getOrDefault(false)

    private fun doSync(ctx: Context) {
        if (!hasProvider(ctx)) { android.util.Log.i("StreamX", "Watch Next : TvProvider absent"); return }
        val resolver = ctx.contentResolver
        val acc = AccountStore.load(ctx)
        val ns = Profile.ns
        // Aucun compte, mode enfant ou profil Enfant : on ne publie rien (et on retire ce qui l'était).
        val kids = acc == null || ParentalStore.kidsMode(ctx) || ViewerProfileStore.active(ctx, acc).kids
        val desired: List<Watch> = if (kids) emptyList() else {
            val hiddenVod = HiddenStore.load(ctx, Kind.VOD)
            val hiddenSeries = HiddenStore.load(ctx, Kind.SERIES)
            val seenSeries = HashSet<String>()
            val list = History.recent(ctx)
            if (Profile.ns != ns) return   // le profil a changé entre-temps : une autre synchro suivra
            list.filter { w ->
                // Comme l'accueil : une seule carte par série, et rien des catégories masquées.
                if (w.key.startsWith("ep:") && !seenSeries.add(cleanTitle(w.title.substringBefore(" · ").trim()).lowercase())) return@filter false
                when (w.kind) {
                    Kind.VOD.key -> w.cat !in hiddenVod
                    Kind.SERIES.key -> w.cat !in hiddenSeries
                    Kind.LIVE.key -> false
                    else -> true
                }
            }.take(MAX)
        }
        val desiredKeys = desired.mapTo(HashSet()) { it.key }

        // Programmes déjà publiés par StreamX : clé -> identifiant système ; doublons et obsolètes supprimés.
        val existing = HashMap<String, Long>()
        resolver.query(TvContractCompat.WatchNextPrograms.CONTENT_URI, WatchNextProgram.PROJECTION, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val p = WatchNextProgram.fromCursor(c)
                val k = p.internalProviderId
                if (k == null || k !in desiredKeys || existing.containsKey(k)) {
                    resolver.delete(TvContractCompat.buildWatchNextProgramUri(p.id), null, null)
                } else existing[k] = p.id
            }
        }

        val now = System.currentTimeMillis()
        desired.forEachIndexed { i, w ->
            val started = w.dur > 0L
            val b = WatchNextProgram.Builder()
                .setType(TvContractCompat.PreviewPrograms.TYPE_MOVIE)
                .setWatchNextType(if (started) TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE else TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_NEXT)
                // Vraie date de lecture (décalée d'une seconde par rang pour garder l'ordre) : un vieux titre ne remonte plus à chaque synchro.
                .setLastEngagementTimeUtcMillis((if (w.at > 0L) w.at else now) - i * 1000L)
                .setTitle(w.title)
                .setInternalProviderId(w.key)
                .setIntentUri(uriFor(w.key))
            if (started) {
                b.setDurationMillis(w.dur.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                b.setLastPlaybackPositionMillis(w.pos.coerceIn(0L, w.dur).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            }
            w.image?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }?.let { b.setPosterArtUri(Uri.parse(it)) }
            val values = b.build().toContentValues()
            val id = existing[w.key]
            if (id != null) resolver.update(TvContractCompat.buildWatchNextProgramUri(id), values, null, null)
            else resolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, values)
        }
        android.util.Log.i("StreamX", "Watch Next : ${desired.size} programme(s) publié(s)")
    }
}

/**
 * Cible des programmes Watch Next (streamx://watchnext/<clé>). Aucune interface.
 * Sécurité : seule la clé de l'URI est lue ; l'adresse de lecture et le titre viennent de l'historique local du profil actif.
 * Clé inconnue, aucun compte ou mode enfant : on ouvre simplement l'appli.
 */
class WatchNextActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = runCatching { buildTarget() }.getOrNull()
        startActivity(target ?: Intent(this, MainActivity::class.java))
        finish()
    }

    private fun buildTarget(): Intent? {
        val data = intent?.data ?: return null
        if (data.scheme != "streamx" || data.host != "watchnext") return null
        val key = data.lastPathSegment?.takeIf { it.isNotBlank() } ?: return null
        val account = AccountStore.load(this) ?: return null   // charge aussi le profil actif (Profile.ns)
        if (ParentalStore.kidsMode(this) || ViewerProfileStore.active(this, account).kids) return null
        val w = History.load(this).firstOrNull { it.key == key } ?: return null
        // Catégorie masquée depuis la publication : on ouvre seulement l'appli.
        if (w.kind == Kind.VOD.key && w.cat in HiddenStore.load(this, Kind.VOD)) return null
        if (w.kind == Kind.SERIES.key && w.cat in HiddenStore.load(this, Kind.SERIES)) return null
        // Même construction que « Reprendre » de l'accueil (ResumeCard).
        val playUrl = DownloadStore.resolvePlaybackUrl(this, w.key, unmaskUrl(account, w.url))
        return playIntent(this, playUrl, w.title, false, w.image, w.key, w.pos, w.kind, w.cat)
    }
}
