package eu.streamx.app

import androidx.lifecycle.lifecycleScope
import android.app.ActivityManager
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.allowRgb565
import coil3.request.crossfade
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.text.Cue
import androidx.media3.ui.SubtitleView
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.io.File
import java.security.SecureRandom
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Garde la trace du dernier plantage sur la télé : l'écran Réglages permet de la copier pour le dépannage. */
class StreamXApplication : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        NetPrefs.init(this)
        PerfPrefs.init(this)
        WrongStreams.init(this)
        LiveTimeshift.cleanupStale(cacheDir)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val stamp = DateFormat.getDateTimeInstance().format(Date())
                val secrets = AccountStore.all(this).flatMap { listOf(it.pass, it.user) }
                File(filesDir, "last_crash.txt").writeText(
                    "$stamp · v${BuildConfig.VERSION_NAME}\n" + Redact.text(android.util.Log.getStackTraceString(e).take(4000), secrets)
                )
            } catch (_: Exception) {
            }
            previous?.uncaughtException(t, e)
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        // Vérification TLS normale (certificats et noms d'hôte contrôlés par Android) : plus de « tout accepter ».
        val okHttpClient = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                    .build()
                chain.proceed(req)
            }
            .build()

        val modest = PerfPrefs.isLite(this)
        return ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, if (modest) 0.10 else 0.14)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "image_cache").toOkioPath())
                    .maxSizeBytes(64L * 1024L * 1024L)
                    .build()
            }
            .allowRgb565(modest)
            .crossfade(!modest)
            .build()
    }
}

private fun crashFile(c: Context) = File(c.filesDir, "last_crash.txt")

/**
 * Réglage de performance propre à chaque appareil TV (enregistré localement sur la télé, indépendant du compte) :
 * - "auto" : détecte automatiquement les clés TV modestes (<= 2 Go de RAM ou Android < 10)
 * - "high" : Qualité maximale (tous les effets de verre, halos lumineux, fondus et animations)
 * - "lite" : Mode allégé (coupe les halos de fond, calques Offscreen et animations lourdes pour les clés TV moins puissantes)
 */
object PerfPrefs {
    private const val PREFS = "streamx_perf"
    private const val KEY_MODE = "mode"
    private const val KEY_MIGRATED_HIGH_60 = "migrated_high_60"
    var version by mutableIntStateOf(0)

    /** Migration unique à la mise à jour : repasse l'appareil en « Qualité max » (tout en laissant le choix modifiable ensuite). */
    fun init(c: Context) {
        val sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!sp.getBoolean(KEY_MIGRATED_HIGH_60, false)) {
            sp.edit()
                .putString(KEY_MODE, "high")
                .putBoolean(KEY_MIGRATED_HIGH_60, true)
                .apply()
            version++
        }
    }

    fun mode(c: Context): String =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MODE, "high") ?: "high"

    fun setMode(c: Context, m: String) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MODE, m)
            .putBoolean(KEY_MIGRATED_HIGH_60, true)
            .apply()
        version++
    }

    fun isHardwareModest(c: Context): Boolean {
        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (am?.isLowRamDevice == true || Build.VERSION.SDK_INT < 29) return true
        return try {
            val mi = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(mi)
            // Clés TV d'entrée de gamme (1 Go à 2 Go de RAM)
            mi.totalMem in 1L..(2_150L * 1024L * 1024L)
        } catch (_: Exception) {
            false
        }
    }

    fun isLite(c: Context): Boolean = when (mode(c)) {
        "lite" -> true
        "high" -> false
        else -> isHardwareModest(c)
    }
}

private fun deviceLabel(): String {
    val mfg = Build.MANUFACTURER.trim().replaceFirstChar { it.uppercase() }
    val model = Build.MODEL.trim()
    return if (mfg.isEmpty() || model.startsWith(mfg, ignoreCase = true)) model else "$mfg $model"
}

