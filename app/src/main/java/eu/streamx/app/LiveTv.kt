package eu.streamx.app

import androidx.lifecycle.lifecycleScope
import android.widget.Toast
import kotlinx.coroutines.launch
import androidx.compose.material.icons.outlined.ErrorOutline
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.withStarted
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// --- Nettoyage des noms (« FR:beINSport4.HD » -> « beIN Sports 4 ») ---
// Le préfixe pays ou fournisseur exige un séparateur (« : » ou « | ») et des MAJUSCULES : sans cela, on rongeait le début de n'importe quel nom.
private val channelPrefixRe = Regex("^\\s*(?:\\|[A-Z]{2,4}\\||\\[[A-Z0-9+ -]{2,8}]|\\([A-Z0-9+ -]{2,8}\\)|(?:[A-Z]{2,5}|BiH|MyHD)\\s*[:|])\\s*")
private val channelDashLeadRe = Regex("^\\s*(?:FR|FRANCE|BE|CH|CA|UK|US|USA|AR|AF|TR|DE|ES|IT|PT)\\s+[-–]\\s+")
private val mixedLeadRe = Regex("^([A-Za-z]{2,6}):\\s*")
private val dotsRe = Regex("[._]+")
private val beinRe = Regex("(?i)^bein\\s*sports?(?=\\s*\\d|\\s|$)")
private val letterDigitRe = Regex("(?<=[a-z])(?=\\d)")
private val plusRe = Regex("\\+(?=[A-Za-z])")
private val formatRe = Regex("\\p{Cf}")
private val edgesRe = Regex("^[\\s\\-:|•]+|[\\s\\-:|•]+$")
private val qualityTagRe = Regex(
    "(?<![A-Za-z0-9])(?:4K|8K|UHD|2160P?|FHD|QHD|FULL\\s*HD|1080[PI]?|HEVC|H\\.?26[45]|HDR|HD|QSD|SD|720P?|LQ|RAW|50FPS|60FPS|BACKUP|BKP)(?![A-Za-z0-9])|[⁴ᴷᴴᴰᶠ]+",
    RegexOption.IGNORE_CASE
)
private val bracketNoiseRe = Regex("\\[(?:FHD|HD|SD|4K|UHD|HEVC|FR|MULTI|BACKUP|BKP)]|\\((?:FHD|HD|SD|4K|UHD|HEVC|FR|MULTI|BACKUP|BKP)\\)", RegexOption.IGNORE_CASE)
private val multiSpaceRe = Regex("\\s{2,}")
private val categoryPrefixRe = Regex("^\\s*(?:\\|?[A-Z]{2,3}\\|?\\s*[:|]|(?:FR|FRANCE)\\s+-\\s+)\\s*")

/** Extrait le badge de qualité (4K, FHD, HEVC, HD) d'un nom brut de chaîne IPTV. */
fun extractQualityBadge(raw: String): String? {
    val u = raw.uppercase()
    return when {
        u.contains("4K") || u.contains("UHD") || u.contains("2160") || raw.contains("⁴ᴷ") -> "4K"
        u.contains("FHD") || u.contains("1080") || u.contains("FULL HD") -> "FHD"
        u.contains("HEVC") || u.contains("H265") || u.contains("H.265") -> "HEVC"
        u.contains("HD") || u.contains("720") || raw.contains("ᴴᴰ") -> "HD"
        else -> null
    }
}

/** Nettoie le nom d'une chaîne (« FR:Canal+Foot.SD » -> « Canal+ Foot », « |FR| TF1 FHD HEVC » -> « TF1 »). */
fun cleanChannelName(raw: String): String {
    var s = formatRe.replace(raw, "").trim()
    s = channelPrefixRe.replaceFirst(s, "")
    s = channelDashLeadRe.replaceFirst(s, "")
    s = mixedLeadRe.replaceFirst(s, "$1 ")
    s = dotsRe.replace(s, " ")
    s = beinRe.replace(s, "beIN Sports ")
    s = letterDigitRe.replace(s, " ")
    s = plusRe.replace(s, "+ ")
    s = bracketNoiseRe.replace(s, " ")
    s = qualityTagRe.replace(s, " ")
    s = edgesRe.replace(s, "")
    return multiSpaceRe.replace(s, " ").trim().ifBlank { raw.trim() }
}

/** Titre d'une catégorie : on n'enlève qu'un vrai préfixe (« FR: », « |FR| », « FR - »), jamais le début du nom. */
fun cleanLiveCategoryName(raw: String): String {
    val s = categoryPrefixRe.replaceFirst(raw.trim(), "").trim()
    return s.ifBlank { raw.trim() }
}
private class FrenchChannelSpec(
    val number: Int,
    val canonicalName: String,
    val matchRx: Regex,
    val excludeRx: Regex? = null
)

/**
 * Les grandes chaînes françaises dans l'ordre officiel de la TNT (numérotation du 6 juin 2025 : C8 et NRJ 12 ont disparu,
 * Canal+ est passé du 4 au 40), puis les grands bouquets (Canal+, Sport, Cinéma), dont les numéros sont propres à StreamX.
 */
private val FAMOUS_FRENCH_CHANNELS = listOf(
    FrenchChannelSpec(1, "TF1", Regex("(^|[^a-z0-9])tf\\s*1([^a-z0-9+]|$)"), Regex("series|films|info|\\+1|kids|doc|(^|\\s)(s\\s*f|f\\s*s)(\\s|$)")),
    FrenchChannelSpec(2, "France 2", Regex("(^|[^a-z0-9])(france\\s*2|fr\\s*2)([^a-z0-9]|$)"), Regex("24|info")),
    FrenchChannelSpec(3, "France 3", Regex("(^|[^a-z0-9])(france\\s*3|fr\\s*3)([^a-z0-9]|$)"), Regex("alpes|alsace|aquitaine|auvergne|basse|bourgogne|bretagne|centre|champagne|corse|cote|franche|haut|languedoc|limousin|lorraine|midi|nord|normandie|nouvelle|occitanie|ouest|paris|pays|picardie|poitou|provence|rhone|via\\s*stella")),
    FrenchChannelSpec(4, "France 4", Regex("(^|[^a-z0-9])(france\\s*4|fr\\s*4)([^a-z0-9]|$)")),
    FrenchChannelSpec(5, "France 5", Regex("(^|[^a-z0-9])(france\\s*5|fr\\s*5)([^a-z0-9]|$)")),
    FrenchChannelSpec(6, "M6", Regex("(^|[^a-z0-9])m\\s*6([^a-z0-9]|$)"), Regex("music|boutique|\\+1")),
    FrenchChannelSpec(7, "Arte", Regex("(^|[^a-z0-9])arte([^a-z0-9]|$)"), Regex("de|allemagne|german")),
    FrenchChannelSpec(8, "LCP", Regex("(^|[^a-z0-9])(lcp|public\\s*senat)([^a-z0-9]|$)")),
    FrenchChannelSpec(9, "W9", Regex("(^|[^a-z0-9])w\\s*9([^a-z0-9]|$)")),
    FrenchChannelSpec(10, "TMC", Regex("(^|[^a-z0-9])tmc([^a-z0-9]|$)")),
    FrenchChannelSpec(11, "TFX", Regex("(^|[^a-z0-9])tfx([^a-z0-9]|$)")),
    FrenchChannelSpec(12, "Gulli", Regex("(^|[^a-z0-9])gulli([^a-z0-9]|$)"), Regex("africa|bil|arab")),
    FrenchChannelSpec(13, "BFM TV", Regex("(^|[^a-z0-9])bfm\\s*(tv)?([^a-z0-9]|$)"), Regex("business|paris|lyon|marseille|lille|nice|alsace|normandie|var|dici|grand")),
    FrenchChannelSpec(14, "CNews", Regex("(^|[^a-z0-9])c\\s*news([^a-z0-9]|$)")),
    FrenchChannelSpec(15, "LCI", Regex("(^|[^a-z0-9])lci([^a-z0-9]|$)")),
    FrenchChannelSpec(16, "franceinfo:", Regex("(^|[^a-z0-9])france\\s*info([^a-z0-9]|$)")),
    FrenchChannelSpec(17, "CStar", Regex("(^|[^a-z0-9])c\\s*star([^a-z0-9]|$)"), Regex("hits")),
    FrenchChannelSpec(18, "T18", Regex("(^|[^a-z0-9])t\\s*18([^a-z0-9]|$)")),
    FrenchChannelSpec(19, "NOVO19", Regex("(^|[^a-z0-9])novo\\s*19([^a-z0-9]|$)")),
    FrenchChannelSpec(20, "TF1 Séries Films", Regex("(^|[^a-z0-9])tf\\s*1\\s*(series(\\s*films)?|s\\s*f|f\\s*s)([^a-z0-9]|$)")),
    FrenchChannelSpec(21, "L'Équipe", Regex("(^|[^a-z0-9])(l\\s*'?\\s*)?equipe(\\s*21|\\s*tv)?([^a-z0-9]|$)"), Regex("live\\s*\\d")),
    FrenchChannelSpec(22, "6ter", Regex("(^|[^a-z0-9])6\\s*ter([^a-z0-9]|$)")),
    FrenchChannelSpec(23, "RMC Story", Regex("(^|[^a-z0-9])rmc\\s*story([^a-z0-9]|$)")),
    FrenchChannelSpec(24, "RMC Découverte", Regex("(^|[^a-z0-9])rmc\\s*decouverte([^a-z0-9]|$)")),
    FrenchChannelSpec(25, "RMC Life", Regex("(^|[^a-z0-9])(rmc\\s*life|cherie\\s*25)([^a-z0-9]|$)")),
    FrenchChannelSpec(40, "Canal+", Regex("(^|[^a-z0-9])canal\\s*\\+?([^a-z0-9]|$)"), Regex("foot|sport|cinema|series|docs|kids|grand\\s*ecran|box\\s*office|family|decale|fiesta|premier|live\\s*\\d")),
    FrenchChannelSpec(28, "Canal+ Cinéma", Regex("(^|[^a-z0-9])canal\\s*\\+?\\s*(box\\s*office|cinema)([^a-z0-9]|$)")),
    FrenchChannelSpec(29, "Canal+ Grand Écran", Regex("(^|[^a-z0-9])canal\\s*\\+?\\s*grand\\s*ecran([^a-z0-9]|$)")),
    FrenchChannelSpec(30, "Canal+ Sport", Regex("(^|[^a-z0-9])canal\\s*\\+?\\s*sport([^a-z0-9]|$)"), Regex("360|\\d")),
    FrenchChannelSpec(31, "Canal+ Foot", Regex("(^|[^a-z0-9])canal\\s*\\+?\\s*foot([^a-z0-9]|$)")),
    FrenchChannelSpec(32, "beIN Sports 1", Regex("(^|[^a-z0-9])bein\\s*sports?\\s*1([^a-z0-9]|$)"), Regex("max|arab|en|es|us|tr")),
    FrenchChannelSpec(33, "RMC Sport 1", Regex("(^|[^a-z0-9])rmc\\s*sport\\s*1([^a-z0-9]|$)")),
    FrenchChannelSpec(34, "Eurosport 1", Regex("(^|[^a-z0-9])eurosport\\s*1([^a-z0-9]|$)")),
    FrenchChannelSpec(35, "Paris Première", Regex("(^|[^a-z0-9])paris\\s*premiere([^a-z0-9]|$)")),
    FrenchChannelSpec(36, "Téva", Regex("(^|[^a-z0-9])teva([^a-z0-9]|$)")),
    FrenchChannelSpec(37, "RTL9", Regex("(^|[^a-z0-9])rtl\\s*9([^a-z0-9]|$)"))
)

