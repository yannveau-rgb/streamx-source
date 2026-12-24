package eu.streamx.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChildCare
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/** Profil spectateur à la Netflix sur un même abonnement : favoris, historique, recommandations et Tube séparés. */
data class ViewerProfile(
    val id: String,
    val name: String,
    val colorIdx: Int = 0,
    val kids: Boolean = false,
    val ns: String = "",
    val avatarId: Int = 0
)

val LocalViewerProfile = compositionLocalOf<ViewerProfile?> { null }

/** Base de 10 avatars originaux StreamX (index 1..10 ; 0 = initiale classique sur dégradé). */
val VIEWER_AVATARS: List<Int> = listOf(
    R.drawable.avatar_fox,
    R.drawable.avatar_cat,
    R.drawable.avatar_robot,
    R.drawable.avatar_panda,
    R.drawable.avatar_astronaut,
    R.drawable.avatar_owl,
    R.drawable.avatar_shiba,
    R.drawable.avatar_alien,
    R.drawable.avatar_dragon,
    R.drawable.avatar_unicorn
)

/** 6 dégradés harmonisés avec la palette StreamX (jamais de rouge). */
val VIEWER_PALETTES: List<Pair<Color, Color>> = listOf(
    Color(0xFF7B52FF) to Color(0xFF3DE0C5), // 0 Violet -> Turquoise
    Color(0xFF2563EB) to Color(0xFF06B6D4), // 1 Bleu -> Cyan
    Color(0xFFF59E0B) to Color(0xFFFACC15), // 2 Ambre -> Or
    Color(0xFFEC4899) to Color(0xFF8B5CF6), // 3 Rose -> Violet
    Color(0xFF10B981) to Color(0xFF3B82F6), // 4 Émeraude -> Bleu
    Color(0xFFFF8A3D) to Color(0xFFFF4D94)  // 5 Corail -> Rose (Enfant)
)

fun viewerPalette(idx: Int): Pair<Color, Color> =
    VIEWER_PALETTES[idx.floorMod(VIEWER_PALETTES.size)]

private fun Int.floorMod(n: Int): Int = ((this % n) + n) % n

object ViewerProfileStore {
    private const val PREFS_PREFIX = "streamx_viewers"
    const val MAX_PROFILES = 6
    var version by mutableIntStateOf(0)

    private fun sp(c: Context, account: Account) =
        c.getSharedPreferences(if (account.ns.isEmpty()) PREFS_PREFIX else "${PREFS_PREFIX}_${account.ns}", Context.MODE_PRIVATE)

