package eu.streamx.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Precision
import kotlinx.coroutines.delay

/**
 * Mise en cache GPU des dégradés et halos : utilise une DisplayList matérielle (`graphicsLayer` + `drawWithCache`)
 * sans allouer de bitmap logiciel géant en RAM CPU.
 * En mode allégé (`LocalLowRamMode`), les halos décoratifs non essentiels (`essential = false`) sont ignorés pour zéro overdraw GPU.
 */
@Composable
fun Modifier.cachedDraw(essential: Boolean = false, bleedStart: androidx.compose.ui.unit.Dp = 0.dp, block: DrawScope.() -> Unit): Modifier {
    val lowRam = LocalLowRamMode.current
    if (lowRam && !essential) return this
    // Les halos sont des dégradés doux plein écran : les redessiner à chaque image coûte ~50 ms de GPU sur la télé (mesuré).
    // On les « cuit » une fois dans une image 8 fois plus petite, qu'on étire ensuite : invisible à l'œil, presque gratuit.
    return this.drawWithCache {
        val scaleDown = 8
        val w = size.width.toInt()
        val h = size.height.toInt()
        if (w < 16 || h < 16) {
            onDrawBehind(block)
        } else {
            val bw = (w / scaleDown).coerceAtLeast(2)
            val bh = (h / scaleDown).coerceAtLeast(2)
            val bmp = androidx.compose.ui.graphics.ImageBitmap(bw, bh)
            val owner = this
            androidx.compose.ui.graphics.drawscope.CanvasDrawScope().draw(
                owner, layoutDirection, androidx.compose.ui.graphics.Canvas(bmp), size
            ) {
                withTransform({ scale(bw / size.width, bh / size.height, pivot = Offset.Zero) }) { block() }
            }
            onDrawBehind {
                drawImage(
                    bmp, dstOffset = androidx.compose.ui.unit.IntOffset(-bleedStart.roundToPx(), 0),
                    dstSize = androidx.compose.ui.unit.IntSize(w + bleedStart.roundToPx(), h),
                    filterQuality = androidx.compose.ui.graphics.FilterQuality.Low
                )
            }
        }
    }
}

/** Largeur du menu à gauche de la page (0 sur téléphone). */
val LocalNavInset = androidx.compose.runtime.staticCompositionLocalOf { 0.dp }

/** Halo de couleur d'une page : il passe aussi sous le menu, pour qu'aucune ligne verticale ne sépare les deux. */
@Composable
fun Modifier.pageGlow(block: DrawScope.() -> Unit): Modifier = cachedDraw(bleedStart = LocalNavInset.current, block = block)

/**
 * Effet « verre » : reflet clair en haut, fond translucide, liseré lumineux qui s'estompe sur les bords.
 * `strength` règle l'intensité (1 = normal, moins = plus discret).
 */
fun Modifier.glass(shape: Shape, strength: Float = 1f): Modifier = this
    .clip(shape)
    .background(
        Brush.verticalGradient(
            listOf(
                Color(1f, 1f, 1f, (0.20f * strength).coerceAtMost(0.16f)),
                Color(1f, 1f, 1f, (0.06f * strength).coerceAtMost(0.20f))
            )
        )
    )
    .border(
        0.8.dp,
        Brush.linearGradient(
            listOf(
                Color(1f, 1f, 1f, (0.50f * strength).coerceAtMost(0.72f)),
                Color(1f, 1f, 1f, 0.08f),
                Color(1f, 1f, 1f, 0.10f)
            )
        ),
        shape
    )

/**
 * Expression régulière pour détecter les hash d'affiches TMDB stockés par les serveurs Xtream
 * ex : "/images/gyUUNoz2XTN8eatTXPCPKGXFbXl_big.jpg" ou avec un domaine mort (voir DeadImageHost)
 */
/** Serveur de l'abonnement actif, pour retrouver les images dont le domaine d'origine n'existe plus. */
object ImageHosts {
    @Volatile var provider: String? = null
}


val TMDB_HASH_REGEX = Regex("""/images/([A-Za-z0-9]{20,45})(?:_big)?\.(?:jpe?g|png|webp)""", RegexOption.IGNORE_CASE)

/**
 * Image réseau optimisée pour la télé : décode l'image exactement à la taille d'affichage demandée
 * au lieu de charger des affiches 2000×3000 en pleine résolution en mémoire.
 */