/** « HD 2 », « FHD (2) », « [BACKUP] 1 », « (2) » : numéro de secours d'un même flux, pas celui d'une autre chaîne. */
private val spareNumberRx = Regex(
    "(?<![A-Za-z0-9])(4K|UHD|FHD|HD|SD|HEVC|RAW|1080[PI]?|720P?|BACKUP|BKP|SECOURS)[)\\]]?\\s*[(\\[#-]?\\s*\\d{1,2}(?![A-Za-z0-9])[)\\]]?|()\\(\\d\\)",
    RegexOption.IGNORE_CASE
)
/** Mots qui ne changent pas la chaîne : pays, qualité, secours, ancien nom. */
private val sameChannelWords = (
    "tv fr france francais vf direct live backup bkp secours bis alt raw vip multi low hq lq sd hd fhd uhd 4k hevc 1080p 720p 3840p 2160p 10bit dolby fps 25fps 50fps 60fps " +
        "25 50 60 tnt sat adsl fibre box original local national ch suisse swiss be belgique belge ca canada quebec plus la chaine l an assemblee nationale public senat ps ex c8 d17 nrj nrj12 series films"
    ).split(' ').toSet()
private val nonAlnumRx = Regex("[^a-z0-9]+")
/** Ce qui, juste après le nom, désigne une AUTRE chaîne : « BFM 2 » n'est pas BFM TV, « W9 Hits » n'est pas W9. */
private val otherChannelRx = Regex("^[^a-z0-9]*(tv[^a-z0-9]*)?([2-9]|hits|max)([^a-z0-9]|$)")

/** Vrai si ce flux désigne bien cette chaîne, et pas une voisine au nom proche. */
private fun FrenchChannelSpec.matches(raw: String, cleanedNorm: String): Boolean {
    if (!matchRx.containsMatchIn(cleanedNorm) || excludeRx?.containsMatchIn(cleanedNorm) == true) return false
    val n = normalize(cleanChannelName(spareNumberRx.replace(raw, "$1")))
    val m = matchRx.find(n) ?: return true
    return !otherChannelRx.containsMatchIn(n.substring(m.range.last + 1))
}

/** Vrai si le nom ne dit rien d'autre que la chaîne : « Canal+ FHD » l'est, « Canal+ Pop » non. */
private fun FrenchChannelSpec.isExact(raw: String): Boolean =
    matchRx.replace(normalize(cleanChannelName(spareNumberRx.replace(raw, "$1"))), " ").split(nonAlnumRx)
        .all { it.isEmpty() || it in sameChannelWords || it == number.toString() }

/** Versions retenues d'une grande chaîne : les noms exacts, et les approchants (« Canal+ Pop ») seulement s'il n'y a rien d'autre. */
private fun <T> FrenchChannelSpec.keepExact(l: List<T>, name: (T) -> String): List<T> = l.filter { isExact(name(it)) }.ifEmpty { l }

/** Pour les tests : versions de cette grande chaîne parmi ces noms. */
internal fun versionsOf(channel: String, names: List<String>): List<String> {
    val spec = FAMOUS_FRENCH_CHANNELS.first { it.canonicalName == channel }
    return spec.keepExact(names.filter { spec.matches(it, normalize(cleanChannelName(it))) }) { it }
}

/** Pour les tests : nom officiel de la première grande chaîne que ce nom désigne, ou null. */
internal fun frenchChannelOf(raw: String): String? =
    normalize(cleanChannelName(raw)).let { n -> FAMOUS_FRENCH_CHANNELS.firstOrNull { it.matches(raw, n) }?.canonicalName }

/** Numéro et nom officiel, pour le lecteur (zapping au pavé numérique). */
internal val FRENCH_CHANNEL_NUMBERS: List<Pair<Int, String>> = FAMOUS_FRENCH_CHANNELS.map { it.number to it.canonicalName }

internal val nonFrTagRx = Regex("(^|[^a-z0-9])(uk|us|usa|de|es|it|pt|ar|arab|tr|nl|pl|ro|ru|al|af|be|ch|ca|suisse|swiss|belge|belgique|quebec|canada|luxembourg)([^a-z0-9]|$)")

internal fun streamQualityScore(rawName: String, isFrCat: Boolean): Int {
    val u = rawName.uppercase()
    var score = if (isFrCat) 100 else 0
    when {
        u.contains("FHD") || u.contains("1080") -> score += 50
        u.contains("HEVC") || u.contains("H265") -> score += 45
        u.contains("4K") || u.contains("UHD") -> score += 42
        u.contains("HD") || u.contains("720") -> score += 35
        u.contains("SD") || u.contains("LQ") -> score += 10
        else -> score += 25
    }
    if (u.contains("BACKUP") || u.contains("BKP") || u.contains(" SECOURS")) score -= 30
    if (u.contains("+1")) score -= 40
    if (nonFrTagRx.containsMatchIn(normalize(rawName))) {
        score -= 200
    } else if (CategoryRules.isFrench(rawName)) {
        score += 5
    }
    return score
}

private class LiveFacet(val key: String, val labelRes: Int, val rx: Regex)

private val musicCategoryRx = Regex("musi(que|c|cal)|concert|clip|radio|mtv|nrj|trace|mcm|mezzo|melody|stingray|rfm|cherie|fun\\s*radio|skyrock|jazz|classique|opera|karaoke|clubbing|dance|hip[\\s-]*hop|rock|pop")

// Facettes calculées sur les noms de catégories (sans accents, en minuscules).
// Sport inclut Ligue 1, Canal+ Live et Coupe du monde ; Jeunesse n'attrape plus Disney+.
private val LIVE_FACETS = listOf(
    LiveFacet("sport", R.string.grp_sport, Regex("sport|foot|bein|dazn|ligue|world\\s*cup|canal\\+?\\s*live|eurosport|equipe|tennis|rugby|f1|ufc|nba|dstv|starz")),
    LiveFacet("cinema", R.string.live_facet_cinema, Regex("cinema|film|serie|box\\s*office|netflix|amazon|prime|disney|ocs|paramount|tcm|vip")),
    LiveFacet("info", R.string.live_facet_news, Regex("info|news|actualit|bfm|cnews|lci")),
    LiveFacet("docu", R.string.facet_docu, Regex("docu|decouverte|nature|histoire|science|planete|geo")),
    LiveFacet("kids", R.string.grp_kids, Regex("enfant|kids|jeunesse|junior|cartoon|nickel|gulli|tiji|manga|toon")),
    LiveFacet("music", R.string.grp_music, musicCategoryRx),
    LiveFacet("intl", R.string.live_facet_intl, Regex("belgique|swiss|suisse|canada|quebec|caraibe|outre|africa|afrique|dstv|international")),
    LiveFacet("arab", R.string.live_facet_arab, Regex("arab|mbc|algerie|tunisie|maroc|shahid|osn|gotv|kurdistan"))
)

private const val TNT_ID = "__tnt__"
private const val MUSIC_ID = "__music__"
private val tntQualityRx = Regex("(^|\\s)france\\s*(fhd|hd|4k|sd)(\\s|$)")
private val spacesRe = Regex("\\s+")