    fun loadAll(c: Context, account: Account): List<ViewerProfile> {
        val p = sp(c, account)
        val raw = p.getString("list", null)
        if (raw == null) {
            // Migration transparente : le 1er profil reprend exactement l'espace `account.ns` (zéro perte de favoris/historique/Tube).
            val defName = c.getString(R.string.viewer_default_name)
            val initial = listOf(ViewerProfile(id = "main", name = defName, colorIdx = 0, kids = false, ns = account.ns, avatarId = 1))
            write(c, account, initial, "main")
            return initial
        }
        val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        val list = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").ifBlank { return@mapNotNull null }
            val name = o.optString("name").ifBlank { c.getString(R.string.viewer_default_name) }
            ViewerProfile(
                id = id,
                name = name,
                colorIdx = o.optInt("color", 0),
                kids = o.optBoolean("kids", false),
                ns = o.optString("ns", if (id == "main") account.ns else "${account.ns}_p_$id"),
                avatarId = o.optInt("avatar", 0).coerceIn(0, VIEWER_AVATARS.size)
            )
        }
        if (list.isEmpty()) {
            val initial = listOf(ViewerProfile("main", c.getString(R.string.viewer_default_name), 0, false, account.ns, avatarId = 1))
            write(c, account, initial, "main")
            return initial
        }
        return list
    }

    private fun write(c: Context, account: Account, list: List<ViewerProfile>, activeId: String) {
        val arr = JSONArray()
        list.forEach { v ->
            arr.put(
                JSONObject()
                    .put("id", v.id)
                    .put("name", v.name)
                    .put("color", v.colorIdx)
                    .put("kids", v.kids)
                    .put("ns", v.ns)
                    .put("avatar", v.avatarId)
            )
        }
        sp(c, account).edit().putString("list", arr.toString()).putString("active", activeId).apply()
        version++
    }

    fun active(c: Context, account: Account): ViewerProfile {
        val list = loadAll(c, account)
        val aid = sp(c, account).getString("active", null)
        return list.firstOrNull { it.id == aid } ?: list.first()
    }

    /** Active un profil spectateur et bascule instantanément tout son espace de données (`Profile.ns`). */
    fun setActive(c: Context, account: Account, viewer: ViewerProfile) {
        val list = loadAll(c, account)
        val found = list.firstOrNull { it.id == viewer.id } ?: list.first()
        sp(c, account).edit().putString("active", found.id).apply()
        Profile.ns = found.ns
        FavVersion.v++
        HistoryVersion.v++
        HiddenVersion.v++
        version++
        WatchNext.syncNow(c)
    }

    fun add(c: Context, account: Account, name: String, colorIdx: Int, kids: Boolean, avatarId: Int = 0): ViewerProfile {
        val list = loadAll(c, account).toMutableList()
        val id = java.lang.Long.toHexString(System.nanoTime()).takeLast(6)
        val ns = if (account.ns.isEmpty()) "p_$id" else "${account.ns}_p_$id"
        val created = ViewerProfile(
            id = id,
            name = name.trim().ifBlank { c.getString(R.string.viewer_default_name) },
            colorIdx = colorIdx,
            kids = kids,
            ns = ns,
            avatarId = avatarId.coerceIn(0, VIEWER_AVATARS.size)
        )
        list.add(created)
        write(c, account, list, created.id)
        return created
    }

    fun update(c: Context, account: Account, updated: ViewerProfile): ViewerProfile {
        val list = loadAll(c, account).map { if (it.id == updated.id) updated else it }
        val activeId = sp(c, account).getString("active", list.first().id) ?: list.first().id
        write(c, account, list, activeId)
        return updated
    }

    fun remove(c: Context, account: Account, target: ViewerProfile): ViewerProfile {
        val list = loadAll(c, account).toMutableList()
        if (list.size <= 1) return list.first()
        // Nettoie les données isolées de ce profil avant suppression.
        val prevNs = Profile.ns
        Profile.ns = target.ns
        History.clear(c)
        HiddenStore.clearAll(c)
        Favorites.clear(c)
        TubeStore.clearAll(c)
        Profile.ns = prevNs
        list.removeAll { it.id == target.id }
        val next = list.first()
        write(c, account, list, next.id)
        return next
    }

    /** Efface tous les profils spectateurs liés à un abonnement lors de la déconnexion complète. */
    fun clearAccount(c: Context, account: Account) {
        val list = loadAll(c, account)
        val prevNs = Profile.ns
        list.forEach { v ->
            Profile.ns = v.ns
            History.clear(c)
            HiddenStore.clearAll(c)
            Favorites.clear(c)
            TubeStore.clearAll(c)
        }
        Profile.ns = prevNs
        sp(c, account).edit().clear().apply()
        version++
    }
}