private fun supportText(c: Context, account: Account, info: AccountInfo?): String = buildString {
    append("StreamX ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
    append("Android ").append(Build.VERSION.RELEASE).append(" · ").append(deviceLabel()).append('\n')
    append("Serveur : ").append(account.server.substringAfter("://").substringBefore("/")).append('\n')
    append("Profil : ").append(account.label.take(2)).append("***\n")
    append("Statut : ").append(info?.status ?: "?").append(" · connexions max ").append(info?.maxConnections ?: 0).append('\n')
    append("Catalogue : films ").append(Catalog.list(Kind.VOD).size).append(", séries ").append(Catalog.list(Kind.SERIES).size)
        .append(", chaînes ").append(Catalog.list(Kind.LIVE).size).append('\n')
    val f = crashFile(c)
    if (f.exists()) append("--- dernier incident ---\n").append(Redact.text(f.readText().take(1500), listOf(account.pass, account.user)))
}

@Composable
private fun SettingSection(label: String) {
    Text(
        label.uppercase(), color = SX.Overline, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.3.sp,
        modifier = Modifier.padding(start = 6.dp, top = 12.dp, bottom = 5.dp)
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingRow(
    title: String,
    subtitle: String? = null,
    badge: String? = null,
    badgeColor: Color = SX.Text2,
    badgeBg: Color = badgeColor.copy(alpha = 0.15f),
    content: @Composable RowScope.() -> Unit
) {
    val shape = RoundedCornerShape(SX.RTile)
    val isCompact = LocalIsCompact.current
    var within by remember { mutableStateOf(false) }
    val boxMod = Modifier
        .fillMaxWidth()
        .onFocusChanged { within = it.hasFocus }
        .background(if (within) Color(0x1FFFFFFF) else Color(0x0FFFFFFF), shape)
        .drawBehind {
            if (within) {
                val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawBehind)) }
                clipPath(path) { drawRect(Color.White, size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height)) }
            }
        }
        .padding(horizontal = if (isCompact) 14.dp else 16.dp, vertical = 11.dp)

    if (isCompact) {
        Column(boxMod) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text = title, color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                if (badge != null) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(badgeBg)
                            .border(0.6.dp, badgeColor.copy(alpha = 0.4f), RoundedCornerShape(50))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text(text = badge, color = badgeColor, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(text = subtitle, color = SX.Muted, fontSize = 11.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(9.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
                content = content
            )
        }
        return
    }

    Row(boxMod, verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier
                .weight(1f)
                .padding(end = 16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (badge != null) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(badgeBg)
                            .border(0.6.dp, badgeColor.copy(alpha = 0.4f), RoundedCornerShape(50))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = badge,
                            color = badgeColor,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = SX.Muted,
                    fontSize = 10.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        // En arrivant sur la ligne (Haut/Bas), le focus va à l'option active, pas à la puce la plus proche.
        val entry = rememberSafeFocus()
        Row(
            Modifier.tvPageEntry(entry),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val scope = this
            androidx.compose.runtime.CompositionLocalProvider(LocalChipEntry provides entry) { scope.content() }
        }
    }
}

@Composable
private fun SettingUpdateRow() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val update = UpdateState.info
    var checking by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(-1) }
    var failed by remember { mutableStateOf(false) }
    var needsPermission by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(SX.RTile)
    val isCompact = LocalIsCompact.current
    var within by remember { mutableStateOf(false) }

    val rowMod = Modifier
        .fillMaxWidth()
        .onFocusChanged { within = it.hasFocus }
        .then(
            if (update != null) {
                Modifier
                    .background(Color(0x2EFFFFFF), shape)
            } else {
                Modifier.background(if (within) Color(0x1FFFFFFF) else Color(0x0FFFFFFF), shape)
            }
        )
        .drawBehind {
            if (within) {
                val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawBehind)) }
                clipPath(path) { drawRect(Color.White, size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height)) }
            }
        }
        .padding(horizontal = if (isCompact) 14.dp else 16.dp, vertical = 11.dp)

    val infoBlock: @Composable (Modifier) -> Unit = { mod ->
        Column(mod) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.set_update),
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.width(8.dp))
                if (update != null) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(SXFocus.SelectedFill)
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "v" + update.versionName,
                            color = Color.White,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x18FFFFFF))
                            .border(0.6.dp, Color(0x2EFFFFFF), RoundedCornerShape(50))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "v" + BuildConfig.VERSION_NAME,
                            color = SX.Text2,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
            if (update != null) {
                val english = Locale.getDefault().language == "en"
                val notes = if (english) update.notesEn else update.notesFr
                Text(
                    text = if (notes.isNotBlank()) notes else stringResource(R.string.update_available, update.versionName),
                    color = SX.Text2,
                    fontSize = 10.5.sp,
                    maxLines = if (isCompact) 3 else 1,
                    overflow = TextOverflow.Ellipsis
                )
                val status = when {
                    failed -> stringResource(R.string.update_failed)
                    needsPermission -> stringResource(R.string.update_permission)
                    progress >= 0 -> stringResource(R.string.update_downloading, progress)
                    else -> null
                }
                if (status != null) {
                    Text(
                        text = status,
                        color = if (failed) SX.Danger else SX.Text2,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                if (progress in 0..100) {
                    Spacer(Modifier.height(3.dp))
                    Box(
                        Modifier
                            .fillMaxWidth(0.6f)
                            .height(3.5.dp)
                            .clip(CircleShape)
                            .background(Color(0x33FFFFFF))
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth((progress / 100f).coerceIn(0.02f, 1f))
                                .fillMaxHeight()
                                .background(Color.White)
                        )
                    }
                }
            } else {
                Text(
                    text = stringResource(
                        if (checking) R.string.update_checking else R.string.update_up_to_date,
                        BuildConfig.VERSION_NAME
                    ),
                    color = SX.Muted,
                    fontSize = 10.5.sp
                )
            }
        }
    }

    val actionBlock: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            if (update != null) {
                PillButton(stringResource(R.string.update_install), true) {
                    if (progress < 0) {
                        failed = false
                        needsPermission = false
                        progress = 0
                        scope.launch {
                            val apk = Updater.download(ctx, update) { progress = it }
                            progress = -1
                            if (apk == null) failed = true else if (!Updater.install(ctx, apk)) needsPermission = true
                        }
                    }
                }
            } else {
                ActionChip(stringResource(if (checking) R.string.update_checking else R.string.update_check_btn)) {
                    if (!checking) {
                        checking = true
                        scope.launch {
                            UpdateState.info = Updater.check()
                            checking = false
                        }
                    }
                }
            }
        }
    }

    if (isCompact) {
        Column(rowMod) {
            infoBlock(Modifier.fillMaxWidth())
            Spacer(Modifier.height(9.dp))
            actionBlock()
        }
    } else {
        Row(rowMod, verticalAlignment = Alignment.CenterVertically) {
            infoBlock(Modifier.weight(1f).padding(end = 16.dp))
            actionBlock()
        }
    }
}

