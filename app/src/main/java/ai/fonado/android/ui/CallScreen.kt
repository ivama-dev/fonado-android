@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package ai.fonado.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ai.fonado.android.model.*
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
internal fun CallScreen(state: AppState, onAction: (AppAction) -> Unit) {
    val original = state.telephony.call ?: return
    val call = state.telephony.consultation ?: original
    var sheet by remember(call.id) { mutableStateOf<String?>(null) }
    var time by remember(call.connectedAt) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(call.connectedAt) { while (call.connectedAt > 0) { time = System.currentTimeMillis(); delay(1000) } }
    val incoming = call.incoming && call.connectedAt == 0L && call.status == "Eingehender Anruf"
    val connected = call.connectedAt > 0L
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            LazyColumn(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentPadding = PaddingValues(26.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
                item { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 20.dp)) { Icon(Icons.Default.Phone, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant); Text(if (incoming) "Fonado · Eingehender Anruf" else "Fonado · Anruf", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                if (state.telephony.consultation != null) item { Text("Gehalten: ${original.name.ifBlank { original.number }}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
                item { Avatar(call.name.ifBlank { call.number }, state.team.firstOrNull { it.number == call.number }?.picture, large = true) }
                item { Text(call.name.ifBlank { call.number }, style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center) }
                if (call.name != call.number && call.number.isNotBlank()) item { Text(call.number, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                item { Text(when { call.held -> "Anruf wird gehalten"; connected && call.status == "Verbunden" -> {
                    val seconds = ((time - epochMillis(call.connectedAt)) / 1000).coerceAtLeast(0)
                    String.format(Locale.getDefault(), "%02d:%02d", seconds / 60, seconds % 60)
                }; else -> call.status }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
                if (state.telephony.consultation != null) item { SettingsCard {
                    GreenButton("Gespräche verbinden", { onAction(AppAction.CompleteTransfer) }, Modifier.fillMaxWidth(), enabled = connected)
                    TextButton({ onAction(AppAction.CancelTransfer) }, Modifier.fillMaxWidth()) { Text("Zurück zum ersten Gespräch") }
                } }
                item {
                    Column(Modifier.widthIn(max = 390.dp).fillMaxWidth().padding(vertical = 26.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CallControl("Stumm", if (call.muted) Icons.Default.MicOff else Icons.Default.Mic, call.muted, connected, Modifier.weight(1f)) { onAction(AppAction.ToggleMute) }
                            CallControl("Audio", if (state.telephony.speaker) Icons.Default.VolumeUp else Icons.Default.PhoneInTalk, state.telephony.speaker, connected, Modifier.weight(1f)) { sheet = "audio" }
                            CallControl("Tastatur", Icons.Default.Dialpad, false, connected, Modifier.weight(1f)) { sheet = "tones" }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CallControl(if (call.held) "Fortsetzen" else "Halten", if (call.held) Icons.Default.PlayArrow else Icons.Default.Pause, call.held, connected && state.telephony.consultation == null, Modifier.weight(1f)) { onAction(AppAction.ToggleHold) }
                            CallControl("Vermitteln", Icons.Default.CallSplit, false, connected && state.telephony.consultation == null, Modifier.weight(1f)) { sheet = "transfer" }
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
                if (incoming) item { GreenButton("Annehmen", { onAction(AppAction.Answer) }, Modifier.widthIn(max = 390.dp).fillMaxWidth(), icon = Icons.Default.Phone) }
                item {
                    Button({ onAction(if (incoming) AppAction.Decline else AppAction.EndCall) }, Modifier.widthIn(max = 390.dp).fillMaxWidth().heightIn(min = 56.dp), shape = RoundedCornerShape(20.dp), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) {
                        Icon(Icons.Default.CallEnd, null); Spacer(Modifier.width(10.dp)); Text(if (incoming) "Ablehnen" else if (state.telephony.consultation != null) "Beide Gespräche beenden" else "Auflegen")
                    }
                }
                state.telephony.error?.let { item { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) } }
                state.message?.let { item { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                item { TextButton({ sheet = "diagnostics" }) { Text("Diagnose") } }
            }
        }
        when (sheet) {
            "audio" -> AlertDialog(onDismissRequest = { sheet = null }, title = { Text("Audioausgabe") }, text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (state.telephony.audioRoutes.isEmpty()) {
                        Text("Wähle, wo du dein Gespräch hörst.", style = MaterialTheme.typography.bodyMedium)
                        Row(Modifier.fillMaxWidth().clickable { onAction(AppAction.ToggleSpeaker); sheet = null }, verticalAlignment = Alignment.CenterVertically) { RadioButton(state.telephony.speaker, { onAction(AppAction.ToggleSpeaker); sheet = null }); Text(if (state.telephony.speaker) "Zum Hörer wechseln" else "Lautsprecher einschalten") }
                    } else state.telephony.audioRoutes.forEach { route -> Row(Modifier.fillMaxWidth().clickable { onAction(AppAction.SelectAudioRoute(route.id)); sheet = null }, verticalAlignment = Alignment.CenterVertically) { RadioButton(route.selected, { onAction(AppAction.SelectAudioRoute(route.id)); sheet = null }); Text(route.name) } }
                    Text("Der Haken zeigt, wo du dein Gespräch hörst.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }, confirmButton = { TextButton({ sheet = null }) { Text("Fertig") } })
            "tones" -> ModalBottomSheet(onDismissRequest = { sheet = null }, containerColor = MaterialTheme.colorScheme.background) {
                var tones by remember(call.id) { mutableStateOf("") }
                Column(Modifier.padding(24.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Tastatur", style = MaterialTheme.typography.headlineSmall)
                    Text(tones.ifBlank { "Ziffern für das Sprachmenü" }, style = MaterialTheme.typography.titleMedium)
                    NumberKeys(Modifier.widthIn(max = 340.dp)) { digit -> tones = (tones + digit).takeLast(64); onAction(AppAction.Dtmf(digit.first())) }
                }
            }
            "transfer" -> TransferDialog(state, onAction) { sheet = null }
            "diagnostics" -> AlertDialog(onDismissRequest = { sheet = null }, title = { Text("Aktuelles Audio") }, text = { AudioDiagnostics(state) }, confirmButton = { TextButton({ sheet = null }) { Text("Fertig") } })
        }
    }
}

@Composable
private fun CallControl(label: String, icon: ImageVector, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(9.dp)) {
        FilledIconButton(onClick, Modifier.size(66.dp), enabled = enabled, shape = RoundedCornerShape(23.dp), colors = IconButtonDefaults.filledIconButtonColors(containerColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface, contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)) { Icon(icon, label, Modifier.size(26.dp)) }
        Text(label, style = MaterialTheme.typography.bodySmall, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun TransferDialog(state: AppState, onAction: (AppAction) -> Unit, dismiss: () -> Unit) {
    var number by remember { mutableStateOf("") }
    var favorites by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Vermitteln") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedTextField(number, { number = it.take(64) }, Modifier.fillMaxWidth(), label = { Text("Durchwahl oder Telefonnummer") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), singleLine = true)
            if (state.favorites.isNotEmpty()) Box {
                TextButton({ favorites = true }) { Text("Favorit auswählen"); Icon(Icons.Default.ExpandMore, null) }
                DropdownMenu(favorites, { favorites = false }) { state.favorites.forEach { contact -> DropdownMenuItem(text = { Text("${contact.name} · ${contact.number}") }, onClick = { number = contact.number; favorites = false }) } }
            }
            GreenButton("Erst Rücksprache halten", { onAction(AppAction.Transfer(number.trim(), attended = true)); dismiss() }, Modifier.fillMaxWidth(), enabled = number.isNotBlank())
            OutlinedButton({ onAction(AppAction.Transfer(number.trim(), attended = false)); dismiss() }, Modifier.fillMaxWidth(), enabled = number.isNotBlank()) { Text("Direkt vermitteln") }
            Text("Bei Rücksprache wird dein bisheriges Gespräch gehalten. Danach kannst du verbinden oder zum ursprünglichen Gespräch zurückkehren.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }, confirmButton = { TextButton(dismiss) { Text("Abbrechen") } })
}

@Composable
internal fun AudioDiagnostics(state: AppState) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val stats = state.telephony.audioStatistics
        if (stats == null) item { Text(if (state.telephony.call == null) "Kein laufendes Gespräch" else "Noch keine Audiomesswerte", style = MaterialTheme.typography.bodyMedium) }
        else {
            item { Detail("Codec", stats.codec + if (stats.sampleRate > 0) " · ${stats.sampleRate} Hz" else "") }
            item { Detail("Empfang", String.format(Locale.getDefault(), "%.1f kbit/s", stats.downloadKbps)) }
            item { Detail("Senden", String.format(Locale.getDefault(), "%.1f kbit/s", stats.uploadKbps)) }
            item { Detail("Jitter", String.format(Locale.getDefault(), "%.1f ms", stats.jitterMs)) }
            item { Detail("Paketverlust Empfang", String.format(Locale.getDefault(), "%.1f %%", stats.lossPercent)) }
        }
        item { Detail("Registrierung", state.telephony.registration) }
        state.telephony.error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
    }
}