/** Avatar arrondi d'un profil spectateur : illustration originale StreamX ou initiale sur dégradé. */
@Composable
fun ViewerAvatar(
    viewer: ViewerProfile,
    size: Dp = 36.dp,
    cornerRadius: Dp = 10.dp,
    modifier: Modifier = Modifier
) {
    val (c1, c2) = viewerPalette(viewer.colorIdx)
    val shape = RoundedCornerShape(cornerRadius)
    val resId = VIEWER_AVATARS.getOrNull(viewer.avatarId - 1)
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(Brush.linearGradient(listOf(c1, c2)))
            .border(1.dp, Color(0x55FFFFFF), shape),
        contentAlignment = Alignment.Center
    ) {
        if (resId != null) {
            androidx.compose.foundation.Image(
                painter = painterResource(resId),
                contentDescription = viewer.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else if (viewer.kids) {
            Icon(
                Icons.Outlined.ChildCare,
                contentDescription = viewer.name,
                tint = Color.White,
                modifier = Modifier.size(size * 0.56f)
            )
        } else {
            val letter = viewer.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "S"
            Text(
                text = letter,
                color = Color.White,
                fontSize = (size.value * 0.44f).sp,
                fontWeight = FontWeight.Black
            )
        }
    }
}

/** Écran « Qui regarde ? » façon Netflix, adapté TV (télécommande) et Smartphone/Tablette (tactile). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfilePickerScreen(
    account: Account,
    /** Code parental déjà vérifié juste avant (cadenas du mode enfant). */
    unlocked: Boolean = false,
    onRelock: () -> Unit = {},
    onSelect: (ViewerProfile) -> Unit,
    onCancel: (() -> Unit)? = null
) {
    if (onCancel != null) BackHandler(onBack = onCancel)
    val ctx = LocalContext.current
    val isCompact = LocalIsCompact.current
    val vv = ViewerProfileStore.version
    val viewers = remember(account, vv) { ViewerProfileStore.loadAll(ctx, account) }
    var managing by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ViewerProfile?>(null) }
    var creating by remember { mutableStateOf(false) }
    val firstFocus = remember { FocusRequester() }

    // Dernière session = profil Enfant (ou mode enfant) : le code protège les autres profils et leur gestion, même après un redémarrage.
    val pv = ParentalStore.version
    val hasPin = remember(pv) { ParentalStore.hasPin(ctx) }
    val kidsMode = remember(pv) { ParentalStore.kidsMode(ctx) }
    val fromKids = remember(account) { ViewerProfileStore.active(ctx, account).kids }
    var pinOk by remember { mutableStateOf(unlocked) }
    var afterPin by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pinWrong by remember { mutableStateOf(false) }
    var afterPinCreated by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun guarded(needsPin: Boolean, action: () -> Unit) {
        if (needsPin && !pinOk) { pinWrong = false; afterPin = action } else action()
    }
    fun guardedManage(action: () -> Unit) = guarded(KidsGate.needsPinToManage(hasPin, kidsMode, fromKids), action)
    fun choose(v: ViewerProfile) = guarded(KidsGate.needsPinToSelect(hasPin, kidsMode, fromKids, v.kids)) { onSelect(v) }
    // Un profil Enfant sans code ne protégerait rien : on fait choisir le code avant de l'enregistrer.
    // Jamais depuis une session enfant : c'est l'enfant qui choisirait le code, et le parent resterait dehors.
    fun withPinIfKids(kids: Boolean, save: () -> Unit) {
        if (KidsGate.mustCreatePin(ParentalStore.hasPin(ctx), fromKids, kids)) afterPinCreated = save else save()
    }
    // Application quittée (touche Accueil, veille) : le code déjà donné ne vaut plus, et rien ne reste ouvert derrière.
    val relock by androidx.compose.runtime.rememberUpdatedState {
        pinOk = false
        afterPin = null
        if (KidsGate.needsPinToManage(hasPin, kidsMode, fromKids)) { managing = false; editing = null; creating = false }
        onRelock()
    }
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) relock()
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(viewers.size) {
        delay(60)
        runCatching { firstFocus.requestFocus() }
    }

    CompositionLocalProvider(LocalNavTheme provides navThemeOf(NavIconType.HOME)) {
        Box(
            Modifier
                .fillMaxSize()
                .cachedDraw(essential = true) {
                    drawRect(Brush.verticalGradient(listOf(SX.BgTop, SX.BgBottom)))
                    drawRect(
                        Brush.radialGradient(
                            listOf(Color(0x327B52FF), Color.Transparent),
                            center = Offset(size.width * 0.25f, size.height * 0.22f),
                            radius = size.width * 0.55f
                        )
                    )
                    drawRect(
                        Brush.radialGradient(
                            listOf(Color(0x243DE0C5), Color.Transparent),
                            center = Offset(size.width * 0.80f, size.height * 0.78f),
                            radius = size.width * 0.50f
                        )
                    )
                }
                .statusBarsPadding()
                .navigationBarsPadding(),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = if (isCompact) 20.dp else 44.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StreamXLogoIcon(Modifier.size(34.dp))
                    Spacer(Modifier.width(10.dp))
                    androidx.compose.foundation.Image(
                        painterResource(R.drawable.wordmark),
                        contentDescription = "StreamX",
                        modifier = Modifier.height(24.dp)
                    )
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    text = stringResource(if (managing) R.string.viewer_manage_title else R.string.viewer_who),
                    color = Color.White,
                    fontSize = if (isCompact) 24.sp else 30.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.viewer_who_sub),
                    color = SX.Muted,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center
                )
                if (!hasPin && viewers.any { it.kids }) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.kids_unprotected),
                        color = SX.Gold,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                }
                Spacer(Modifier.height(28.dp))

                val tileSize = if (isCompact) 92.dp else 118.dp
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(if (isCompact) 18.dp else 24.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    viewers.forEachIndexed { idx, v ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.width(tileSize + 10.dp)
                        ) {
                            val tileShape = RoundedCornerShape(22.dp)
                            Box(
                                Modifier
                                    .then(if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier)
                                    .tvFocus(tileShape, scale = 1.08f) {
                                        if (managing) editing = v else choose(v)
                                    }
                            ) {
                                ViewerAvatar(v, size = tileSize, cornerRadius = 22.dp)
                                if (managing) {
                                    Box(
                                        Modifier
                                            .matchParentSize()
                                            .clip(tileShape)
                                            .background(Color(0x8805060F)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Outlined.Edit, null, tint = Color.White, modifier = Modifier.size(32.dp))
                                    }
                                }
                                if (v.kids) {
                                    Box(
                                        Modifier
                                            .align(Alignment.BottomCenter)
                                            .padding(bottom = 8.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(Color(0xCC0B0D19))
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            stringResource(R.string.nav_kids),
                                            color = Color.White,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = v.name,
                                color = Color.White,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }

                    if (viewers.size < ViewerProfileStore.MAX_PROFILES) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.width(tileSize + 10.dp)
                        ) {
                            val addShape = RoundedCornerShape(22.dp)
                            Box(
                                Modifier
                                    .size(tileSize)
                                    .tvFocus(addShape, scale = 1.08f) { guardedManage { creating = true } }
                                    .glass(addShape, 0.9f),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Outlined.Add, null, tint = Color.White, modifier = Modifier.size(38.dp))
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = stringResource(R.string.viewer_add),
                                color = SX.Text2,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                Spacer(Modifier.height(30.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionChip(stringResource(if (managing) R.string.cat_done else R.string.viewer_manage)) {
                        if (managing) managing = false else guardedManage { managing = true }
                    }
                    if (onCancel != null) {
                        ActionChip(stringResource(R.string.back)) { onCancel() }
                    }
                }
            }

            if (creating) {
                val suggestedAvatar = remember(viewers) {
                    val used = viewers.map { it.avatarId }.toSet()
                    (1..VIEWER_AVATARS.size).firstOrNull { it !in used } ?: 1
                }
                ViewerProfileEditDialog(
                    initial = null,
                    defaultAvatarId = suggestedAvatar,
                    canDelete = false,
                    onSave = { name, colorIdx, kids, avatarId ->
                        withPinIfKids(kids) {
                            val created = ViewerProfileStore.add(ctx, account, name, colorIdx, kids, avatarId)
                            creating = false
                            if (!managing) onSelect(created)
                        }
                    },
                    onDelete = {},
                    onDismiss = { creating = false }
                )
            }
            val editTarget = editing
            if (editTarget != null) {
                ViewerProfileEditDialog(
                    initial = editTarget,
                    defaultAvatarId = editTarget.avatarId,
                    canDelete = viewers.size > 1,
                    onSave = { name, colorIdx, kids, avatarId ->
                        withPinIfKids(kids) {
                            ViewerProfileStore.update(
                                ctx, account,
                                editTarget.copy(name = name, colorIdx = colorIdx, kids = kids, avatarId = avatarId)
                            )
                            editing = null
                        }
                    },
                    onDelete = {
                        ViewerProfileStore.remove(ctx, account, editTarget)
                        editing = null
                    },
                    onDismiss = { editing = null }
                )
            }
            val pending = afterPin
            if (pending != null) {
                PinPrompt(stringResource(R.string.pin_enter), pinWrong, onSubmit = { p ->
                    if (ParentalStore.check(ctx, p)) {
                        pinOk = true
                        afterPin = null
                        pending()
                    } else pinWrong = true
                }, onCancel = { afterPin = null })
            }
            val pendingSave = afterPinCreated
            if (pendingSave != null) {
                PinCreate(onDone = { afterPinCreated = null; pendingSave() }, onCancel = { afterPinCreated = null })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ViewerProfileEditDialog(
    initial: ViewerProfile?,
    defaultAvatarId: Int = 1,
    canDelete: Boolean,
    onSave: (String, Int, Boolean, Int) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val isCompact = LocalIsCompact.current
    var name by remember(initial) { mutableStateOf(initial?.name ?: "") }
    var colorIdx by remember(initial) { mutableIntStateOf(initial?.colorIdx ?: ((System.currentTimeMillis() / 1000L).toInt() % VIEWER_PALETTES.size)) }
    var kids by remember(initial) { mutableStateOf(initial?.kids ?: false) }
    var avatarId by remember(initial) { mutableIntStateOf(initial?.avatarId ?: defaultAvatarId) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xCC05060F))
                .imePadding()
                .padding(if (isCompact) 14.dp else 20.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier
                    .widthIn(max = 500.dp)
                    .fillMaxWidth()
                    .glass(RoundedCornerShape(SX.RPanel), 1.1f)
                    .background(Color(0xF51C1D21))
                    .verticalScroll(rememberScrollState())
                    .padding(if (isCompact) 18.dp else 22.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ViewerAvatar(
                        ViewerProfile("preview", name.ifBlank { "S" }, colorIdx, kids, avatarId = avatarId),
                        size = 54.dp,
                        cornerRadius = 16.dp
                    )
                    Spacer(Modifier.width(14.dp))
                    Text(
                        stringResource(if (initial == null) R.string.viewer_new_title else R.string.viewer_edit_title),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.height(14.dp))
                LoginField(stringResource(R.string.viewer_name_label), name, { name = it.take(20) })

                Text(stringResource(R.string.viewer_avatar_label), color = SX.Muted, fontSize = 11.sp, modifier = Modifier.padding(bottom = 8.dp))
                val avSize = if (isCompact) 48.dp else 54.dp
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // Option 0 : initiale classique sur dégradé ; 1..10 : avatars originaux StreamX
                    for (id in 0..VIEWER_AVATARS.size) {
                        val selected = id == avatarId
                        val tileShape = RoundedCornerShape(14.dp)
                        Box(
                            Modifier
                                .tvFocus(tileShape, scale = 1.1f) { avatarId = id }
                                .border(
                                    if (selected) 2.5.dp else 0.dp,
                                    if (selected) Color.White else Color.Transparent,
                                    tileShape
                                )
                        ) {
                            ViewerAvatar(
                                ViewerProfile("pick_$id", name.ifBlank { "S" }, colorIdx, kids, avatarId = id),
                                size = avSize,
                                cornerRadius = 14.dp
                            )
                        }
                    }
                }

                if (avatarId == 0) {
                    Spacer(Modifier.height(14.dp))
                    Text(stringResource(R.string.viewer_color_label), color = SX.Muted, fontSize = 11.sp, modifier = Modifier.padding(bottom = 6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        VIEWER_PALETTES.forEachIndexed { idx, (c1, c2) ->
                            val selected = idx == colorIdx
                            Box(
                                Modifier
                                    .size(if (selected) 34.dp else 28.dp)
                                    .tvFocus(CircleShape, scale = 1.12f) { colorIdx = idx }
                                    .clip(CircleShape)
                                    .background(Brush.linearGradient(listOf(c1, c2)))
                                    .border(if (selected) 2.5.dp else 1.dp, if (selected) Color.White else Color(0x44FFFFFF), CircleShape)
                            )
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SelectChip(stringResource(R.string.viewer_type_standard), !kids) { kids = false }
                    SelectChip(stringResource(R.string.viewer_type_kids), kids, icon = Icons.Outlined.ChildCare) { kids = true }
                }

                Spacer(Modifier.height(18.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PillButton(stringResource(R.string.m3u_save), true) {
                        if (name.isNotBlank()) onSave(name.trim(), colorIdx, kids, avatarId)
                    }
                    ActionChip(stringResource(R.string.cancel)) { onDismiss() }
                    if (canDelete) {
                        ActionChip(stringResource(R.string.viewer_delete)) { onDelete() }
                    }
                }
            }
        }
    }
}
