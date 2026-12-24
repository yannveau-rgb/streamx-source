package eu.streamx.app

import android.content.Context
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Code parental (jamais enregistré en clair : sel + PBKDF2-SHA256, 10 000 itérations) et état du mode enfant.
 * Après 5 codes faux, la saisie est bloquée 30 s, puis le délai double à chaque nouvel échec (1 h au plus) :
 * essayer les 10 000 codes à 4 chiffres depuis la télécommande devient impraticable.
 */
object ParentalStore {
    private const val PREFS = "streamx_parental"
    var version by mutableIntStateOf(0)

    private fun sp(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    /** Ancien format (avant 0.12.2) : une seule passe SHA-256, encore lu puis converti au premier code juste. */
    private fun legacyHash(salt: ByteArray, pin: String): String =
        Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(salt + pin.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)

    // Calculé au clic sur « Valider » : 10 000 itérations restent imperceptibles sur une clé TV ; le vrai rempart est le blocage progressif.
    private const val ITERATIONS = 10_000
    private fun hash(salt: ByteArray, pin: String): String {
        val spec = javax.crypto.spec.PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 256)
        val raw = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return Base64.encodeToString(raw, Base64.NO_WRAP)
    }

    private const val FREE_TRIES = 5
    private const val FIRST_LOCK_MS = 30_000L
    private const val MAX_LOCK_MS = 60 * 60_000L

    /** Temps restant avant de pouvoir ressaisir un code (0 = libre). */
    fun lockRemainingMs(c: Context): Long =
        (sp(c).getLong("lock_until", 0L) - System.currentTimeMillis()).coerceIn(0L, MAX_LOCK_MS)

    private fun recordFailure(c: Context) {
        val fails = sp(c).getInt("fails", 0) + 1
        val e = sp(c).edit().putInt("fails", fails)
        if (fails >= FREE_TRIES) {
            val lock = (FIRST_LOCK_MS shl (fails - FREE_TRIES).coerceAtMost(7)).coerceAtMost(MAX_LOCK_MS)
            e.putLong("lock_until", System.currentTimeMillis() + lock)
        }
        e.apply()
        version++
    }

    fun hasPin(c: Context): Boolean = sp(c).contains("hash")

    fun setPin(c: Context, pin: String) {
        val salt = ByteArray(12).also { SecureRandom().nextBytes(it) }
        sp(c).edit().putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP)).putString("hash", hash(salt, pin))
            .putInt("algo", 2).remove("fails").remove("lock_until").apply()
        version++
    }

    /** Vérifie le code. Refuse sans calculer pendant un blocage ; compte les échecs. */
    fun check(c: Context, pin: String): Boolean {
        if (lockRemainingMs(c) > 0) return false
        val salt = sp(c).getString("salt", null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return false
        val legacy = sp(c).getInt("algo", 1) < 2
        val computed = if (legacy) legacyHash(salt, pin) else hash(salt, pin)
        val ok = MessageDigest.isEqual(computed.toByteArray(), (sp(c).getString("hash", "") ?: "").toByteArray())
        if (!ok) {
            recordFailure(c)
            return false
        }
        if (legacy) {
            // Conversion transparente vers le format renforcé, sans toucher au mode enfant.
            val kids = sp(c).getBoolean("kids", false)
            setPin(c, pin)
            sp(c).edit().putBoolean("kids", kids).apply()
        } else if (sp(c).contains("fails")) {
            sp(c).edit().remove("fails").remove("lock_until").apply()
        }
        return true
    }

    fun clearPin(c: Context) {
        sp(c).edit().remove("salt").remove("hash").remove("algo").remove("fails").remove("lock_until").putBoolean("kids", false).apply()
        version++
    }

    fun kidsMode(c: Context): Boolean = sp(c).getBoolean("kids", false) && hasPin(c)

    fun setKids(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("kids", on).apply()
        version++
        // Rangée « Continuer à regarder » de Google TV : vidée en mode enfant, remise en sortant.
        WatchNext.syncNow(c)
    }
}

/** Vrai dans [KidsShell] : les fiches y masquent ce qui sort de l'univers Enfants (YouTube, titres similaires non filtrés). */
val LocalKidsMode = staticCompositionLocalOf { false }

/** Règles de l'écran « Qui regarde ? » : quand faut-il le code parental ? (sans Android, donc testables) */
internal object KidsGate {
    /** Passer d'un profil Enfant à un autre type de profil. En mode enfant global, tout profil reste dans l'univers Enfants : pas de code. */
    fun needsPinToSelect(hasPin: Boolean, kidsMode: Boolean, activeIsKids: Boolean, targetIsKids: Boolean): Boolean =
        hasPin && !kidsMode && activeIsKids && !targetIsKids

    /** Créer, modifier ou supprimer un profil depuis une session enfant. */
    fun needsPinToManage(hasPin: Boolean, kidsMode: Boolean, activeIsKids: Boolean): Boolean =
        hasPin && (kidsMode || activeIsKids)