/** Aperçu en direct du style des sous-titres : la vraie SubtitleView de Media3, avec le même code d'application que le lecteur. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun SubtitlePreviewRow(size: String, bg: String, pos: String) {
    val shape = RoundedCornerShape(SX.RTile)
    val sample = stringResource(R.string.sub_preview_text)
    Column(
        Modifier
            .fillMaxWidth()
            .background(Color(0x0FFFFFFF), shape)
            .padding(horizontal = 16.dp, vertical = 11.dp)
    ) {
        Text(stringResource(R.string.sub_preview_label), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(7.dp))
        AndroidView(
            factory = { c -> SubtitleView(c) },
            update = { v ->
                SubtitleStyle.apply(v, size, bg, pos)
                v.setCues(listOf(Cue.Builder().setText(sample).build()))
            },
            modifier = Modifier
                .width(320.dp)
                .height(180.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF3A4A6B), Color(0xFF1B2238))))
        )
    }
}

/** « 5467875780… » devient « 54••••27 » : l'identifiant ne s'affiche jamais en entier à l'écran. */
fun maskLabel(s: String): String = if (s.length <= 4) s else s.take(2) + "••••" + s.takeLast(2)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun AccountScreen(
    account: Account,
    profiles: List<Account>,
    onSwitch: (Account) -> Unit,
    onAddProfile: () -> Unit,
    onUpdateAccount: (Account, AccountInfo?) -> Unit,
    onOpenM3u: () -> Unit,
    onSwitchProfile: () -> Unit = {},
    onLogout: () -> Unit,
    restoreM3uTick: Int = 0
) {
    val info = LocalAccountInfo.current
    val ctx = LocalContext.current
    val isCompact = LocalIsCompact.current
    val activeViewer = LocalViewerProfile.current
    val vpVer = ViewerProfileStore.version
    val viewerCount = remember(account.ns, vpVer) { ViewerProfileStore.loadAll(ctx, account).size }
    val pendingUpdate = UpdateState.info
    var audio by remember { mutableStateOf(PlayerPrefs.audio(ctx)) }
    var subs by remember { mutableStateOf(PlayerPrefs.subs(ctx)) }
    var uaPreset by remember(NetPrefs.version) { mutableStateOf(NetPrefs.preset(ctx)) }
    var subSize by remember { mutableStateOf(SubtitleStyle.size(ctx)) }
    var subBg by remember { mutableStateOf(SubtitleStyle.background(ctx)) }
    var subPos by remember { mutableStateOf(SubtitleStyle.position(ctx)) }
    var showSend by remember { mutableStateOf(false) }
    var showReceive by remember { mutableStateOf(false) }
    val sendFocus = rememberSafeFocus()
    val receiveFocus = rememberSafeFocus()
    var appLang by remember { mutableStateOf(AppLang.get(ctx)) }
    var perfMode by remember(PerfPrefs.version) { mutableStateOf(PerfPrefs.mode(ctx)) }
    val isLiteActive = LocalLowRamMode.current
    var livePreview by remember(isLiteActive) { mutableStateOf(PlayerPrefs.livePreview(ctx, isLiteActive)) }
    var crash by remember { mutableStateOf(crashFile(ctx).takeIf { it.exists() }?.readText()?.lineSequence()?.firstOrNull()) }
    val theme = navThemeOf(NavIconType.SETTINGS)
    // Saisie du code parental : "new1" (nouveau) -> "new2" (confirmation) ; "old" (ancien code) -> "new1" ; "remove" (code actuel).
    var pinStep by remember { mutableStateOf("") }
    var pinFirst by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }
    var showServers by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    val firstFocus = rememberSafeFocus()
    val serversFocus = rememberSafeFocus()
    val m3uFocus = rememberSafeFocus()
    val removeFocus = rememberSafeFocus()
    val parentalFocus = rememberSafeFocus()
    LaunchedEffect(Unit) { scrollState.scrollTo(0) }
    LaunchedEffect(restoreM3uTick) {
        if (restoreM3uTick > 0) {
            delay(50)
            m3uFocus.focusReliably()
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .pageGlow {
                drawRect(
                    Brush.radialGradient(
                        listOf(theme.c1.copy(alpha = 0.24f), Color.Transparent),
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
        Column(
            Modifier
                .fillMaxSize()
                .padding(
                    start = if (isCompact) 14.dp else 26.dp,
                    end = if (isCompact) 14.dp else 26.dp,
                    top = if (isCompact) 12.dp else 16.dp,
                    bottom = 24.dp
                )
                .verticalScroll(scrollState)
                .focusProperties { enter = { firstFocus.orDefault() } }
                .focusGroup()
        ) {
            // En-tête compact Réglages
            PageHeader(
                NavIconType.SETTINGS, stringResource(R.string.settings),
                trailing = if (pendingUpdate == null) null else ({
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xFFF59E0B))
                            .padding(horizontal = 9.dp, vertical = 2.5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(5.5.dp).clip(CircleShape).background(SXFocus.On))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = stringResource(R.string.update_available, pendingUpdate.versionName),
                            color = SXFocus.On,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                })
            )
            Spacer(Modifier.height(10.dp))

            // Groupe : Compte
            SettingSection(stringResource(R.string.set_sec_account))
            // 1. Profil & Abonnement
            SettingRow(
                title = stringResource(R.string.profile_title, maskLabel(account.label)),
                subtitle = if (account.isM3u) "Playlist M3U · " + originDisplay(account.activeOrigin) else originDisplay(account.activeOrigin),
                badge = expiryShort(info),
                badgeColor = if (account.isM3u) SX.Turquoise else SX.Gold
            ) {
                profiles.forEachIndexed { idx, p ->
                    SelectChip(
                        stringResource(R.string.profile_n, idx + 1),
                        p.sameProfile(account),
                        modifier = if (idx == 0) Modifier.safeFocusTarget(firstFocus) else Modifier
                    ) {
                        if (!p.sameProfile(account)) onSwitch(p)
                    }
                }
                ActionChip(
                    stringResource(R.string.add_profile),
                    modifier = if (profiles.isEmpty()) Modifier.safeFocusTarget(firstFocus) else Modifier
                ) { onAddProfile() }
                ActionChip(stringResource(R.string.remove_profile), Modifier.safeFocusTarget(removeFocus)) { confirmLogout = true }
            }

            Spacer(Modifier.height(7.dp))
            // 1a. Profils spectateurs (Qui regarde ?)
            val viewerBadge = (activeViewer?.name ?: stringResource(R.string.viewer_default_name)) +
                if (viewerCount > 1) " · $viewerCount" else ""
            SettingRow(
                title = stringResource(R.string.set_viewers),
                subtitle = stringResource(R.string.set_viewers_sub),
                badge = viewerBadge,
                badgeColor = SX.Turquoise
            ) {
                ActionChip(stringResource(R.string.viewer_switch_btn)) { onSwitchProfile() }
            }

            Spacer(Modifier.height(7.dp))
            // 1b. Serveurs & Miroirs de secours
            val mirrorCount = (account.allOrigins.size - 1).coerceAtLeast(0)
            val serversSub = if (mirrorCount > 0) {
                stringResource(R.string.servers_sub_count, originDisplay(account.activeOrigin), mirrorCount)
            } else {
                stringResource(R.string.servers_sub_none, originDisplay(account.activeOrigin))
            }
            SettingRow(
                title = stringResource(R.string.set_servers),
                subtitle = serversSub,
                badge = if (mirrorCount > 0) stringResource(R.string.servers_badge, mirrorCount + 1) else null,
                badgeColor = SX.Turquoise
            ) {
                ActionChip(stringResource(R.string.servers_manage), Modifier.safeFocusTarget(serversFocus)) { showServers = true }
            }

            Spacer(Modifier.height(7.dp))
            // 6. Listes M3U
            SettingRow(
                title = stringResource(R.string.m3u),
                subtitle = stringResource(R.string.m3u_desc)
            ) {
                ActionChip(stringResource(R.string.m3u_open), Modifier.safeFocusTarget(m3uFocus)) { onOpenM3u() }
            }

            Spacer(Modifier.height(7.dp))
            // 6b. Contrôle parental : code + mode enfant
            val pv = ParentalStore.version
            val hasPin = remember(pv) { ParentalStore.hasPin(ctx) }
            SettingRow(
                title = stringResource(R.string.set_parental),
                subtitle = stringResource(R.string.parental_desc),
                badge = if (hasPin) stringResource(R.string.parental_on) else null,
                badgeColor = SX.Turquoise
            ) {
                if (!hasPin) {
                    ActionChip(stringResource(R.string.pin_set), Modifier.safeFocusTarget(parentalFocus)) { pinStep = "new1"; pinError = false }
                } else {
                    ActionChip(stringResource(R.string.kids_enable), Modifier.safeFocusTarget(parentalFocus)) { ParentalStore.setKids(ctx, true) }
                    ActionChip(stringResource(R.string.pin_change)) { pinStep = "old"; pinError = false }
                    ActionChip(stringResource(R.string.pin_remove)) { pinStep = "remove"; pinError = false }
                }
            }
            Spacer(Modifier.height(7.dp))
            SettingSection(stringResource(R.string.set_sec_playback))
            // 4. Langues : Voix
            SettingRow(
                title = stringResource(R.string.pref_audio),
                subtitle = stringResource(R.string.pref_audio_sub)
            ) {
                LangPicker(audio, listOf("orig" to stringResource(R.string.lang_orig)), { audio = it; PlayerPrefs.setAudio(ctx, it) })
            }

            Spacer(Modifier.height(7.dp))
            // 5. Langues : Sous-titres
            SettingRow(
                title = stringResource(R.string.pref_subs),
                subtitle = stringResource(R.string.pref_subs_sub)
            ) {
                LangPicker(
                    subs,
                    listOf("auto" to stringResource(R.string.subs_auto), "off" to stringResource(R.string.subs_off)),
                    { subs = it; PlayerPrefs.setSubs(ctx, it) }
                )
            }

            Spacer(Modifier.height(7.dp))
            // 5a. Style des sous-titres : taille, fond, position, avec aperçu en direct
            SettingRow(
                title = stringResource(R.string.set_sub_size),
                subtitle = stringResource(R.string.set_sub_size_sub)
            ) {
                SelectChip(stringResource(R.string.sub_size_small), subSize == SubtitleStyle.SIZE_SMALL) { subSize = SubtitleStyle.SIZE_SMALL; SubtitleStyle.setSize(ctx, subSize) }
                SelectChip(stringResource(R.string.sub_size_normal), subSize == SubtitleStyle.SIZE_NORMAL) { subSize = SubtitleStyle.SIZE_NORMAL; SubtitleStyle.setSize(ctx, subSize) }
                SelectChip(stringResource(R.string.sub_size_large), subSize == SubtitleStyle.SIZE_LARGE) { subSize = SubtitleStyle.SIZE_LARGE; SubtitleStyle.setSize(ctx, subSize) }
                SelectChip(stringResource(R.string.sub_size_xlarge), subSize == SubtitleStyle.SIZE_XLARGE) { subSize = SubtitleStyle.SIZE_XLARGE; SubtitleStyle.setSize(ctx, subSize) }
            }
            Spacer(Modifier.height(7.dp))
            SettingRow(
                title = stringResource(R.string.set_sub_bg),
                subtitle = stringResource(R.string.set_sub_bg_sub)
            ) {
                SelectChip(stringResource(R.string.sub_bg_none), subBg == SubtitleStyle.BG_NONE) { subBg = SubtitleStyle.BG_NONE; SubtitleStyle.setBackground(ctx, subBg) }
                SelectChip(stringResource(R.string.sub_bg_shadow), subBg == SubtitleStyle.BG_SHADOW) { subBg = SubtitleStyle.BG_SHADOW; SubtitleStyle.setBackground(ctx, subBg) }
                SelectChip(stringResource(R.string.sub_bg_band), subBg == SubtitleStyle.BG_BAND) { subBg = SubtitleStyle.BG_BAND; SubtitleStyle.setBackground(ctx, subBg) }
            }
            Spacer(Modifier.height(7.dp))
            SettingRow(
                title = stringResource(R.string.set_sub_pos),
                subtitle = stringResource(R.string.set_sub_pos_sub)
            ) {
                SelectChip(stringResource(R.string.sub_pos_bottom), subPos == SubtitleStyle.POS_BOTTOM) { subPos = SubtitleStyle.POS_BOTTOM; SubtitleStyle.setPosition(ctx, subPos) }
                SelectChip(stringResource(R.string.sub_pos_higher), subPos == SubtitleStyle.POS_HIGHER) { subPos = SubtitleStyle.POS_HIGHER; SubtitleStyle.setPosition(ctx, subPos) }
            }
            Spacer(Modifier.height(7.dp))
            SubtitlePreviewRow(subSize, subBg, subPos)

            Spacer(Modifier.height(7.dp))
            // 5b. Aperçu TV en direct dans les vignettes
            SettingRow(
                title = stringResource(R.string.pref_live_preview),
                subtitle = stringResource(R.string.pref_live_preview_sub)
            ) {
                SelectChip(stringResource(R.string.pref_on), livePreview) {
                    livePreview = true
                    PlayerPrefs.setLivePreview(ctx, true)
                }
                SelectChip(stringResource(R.string.pref_off), !livePreview) {
                    livePreview = false
                    PlayerPrefs.setLivePreview(ctx, false)
                }
            }

            Spacer(Modifier.height(7.dp))
            // 5b0. Format du direct : HLS ou flux continu TS (certains fournisseurs livrent l'un plus proprement que l'autre).
            var liveTs by remember { mutableStateOf(PlayerPrefs.liveTs(ctx)) }
            SettingRow(
                title = stringResource(R.string.pref_live_format),
                subtitle = stringResource(R.string.pref_live_format_sub)
            ) {
                SelectChip("HLS", !liveTs) { liveTs = false; PlayerPrefs.setLiveTs(ctx, false) }
                SelectChip("TS", liveTs) { liveTs = true; PlayerPrefs.setLiveTs(ctx, true) }
            }

            Spacer(Modifier.height(7.dp))
            // 5b1. Fréquence de l'écran calée sur le programme (50 Hz pour la TV française) : supprime les saccades.
            var matchFps by remember { mutableStateOf(PlayerPrefs.matchFrameRate(ctx)) }
            SettingRow(
                title = stringResource(R.string.pref_match_fps),
                subtitle = stringResource(R.string.pref_match_fps_sub)
            ) {
                SelectChip(stringResource(R.string.pref_on), matchFps) { matchFps = true; PlayerPrefs.setMatchFrameRate(ctx, true) }
                SelectChip(stringResource(R.string.pref_off), !matchFps) { matchFps = false; PlayerPrefs.setMatchFrameRate(ctx, false) }
            }

            Spacer(Modifier.height(7.dp))
            // 5b2. Bande-annonce muette dans le bandeau d'accueil
            var heroTrailer by remember { mutableStateOf(HeroTrailer.isEnabled(ctx)) }
            SettingRow(
                title = stringResource(R.string.hero_trailer_setting),
                subtitle = stringResource(R.string.hero_trailer_setting_desc)
            ) {
                SelectChip(stringResource(R.string.pref_on), heroTrailer) { heroTrailer = true; HeroTrailer.setEnabled(ctx, true) }
                SelectChip(stringResource(R.string.pref_off), !heroTrailer) { heroTrailer = false; HeroTrailer.setEnabled(ctx, false) }
            }

            Spacer(Modifier.height(7.dp))
            // 5b3. Météo de l'accueil : activée / désactivée, ville
            var weatherOn by remember { mutableStateOf(Weather.isEnabled(ctx)) }
            var showWeather by remember { mutableStateOf(false) }
            val weatherCity = remember(showWeather, Weather.version) { Weather.city(ctx) }
            SettingRow(
                title = stringResource(R.string.weather_title),
                subtitle = if (weatherCity != null) stringResource(R.string.weather_city_value, weatherCity) else stringResource(R.string.weather_city_auto)
            ) {
                SelectChip(stringResource(R.string.pref_on), weatherOn) { weatherOn = true; Weather.setEnabled(ctx, true) }
                SelectChip(stringResource(R.string.pref_off), !weatherOn) { weatherOn = false; Weather.setEnabled(ctx, false) }
                SelectChip(stringResource(R.string.set_weather_city), false) { showWeather = true }
            }
            if (showWeather) WeatherSettingsDialog { showWeather = false; weatherOn = Weather.isEnabled(ctx) }

            Spacer(Modifier.height(7.dp))
            // 5c. Compatibilité serveur (User-Agent)
            SettingRow(
                title = stringResource(R.string.pref_ua),
                subtitle = stringResource(R.string.pref_ua_sub)
            ) {
                SelectChip("VLC", uaPreset == NetPrefs.PRESET_VLC) {
                    uaPreset = NetPrefs.PRESET_VLC
                    NetPrefs.setPreset(ctx, NetPrefs.PRESET_VLC)
                }
                SelectChip("Smarters", uaPreset == NetPrefs.PRESET_SMARTERS) {
                    uaPreset = NetPrefs.PRESET_SMARTERS
                    NetPrefs.setPreset(ctx, NetPrefs.PRESET_SMARTERS)
                }
                SelectChip("ExoPlayer", uaPreset == NetPrefs.PRESET_EXO) {
                    uaPreset = NetPrefs.PRESET_EXO
                    NetPrefs.setPreset(ctx, NetPrefs.PRESET_EXO)
                }
                SelectChip("StreamX", uaPreset == NetPrefs.PRESET_STREAMX) {
                    uaPreset = NetPrefs.PRESET_STREAMX
                    NetPrefs.setPreset(ctx, NetPrefs.PRESET_STREAMX)
                }
            }

            Spacer(Modifier.height(7.dp))
            SettingSection(stringResource(R.string.set_sec_app))
            SettingRow(
                title = stringResource(R.string.pref_app_lang),
                subtitle = stringResource(R.string.pref_app_lang_sub)
            ) {
                val act = ctx as? android.app.Activity
                val pick = { v: String -> if (v != appLang) { appLang = v; AppLang.set(ctx, v); act?.recreate() } }
                SelectChip(stringResource(R.string.lang_system), appLang == "auto") { pick("auto") }
                SelectChip("Français", appLang == "fr") { pick("fr") }
                SelectChip("English", appLang == "en") { pick("en") }
            }
            Spacer(Modifier.height(7.dp))
            // 3. Performance & Fluidité
            SettingRow(
                title = stringResource(R.string.set_perf),
                subtitle = stringResource(R.string.perf_desc),
                badge = stringResource(if (isLiteActive) R.string.perf_lite else R.string.perf_high),
                badgeColor = if (isLiteActive) SX.Turquoise else SX.Text2
            ) {
                SelectChip(stringResource(R.string.perf_auto), perfMode == "auto") {
                    perfMode = "auto"
                    PerfPrefs.setMode(ctx, "auto")
                }
                SelectChip(stringResource(R.string.perf_high), perfMode == "high") {
                    perfMode = "high"
                    PerfPrefs.setMode(ctx, "high")
                }
                SelectChip(stringResource(R.string.perf_lite), perfMode == "lite") {
                    perfMode = "lite"
                    PerfPrefs.setMode(ctx, "lite")
                }
            }

            Spacer(Modifier.height(7.dp))
            // 2. Mise à jour
            SettingUpdateRow()

            val wrongCount = WrongStreams.count()
            if (wrongCount > 0) {
                Spacer(Modifier.height(7.dp))
                val wrongScope = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycleScope
                SettingRow(title = stringResource(R.string.set_wrong, wrongCount), subtitle = stringResource(R.string.set_wrong_sub)) {
                    ActionChip(stringResource(R.string.set_wrong_restore)) {
                        WrongStreams.clear(ctx)
                        wrongScope.launch { Catalog.refreshLive() }
                        Toast.makeText(ctx, ctx.getString(R.string.set_wrong_restored), Toast.LENGTH_SHORT).show()
                    }
                }
            }
            Spacer(Modifier.height(7.dp))
            SettingRow(title = stringResource(R.string.set_dream), subtitle = stringResource(R.string.set_dream_sub)) {
                ActionChip(stringResource(R.string.set_dream_open)) {
                    try { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_DREAM_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    catch (e: Exception) { Toast.makeText(ctx, ctx.getString(R.string.set_dream_manual), Toast.LENGTH_LONG).show() }
                }
            }
            Spacer(Modifier.height(7.dp))
            SettingRow(title = stringResource(R.string.set_restart), subtitle = stringResource(R.string.set_restart_sub)) {
                ActionChip(stringResource(R.string.restart_app)) { AppRestart.restart(ctx) }
            }
            Spacer(Modifier.height(7.dp))
            // Transfert d'une télé à l'autre (profils, favoris, historique, réglages ; compte IPTV en option)
            SettingSection(stringResource(R.string.set_sec_transfer))
            SettingRow(title = stringResource(R.string.set_transfer), subtitle = stringResource(R.string.set_transfer_sub)) {
                ActionChip(stringResource(R.string.xfer_send_btn), Modifier.safeFocusTarget(sendFocus)) { showSend = true }
            }
            Spacer(Modifier.height(7.dp))
            SettingRow(title = stringResource(R.string.set_receive), subtitle = stringResource(R.string.set_receive_sub)) {
                ActionChip(stringResource(R.string.xfer_receive_btn), Modifier.safeFocusTarget(receiveFocus)) { showReceive = true }
            }
            Spacer(Modifier.height(7.dp))
            // Mention obligatoire de la licence TMDB, avec le logo officiel (placée avant la dernière ligne focalisable pour rester visible).
            if (Tmdb.enabled) {
                SettingRow(
                    title = stringResource(R.string.tmdb_credit_title),
                    subtitle = stringResource(R.string.tmdb_credit)
                ) {
                    androidx.compose.foundation.Image(
                        painter = androidx.compose.ui.res.painterResource(R.drawable.tmdb_logo),
                        contentDescription = "TMDB",
                        modifier = Modifier.height(18.dp)
                    )
                }
                Spacer(Modifier.height(7.dp))
            }
            // 7. Assistance & Diagnostic
            val supportSub = deviceLabel() + if (crash != null) " · " + stringResource(R.string.crash_last, crash.orEmpty()) else ""
            SettingRow(
                title = stringResource(R.string.set_support),
                subtitle = supportSub,
                badge = "Android " + Build.VERSION.RELEASE
            ) {
                ActionChip(stringResource(R.string.support_copy)) {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("StreamX", supportText(ctx, account, info)))
                    Toast.makeText(ctx, ctx.getString(R.string.support_copied), Toast.LENGTH_SHORT).show()
                }
                if (crash != null) {
                    ActionChip(stringResource(R.string.crash_clear)) {
                        crashFile(ctx).delete()
                        crash = null
                    }
                }
            }
            Spacer(Modifier.height(7.dp))
            // 6c. Mention obligatoire de la licence TMDB (tendances, affiches)
        }
        var wasConfirmLogout by remember { mutableStateOf(false) }
        LaunchedEffect(confirmLogout) {
            if (confirmLogout) wasConfirmLogout = true
            else if (wasConfirmLogout) { wasConfirmLogout = false; delay(40); removeFocus.focusReliably() }
        }
        var wasPinStep by remember { mutableStateOf(false) }
        LaunchedEffect(pinStep) {
            if (pinStep.isNotEmpty()) wasPinStep = true
            else if (wasPinStep) { wasPinStep = false; delay(40); parentalFocus.focusReliably() }
        }
        var wasServers by remember { mutableStateOf(false) }
        LaunchedEffect(showServers) {
            if (showServers) wasServers = true
            else if (wasServers) { wasServers = false; delay(40); serversFocus.focusReliably() }
        }
        var wasSend by remember { mutableStateOf(false) }
        LaunchedEffect(showSend) {
            if (showSend) wasSend = true
            else if (wasSend) { wasSend = false; delay(40); sendFocus.focusReliably() }
        }
        var wasReceive by remember { mutableStateOf(false) }
        LaunchedEffect(showReceive) {
            if (showReceive) wasReceive = true
            else if (wasReceive) { wasReceive = false; delay(40); receiveFocus.focusReliably() }
        }
        if (showSend) TransferSendDialog(account = account, onDismiss = { showSend = false })
        if (showReceive) TransferReceiveDialog(account = account, onDismiss = { showReceive = false })
        if (showServers) {
            ServerMirrorsDialog(
                account = account,
                onUpdateAccount = onUpdateAccount,
                onDismiss = { showServers = false }
            )
        }
        if (confirmLogout) {
            val cancelFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { delay(50); runCatching { cancelFocus.requestFocus() } }
            Dialog(onDismissRequest = { confirmLogout = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                Box(Modifier.fillMaxSize().background(Color(0xCC05060F)), contentAlignment = Alignment.Center) {
                    Column(
                        Modifier
                            .widthIn(max = 380.dp)
                            .fillMaxWidth(0.9f)
                            .glass(RoundedCornerShape(SX.RPanel), 1.1f)
                            .background(Color(0xF51C1D21))
                            .padding(22.dp)
                    ) {
                        Text(stringResource(R.string.logout_confirm_title), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.logout_confirm_msg, maskLabel(account.label)), color = SX.Text2, fontSize = 12.5.sp)
                        Spacer(Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                            PillButton(stringResource(R.string.cancel), true, Modifier.focusRequester(cancelFocus)) { confirmLogout = false }
                            PillButton(stringResource(R.string.remove_profile), false) { confirmLogout = false; onLogout() }
                        }
                    }
                }
            }
        }
        if (pinStep.isNotEmpty()) {
            val title = stringResource(
                when (pinStep) { "new1" -> R.string.pin_new; "new2" -> R.string.pin_confirm; "old" -> R.string.pin_enter_old; else -> R.string.pin_enter }
            )
            PinPrompt(title, pinError, onSubmit = { p ->
                when (pinStep) {
                    "new1" -> { pinFirst = p; pinStep = "new2"; pinError = false }
                    "new2" -> if (p == pinFirst) { ParentalStore.setPin(ctx, p); pinStep = ""; pinFirst = "" } else { pinError = true }
                    "old" -> if (ParentalStore.check(ctx, p)) { pinStep = "new1"; pinError = false } else pinError = true
                    "remove" -> if (ParentalStore.check(ctx, p)) { ParentalStore.clearPin(ctx); pinStep = "" } else pinError = true
                }
            }, onCancel = { pinStep = ""; pinFirst = ""; pinError = false })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServerMirrorsDialog(
    account: Account,
    onUpdateAccount: (Account, AccountInfo?) -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val isCompact = LocalIsCompact.current
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var probes by remember { mutableStateOf<Map<String, MirrorProbe>>(emptyMap()) }
    var addingManual by remember { mutableStateOf(false) }
    var manualInput by remember { mutableStateOf("") }

    var qrUrl by remember { mutableStateOf<String?>(null) }
    var qrReady by remember { mutableStateOf(false) }
    var qrGen by remember { mutableIntStateOf(0) }
    val testBtnFocus = remember { FocusRequester() }
    // Serveurs reçus par QR : rien n'est ajouté ni testé (les tests envoient les identifiants) sans accord sur la télé.
    var pendingMirrors by remember { mutableStateOf<List<String>?>(null) }
    val confirmFocus = remember { FocusRequester() }
    var hadPending by remember { mutableStateOf(false) }
    LaunchedEffect(pendingMirrors) {
        if (pendingMirrors != null) {
            hadPending = true
            delay(80)
            runCatching { confirmFocus.requestFocus() }
        } else if (hadPending) {
            // Les boutons Ajouter/Annuler viennent de disparaître avec le focus : on le rend au bouton Tester.
            delay(80)
            runCatching { testBtnFocus.requestFocus() }
        }
    }

    LaunchedEffect(Unit) {
        delay(60)
        runCatching { testBtnFocus.requestFocus() }
    }

    fun runProbeAndSwitch(targetAcc: Account, autoSwitch: Boolean) {
        if (testing) return
        testing = true
        statusMsg = ctx.getString(R.string.servers_testing)
        scope.launch {
            val results = MirrorManager.probeAll(targetAcc)
            probes = results.associateBy { it.origin }
            testing = false
            val working = results.filter { it.state == MirrorState.OK }.sortedBy { it.latencyMs }
            if (working.isEmpty()) {
                statusMsg = ctx.getString(R.string.servers_none_ok)
            } else {
                val activeOk = working.firstOrNull { it.origin == targetAcc.activeOrigin }
                val chosen = if (autoSwitch && activeOk == null) working.first() else (activeOk ?: working.first())
                if (chosen.origin != targetAcc.activeOrigin) {
                    val switched = targetAcc.withOrigin(chosen.origin)
                    onUpdateAccount(switched, chosen.info)
                    statusMsg = ctx.getString(R.string.servers_switched, originDisplay(chosen.origin), chosen.latencyMs.toInt())
                } else {
                    statusMsg = ctx.getString(R.string.servers_active_ok, originDisplay(chosen.origin), chosen.latencyMs.toInt())
                }
            }
        }
    }

    val latestAccount by androidx.compose.runtime.rememberUpdatedState(account)

    DisposableEffect(qrGen, isCompact) {
        if (isCompact) {
            onDispose { }
        } else {
            qrReady = false
            val srv = QrLoginServer(
                onReady = { u -> qrUrl = u; qrReady = true },
                onReceived = { payload ->
                    if (payload is QrPayload.Mirrors) {
                        val known = latestAccount.allOrigins
                        val fresh = payload.origins.filter { it !in known }
                        if (fresh.isNotEmpty()) pendingMirrors = fresh else qrGen++
                    }
                },
                mirrorsOnly = true,
                onExpired = { qrGen++ }
            )
            srv.start()
            onDispose { srv.close() }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color(0xD805060F)).imePadding(), contentAlignment = Alignment.Center) {
            Row(
                Modifier.padding(horizontal = if (isCompact) 14.dp else 28.dp, vertical = if (isCompact) 16.dp else 20.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Colonne gauche : serveurs enregistrés, test auto et ajout manuel
                Column(
                    Modifier
                        .then(if (isCompact) Modifier.fillMaxWidth() else Modifier.width(480.dp))
                        .heightIn(max = if (isCompact) 580.dp else 460.dp)
                        .glass(RoundedCornerShape(SX.RPanel), 1.05f)
                        .background(Color(0xF51C1D21))
                        .padding(if (isCompact) 16.dp else 20.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.set_servers), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.servers_dialog_sub), color = SX.Muted, fontSize = 11.sp)
                        }
                        ActionChip(stringResource(R.string.back)) { onDismiss() }
                    }
                    Spacer(Modifier.height(12.dp))

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PillButton(
                            if (testing) stringResource(R.string.servers_testing_btn) else stringResource(R.string.servers_test_all),
                            true,
                            Modifier.focusRequester(testBtnFocus)
                        ) { runProbeAndSwitch(account, autoSwitch = true) }
                        ActionChip(stringResource(R.string.servers_add_manual)) { addingManual = !addingManual }
                    }

                    if (statusMsg != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(statusMsg!!, color = SX.Turquoise, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }

                    if (addingManual) {
                        Spacer(Modifier.height(10.dp))
                        LoginField(stringResource(R.string.servers_manual_hint), manualInput, { manualInput = it }, uri = true)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ActionChip(stringResource(R.string.m3u_save)) {
                                val parsed = extractServerOrigins(manualInput)
                                if (parsed.isNotEmpty()) {
                                    val merged = account.withMirrors(parsed)
                                    onUpdateAccount(merged, null)
                                    manualInput = ""
                                    addingManual = false
                                    runProbeAndSwitch(merged, autoSwitch = true)
                                }
                            }
                            ActionChip(stringResource(R.string.cancel)) { addingManual = false }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    val all = account.allOrigins
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        all.forEach { origin ->
                            val isActive = origin == account.activeOrigin
                            val probe = probes[origin]
                            val rowShape = RoundedCornerShape(SX.RTile)
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .background(if (isActive) Color(0x263DE0C5) else Color(0x14FFFFFF), rowShape)
                                    .border(0.8.dp, if (isActive) SX.Turquoise.copy(alpha = 0.55f) else Color(0x22FFFFFF), rowShape)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        originDisplay(origin),
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val detail = when {
                                        probe != null && probe.state == MirrorState.OK ->
                                            stringResource(R.string.servers_status_ok, probe.latencyMs.toInt())
                                        probe != null && probe.state == MirrorState.BAD_CREDENTIALS ->
                                            stringResource(R.string.servers_status_auth)
                                        probe != null ->
                                            stringResource(R.string.servers_status_ko)
                                        isActive ->
                                            stringResource(R.string.servers_status_active)
                                        else ->
                                            stringResource(R.string.servers_status_backup)
                                    }
                                    val detailColor = when {
                                        probe?.state == MirrorState.OK -> SX.Turquoise
                                        probe != null -> Color(0xFFF59E0B)
                                        isActive -> SX.Turquoise
                                        else -> SX.Muted
                                    }
                                    Text(detail, color = detailColor, fontSize = 10.5.sp)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (!isActive) {
                                        ActionChip(stringResource(R.string.servers_use)) {
                                            val switched = account.withOrigin(origin)
                                            onUpdateAccount(switched, probe?.info)
                                            statusMsg = ctx.getString(R.string.mirror_switched, originDisplay(origin))
                                        }
                                        val isBundled = origin in bundledMirrorsFor(account.activeOrigin, account.mirrors)
                                        if (!isBundled) {
                                            ActionChip("✕") {
                                                onUpdateAccount(account.withoutMirror(origin), null)
                                            }
                                        }
                                    } else {
                                        Text("✓", color = SX.Turquoise, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp))
                                    }
                                }
                            }
                        }
                    }
                }

                if (!isCompact) {
                // Colonne droite : QR code pour coller toute la liste d'URLs depuis le téléphone
                Column(
                    Modifier
                        .width(270.dp)
                        .glass(RoundedCornerShape(SX.RPanel), 1.05f)
                        .background(Color(0xF51C1D21))
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.QrCode2, null, tint = SX.Turquoise, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(7.dp))
                        Text(stringResource(R.string.servers_qr_title), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(R.string.servers_qr_sub),
                        color = SX.Muted, fontSize = 11.sp, textAlign = TextAlign.Center, lineHeight = 15.sp
                    )
                    Spacer(Modifier.height(14.dp))
                    val u = qrUrl
                    val pending = pendingMirrors
                    when {
                        pending != null -> {
                            Text(stringResource(R.string.mirrors_confirm_title), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                            Spacer(Modifier.height(6.dp))
                            pending.take(5).forEach { o ->
                                Text(originDisplay(o), color = SX.Text2, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (pending.size > 5) {
                                Text(stringResource(R.string.mirrors_confirm_more, pending.size - 5), color = SX.Muted, fontSize = 11.sp)
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.mirrors_confirm_sub), color = SX.Muted, fontSize = 10.5.sp, textAlign = TextAlign.Center, lineHeight = 14.sp)
                            Spacer(Modifier.height(12.dp))
                            PillButton(stringResource(R.string.mirrors_confirm_ok), true, Modifier.fillMaxWidth().focusRequester(confirmFocus)) {
                                val merged = latestAccount.withMirrors(pending)
                                pendingMirrors = null
                                onUpdateAccount(merged, null)
                                qrGen++
                                runProbeAndSwitch(merged, autoSwitch = true)
                            }
                            Spacer(Modifier.height(6.dp))
                            PillButton(stringResource(R.string.cancel), false, Modifier.fillMaxWidth()) {
                                pendingMirrors = null
                                qrGen++
                            }
                        }
                        u != null -> {
                            QrCodeImage(u, size = 150.dp)
                            Spacer(Modifier.height(8.dp))
                            Text(
                                u,
                                color = SX.Muted, fontSize = 10.5.sp, textAlign = TextAlign.Center,
                                maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                        }
                        qrReady -> {
                            Text(stringResource(R.string.qr_no_wifi), color = SX.Muted, fontSize = 11.sp, textAlign = TextAlign.Center)
                            Spacer(Modifier.height(8.dp))
                            ActionChip(stringResource(R.string.retry)) { qrGen++ }
                        }
                    }
                }
                }
            }
        }
    }
}
