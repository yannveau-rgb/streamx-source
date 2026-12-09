package eu.streamx.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Réglage de la météo : activée / désactivée, ville saisie au clavier (géocodage Open-Meteo) ou position automatique.
 * Ouvert par OK sur le widget météo de l'accueil ; Réglages peut aussi l'ouvrir : `if (show) WeatherSettingsDialog { show = false }`.
 */
@Composable
fun WeatherSettingsDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    // Lus à chaque changement de réglage (Weather.version) pour rester à jour.
    val ver = Weather.version
    val enabled = remember(ver) { Weather.isEnabled(ctx) }
    val city = remember(ver) { Weather.city(ctx) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Weather.Place>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(60); runCatching { first.requestFocus() } }

    fun search() {
        if (busy || query.trim().length < 2) return
        busy = true; failed = false
        scope.launch {
            val r = Weather.search(query)
            failed = r == null
            results = r ?: emptyList()
            busy = false
        }
    }

    Popup(
        alignment = Alignment.Center,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true, dismissOnBackPress = true, dismissOnClickOutside = true)
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xC2050711))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
            contentAlignment = Alignment.Center
        ) {
            val panelShape = RoundedCornerShape(20.dp)
            Column(
                Modifier
                    .widthIn(max = 460.dp)
                    .fillMaxWidth(0.92f)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
                    .clip(panelShape)
                    .background(Brush.verticalGradient(listOf(Color(0xF5151931), Color(0xFA0C0E1D))))
                    .border(1.1.dp, Brush.linearGradient(listOf(Color(0x80FFFFFF), LocalNavTheme.current.ring.copy(alpha = 0.55f), Color(0x28FFFFFF))), panelShape)
                    .padding(22.dp)
            ) {
                Text(stringResource(R.string.weather_title), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(if (enabled) R.string.weather_state_on else R.string.weather_state_off) + "  ·  " +
                        (if (city != null) stringResource(R.string.weather_city_value, city) else stringResource(R.string.weather_city_auto)),
                    color = SX.Text2, fontSize = 12.sp
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionChip(stringResource(if (enabled) R.string.weather_turn_off else R.string.weather_turn_on), Modifier.focusRequester(first)) {
                        Weather.setEnabled(ctx, !enabled)
                    }
                    if (city != null) ActionChip(stringResource(R.string.weather_use_auto)) { Weather.clearCity(ctx) }
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                    GlassInputBox(
                        value = query,
                        onValueChange = { query = it },
                        hint = stringResource(R.string.weather_city_hint),
                        shape = RoundedCornerShape(50),
                        fontSizeSp = 12f,
                        horizontalPadding = 16.dp,
                        verticalPadding = 8.dp,
                        modifier = Modifier.weight(1f),
                        onSubmit = { search() }
                    )
                    ActionChip(stringResource(R.string.weather_search)) { search() }
                }
                Spacer(Modifier.height(10.dp))
                val r = results
                when {
                    busy -> Text(stringResource(R.string.weather_searching), color = SX.Muted, fontSize = 12.sp)
                    failed -> Text(stringResource(R.string.weather_search_error), color = SX.Muted, fontSize = 12.sp)
                    r != null && r.isEmpty() -> Text(stringResource(R.string.weather_no_result), color = SX.Muted, fontSize = 12.sp)
                    r != null -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        r.forEach { p ->
                            SelectChip(p.label, p.name == city, Modifier.fillMaxWidth()) {
                                Weather.setCity(ctx, p)
                                onDismiss()
                            }
                        }
                    }
                    else -> Text(stringResource(R.string.weather_ip_note), color = SX.Muted, fontSize = 11.sp)
                }
                Spacer(Modifier.height(14.dp))
                ActionChip(stringResource(R.string.weather_close), onClick = onDismiss)
            }
        }
    }
}