fun sanitizeImageUrl(raw: String?): String? {
    if (raw.isNullOrBlank() || raw == "null") return null
    var s = raw.trim()
    if (s.startsWith("//")) s = "https:$s"
    if (s.startsWith("http://image.tmdb.org", ignoreCase = true)) {
        s = "https://image.tmdb.org" + s.substring("http://image.tmdb.org".length)
    } else if (s.startsWith("http://api.themoviedb.org", ignoreCase = true)) {
        s = "https://api.themoviedb.org" + s.substring("http://api.themoviedb.org".length)
    } else if (s.startsWith("http://m.media-amazon.com", ignoreCase = true)) {
        s = "https://m.media-amazon.com" + s.substring("http://m.media-amazon.com".length)
    } else if (s.startsWith("http://ia.media-imdb.com", ignoreCase = true)) {
        s = "https://ia.media-imdb.com" + s.substring("http://ia.media-imdb.com".length)
    }

    // Récupération directe sur le CDN officiel TMDB pour toute affiche encodée par hash
    // Résout instantanément les domaines IPTV morts (voir DeadImageHost dans ServerNet.kt)
    val tmdbMatch = TMDB_HASH_REGEX.find(s)
    if (tmdbMatch != null) {
        val hash = tmdbMatch.groupValues[1].removeSuffix("_big")
        return "https://image.tmdb.org/t/p/w500/$hash.jpg"
    }

    // Ancien domaine d'images mort : on le remplace par le serveur de l'abonnement actif (jamais par une adresse codée en dur).
    s = DeadImageHost.rewrite(s, ImageHosts.provider)

    if (s.contains(' ')) {
        s = s.replace(" ", "%20")
    }
    return s
}

@Composable
fun NetImage(
    url: String?,
    widthDp: Dp,
    heightDp: Dp,
    contentScale: ContentScale = ContentScale.Crop,
    alpha: Float = 1f,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.Center
) {
    val cleanUrl = remember(url) { sanitizeImageUrl(url) }
    if (cleanUrl.isNullOrBlank()) return
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val lowRam = LocalLowRamMode.current
    val req = remember(cleanUrl, widthDp, heightDp, lowRam) {
        val factor = if (lowRam) 0.72f else 1f
        val wPx = with(density) { (widthDp * factor).roundToPx().coerceAtLeast(48) }
        val hPx = with(density) { (heightDp * factor).roundToPx().coerceAtLeast(48) }
        ImageRequest.Builder(ctx)
            .data(cleanUrl)
            .size(wPx, hPx)
            .precision(Precision.INEXACT)
            .listener(
                onError = { _, res ->
                    android.util.Log.e("StreamXImg", "ERR ${runCatching { java.net.URI(cleanUrl).host }.getOrNull()}: ${res.throwable.javaClass.simpleName}")
                }
            )
            .build()
    }
    AsyncImage(
        model = req,
        contentDescription = null,
        contentScale = contentScale,
        alignment = alignment,
        alpha = alpha,
        modifier = modifier
    )
}