    /** Enregistrer un profil Enfant sans code existant : le faire choisir, mais seulement par un adulte (hors session enfant). */
    fun mustCreatePin(hasPin: Boolean, activeIsKids: Boolean, savedIsKids: Boolean): Boolean =
        savedIsKids && !hasPin && !activeIsKids
}

/** Choix d'un premier code parental (saisie puis confirmation) ; [onDone] n'est appelé qu'une fois le code enregistré. */
@Composable
fun PinCreate(onDone: () -> Unit, onCancel: () -> Unit) {
    val ctx = LocalContext.current
    var first by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    PinPrompt(
        stringResource(if (first.isEmpty()) R.string.kids_pin_required else R.string.pin_confirm), wrong,
        onSubmit = { p ->
            when {
                first.isEmpty() -> { first = p; wrong = false }
                p == first -> { ParentalStore.setPin(ctx, p); onDone() }
                else -> wrong = true
            }
        },
        onCancel = onCancel
    )
}

/** Saisie d'un code à 4 chiffres dans une fenêtre à part (le focus reste dans la fenêtre). */
@Composable
fun PinPrompt(title: String, error: Boolean, onSubmit: (String) -> Unit, onCancel: () -> Unit) {
    // Le champ repart vide à chaque étape (nouveau code, confirmation…) et après un code refusé.
    val ctx = LocalContext.current
    var pin by remember(title, error, ParentalStore.version) { mutableStateOf("") }
    // Compte à rebours affiché pendant un blocage après trop de codes faux.
    var lockLeft by remember { mutableStateOf(ParentalStore.lockRemainingMs(ctx)) }
    LaunchedEffect(ParentalStore.version) {
        lockLeft = ParentalStore.lockRemainingMs(ctx)
        while (lockLeft > 0) {
            delay(1000)
            lockLeft = ParentalStore.lockRemainingMs(ctx)
        }
    }
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color(0xCC05060F)), contentAlignment = Alignment.Center) {
            Column(Modifier.width(360.dp).glass(RoundedCornerShape(SX.RPanel), 1.1f).background(Color(0xF51C1D21)).padding(22.dp)) {
                Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                LoginField(stringResource(R.string.pin_label), pin, { pin = it.filter { c -> c.isDigit() }.take(8) }, password = true)
                if (lockLeft > 0) {
                    Text(stringResource(R.string.pin_locked, ((lockLeft + 999) / 1000).toInt()), color = SX.Danger, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
                } else if (error) {
                    Text(stringResource(R.string.pin_wrong), color = SX.Danger, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                    PillButton(stringResource(R.string.pin_ok), true) { if (pin.length >= 4 && lockLeft == 0L) onSubmit(pin) }
                    PillButton(stringResource(R.string.cancel), false) { onCancel() }
                }
            }
        }
    }
}

/**
 * Mode enfant : seul l'univers Enfants est accessible (pas de Réglages, ni de recherche, ni d'autres rubriques).
 * Le cadenas en haut à droite demande le code pour en sortir. [onSwitchProfile] reçoit vrai si le code vient d'être donné.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun KidsShell(account: Account, onSwitchProfile: ((unlocked: Boolean) -> Unit)? = null) {
    val ctx = LocalContext.current
    val focus = LocalFocusManager.current
    var detail by remember { mutableStateOf<Pair<Kind, Item>?>(null) }
    var asking by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf(false) }
    val open: OpenDetail = { k, i ->
        if (detail == null) FocusMemory.onOpenDetail()
        detail = k to i
    }
    val closeDetail: () -> Unit = {
        FocusMemory.onCloseDetail()
        detail = null
    }
    BackHandler(enabled = detail != null) { closeDetail() }
    val sectionType = when (detail?.first) {
        Kind.SERIES -> NavIconType.SERIES
        Kind.VOD -> NavIconType.MOVIES
        else -> NavIconType.KIDS
    }
    CompositionLocalProvider(LocalNavTheme provides navThemeOf(sectionType), LocalKidsMode provides true) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(SX.BgTop, SX.BgBottom)))) {
            val d = detail
            when {
                d != null && d.first == Kind.SERIES -> SeriesScreen(account, d.second) { closeDetail() }
                d != null -> MovieScreen(account, d.second, { closeDetail() }, open)
                else -> ThemedHubScreen(HubTheme.KIDS, account, open)
            }
            Box(Modifier.align(Alignment.TopEnd).padding(top = 18.dp, end = 28.dp)) {
                RoundGlassButton(Icons.Outlined.Lock, false, {
                    if (ParentalStore.hasPin(ctx)) {
                        wrong = false
                        asking = true
                    } else if (onSwitchProfile != null) {
                        onSwitchProfile(false)
                    }
                }, description = stringResource(R.string.kids_exit))
            }
            if (asking) {
                PinPrompt(stringResource(R.string.kids_exit_title), wrong, onSubmit = { p ->
                    if (ParentalStore.check(ctx, p)) {
                        asking = false
                        ParentalStore.setKids(ctx, false)
                        onSwitchProfile?.invoke(true)
                    } else wrong = true
                }, onCancel = { asking = false })
            }
        }
    }
}
