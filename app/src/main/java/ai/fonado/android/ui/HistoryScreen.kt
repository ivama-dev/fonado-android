@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package ai.fonado.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ai.fonado.android.model.*
import java.text.DateFormat
import java.util.Date

private data class HistoryGroup(val calls: List<HistoryEntry>) { val latest get() = calls.first() }
private fun groupCalls(entries: List<HistoryEntry>): List<HistoryGroup> {
    val grouped = mutableListOf<HistoryGroup>()
    entries.sortedByDescending { it.timestamp }.forEach { entry ->
        val previous = grouped.lastOrNull()
        val sameDate = previous != null && DateFormat.getDateInstance().format(Date(epochMillis(previous.latest.timestamp))) == DateFormat.getDateInstance().format(Date(epochMillis(entry.timestamp)))
        if (entry.missed && previous?.latest?.missed == true && previous.latest.number == entry.number && sameDate) grouped[grouped.lastIndex] = previous.copy(calls = previous.calls + entry)
        else grouped += HistoryGroup(listOf(entry))
    }
    return grouped
}
internal fun epochMillis(timestamp: Long) = if (timestamp < 100_000_000_000L) timestamp * 1000 else timestamp

@Composable
internal fun HistoryScreen(state: AppState, onAction: (AppAction) -> Unit, directory: HistoryAddressBook? = null) {
    var missedOnly by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by remember(state.userId, state.selectedTenantId, state.historyDirectoryGeneration, state.signedIn) {
        mutableStateOf<HistoryGroup?>(null)
    }
    var clearAll by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = state.historyAddressBookScope
    val resolver = remember(directory, scope, refresh) { HistoryAddressBookResolver() }
    val names = key(resolver) { resolver.names.collectAsState().value }
    val entries = remember(state.history, missedOnly, query, names) {
        groupCalls(state.history.filter {
            (!missedOnly || it.missed) && matches(query, it.addressBookDisplayName(names), it.name, it.number)
        })
    }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(!missedOnly, onClick = { missedOnly = false }, label = { Text("Alle") })
            Spacer(Modifier.width(8.dp))
            FilterChip(missedOnly, onClick = { missedOnly = true }, label = { Text("Verpasst") })
            Spacer(Modifier.weight(1f))
            IconButton({ refresh++; onAction(AppAction.Refresh) }) { Icon(Icons.Default.Refresh, "Anrufliste aktualisieren") }
            if (state.history.isNotEmpty()) IconButton({ clearAll = true }) { Icon(Icons.Default.DeleteOutline, "Anrufliste leeren") }
        } }
        item { SearchField(query, { query = it }) }
        if (entries.isEmpty()) item { EmptyState(Icons.Default.Schedule, if (missedOnly) "Keine verpassten Anrufe" else "Deine Anrufliste", if (query.isBlank()) "Abgeschlossene Anrufe werden mit deinem Fonado-Konto synchronisiert." else "Keine passenden Anrufe gefunden.") }
        items(entries, key = { it.latest.id }) { group ->
            val call = group.latest
            val name = call.addressBookDisplayName(names)
            ResolveHistoryName(call, directory, scope, resolver)
            Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable { onAction(AppAction.Dial(call.number, call.name)) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(if (call.missed) Icons.Default.CallMissed else if (call.direction in listOf("outgoing", "outbound")) Icons.Default.CallMade else Icons.Default.CallReceived, null, tint = if (call.missed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(name + if (group.calls.size > 1) " (${group.calls.size})" else "", style = MaterialTheme.typography.titleMedium, color = if (call.missed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                            Text(call.number, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(epochMillis(call.timestamp))), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    IconButton({ selected = group }) { Icon(Icons.Default.Info, "Details zu $name", tint = MaterialTheme.colorScheme.primary) }
                }
            }
        }
    }
    selected?.let { group ->
        val call = group.latest
        val name = call.addressBookDisplayName(names)
        ResolveHistoryName(call, directory, scope, resolver)
        ModalBottomSheet(onDismissRequest = { selected = null }, containerColor = MaterialTheme.colorScheme.background) {
            LazyColumn(contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                item { Avatar(name, large = true) }
                item { Text(name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center) }
                item { Text(call.number, style = MaterialTheme.typography.bodyLarge) }
                items(group.calls, key = { it.id }) { entry ->
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMillis(entry.timestamp))), style = MaterialTheme.typography.titleSmall)
                        Text(if (entry.missed) "Verpasster Anruf" else if (entry.direction in listOf("outgoing", "outbound")) "Ausgehender Anruf" else "Eingehender Anruf", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (entry.duration > 0) Text("${entry.duration / 60} Min. ${entry.duration % 60} Sek.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                item { GreenButton("Anrufen", { selected = null; onAction(AppAction.Dial(call.number, call.name)) }, Modifier.fillMaxWidth(), enabled = state.sipConfiguration != null, icon = Icons.Default.Phone) }
                item { Row(verticalAlignment = Alignment.CenterVertically) { FavoriteToggle(state, "number:${call.number}", call.name.ifBlank { call.number }, call.number, "", onAction); Text("Als Favorit speichern", style = MaterialTheme.typography.bodyMedium) } }
                item { NativeContactButton(call.name, call.number) }
                item { TextButton({ onAction(AppAction.DeleteHistory(group.calls.map { it.id })); selected = null }) { Text(if (group.calls.size > 1) "Diese Anrufe löschen" else "Anruf löschen", color = MaterialTheme.colorScheme.error) } }
                item { Spacer(Modifier.navigationBarsPadding()) }
            }
        }
    }
    if (clearAll) AlertDialog(onDismissRequest = { clearAll = false }, title = { Text("Anrufliste leeren?") }, text = { Text("Die Einträge werden aus deiner persönlichen Fonado-Anrufliste entfernt.") }, confirmButton = { TextButton({ onAction(AppAction.DeleteHistory(clearAll = true)); clearAll = false }) { Text("Anrufliste leeren", color = MaterialTheme.colorScheme.error) } }, dismissButton = { TextButton({ clearAll = false }) { Text("Abbrechen") } })
}

@Composable
private fun ResolveHistoryName(
    call: HistoryEntry, directory: HistoryAddressBook?, scope: HistoryAddressBookScope?, resolver: HistoryAddressBookResolver
) {
    if (directory == null || scope == null) return
    val number = call.addressBookLookupNumber() ?: return
    LaunchedEffect(resolver, number) {
        resolver.resolve(number) { directory.lookupHistoryAddressBook(scope, it) }
    }
}