/**
 * Champ de saisie unifié en verre dépoli pour télécommande Android TV :
 * OK pour activer le clavier virtuel, flèches pour naviguer sans rester piégé dans la saisie.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GlassInputBox(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String = "",
    shape: Shape = RoundedCornerShape(50),
    password: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    fontSizeSp: Float = 13f,
    horizontalPadding: Dp = 16.dp,
    verticalPadding: Dp = 10.dp,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    onSubmit: (() -> Unit)? = null
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val isTouch = LocalIsTouch.current
    val innerFocus = remember { FocusRequester() }
    var tf by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    LaunchedEffect(value) { if (value != tf.text) tf = TextFieldValue(value, TextRange(value.length)) }
    var focused by remember { mutableStateOf(false) }
    var editing by remember(isTouch) { mutableStateOf(isTouch) }
    val imeVisible = WindowInsets.isImeVisible
    var imeSeen by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible, editing, isTouch) {
        if (isTouch) return@LaunchedEffect
        if (!editing) imeSeen = false
        else if (imeVisible) imeSeen = true
        else if (imeSeen) { editing = false; imeSeen = false }
    }
    BackHandler(enabled = !isTouch && focused && editing) {
        editing = false
        keyboard?.hide()
    }
    Box(
        modifier
            .glass(shape, 0.9f)
            .background(if (focused) Color(0x29FFFFFF) else Color.Transparent, shape)
            .border(
                width = if (focused) 2.dp else 0.6.dp,
                color = if (focused) Color(0xF2FFFFFF) else Color(0x38FFFFFF),
                shape = shape
            )
            .then(
                if (isTouch) Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    editing = true
                    runCatching { innerFocus.requestFocus() }
                    keyboard?.show()
                } else Modifier
            )
            .padding(horizontal = horizontalPadding, vertical = verticalPadding)
    ) {
        if (tf.text.isEmpty() && hint.isNotEmpty()) {
            Text(hint, color = SX.Muted, fontSize = fontSizeSp.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        BasicTextField(
            value = tf,
            onValueChange = {
                tf = it
                if (it.text != value) onValueChange(it.text)
            },
            singleLine = true,
            readOnly = if (isTouch) false else !editing,
            textStyle = TextStyle(color = Color.White, fontSize = fontSizeSp.sp, fontFamily = SX.Sans),
            cursorBrush = SolidColor(Color.White),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = keyboardOptions,
            keyboardActions = KeyboardActions(
                onSearch = { if (!isTouch) editing = false; keyboard?.hide(); onSubmit?.invoke() },
                onNext = { if (!isTouch) editing = false; focusManager.moveFocus(FocusDirection.Down) },
                onDone = { if (!isTouch) editing = false; keyboard?.hide(); onSubmit?.invoke() }
            ),
            modifier = fieldModifier
                .focusRequester(innerFocus)
                .fillMaxWidth()
                .onFocusChanged {
                    focused = it.isFocused
                    if (!isTouch && !it.isFocused) editing = false
                    if (isTouch && it.isFocused) keyboard?.show()
                }
                .onPreviewKeyEvent { ev ->
                    if (isTouch) return@onPreviewKeyEvent false
                    if (editing) {
                        if (ev.type == KeyEventType.KeyDown) {
                            val out = when {
                                ev.key == Key.DirectionUp -> FocusDirection.Up
                                ev.key == Key.DirectionDown -> FocusDirection.Down
                                ev.key == Key.DirectionRight && tf.selection.end >= tf.text.length -> FocusDirection.Right
                                ev.key == Key.DirectionLeft && tf.selection.start == 0 -> FocusDirection.Left
                                else -> null
                            }
                            if (out != null) {
                                editing = false
                                keyboard?.hide()
                                focusManager.moveFocus(out)
                                return@onPreviewKeyEvent true
                            }
                        }
                        return@onPreviewKeyEvent false
                    }
                    val dir = when (ev.key) {
                        Key.DirectionRight -> FocusDirection.Right
                        Key.DirectionLeft -> FocusDirection.Left
                        Key.DirectionUp -> FocusDirection.Up
                        Key.DirectionDown -> FocusDirection.Down
                        else -> null
                    }
                    when {
                        dir != null -> {
                            if (ev.type == KeyEventType.KeyDown) focusManager.moveFocus(dir)
                            true
                        }
                        ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter -> {
                            if (ev.type == KeyEventType.KeyUp) {
                                editing = true
                                keyboard?.show()
                            }
                            true
                        }
                        else -> false
                    }
                }
        )
    }
}

/**
 * Une rangée dont la zone (et donc son découpage) déborde de `amount` vers la gauche : le premier élément, agrandi au focus,
 * n'est plus rogné. À utiliser avec contentPadding(horizontal = amount) sur la LazyRow.
 */
fun Modifier.bleedStart(amount: Dp = SX.Gutter): Modifier = layout { measurable, constraints ->
    if (!constraints.hasBoundedWidth) {
        val p = measurable.measure(constraints)
        layout(p.width, p.height) { p.place(0, 0) }
    } else {
        val g = amount.roundToPx()
        val p = measurable.measure(constraints.copy(minWidth = 0, maxWidth = constraints.maxWidth + g))
        layout((p.width - g).coerceAtLeast(0), p.height) { p.place(-g, 0) }
    }
}

/**
 * Cible tactile d'au moins 48 dp (mode tactile uniquement) : la taille visuelle ne change pas, seule la zone de toucher grandit.
 * Sur TV, ne fait rien (apparence et focus inchangés). À placer en tête de chaîne, avant size() et tvFocus().
 */
fun Modifier.touchTarget48(): Modifier = this.composed {
    if (LocalIsTouch.current) Modifier.minimumInteractiveComponentSize() else Modifier
}