/** Noms propres des catégories de ce fournisseur ; les autres gardent leur nom nettoyé. */
private val LIVE_CATEGORY_TITLES = mapOf(
    "sports fr" to "Sport", "sports live fr" to "Sport · événements", "ligue 1 fr" to "Ligue 1",
    "canal+live" to "Canal+ · événements", "dazn disney+" to "DAZN & LaLiga", "world cup 2026" to "Coupe du monde 2026",
    "france news" to "Info", "france vip" to "Bouquets & thématiques", "france kids" to "Jeunesse", "music tv" to "Musique", "musique" to "Musique",
    "box office fr" to "Box-office", "netflix fr" to "Netflix (chaînes)", "amazon fr" to "Prime Video (chaînes)", "disney fr" to "Disney+ (chaînes)",
    "belgique" to "Belgique", "swiss" to "Suisse", "canada" to "Canada / Québec", "canal+ caraibe" to "Outre-mer & Caraïbes",
    "canal+ afrique" to "Canal+ Afrique", "africa" to "Afrique", "no category" to "Divers", "tnt" to "TNT"
)

fun liveCategoryTitle(raw: String): String = LIVE_CATEGORY_TITLES[normalize(raw).trim()] ?: cleanLiveCategoryName(raw)

/** Ordre d'affichage : TNT, info, bouquets, plateformes, sport, jeunesse, musique, puis les autres chaînes françaises, enfin l'étranger. */
private val LIVE_RANK = listOf(
    "tnt", "france news", "france vip", "box office fr", "netflix fr", "amazon fr", "disney fr",
    "sports fr", "sports live fr", "ligue 1 fr", "canal+live", "dazn disney+", "france kids", "music tv", "musique"
)

private fun liveCategoryRank(c: Category, frIds: Set<String>): Int {
    val n = normalize(c.name).trim()
    val i = LIVE_RANK.indexOf(n)
    return when {
        CategoryRules.isAdult(c.name) -> 1000
        i >= 0 -> i
        c.id in frIds -> 50
        else -> 100
    }
}

/**
 * Unique lecteur léger pour la prévisualisation en direct dans la vignette survolée.
 * Une seule connexion active à la fois (respecte `maxConnections = 1`), muet, coupé dès le lancement du plein écran.
 */
object LivePreviewHost {
    var player: ExoPlayer? = null
        private set
    var activeId by mutableStateOf<String?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    private var activeUrl: String? = null
    private var triedTs = false

    fun start(ctx: android.content.Context, id: String, url: String) {
        if (PlaybackHost.pipActive) return // une petite fenêtre lit déjà : l'aperçu ouvrirait une seconde connexion
        if (activeId == id && player != null) return
        val exo = player ?: run {
            val http = DefaultHttpDataSource.Factory()
                .setUserAgent(NetPrefs.userAgent())
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(8_000)
                .setReadTimeoutMs(10_000)
            ExoPlayer.Builder(ctx.applicationContext, streamXRenderersFactory(ctx.applicationContext))
                .setMediaSourceFactory(DefaultMediaSourceFactory(http))
                .build().also { p ->
                    p.volume = 0f
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setMaxVideoSize(640, 360)
                        .build()
                    p.addListener(object : Player.Listener {
                        override fun onRenderedFirstFrame() {
                            ready = true
                        }
                        override fun onPlayerError(error: PlaybackException) {
                            val u = activeUrl
                            if (!triedTs && u != null && u.endsWith(".m3u8")) {
                                triedTs = true
                                val ts = u.removeSuffix(".m3u8") + ".ts"
                                activeUrl = ts
                                p.setMediaItem(MediaItem.fromUri(ts))
                                p.prepare()
                                p.playWhenReady = true
                            } else {
                                stop()
                            }
                        }
                    })
                    player = p
                }
        }
        exo.stop()
        exo.clearMediaItems()
        activeId = id
        activeUrl = url
        ready = false
        triedTs = false
        exo.setMediaItem(MediaItem.fromUri(url))
        exo.prepare()
        exo.playWhenReady = true
    }

    /** Libère complètement la connexion et le décodeur d'aperçu (garantit 0 connexion résiduelle sur `maxConnections = 1`). */
    fun stop() {
        player?.stop()
        player?.clearMediaItems()
        player?.release()
        player = null
        activeId = null
        activeUrl = null
        ready = false
        triedTs = false
    }
}

private val variantChRx = Regex("(^|[^a-z0-9])(suisse|swiss|ch)([^a-z0-9]|$)")
private val variantBeRx = Regex("(^|[^a-z0-9])(belgique|belge|be)([^a-z0-9]|$)")
private val variantCaRx = Regex("(^|[^a-z0-9])(quebec|canada|ca)([^a-z0-9]|$)")

private fun variantLabel(raw: String): String {
    val base = extractQualityBadge(raw) ?: run {
        val u = raw.uppercase()
        if (u.contains("SD") || u.contains("LQ")) "SD" else "Standard"
    }
    val n = normalize(raw)
    val region = when {
        variantChRx.containsMatchIn(n) -> "CH"
        variantBeRx.containsMatchIn(n) -> "BE"
        variantCaRx.containsMatchIn(n) -> "CA"
        else -> null
    }
    return if (region != null) "$base · $region" else base
}

private fun buildVariants(sorted: List<Item>): List<LiveVariant> {
    val seen = HashMap<String, Int>()
    return sorted.map { it ->
        val base = variantLabel(it.name)
        val n = (seen[base] ?: 0) + 1
        seen[base] = n
        val label = if (n == 1) base else "$base $n"
        LiveVariant(it.id, label, it.name)
    }
}

/**
 * Une carte par chaîne : les versions SD / HD / FHD / 4K d'une même chaîne sont regroupées, la meilleure qualité est lancée
 * en premier et les autres servent de secours si elle ne démarre pas ou sont choisissables manuellement.
 */
fun groupLiveQualities(items: List<Item>): List<Item> {
    val groups = LinkedHashMap<String, MutableList<Item>>()
    for (it in items) {
        val key = spacesRe.replace(normalize(cleanChannelName(it.name)), "").ifEmpty { it.id }
        groups.getOrPut(key) { ArrayList() }.add(it)
    }
    return groups.values.map { g ->
        if (g.size == 1) g[0] else {
            val sorted = g.sortedByDescending { streamQualityScore(it.name, false) }
            sorted[0].copy(alts = sorted.drop(1).map { it.id }, variants = buildVariants(sorted))
        }
    }
}

/** Lance une chaîne en gardant la rangée comme liste de zapping (CH+/CH−, numéro, dernière chaîne) et ses qualités. */
fun openLiveZap(
    ctx: android.content.Context,
    account: Account,
    item: Item,
    list: List<Item>,
    /** Qualité choisie à la main ; null : la meilleure, et le lecteur change seul si elle accroche. */
    chosenId: String? = null
) {
    LivePreviewHost.stop()
    val idx = list.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
    val from = (idx - 150).coerceAtLeast(0)
    val to = (idx + 150).coerceAtMost(list.size)
    val zap = list.subList(from, to).map { ch ->
        ZapItem(
            LiveTntNumbers.nameById[ch.id] ?: cleanChannelName(ch.name),
            streamUrl(account, "live", ch.id, "m3u8"),
            ch.alts.map { a -> streamUrl(account, "live", a, "m3u8") },
            ch.variants.map { v -> streamUrl(account, "live", v.id, "m3u8") to v.label },
            num = LiveTntNumbers.byId[ch.id] ?: 0
        )
    }
    val allIds = (listOf(item.id) + item.alts).distinct()
    val startId = chosenId ?: item.id
    val altIds = allIds.filter { it != startId }
    ctx.startActivity(
        playIntent(
            ctx,
            streamUrl(account, "live", startId, "m3u8"),
            cleanChannelName(item.name),
            true,
            item.image,
            alts = altIds.map { streamUrl(account, "live", it, "m3u8") },
            zap = zap,
            zapIdx = idx - from,
            variants = item.variants.map { v -> streamUrl(account, "live", v.id, "m3u8") to v.label }
        ).putExtra("pinned", chosenId != null)
    )
}
/** Numéro TNT des grandes chaînes françaises repérées dans le bouquet, par identifiant de flux (pour le zapping par numéro). */
object LiveTntNumbers {
    @Volatile var byId: Map<String, Int> = emptyMap()
    /** Nom officiel (« Canal+ », « France 2 »…), le nettoyage des noms retirant parfois le « + ». */
    @Volatile var nameById: Map<String, String> = emptyMap()
}

data class FeaturedFrenchChannel(val number: Int, val canonicalName: String, val item: Item)

internal class LiveComputedData(
    val frIds: Set<String> = emptySet(),
    val tntIds: Set<String> = emptySet(),
    val tntItems: List<Item> = emptyList(),
    val featuredFrench: List<FeaturedFrenchChannel> = emptyList(),
    val musicExtraItems: List<Item> = emptyList(),
    val hasMusicCat: Boolean = false
)

/**
 * Cache mémoire haute performance pour « TV en direct » :
 * - Regroupement SD/HD/FHD/4K (`groupLiveQualities`) calculé hors du fil principal et mis en cache par catégorie.
 * - Grandes chaînes françaises (TNT & Canal+) calculées en UNE SEULE passe (37x plus rapide) et gardées en RAM.
 * - Chaînes musicales françaises hors bouquet Musique extraites et regroupées automatiquement.
 */
object LiveCatalogCache {
    private var cachedStamp: Pair<Int, Int>? = null
    private var cachedData: LiveComputedData? = null
    private var groupedStamp = -1
    private val groupedByCat = java.util.concurrent.ConcurrentHashMap<String, List<Item>>(128)

    @Synchronized
    internal fun peekData(cv: Int, hv: Int): LiveComputedData? =
        if (cachedStamp == (cv to hv)) cachedData else null

    @Synchronized
    private fun storeData(cv: Int, hv: Int, d: LiveComputedData) {
        cachedStamp = cv to hv
        cachedData = d
    }

    fun peekGrouped(cv: Int, catId: String): List<Item>? {
        synchronized(this) {
            if (groupedStamp != cv) {
                groupedByCat.clear()
                groupedStamp = cv
                return null
            }
        }
        return groupedByCat[catId]
    }

