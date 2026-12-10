package ai.fonado.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ai.fonado.android.model.AppAction
import ai.fonado.android.model.AppState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Only the SIP adapter's opt-in, sanitized in-memory messages are displayed. */
@Composable
internal fun SipMessagesScreen(state: AppState, onAction: (AppAction) -> Unit) {
    var followLatest by rememberSaveable { mutableStateOf(true) }
    val packets = state.telephony.sipMessages.takeLast(150)
    val list = rememberLazyListState()
    LaunchedEffect(followLatest, packets.lastOrNull()) {
        if (followLatest && packets.isNotEmpty()) list.scrollToItem(packets.size)
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("SIP-Mitschnitt aktiv", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Switch(state.telephony.sipCaptureEnabled, { onAction(AppAction.SetSipCapture(it)) }, modifier = Modifier.semantics { contentDescription = "SIP-Mitschnitt aktiv" })
                IconButton({ onAction(AppAction.ClearSipMessages) }, enabled = packets.isNotEmpty()) { Icon(Icons.Default.DeleteOutline, "SIP-Meldungen löschen") }
            }
            Text("Vor dem Registrieren aktivieren. Zeigt SIP-Adressen und Rufnummern; Authentifizierung und Schlüssel sind ausgeblendet. Nur im Arbeitsspeicher, maximal 150 Meldungen.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Neueste Meldung verfolgen", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(followLatest, { followLatest = it }, modifier = Modifier.semantics { contentDescription = "Neueste Meldung verfolgen" })
            }
        }
        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth().background(FonadoAnthracite), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            if (packets.isEmpty()) item {
                Text(if (state.telephony.sipCaptureEnabled) "Warte auf SIP-Meldungen …\nBeim nächsten Registrierungsversuch oder Gespräch erscheinen hier gefilterte SDK-Meldungen." else "Mitschnitt ausgeschaltet. Aktiviere ihn vor dem nächsten Registrierungsversuch.", color = Color.White, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
            }
            items(packets) { packet ->
                SelectionContainer {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(packet.direction, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold), color = Color(0xFFA6CCFF), modifier = Modifier.weight(1f))
                            Text(SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date(epochMillis(packet.timestamp))), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = Color(0xFFA6CCFF))
                        }
                        Text(packet.text, color = Color.White, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                        HorizontalDivider(color = Color.Gray)
                    }
                }
            }
            item { Spacer(Modifier.height(1.dp)) }
        }
        Text("Gefilterte SDK-Meldungen, kein vollständiger Netzwerkmitschnitt. Nicht freigegebene Header und Nachrichteninhalte werden ausgeblendet.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