@Composable
fun RoundGlassButton(
    icon: ImageVector,
    hasNotification: Boolean,
    onClick: () -> Unit = {},
    description: String? = null,
    spinning: Boolean = false,
    modifier: Modifier = Modifier
) {
    val angle = if (spinning) {
        val transition = rememberInfiniteTransition(label = "btn_spin")
        val anim by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "btn_spin_angle"
        )
        anim
    } else 0f
    var focused by remember { mutableStateOf(false) }
    val p by rememberFocusProgress(focused)
    Box(
        modifier
            .touchTarget48()
            .size(40.dp)
            .onFocusChanged { focused = it.isFocused }
            .tvFocus(shape = CircleShape, scale = 1.1f, decorate = false, onClick = onClick)
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(CircleShape)
                // Fond sombre sous le gris : le bouton reste lisible sur une image claire de l'accueil.
                .background(androidx.compose.ui.graphics.lerp(Color(0xB32A2B30), SXFocus.Fill, p)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = description,
                tint = androidx.compose.ui.graphics.lerp(Color.White, SXFocus.On, p),
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer { rotationZ = angle }
            )
        }
        if (hasNotification) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 1.dp, end = 1.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFF59E0B))
                    .border(1.dp, Color(0xFF181A28), CircleShape)
            )
        }
    }
}

class QuickAction(
    val label: String,
    val icon: ImageVector,
    val accent: Color,
    val onSelect: () -> Unit
)

/**
 * Retrouve le (Kind, Item) correspondant à une entrée « Reprendre la lecture » afin de pouvoir
 * l'ajouter ou la retirer des favoris directement depuis l'appui long sur sa vignette.
 */
fun resolveWatchFavItem(w: Watch): Pair<Kind, Item>? {
    if (w.key.startsWith("vod:") || w.kind == Kind.VOD.key) {
        val vodId = w.key.removePrefix("vod:").trim()
        if (vodId.isEmpty()) return null
        val entry = Catalog.list(Kind.VOD).firstOrNull { it.id == vodId }
        val item = entry?.toItem() ?: Item(
            id = vodId,
            name = w.title,
            image = w.image,
            ext = null,
            cat = w.cat,
            rating = 0f,
            kind = Kind.VOD
        )
        return Kind.VOD to item
    }
    if (w.key.startsWith("ep:") || w.kind == Kind.SERIES.key) {
        val seriesTitle = cleanTitle(w.title.substringBefore(" · ").trim())
        val entry = Catalog.list(Kind.SERIES).firstOrNull { e ->
            (w.image != null && e.image == w.image) ||
                cleanTitle(e.name).equals(seriesTitle, ignoreCase = true)
        } ?: return null
        return Kind.SERIES to entry.toItem()
    }
    return null
}

/**
 * Renvoie les clés d'historique (« Reprendre la lecture ») associées à un film ou une série.
 */
fun matchingWatchKeys(ctx: Context, kind: Kind, item: Item): List<String> {
    if (kind == Kind.LIVE) return emptyList()
    val hist = History.load(ctx)
    if (hist.isEmpty()) return emptyList()
    return when (kind) {
        Kind.VOD -> {
            val k = "vod:" + item.id
            hist.filter { it.key == k }.map { it.key }
        }
        Kind.SERIES -> {
            val seriesClean = cleanTitle(item.name)
            hist.filter { w ->
                (w.kind == Kind.SERIES.key || w.key.startsWith("ep:")) &&
                    ((item.image != null && w.image == item.image) ||
                        cleanTitle(w.title.substringBefore(" · ").trim()).equals(seriesClean, ignoreCase = true))
            }.map { it.key }
        }
        Kind.LIVE -> emptyList()
    }
}

/**
 * Menu contextuel en verre dépoli (appui long OK ou touche Menu sur une vignette) :
 * permet de retirer un titre de « Reprendre la lecture » ou d'ajouter / retirer un favori.
 */