    fun groupedForCategory(cv: Int, catId: String, raw: List<Item>): List<Item> {
        peekGrouped(cv, catId)?.let { return it }
        val g = groupLiveQualities(raw)
        synchronized(this) {
            if (groupedStamp != cv) {
                groupedByCat.clear()
                groupedStamp = cv
            }
        }
        groupedByCat[catId] = g
        return g
    }

    internal fun computeData(cats: List<Category>, hidden: Set<String>): LiveComputedData {
        val rawVisible = cats.filter { it.id !in hidden }
        if (rawVisible.isEmpty()) return LiveComputedData()

        val frIds = CategoryRules.frenchIds(Kind.LIVE, cats)
        val tntIds = rawVisible.filter { tntQualityRx.containsMatchIn(normalize(it.name)) }.mapTo(HashSet()) { it.id }
        val nonAdultCatIds = rawVisible.filter { !CategoryRules.isAdult(it.name) }.mapTo(HashSet()) { it.id }
        val frCatIds = rawVisible.filter { it.id in frIds && !CategoryRules.isAdult(it.name) }.mapTo(HashSet()) { it.id }
        val nonFrCatIds = rawVisible.filter { nonFrTagRx.containsMatchIn(normalize(it.name)) }.mapTo(HashSet()) { it.id }
        val musicCatIds = rawVisible.filter { !CategoryRules.isAdult(it.name) && musicCategoryRx.containsMatchIn(normalize(it.name)) }.mapTo(HashSet()) { it.id }

        val allStreams = Catalog.list(Kind.LIVE)
        if (allStreams.isEmpty()) {
            return LiveComputedData(frIds = frIds, tntIds = tntIds, hasMusicCat = musicCatIds.isNotEmpty())
        }

        val tntRaw = if (tntIds.isEmpty()) emptyList() else allStreams.filter { it.cat in tntIds }.map { it.toItem() }
        val tntItems = if (tntRaw.isEmpty()) emptyList() else groupLiveQualities(tntRaw)

        // Extraction en UNE SEULE passe des grandes chaînes françaises (au lieu de 37 boucles complètes)
        val buckets = Array(FAMOUS_FRENCH_CHANNELS.size) { ArrayList<Pair<Entry, Int>>() }
        val existingMusicNames = HashSet<String>()
        val extraMusicCandidates = ArrayList<Item>()

        for (e in allStreams) {
            if (e.cat !in nonAdultCatIds) continue
            if (e.cat in musicCatIds) {
                existingMusicNames.add(spacesRe.replace(normalize(cleanChannelName(e.name)), ""))
            }
            val normRaw = normalize(e.name)
            if (e.cat in nonFrCatIds || nonFrTagRx.containsMatchIn(normRaw)) continue

            val cleanedNorm = normalize(cleanChannelName(e.name))
            for (i in FAMOUS_FRENCH_CHANNELS.indices) {
                val spec = FAMOUS_FRENCH_CHANNELS[i]
                if (!spec.matches(e.name, cleanedNorm)) continue
                val s = streamQualityScore(e.name, e.cat in frCatIds) + (if (e.image != null) 15 else 0)
                buckets[i].add(e to s)
            }

            if (e.cat !in musicCatIds && HubMatcher.matchesEntryTitle(HubTheme.MUSIC, Kind.LIVE, e.name) && !nonFrTagRx.containsMatchIn(normRaw)) {
                extraMusicCandidates.add(e.toItem())
            }
        }

        val featured = ArrayList<FeaturedFrenchChannel>(FAMOUS_FRENCH_CHANNELS.size)
        for (i in FAMOUS_FRENCH_CHANNELS.indices) {
            val matched = FAMOUS_FRENCH_CHANNELS[i].keepExact(buckets[i]) { it.first.name }
            if (matched.isNotEmpty()) {
                val spec = FAMOUS_FRENCH_CHANNELS[i]
                val sorted = matched.sortedByDescending { it.second }.map { it.first.toItem() }.distinctBy { it.id }
                val best = if (sorted.size == 1) sorted[0] else sorted[0].copy(
                    alts = sorted.drop(1).map { it.id },
                    variants = buildVariants(sorted)
                )
                featured.add(FeaturedFrenchChannel(spec.number, spec.canonicalName, best))
            }
        }

        val filteredExtraMusic = extraMusicCandidates.filter {
            spacesRe.replace(normalize(cleanChannelName(it.name)), "") !in existingMusicNames
        }
        val musicExtraItems = if (filteredExtraMusic.isEmpty()) emptyList() else groupLiveQualities(filteredExtraMusic)

        LiveTntNumbers.byId = HashMap<String, Int>().apply {
            for (f in featured) (listOf(f.item.id) + f.item.alts).forEach { putIfAbsent(it, f.number) }
        }
        LiveTntNumbers.nameById = HashMap<String, String>().apply {
            for (f in featured) (listOf(f.item.id) + f.item.alts).forEach { putIfAbsent(it, f.canonicalName) }
        }
        return LiveComputedData(
            frIds = frIds,
            tntIds = tntIds,
            tntItems = tntItems,
            featuredFrench = featured,
            musicExtraItems = musicExtraItems,
            hasMusicCat = musicCatIds.isNotEmpty()
        )
    }

    /** Ajoute à des chaînes leurs autres qualités et flux de secours (hors du fil principal). */
    internal fun enrich(cv: Int, data: LiveComputedData, items: List<Item>): List<Item> {
        // Par chacune de ses versions : un favori n'est pas forcément la meilleure.
        val known = HashMap<String, Item>()
        for (it in data.featuredFrench.map { f -> f.item } + data.tntItems) (listOf(it.id) + it.alts).forEach { id -> known.putIfAbsent(id, it) }
        return items.map { base ->
            val rich = known[base.id]
                ?: Catalog.itemsInCategory(Kind.LIVE, base.cat)?.let { raw ->
                    groupedForCategory(cv, base.cat, raw).firstOrNull { it.id == base.id || base.id in it.alts }
                }
            if (rich == null) base else base.copy(
                alts = (listOf(rich.id) + rich.alts).filter { it != base.id }, variants = rich.variants
            )
        }
    }

    /** Flux du bouquet portant cet identifiant, avec toutes ses versions (les cartes des favoris ou de la recherche ne les connaissent pas). */
    internal suspend fun withVersions(ctx: android.content.Context, id: String): Item? {
        val e = Catalog.list(Kind.LIVE).firstOrNull { it.id == id } ?: return null
        val cv = Catalog.version
        val data = getOrCompute(cv, HiddenVersion.v, Catalog.categoriesOf(Kind.LIVE).orEmpty(), HiddenStore.load(ctx, Kind.LIVE))
        return enrich(cv, data, listOf(e.toItem())).first()
    }

    /**
     * Retrouve dans le bouquet les chaînes les plus regardées ([keys], voir [LiveStats]) : une carte par chaîne, sans les catégories
     * masquées ni adultes. Le numéro vaut 0 hors des grandes chaînes françaises.
     */
    internal fun mostWatched(keys: List<String>, cv: Int, data: LiveComputedData, hidden: Set<String>, max: Int = 12): List<FeaturedFrenchChannel> {
        if (keys.isEmpty()) return emptyList()
        val wanted = keys.toHashSet()
        val adult = Catalog.categoriesOf(Kind.LIVE).orEmpty().filter { CategoryRules.isAdult(it.name) }.mapTo(HashSet()) { it.id }
        val found = HashMap<String, Entry>()
        for (e in Catalog.list(Kind.LIVE)) {
            if (e.cat in hidden || e.cat in adult) continue
            val k = LiveStats.key(e.id)
            if (k in wanted) found.putIfAbsent(k, e)
        }
        val featured = HashMap<String, FeaturedFrenchChannel>()
        for (f in data.featuredFrench) (listOf(f.item.id) + f.item.alts).forEach { featured.putIfAbsent(it, f) }
        return keys.mapNotNull { found[it] }.map { e ->
            featured[e.id] ?: enrich(cv, data, listOf(e.toItem())).first().let { FeaturedFrenchChannel(0, cleanChannelName(it.name), it) }
        // Un même flux peut représenter deux chaînes (« LCP / France 4 ») : une seule carte, sinon deux clés identiques dans la rangée.
        }.distinctBy { normalize(it.canonicalName) }.distinctBy { it.item.id }.take(max)
    }

    suspend fun prewarm(ctx: android.content.Context) {
        val cv = Catalog.version
        val hv = HiddenVersion.v
        if (peekData(cv, hv) != null) return
        val cats = Catalog.categoriesOf(Kind.LIVE) ?: return
        if (Catalog.list(Kind.LIVE).isEmpty()) return
        withContext(Dispatchers.Default) {
            val hidden = HiddenStore.load(ctx, Kind.LIVE)
            if (peekData(cv, hv) == null) {
                storeData(cv, hv, computeData(cats, hidden))
            }
        }
    }

    internal suspend fun getOrCompute(cv: Int, hv: Int, cats: List<Category>, hidden: Set<String>): LiveComputedData {
        peekData(cv, hv)?.let { return it }
        return withContext(Dispatchers.Default) {
            peekData(cv, hv) ?: computeData(cats, hidden).also { storeData(cv, hv, it) }
        }
    }
}

private class LiveFocusHolder {
    var item by mutableStateOf<Item?>(null)
    var displayName by mutableStateOf<String?>(null)
    var channelNum by mutableStateOf<Int?>(null)
}

/**
 * Bandeau « À l'antenne » en verre fumé sous les filtres : affiche en entier le programme en cours,
 * les horaires, la progression et le programme suivant de la chaîne survolée (sans rogner l'aperçu vidéo).
 */
@Composable
private fun LiveOnAirBar(
    account: Account,
    holder: LiveFocusHolder,
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    val isCompact = LocalIsCompact.current
    val isTouch = LocalIsTouch.current
    val ch = holder.item
    val displayName = holder.displayName
    val chNum = holder.channelNum
    val fv = FavVersion.v
    val isFav = remember(ch?.id, fv) { ch != null && Favorites.contains(ctx, Kind.LIVE, ch.id) }
    val cleanName = remember(ch?.name, displayName) { displayName ?: ch?.let { cleanChannelName(it.name) } ?: "" }
    val quality = remember(ch?.name) { ch?.let { extractQualityBadge(it.name) } }

    val epgPair by produceState<Pair<Epg?, Epg?>>(null to null, ch?.id, account.activeOrigin) {
        value = null to null
        if (ch != null && !account.isM3u) {
            delay(220)
            value = EpgNow.currentAndNext(account, ch.id)
        }
    }

    val shape = RoundedCornerShape(13.dp)
    val (cur, next) = epgPair
    Row(
        modifier
            .fillMaxWidth()
            .height(if (isCompact) 44.dp else 52.dp)
            .clip(shape)
            .background(Color(0xB31C1D21))
            .border(0.8.dp, Color(0x28FFFFFF), shape)
            .padding(horizontal = if (isCompact) 12.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (ch == null) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(SX.Turquoise))
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.live_on_air_idle),
                color = SX.Muted,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            return@Row
        }

        // Bloc gauche : pastille direct + numéro + nom de chaîne + qualité
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (isFav) Color(0xFFF472B6) else SX.Turquoise)
            )
            Spacer(Modifier.width(8.dp))
            if (chNum != null) {
                Text(
                    text = chNum.toString(),
                    color = SX.Turquoise,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color(0x243DE0C5))
                        .padding(horizontal = 5.5.dp, vertical = 1.dp)
                )
                Spacer(Modifier.width(7.dp))
            }
            Text(
                text = cleanName,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (quality != null) {
                Spacer(Modifier.width(7.dp))
                val isUhd = quality == "4K"
                Text(
                    text = quality,
                    color = if (isUhd) SX.Gold else Color(0xFFD6DCFA),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (isUhd) Color(0x2EF6C244) else Color(0x1EFFFFFF))
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                )
            }
            if (isFav) {
                Spacer(Modifier.width(6.dp))
                Icon(Icons.Filled.Favorite, null, tint = Color(0xFFF472B6), modifier = Modifier.size(13.dp))
            }
        }

        // Séparateur vertical subtil
        Box(
            Modifier
                .padding(horizontal = 14.dp)
                .width(1.dp)
                .height(24.dp)
                .background(Color(0x28FFFFFF))
        )

        // Bloc central : programme en cours en entier + horaires + progression + programme suivant
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            if (cur != null) {
                val df = remember { java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT) }
                val frac = ((System.currentTimeMillis() - cur.startMs).toFloat() / (cur.endMs - cur.startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = cur.title,
                        color = Color.White,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = df.format(java.util.Date(cur.startMs)) + " – " + df.format(java.util.Date(cur.endMs)),
                        color = SX.Text2,
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                    Spacer(Modifier.width(10.dp))
                    Box(
                        Modifier
                            .width(72.dp)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(Color(0x2EFFFFFF))
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(frac)
                                .height(3.dp)
                                .background(Brush.horizontalGradient(listOf(SX.Turquoise, Color(0xFF38BDF8))))
                        )
                    }
                }
                if (next != null && !isCompact) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.epg_next) + " · " + df.format(java.util.Date(next.startMs)) + "  " + next.title,
                        color = SX.Muted,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Text(
                    text = stringResource(R.string.live_on_air_no_epg),
                    color = SX.Muted,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (!isTouch && !isCompact) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = stringResource(R.string.live_hint_options),
                color = SX.Muted,
                fontSize = 10.5.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(0x16FFFFFF))
                    .border(0.6.dp, Color(0x24FFFFFF), RoundedCornerShape(50))
                    .padding(horizontal = 9.dp, vertical = 3.dp)
            )
        }
    }
}