@Composable
fun QuickActionModal(
    title: String,
    subtitle: String,
    image: String?,
    landscapeImage: Boolean = false,
    subtitleLines: Int = 1,
    actions: List<QuickAction>,
    onDismiss: () -> Unit
) {
    val firstFocus = remember { FocusRequester() }
    val openedAt = remember { android.os.SystemClock.uptimeMillis() }
    LaunchedEffect(Unit) {
        delay(60)
        runCatching { firstFocus.requestFocus() }
    }
    Popup(
        alignment = Alignment.Center,
        onDismissRequest = onDismiss,
        properties = PopupProperties(
            focusable = true,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xC2050711))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                ),
            contentAlignment = Alignment.Center
        ) {
            val panelShape = RoundedCornerShape(20.dp)
            Column(
                Modifier
                    .widthIn(max = 356.dp)
                    .fillMaxWidth(0.9f)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
                    .clip(panelShape)
                    .background(
                        Brush.verticalGradient(
                            listOf(SX.Surface, SX.SurfaceLow)
                        )
                    )
                    .border(
                        1.1.dp,
                        Brush.linearGradient(
                            listOf(
                                Color(0x38FFFFFF),
                                Color(0x14FFFFFF)
                            )
                        ),
                        panelShape
                    )
                    .padding(horizontal = 20.dp, vertical = 18.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val thumbW = if (landscapeImage) 64.dp else 44.dp
                    val thumbH = if (landscapeImage) 42.dp else 62.dp
                    val thumbShape = RoundedCornerShape(10.dp)
                    Box(
                        Modifier
                            .width(thumbW)
                            .height(thumbH)
                            .clip(thumbShape)
                            .background(SX.Placeholder)
                            .border(0.7.dp, Color(0x40FFFFFF), thumbShape),
                        contentAlignment = Alignment.Center
                    ) {
                        if (!image.isNullOrBlank()) {
                            NetImage(
                                url = image,
                                widthDp = thumbW,
                                heightDp = thumbH,
                                contentScale = if (landscapeImage) ContentScale.Fit else ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(if (landscapeImage) Modifier.padding(6.dp) else Modifier)
                            )
                        } else {
                            Text(
                                text = title.take(2).uppercase(),
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(Modifier.width(13.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = title,
                            color = Color.White,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = subtitle,
                            color = SX.Text2,
                            fontSize = 11.sp,
                            maxLines = subtitleLines,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(0.8.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color.Transparent, Color(0x33FFFFFF), Color.Transparent)
                            )
                        )
                )
                Spacer(Modifier.height(12.dp))

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    actions.forEachIndexed { idx, act ->
                        var rowFocused by remember { mutableStateOf(false) }
                        val rowShape = RoundedCornerShape(SX.RTile)
                        val rp = rememberFocusProgress(rowFocused).value
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .then(if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier)
                                .onFocusChanged { rowFocused = it.isFocused }
                                .tvFocus(
                                    shape = rowShape,
                                    scale = 1.0f,
                                    decorate = false,
                                    onClick = {
                                        if (android.os.SystemClock.uptimeMillis() - openedAt >= 320L) {
                                            onDismiss()
                                            act.onSelect()
                                        }
                                    }
                                )
                                .clip(rowShape)
                                .background(lerp(Color(0x14FFFFFF), SXFocus.Fill, rp))
                                .padding(horizontal = 13.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier
                                    .size(28.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(lerp(Color(0x1FFFFFFF), Color(0x140B0D19), rp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = act.icon,
                                    contentDescription = null,
                                    // Accent blanc : il s'inverse sous la télécommande (ligne blanche).
                                    tint = if (act.accent == Color.White) lerp(Color.White, SXFocus.On, rp) else act.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(Modifier.width(11.dp))
                            Text(
                                text = act.label,
                                color = lerp(Color.White, SXFocus.On, rp),
                                fontSize = 13.5.sp,
                                fontWeight = if (rowFocused) FontWeight.Bold else FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    // Bouton Annuler
                    var cancelFocused by remember { mutableStateOf(false) }
                    val cancelShape = RoundedCornerShape(SX.RTile)
                    val cp = rememberFocusProgress(cancelFocused).value
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .onFocusChanged { cancelFocused = it.isFocused }
                            .tvFocus(
                                shape = cancelShape,
                                scale = 1.0f,
                                decorate = false,
                                onClick = {
                                    if (android.os.SystemClock.uptimeMillis() - openedAt >= 320L) {
                                        onDismiss()
                                    }
                                }
                            )
                            .clip(cancelShape)
                            .background(lerp(Color(0x0FFFFFFF), SXFocus.Fill, cp))
                            .padding(horizontal = 13.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0x22FFFFFF)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = null,
                                tint = lerp(SX.Text2, SXFocus.On, cp),
                                modifier = Modifier.size(15.dp)
                            )
                        }
                        Spacer(Modifier.width(11.dp))
                        Text(
                            text = stringResource(R.string.cancel),
                            color = lerp(SX.Text2, SXFocus.On, cp),
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

/** Pastille « Favori » posée sur une jaquette : cœur blanc sur rouge vif, cerclé de blanc, lisible sur n'importe quelle image. */
@Composable
fun FavBadge(modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp = 22.dp) {
    androidx.compose.foundation.layout.Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(Color(0xFFEC4899))
            .border(1.5.dp, Color.White, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        androidx.compose.material3.Icon(
            androidx.compose.material.icons.Icons.Filled.Favorite, null,
            tint = Color.White, modifier = Modifier.size(size * 0.58f)
        )
    }
}