@Composable
fun LiveTvScreen(account: Account, onDetail: OpenDetail) {
    val ctx = LocalContext.current
    val isCompact = LocalIsCompact.current
    val padH = if (isCompact) 14.dp else 28.dp
    var managing by remember { mutableStateOf(false) }
    var wasManaging by remember { mutableStateOf(false) }
    val notifySub = LocalNotifySubScreen.current
    LaunchedEffect(managing) {
        notifySub(managing)
        if (managing) wasManaging = true
    }
    val manageFocus = rememberSafeFocus()
    val firstChipFocus = rememberSafeFocus()
    // Grille des programmes plein écran (EpgGrid.kt) : s'affiche par-dessus la page, le focus revient à la puce « Guide TV » à la fermeture.
    var showGuide by remember { mutableStateOf(false) }
    var wasGuide by remember { mutableStateOf(false) }
    val guideFocus = rememberSafeFocus()
    LaunchedEffect(showGuide) {
        if (showGuide) {
            notifySub(true)
            wasGuide = true
        } else if (wasGuide) {
            wasGuide = false
            notifySub(false)
            kotlinx.coroutines.delay(60)
            guideFocus.focusReliably()
        }
    }
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(Unit) {
        onDispose { LivePreviewHost.stop() }
    }
    DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) LivePreviewHost.stop()
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(managing) {
        if (!managing && wasManaging) {
            wasManaging = false
            kotlinx.coroutines.delay(50)
            manageFocus.focusReliably()
        }
    }
    if (managing) {
        BackHandler { managing = false }
        CategoriesScreen(Kind.LIVE, account, R.string.live) { managing = false }
        return
    }

    val open: (Item) -> Unit = remember(ctx, account, onDetail) { { openItem(ctx, account, Kind.LIVE, it, onDetail) } }
    val zapOpen: (Item, List<Item>) -> Unit = remember(ctx, account) { { it, l -> openLiveZap(ctx, account, it, l) } }
    val cv = Catalog.version
    val hv = HiddenVersion.v
    val fv = FavVersion.v
    var cats by remember(account, cv) { mutableStateOf(Catalog.categoriesOf(Kind.LIVE)) }
    var failed by remember(account) { mutableStateOf(false) }
    // Incrémenté par « Réessayer » pour relancer le chargement des catégories.
    var retryTick by remember(account) { mutableStateOf(0) }
    val hidden = remember(managing, hv) { HiddenStore.load(ctx, Kind.LIVE) }

    LaunchedEffect(account, retryTick) {
        if (cats == null) {
            val r = Catalog.ensureCategories(account, ctx.cacheDir, Kind.LIVE)
            if (r == null) failed = true else cats = r
        }
    }

    var facet by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    // État de la chaîne survolée isolé : déplacer le curseur ne recompose plus LiveTvScreen ni la LazyColumn.
    val focusHolder = remember { LiveFocusHolder() }
    val onFocusCh: (Item) -> Unit = remember(focusHolder) {
        { it ->
            focusHolder.item = it
            focusHolder.displayName = null
            focusHolder.channelNum = null
        }
    }
    val onFocusFeatured: (FeaturedFrenchChannel) -> Unit = remember(focusHolder) {
        { f ->
            focusHolder.item = f.item
            focusHolder.displayName = f.canonicalName
            focusHolder.channelNum = f.number
        }
    }

    val liveData by produceState(LiveCatalogCache.peekData(cv, hv) ?: LiveComputedData(), cats, cv, hv, hidden) {
        val c = cats ?: return@produceState
        value = LiveCatalogCache.getOrCompute(cv, hv, c, hidden)
    }

    // Chaînes favorites visibles, affichées aussitôt puis enrichies avec les variantes de qualité / flux de secours du catalogue.
    // Le regroupement d'une catégorie peut prendre des centaines de millisecondes : jamais sur le fil de l'interface.
    val favBase = remember(fv, hv, hidden) {
        Favorites.load(ctx)
            .filter { it.kind == Kind.LIVE.key && it.cat !in hidden }
            .map { it.toItem() to normalize(cleanChannelName(it.name)) }.sortedBy { it.second }.map { it.first }
    }
    val favRich by produceState(emptyMap<String, Item>(), favBase, cv, liveData) {
        value = withContext(Dispatchers.Default) { LiveCatalogCache.enrich(cv, liveData, favBase) }.associateBy { it.id }
    }
    val favLive = remember(favBase, favRich) { favBase.map { favRich[it.id] ?: it } }

    // « Mes chaînes les plus regardées » : temps réellement passé ces 30 derniers jours, sur ce profil.
    val lsv = LiveStats.version
    val mostWatched by produceState(emptyList<FeaturedFrenchChannel>(), lsv, cv, hidden, liveData, account) {
        value = withContext(Dispatchers.Default) { LiveCatalogCache.mostWatched(LiveStats.top(ctx), cv, liveData, hidden) }
    }

    val frIds = liveData.frIds
    val tntIds = liveData.tntIds
    val tntItems = liveData.tntItems
    val featuredFrench = liveData.featuredFrench
    val musicExtraItems = liveData.musicExtraItems

    val rawVisible = remember(cats, hidden) { cats?.filter { it.id !in hidden } }
    val visibleCats = remember(rawVisible, frIds, tntIds, liveData.hasMusicCat, musicExtraItems.isNotEmpty()) {
        rawVisible?.let { list ->
            // On retire les bouquets bruts FRANCE SD/HD/FHD/4K qui font doublon avec « Grandes chaînes françaises (TNT & Canal+) ».
            var base = list.filter { it.id !in tntIds }
            if (!liveData.hasMusicCat && musicExtraItems.isNotEmpty()) base = base + Category(MUSIC_ID, "Musique")
            base.map { it to liveCategoryRank(it, frIds) }.sortedBy { it.second }.map { it.first }
        }
    }

    val normCats = remember(visibleCats) { visibleCats?.associate { it.id to normalize(it.name) } ?: emptyMap() }
    val availableFacets = remember(visibleCats, normCats, musicExtraItems.isNotEmpty()) {
        if (visibleCats == null) emptyList()
        else LIVE_FACETS.filter { f ->
            (f.key == "music" && musicExtraItems.isNotEmpty()) ||
                visibleCats.any { f.rx.containsMatchIn(normCats[it.id] ?: "") }
        }
    }

    val theme = navThemeOf(NavIconType.LIVE)

    Box(
        Modifier
            .fillMaxSize()
            .tvPageEntry(firstChipFocus)
            .pageGlow {
                drawRect(
                    Brush.radialGradient(
                        listOf(theme.c1.copy(alpha = 0.25f), Color.Transparent),
                        center = Offset(size.width * 0.78f, size.height * 0.14f),
                        radius = size.width * 0.48f
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        listOf(theme.c2.copy(alpha = 0.18f), Color.Transparent),
                        center = Offset(size.width * 0.24f, size.height * 0.20f),
                        radius = size.width * 0.38f
                    )
                )
            }
    ) {
        Column(Modifier.fillMaxSize().padding(top = if (isCompact) 12.dp else 20.dp)) {
            PageHeader(
                NavIconType.LIVE, stringResource(R.string.live), stringResource(R.string.live_subtitle),
                modifier = Modifier.padding(horizontal = padH),
                // Réglage de la liste, à part des filtres.
                trailing = {
                    ActionChip(
                        stringResource(R.string.cat_manage),
                        Modifier.safeFocusTarget(manageFocus).tvDownTarget(firstChipFocus),
                        icon = Icons.Outlined.Tune
                    ) { managing = true }
                }
            )
            Spacer(Modifier.height(8.dp))

            // Barre de filtres thématiques + favoris
            LazyRow(
                Modifier.tvUpAction(manageFocus),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                contentPadding = PaddingValues(horizontal = padH, vertical = 4.dp)
            ) {
                item(key = "all") {
                    SelectChip(stringResource(R.string.facet_all), facet == null, Modifier.safeFocusTarget(firstChipFocus)) { facet = null }
                }
                if (!account.isM3u) {
                    item(key = "epg_guide") {
                        SelectChip(
                            stringResource(R.string.epgg_title), false, Modifier.safeFocusTarget(guideFocus),
                            icon = Icons.Outlined.CalendarMonth
                        ) { LivePreviewHost.stop(); showGuide = true }
                    }
                }
                if (favLive.isNotEmpty()) {
                    item(key = "favs") {
                        SelectChip(stringResource(R.string.favorites) + " (${favLive.size})", facet == "favs", icon = androidx.compose.material.icons.Icons.Filled.Favorite) { facet = "favs" }
                    }
                }
                if (featuredFrench.isNotEmpty()) {
                    item(key = "fr_top") {
                        SelectChip(stringResource(R.string.live_fr_top_chip), facet == "fr_top") { facet = "fr_top" }
                    }
                }
                items(availableFacets, key = { it.key }) { f ->
                    SelectChip(stringResource(f.labelRes), facet == f.key) { facet = f.key }
                }
            }
            if (!isCompact) {
                Spacer(Modifier.height(6.dp))
                LiveOnAirBar(account = account, holder = focusHolder, modifier = Modifier.padding(horizontal = padH))
            }
            Spacer(Modifier.height(6.dp))

            when {
                visibleCats == null && failed -> LoadErrorRetry(stringResource(R.string.cat_error), Modifier.padding(start = padH)) {
                    failed = false
                    retryTick++
                }
                visibleCats == null -> Text(
                    stringResource(R.string.cat_loading),
                    color = SX.Muted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(start = padH)
                )
                visibleCats.isEmpty() -> Text(
                    stringResource(R.string.cat_none_visible),
                    color = SX.Muted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(start = padH)
                )
                else -> {
                    val activeFacet = availableFacets.firstOrNull { it.key == facet }
                    val shownCats = remember(visibleCats, facet, activeFacet, normCats, frIds) {
                        when {
                            facet == "favs" -> emptyList()
                            facet == "fr_top" -> visibleCats.filter { (it.id in frIds || it.id == MUSIC_ID) && !CategoryRules.isAdult(it.name) }
                            activeFacet != null -> visibleCats.filter { activeFacet.rx.containsMatchIn(normCats[it.id] ?: "") }
                            else -> visibleCats
                        }
                    }
                    val frItems = remember(featuredFrench) { featuredFrench.map { it.item } }
                    val rowH = if (isCompact) 114.dp else 128.dp

                    // Favoris et chaînes les plus regardées arrivent un peu après l'ouverture : on reste tout en haut tant qu'on n'a pas touché à la liste.
                    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
                    var userMoved by androidx.compose.runtime.saveable.rememberSaveable(facet) { mutableStateOf(false) }
                    LaunchedEffect(favLive.size, mostWatched.size, featuredFrench.size, facet) {
                        if (!userMoved) listState.scrollToItem(0)
                    }
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth().onFocusChanged { if (it.hasFocus) userMoved = true },
                        state = listState,
                        contentPadding = PaddingValues(start = padH, top = 4.dp, bottom = 20.dp)
                    ) {
                        // 1. Mes chaînes favorites — Épinglées dès l'arrivée sur TV en direct
                        if (favLive.isNotEmpty() && (facet == null || facet == "favs")) {
                            item(key = "fav_live", contentType = "live_row") {
                                Row(
                                    Modifier.padding(bottom = 3.dp, end = padH),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        Modifier
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(SXFocus.SelectedFill)
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Icon(androidx.compose.material.icons.Icons.Filled.Favorite, null, tint = Color.White, modifier = Modifier.size(11.dp))
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(R.string.favs_live),
                                        color = Color.White,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                val favFocus = remember { BooleanArray(1) }
                                LazyRow(
                                    Modifier.height(rowH).onFocusChanged { favFocus[0] = it.hasFocus }.bleedStart(padH),
                                    state = rememberRowStartState(favLive, favFocus),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    contentPadding = PaddingValues(horizontal = padH, vertical = 10.dp)
                                ) {
                                    items(favLive, key = { "fav_" + it.id }) { ch ->
                                        LiveChannelCard(
                                            item = ch,
                                            rowKey = "fav",
                                            showNow = true,
                                            deepNow = true,
                                            onFocus = { onFocusCh(ch) },
                                            onPickVariant = { v -> openLiveZap(ctx, account, ch, favLive, chosenId = v.id) },
                                            onClick = { zapOpen(ch, favLive) }
                                        )
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                        }

                        // 2. Les chaînes réellement regardées ces 30 derniers jours
                        if (mostWatched.size >= 3 && facet == null) {
                            item(key = "most_watched", contentType = "live_row") {
                                Text(
                                    text = stringResource(R.string.live_most_watched),
                                    color = Color.White,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(bottom = 3.dp, end = padH)
                                )
                                val mwItems = remember(mostWatched) { mostWatched.map { it.item } }
                                val mwFocus = remember { BooleanArray(1) }
                                LazyRow(
                                    Modifier.height(rowH).onFocusChanged { mwFocus[0] = it.hasFocus }.bleedStart(padH),
                                    state = rememberRowStartState(mwItems, mwFocus),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    contentPadding = PaddingValues(horizontal = padH, vertical = 10.dp)
                                ) {
                                    items(mostWatched, key = { "mw_" + it.item.id }) { ch ->
                                        LiveChannelCard(
                                            item = ch.item,
                                            displayName = ch.canonicalName,
                                            channelNum = ch.number.takeIf { it > 0 },
                                            rowKey = "mw",
                                            showNow = true,
                                            deepNow = true,
                                            onFocus = { if (ch.number > 0) onFocusFeatured(ch) else onFocusCh(ch.item) },
                                            onPickVariant = { v -> openLiveZap(ctx, account, ch.item, mwItems, chosenId = v.id) },
                                            onClick = { zapOpen(ch.item, mwItems) }
                                        )
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                        }

                        // 3. Rangée vedette : Les grandes chaînes françaises (TNT & Canal+)
                        if (featuredFrench.isNotEmpty() && (facet == null || facet == "fr_top")) {
                            item(key = "featured_french", contentType = "live_row") {
                                Row(
                                    Modifier.padding(bottom = 3.dp, end = padH),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = stringResource(R.string.live_fr_top_title),
                                        color = Color.White,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                val frFocus = remember { BooleanArray(1) }
                                LazyRow(
                                    Modifier.height(rowH).onFocusChanged { frFocus[0] = it.hasFocus }.bleedStart(padH),
                                    state = rememberRowStartState(frItems, frFocus),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    contentPadding = PaddingValues(horizontal = padH, vertical = 10.dp)
                                ) {
                                    itemsIndexed(featuredFrench, key = { _, ch -> "fr_" + ch.number + "_" + ch.item.id }) { _, ch ->
                                        LiveChannelCard(
                                            item = ch.item,
                                            displayName = ch.canonicalName,
                                            channelNum = ch.number,
                                            rowKey = "fr",
                                            showNow = true,
                                            deepNow = true,
                                            onFocus = { onFocusFeatured(ch) },
                                            onPickVariant = { v -> openLiveZap(ctx, account, ch.item, frItems, chosenId = v.id) },
                                            onClick = { zapOpen(ch.item, frItems) }
                                        )
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                        }

                        // 4. Toutes les catégories TV en direct (catégories françaises en tête, dont Musique)
                        items(shownCats, key = { it.id }, contentType = { "live_cat" }) { c ->
                            LiveCategoryShelf(
                                account, c, "", onFocusCh, open,
                                itemsOverride = when (c.id) {
                                    TNT_ID -> tntItems
                                    MUSIC_ID -> musicExtraItems
                                    else -> null
                                },
                                french = c.id == TNT_ID || c.id == MUSIC_ID || c.id in frIds,
                                onOpenZap = zapOpen,
                                showNow = true
                            )
                        }

                        // 5. Dans la catégorie « Musique », affiche aussi les chaînes musicales françaises rangées ailleurs dans le bouquet
                        if (facet == "music" && liveData.hasMusicCat && musicExtraItems.isNotEmpty()) {
                            item(key = "music_extra_live", contentType = "live_cat") {
                                LiveCategoryShelf(
                                    account = account,
                                    cat = Category("__music_extra__", stringResource(R.string.hub_music_live)),
                                    hubTag = "",
                                    onFocusItem = onFocusCh,
                                    onOpen = open,
                                    itemsOverride = musicExtraItems,
                                    french = true,
                                    onOpenZap = zapOpen
                                )
                            }
                        }
                    }
                }
            }
        }
        if (showGuide) {
            val guideChannels = remember(featuredFrench, favLive) {
                featuredFrench.map { GridChannel(it.item, it.number, it.canonicalName) } +
                    favLive.map { GridChannel(it, LiveTntNumbers.byId[it.id] ?: 0, cleanChannelName(it.name)) }
            }
            EpgGridScreen(account, guideChannels) { showGuide = false }
        }
    }
}

/**
 * État de défilement d'une rangée de chaînes : redémarre toujours au début (carte 1 alignée sur le titre) quand la liste
 * est (re)construite, tant que le focus n'est pas dans la rangée. Sans cela, une LazyRow qui reçoit sa liste en plusieurs temps
 * (chargement, regroupement des qualités, rafraîchissement du catalogue) garde l'élément « premier visible » par sa clé et
 * peut se retrouver décalée, sa première carte à moitié sous la barre latérale.
 */
@Composable
private fun rememberRowStartState(list: List<Item>?, focusInRow: BooleanArray): LazyListState {
    val state = rememberLazyListState()
    // Signature de la liste, conservée quand la rangée sort puis revient à l'écran : on ne remet au début
    // que si le contenu a réellement changé (rechargement, regroupement des qualités), pas à chaque recomposition.
    val sig = list?.let { l -> l.size * 31 + (l.firstOrNull()?.id?.hashCode() ?: 0) }
    var lastSig by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(sig) }
    LaunchedEffect(sig) {
        if (sig == lastSig) return@LaunchedEffect
        lastSig = sig
        if (!focusInRow[0] && (state.firstVisibleItemIndex != 0 || state.firstVisibleItemScrollOffset != 0)) {
            state.scrollToItem(0)
        }
    }
    return state
}

@Composable
fun LiveCategoryShelf(
    account: Account,
    cat: Category,
    hubTag: String = "",
    onFocusItem: (Item) -> Unit,
    onOpen: (Item) -> Unit,
    itemsOverride: List<Item>? = null,
    french: Boolean? = null,
    onOpenZap: ((Item, List<Item>) -> Unit)? = null,
    showNow: Boolean = false
) {
    val cv = Catalog.version
    val inMemory = remember(cat.id, cv) { if (itemsOverride != null) null else Catalog.itemsInCategory(Kind.LIVE, cat.id) }
    var netData by remember(cat.id) { mutableStateOf(if (itemsOverride != null) null else ItemCache.get(Kind.LIVE, cat.id)) }
    var failed by remember(cat.id) { mutableStateOf(false) }
    val data = itemsOverride ?: inMemory ?: netData

    LaunchedEffect(cat.id, inMemory, itemsOverride) {
        if (itemsOverride == null && inMemory == null && netData == null) {
            val r = XtreamApi.items(account, Kind.LIVE, cat.id)
            if (r == null) failed = true else { ItemCache.put(Kind.LIVE, cat.id, r); netData = r }
        }
    }

    val cleanCatTitle = remember(cat.name) { liveCategoryTitle(cat.name) }
    // Une carte par chaîne (SD / HD / FHD / 4K regroupés), lu depuis le cache mémoire ou calculé hors du fil principal.
    val initialGrouped = remember(cv, cat.id, itemsOverride) {
        itemsOverride ?: LiveCatalogCache.peekGrouped(cv, cat.id)
    }
    val grouped by produceState<List<Item>?>(initialGrouped, cv, cat.id, data, itemsOverride) {
        value = when {
            itemsOverride != null -> itemsOverride
            data == null -> null
            else -> LiveCatalogCache.peekGrouped(cv, cat.id)
                ?: withContext(Dispatchers.Default) { LiveCatalogCache.groupedForCategory(cv, cat.id, data) }
        }
    }

    val isCompact = LocalIsCompact.current
    val padH = if (isCompact) 14.dp else 28.dp
    val rowH = if (isCompact) 114.dp else 128.dp
    // Dans Musique / Enfants, une rangée qui porte le nom de la page répète le titre : on la laisse sans intitulé.
    val redundant = hubTag.isNotEmpty() && normalize(cleanCatTitle).trim() in setOf("musique", "music", "enfants", "kids", "enfant")
    Row(
        Modifier.padding(bottom = if (redundant) 0.dp else 2.dp, end = padH),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!redundant) Text(
            text = cleanCatTitle,
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }

    Box(Modifier.height(rowH)) {
        val l = if (hubTag == "kids") grouped?.filter { !HubExclusions.isExcluded(it.name) } else grouped
        if (l != null) {
            if (l.isEmpty()) {
                Text(stringResource(R.string.items_empty), color = SX.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            } else {
                val focusInRow = remember { BooleanArray(1) }
                val rowState = rememberRowStartState(l, focusInRow)
                LazyRow(
                    Modifier.onFocusChanged { focusInRow[0] = it.hasFocus }.bleedStart(padH),
                    state = rowState,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(horizontal = padH, vertical = 10.dp)
                ) {
                    items(l, key = { it.id }) { ch ->
                        val ctx = LocalContext.current
                        LiveChannelCard(
                            item = ch,
                            hubTag = hubTag,
                            rowKey = cat.id,
                            showNow = showNow,
                            onFocus = { onFocusItem(ch) },
                            onPickVariant = { v -> openLiveZap(ctx, account, ch, l, chosenId = v.id) },
                            onClick = { if (onOpenZap != null) onOpenZap(ch, l) else onOpen(ch) }
                        )
                    }
                }
            }
        } else {
            Text(
                stringResource(if (failed) R.string.items_error else R.string.cat_loading),
                color = SX.Muted,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
    }
    Spacer(Modifier.height(10.dp))
}

/** « Ce n'est pas la bonne chaîne » : écarte ce flux, passe à une autre version de la chaîne s'il y en a une, et prévient. */
private suspend fun reportWrongStream(ctx: android.content.Context, item: Item, rowKey: String, hubTag: String, leaveCard: () -> Unit) {
    val known = withContext(Dispatchers.Default) { LiveCatalogCache.withVersions(ctx, item.id) }
    if (known == null) {
        Toast.makeText(ctx, ctx.getString(R.string.live_wrong_unknown), Toast.LENGTH_LONG).show()
        return
    }
    val next = known.variants.ifEmpty { item.variants }.firstOrNull { it.id != item.id }
    WrongStreams.add(ctx, item.id, known.name)
    // Dans « les plus regardées », les favoris ou la recherche, aucune nouvelle carte ne remplace forcément celle-ci.
    if (next != null && rowKey.isNotEmpty() && rowKey != "mw") WrongStreams.expectFocus("$rowKey|${next.id}")
    else { delay(150); leaveCard() } // la carte va disparaître : la sélection passe à sa voisine, pas au menu
    Catalog.refreshLive()
    // Le favori suit la version gardée.
    if (Favorites.contains(ctx, Kind.LIVE, item.id)) {
        Favorites.toggle(ctx, Kind.LIVE, item, hubTag)
        if (next != null && !Favorites.contains(ctx, Kind.LIVE, next.id)) Favorites.toggle(ctx, Kind.LIVE, known.copy(id = next.id, name = next.name), hubTag)
    }
    Toast.makeText(
        ctx,
        if (next != null) ctx.getString(R.string.live_wrong_next, next.label) else ctx.getString(R.string.live_wrong_removed),
        Toast.LENGTH_LONG
    ).show()
}

/**
 * Carte de chaîne TV en direct inspirée de myCANAL / Apple TV :
 * - Clic OK = lance le direct
 * - Appui long OK (ou touche Menu) = ouvre la modale d'options (Ajouter / Retirer des favoris, Regarder le direct)
 */
@Composable
fun LiveChannelCard(
    item: Item,
    displayName: String? = null,
    channelNum: Int? = null,
    hubTag: String = "",
    /** Rangée de la carte : la même chaîne peut figurer dans plusieurs. */
    rowKey: String = "",
    /** Affiche le programme en cours même quand la carte n'est pas survolée ([deepNow] : quitte à lire le guide complet). */
    showNow: Boolean = false,
    deepNow: Boolean = false,
    modifier: Modifier = Modifier,
    onFocus: (() -> Unit)? = null,
    onPickVariant: ((LiveVariant) -> Unit)? = null,
    onClick: () -> Unit
) {
    val ctx = LocalContext.current
    val isCompact = LocalIsCompact.current
    val lowRam = LocalLowRamMode.current
    val prefVer = PlayerPrefs.version
    val previewEnabled = remember(lowRam, prefVer) { PlayerPrefs.livePreview(ctx, lowRam) }
    val fv = FavVersion.v
    val isFav = remember(item.id, fv) { Favorites.contains(ctx, Kind.LIVE, item.id) }
    val shape = RoundedCornerShape(13.dp)
    val w = if (isCompact) 156.dp else 186.dp
    val h = if (isCompact) 94.dp else 108.dp
    val cleanName = remember(item.name, displayName) { displayName ?: cleanChannelName(item.name) }
    val quality = remember(item.name) { extractQualityBadge(item.name) }
    var showMenu by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    // Portée de l'activité, pas de la carte : celle-ci disparaît justement quand le flux est écarté.
    val wrongScope = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycleScope
    val cardFocus = rememberSafeFocus()
    val kidsMode = LocalKidsMode.current
    val focusMgr = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(item.id) {
        val me = "$rowKey|${item.id}"
        repeat(10) {
            if (WrongStreams.refocus != me) return@LaunchedEffect
            cardFocus.tryFocus()
            delay(80)
            if (focused) WrongStreams.refocus = null
        }
    }
    // Programme en cours (cache partagé avec LiveOnAirBar) pour la fine jauge de progression en bas de la carte.
    val activeAcc = LocalActiveAccount.current
    val acc = activeAcc ?: remember { AccountStore.load(ctx) }
    // Sur les autres cartes, il n'est demandé que si elles restent à l'écran, et jamais en mode allégé.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val nowOnCard = showNow && !lowRam && acc != null && !acc.isM3u
    val prog by produceState<Epg?>(null, item.id, focused, nowOnCard) {
        if (acc == null || acc.isM3u || (!focused && !nowOnCard)) { value = null; return@produceState }
        delay(if (focused) 280 else 600)
        while (true) {
            lifecycle.withStarted { } // rien n'est demandé au fournisseur pendant qu'un film ou une chaîne est à l'écran
            val e = EpgNow.forCard(acc, item.id, focused, deepNow || focused)
            value = e
            if (e == null) break
            // Programme suivant dès la fin de celui-ci, sans attendre un nouveau passage sur la carte.
            delay((e.endMs - System.currentTimeMillis() + 5_000L).coerceAtLeast(5_000L))
        }
    }
    // Prévisualisation vidéo muette dans la vignette si l'utilisateur s'arrête ~900 ms dessus.
    LaunchedEffect(item.id, focused, previewEnabled, showMenu) {
        if (focused && previewEnabled && !showMenu && acc != null) {
            delay(900)
            LivePreviewHost.start(ctx, item.id, streamUrl(acc, "live", item.id, "m3u8"))
        } else if ((!focused || showMenu) && LivePreviewHost.activeId == item.id) {
            LivePreviewHost.stop()
        }
    }

    if (showMenu) {
        val sub = buildList {
            add(stringResource(R.string.badge_live))
            if (channelNum != null) add("N° $channelNum")
            if (quality != null) add(quality)
        }.joinToString("  ·  ")

        val actions = buildList {
            add(
                QuickAction(
                    label = stringResource(if (isFav) R.string.action_remove_fav else R.string.action_add_fav),
                    icon = if (isFav) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    accent = Color(0xFFEC4899),
                    onSelect = { Favorites.toggle(ctx, Kind.LIVE, item, hubTag) }
                )
            )
            if (item.variants.size > 1 && onPickVariant != null) {
                item.variants.take(4).forEach { v ->
                    add(
                        QuickAction(
                            label = stringResource(R.string.live_watch_quality, v.label),
                            icon = Icons.Filled.PlayArrow,
                            accent = if (v.label.startsWith("4K")) SX.Gold else Color.White,
                            onSelect = { onPickVariant(v) }
                        )
                    )
                }
            } else {
                add(
                    QuickAction(
                        label = stringResource(R.string.action_watch_live),
                        icon = Icons.Filled.PlayArrow,
                        accent = Color.White,
                        onSelect = onClick
                    )
                )
            }
            // Pas dans un profil enfant : les Réglages, seul endroit où l'annuler, n'y sont pas accessibles.
            if (!kidsMode) add(
                QuickAction(
                    label = stringResource(R.string.live_wrong),
                    icon = Icons.Outlined.ErrorOutline,
                    accent = Color.White,
                    onSelect = { wrongScope.launch { reportWrongStream(ctx, item, rowKey, hubTag) { focusMgr.moveFocus(androidx.compose.ui.focus.FocusDirection.Right) || focusMgr.moveFocus(androidx.compose.ui.focus.FocusDirection.Left) } } }
                )
            )
        }

        QuickActionModal(
            title = cleanName,
            subtitle = sub,
            image = item.image,
            landscapeImage = true,
            actions = actions,
            onDismiss = { showMenu = false }
        )
    }

    val previewing = focused && previewEnabled && !showMenu && LivePreviewHost.activeId == item.id && LivePreviewHost.player != null
    val previewReady = previewing && LivePreviewHost.ready

    Box(
        modifier
            .width(w)
            .height(h)
            .onFocusChanged { focused = it.hasFocus; if (it.hasFocus) onFocus?.invoke() }
            .safeFocusTarget(cardFocus)
            .tvFocus(
                shape = shape,
                cornerRadius = 12.dp,
                scale = 1.06f,
                onLongClick = { showMenu = true },
                onClick = onClick
            )
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(SX.Surface, SX.SurfaceLow)
                )
            )
            .border(1.dp, Color(0x1FFFFFFF), shape)
    ) {
        if (previewing) {
            AndroidView(
                factory = { c ->
                    (LayoutInflater.from(c).inflate(R.layout.preview_player_view, null, false) as PlayerView).apply {
                        player = LivePreviewHost.player
                    }
                },
                update = { pv ->
                    if (pv.player !== LivePreviewHost.player) pv.player = LivePreviewHost.player
                },
                onRelease = { pv -> pv.player = null },
                modifier = Modifier.fillMaxSize()
            )
        }
        // Zone centrale du logo avec marges franches pour ne jamais toucher les badges N° / FHD ni le bandeau bas.
        if (!previewReady) Box(
            Modifier
                .fillMaxSize()
                .padding(start = 24.dp, end = 24.dp, top = if (nowOnCard) 18.dp else 22.dp, bottom = if (nowOnCard) 43.dp else 30.dp)
                .background(
                    Brush.radialGradient(
                        listOf(
                            Color(0x14FFFFFF),
                            Color.Transparent
                        ),
                        radius = 120f
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            val logoUrl = ChannelLogos.logo(item.name, item.image, canonicalName = displayName)
            if (!logoUrl.isNullOrBlank()) {
                NetImage(
                    url = logoUrl,
                    widthDp = 124.dp,
                    heightDp = 46.dp,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(6.dp))
                )
            } else {
                Text(
                    text = cleanName.take(14),
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }

        // En haut à gauche : N° de chaîne TNT et/ou badge Favori ♥
        Row(
            Modifier
                .align(Alignment.TopStart)
                .padding(7.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (channelNum != null) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color(0xCC0B0D19))
                        .border(0.6.dp, Color(0x40FFFFFF), RoundedCornerShape(5.dp))
                        .padding(horizontal = 5.5.dp, vertical = 1.5.dp)
                ) {
                    Text(
                        text = channelNum.toString(),
                        color = Color.White,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            if (isFav) FavBadge(size = 20.dp)
        }

        // Badge qualité (4K / FHD / HEVC / HD) en haut à droite
        if (quality != null) {
            val isUhd = quality == "4K"
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(7.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (isUhd) Color(0x33F6C244) else Color(0xB80B0D19))
                    .border(
                        0.6.dp,
                        if (isUhd) Color(0x80F6C244) else Color(0x38FFFFFF),
                        RoundedCornerShape(5.dp)
                    )
                    .padding(horizontal = 5.dp, vertical = 1.5.dp)
            ) {
                Text(
                    text = quality,
                    color = if (isUhd) SX.Gold else Color(0xFFD6DCFA),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Pied de carte discret : dégradé léger sur l'aperçu vidéo (ne coupe plus l'image en deux), nom de chaîne + fine jauge EPG.
        val cur = if (focused) prog else null
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    if (previewReady) {
                        Brush.verticalGradient(listOf(Color.Transparent, Color(0x99090B16), Color(0xEB090B16)))
                    } else {
                        Brush.verticalGradient(listOf(Color(0xD9090B16), Color(0xF0090B16)))
                    }
                )
                .padding(start = 10.dp, end = 10.dp, top = if (previewReady) 12.dp else 5.dp, bottom = 5.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(if (isFav) Color(0xFFF472B6) else SX.Turquoise)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = cleanName,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            // Hauteur réservée dès le départ : le logo ne bouge pas quand le programme arrive.
            if (nowOnCard) Text(
                text = prog?.title.orEmpty(),
                color = SX.Text2,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 11.dp)
            )
            if (cur != null) {
                Spacer(Modifier.height(if (nowOnCard) 2.dp else 4.dp))
                val frac = ((System.currentTimeMillis() - cur.startMs).toFloat() / (cur.endMs - cur.startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
                Box(Modifier.fillMaxWidth().height(2.5.dp).clip(CircleShape).background(Color(0x33FFFFFF))) {
                    Box(
                        Modifier
                            .fillMaxWidth(frac)
                            .height(2.5.dp)
                            .background(Brush.horizontalGradient(listOf(SX.Turquoise, Color(0xFF38BDF8))))
                    )
                }
            }
        }
    }
}
