package ai.fonado.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.fonado.android.model.*
import java.text.DateFormat
import java.util.Date
import java.util.UUID

@Composable
internal fun FavoritesScreen(state: AppState, onAction: (AppAction) -> Unit, onEdit: () -> Unit, onContact: (DeviceContact) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { SearchField(query, { query = it }) }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Deine Kurzwahl", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                TextButton(onEdit, enabled = state.signedIn) { Text("Bearbeiten") }
            }
        }
        if (query.isBlank()) {
            if (state.favorites.isEmpty() && state.favoriteGroups.size <= 1) item {
                EmptyState(Icons.Default.StarBorder, "Deine Favoriten", "Öffne Kontakte oder suche hier nach einem Namen. Mit dem Stern speicherst du eine Rufnummer als Favorit.")
            }
            state.favoriteGroups.forEach { group ->
                item(key = "group-${group.id}") { SectionTitle(group.name) }
                val contacts = state.favorites.filter { it.groupId == group.id }
                if (contacts.isEmpty() && state.favoriteGroups.size > 1) item { Text("Noch keine Favoriten in dieser Gruppe.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                contacts.chunked(2).forEach { row -> item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { favorite ->
                            Surface(onClick = { onAction(AppAction.Dial(favorite.number, favorite.name)) }, shape = RoundedCornerShape(23.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.weight(1f).semantics { contentDescription = "${favorite.name} anrufen, ${favorite.number}" }) {
                                Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                                        val person = favoriteMember(favorite, state)
                                        Avatar(favorite.name, person?.picture)
                                        Icon(Icons.Default.Phone, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                    }
                                    Spacer(Modifier.height(9.dp))
                                    Text(favorite.name, style = MaterialTheme.typography.titleMedium)
                                    Text(listOf(favorite.role, favorite.number).filter(String::isNotBlank).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    favoriteMember(favorite, state)?.let { Presence(it.presence, peerText(it, state)) }
                                }
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                } }
            }
        } else {
            val favorites = state.favorites.filter { matches(query, it.name, it.number, it.role) }
            if (favorites.isNotEmpty()) item { SectionTitle("Favoriten") }
            items(favorites, key = { "fav-${it.id}" }) { favorite -> ContactRow(favorite.name, favorite.number, onClick = { onAction(AppAction.Dial(favorite.number, favorite.name)) }) }
            val local = state.contacts.filter { matches(query, it.name, *it.numbers.map { n -> n.number }.toTypedArray()) }
            if (!state.contactsPermission) item { ContactPermission(onAction) }
            else {
                if (local.isNotEmpty()) item { SectionTitle("Gerätekontakte") }
                items(local, key = { "local-${it.id}" }) { person -> DeviceContactRow(person, state, onAction, onContact) }
                if (local.isEmpty() && favorites.isEmpty()) item { EmptyState(Icons.Default.Search, "Kein Kontakt gefunden", "Suche nach einem Namen oder einem Teil der Telefonnummer.") }
            }
        }
        state.favoriteSyncMessage?.let { item { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
    }
}

@Composable
internal fun FavoriteEditor(state: AppState, onAction: (AppAction) -> Unit) {
    var groupsMode by rememberSaveable { mutableStateOf(true) }
    var editingGroup by remember { mutableStateOf<FavoriteGroup?>(null) }
    var groupName by rememberSaveable { mutableStateOf("") }
    var newGroup by rememberSaveable { mutableStateOf(false) }
    var deletingGroup by remember { mutableStateOf<FavoriteGroup?>(null) }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(groupsMode, onClick = { groupsMode = true }, label = { Text("Gruppen") })
            FilterChip(!groupsMode, onClick = { groupsMode = false }, label = { Text("Favoriten") })
        } }
        if (groupsMode) {
            item { Text("Reihenfolge der Gruppen", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(state.favoriteGroups, key = { it.id }) { group ->
                var expanded by remember { mutableStateOf(false) }
                val index = state.favoriteGroups.indexOf(group)
                Surface(shape = RoundedCornerShape(18.dp)) {
                    Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(group.name, style = MaterialTheme.typography.titleMedium)
                            Text("${state.favorites.count { it.groupId == group.id }} Favoriten", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        ReorderHandle(group.name, index, state.favoriteGroups.size) { onAction(AppAction.MoveGroup(group.id, it)) }
                        if (group.id != "ungrouped") Box {
                            IconButton(onClick = { expanded = true }) { Icon(Icons.Default.MoreHoriz, "Gruppe ${group.name} bearbeiten") }
                            DropdownMenu(expanded, { expanded = false }) {
                                DropdownMenuItem(text = { Text("Umbenennen") }, onClick = { editingGroup = group; groupName = group.name; expanded = false })
                                DropdownMenuItem(text = { Text("Gruppe löschen", color = MaterialTheme.colorScheme.error) }, onClick = { deletingGroup = group; expanded = false })
                            }
                        }
                    }
                }
            }
            item { GreenButton("Gruppe anlegen", { groupName = ""; newGroup = true }, enabled = state.favoriteGroups.size < 50, icon = Icons.Default.Add) }
            item { Text("Beim Löschen einer Gruppe bleiben ihre Favoriten unter Allgemein erhalten. Die Reihenfolge wird auf allen Geräten synchronisiert.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else {
            state.favoriteGroups.forEach { group ->
                item { SectionTitle(group.name) }
                val favorites = state.favorites.filter { it.groupId == group.id }
                if (favorites.isEmpty()) item { Text("Noch keine Favoriten", style = MaterialTheme.typography.bodySmall) }
                items(favorites, key = { it.id }) { favorite ->
                    var expanded by remember { mutableStateOf(false) }
                    val index = favorites.indexOf(favorite)
                    Surface(shape = RoundedCornerShape(18.dp)) {
                        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) { Text(favorite.name, style = MaterialTheme.typography.titleMedium); Text(favorite.number, style = MaterialTheme.typography.bodySmall) }
                            ReorderHandle(favorite.name, index, favorites.size) { onAction(AppAction.MoveFavorite(favorite.id, group.id, it)) }
                            Box {
                                IconButton({ expanded = true }) { Icon(Icons.Default.Folder, "${favorite.name} einer Gruppe zuordnen") }
                                DropdownMenu(expanded, { expanded = false }) {
                                    state.favoriteGroups.forEach { destination -> DropdownMenuItem(text = { Text(destination.name) }, enabled = destination.id != favorite.groupId, onClick = { onAction(AppAction.MoveFavorite(favorite.id, destination.id, Int.MAX_VALUE)); expanded = false }) }
                                    HorizontalDivider()
                                    DropdownMenuItem(text = { Text("Favorit entfernen", color = MaterialTheme.colorScheme.error) }, onClick = { onAction(AppAction.RemoveFavorite(favorite.id)); expanded = false })
                                }
                            }
                        }
                    }
                }
            }
        }
        state.favoriteSyncMessage?.let { item { Text(it, style = MaterialTheme.typography.bodySmall) } }
    }
    if (newGroup || editingGroup != null) AlertDialog(onDismissRequest = { newGroup = false; editingGroup = null }, title = { Text(if (newGroup) "Neue Gruppe" else "Gruppe umbenennen") }, text = { OutlinedTextField(groupName, { groupName = it.take(80) }, label = { Text("Gruppenname") }, singleLine = true) }, confirmButton = { TextButton(onClick = { if (newGroup) onAction(AppAction.AddGroup(groupName.trim())) else editingGroup?.let { onAction(AppAction.RenameGroup(it.id, groupName.trim())) }; newGroup = false; editingGroup = null }, enabled = groupName.isNotBlank()) { Text("Speichern") } }, dismissButton = { TextButton({ newGroup = false; editingGroup = null }) { Text("Abbrechen") } })
    deletingGroup?.let { group -> AlertDialog(onDismissRequest = { deletingGroup = null }, title = { Text("Gruppe „${group.name}“ löschen?") }, text = { Text("Ihre Favoriten werden nach Allgemein verschoben.") }, confirmButton = { TextButton({ onAction(AppAction.DeleteGroup(group.id)); deletingGroup = null }) { Text("Gruppe löschen", color = MaterialTheme.colorScheme.error) } }, dismissButton = { TextButton({ deletingGroup = null }) { Text("Abbrechen") } }) }
}

@Composable
internal fun ContactsScreen(
    state: AppState, onAction: (AppAction) -> Unit, onContact: (DeviceContact) -> Unit, onMember: (String) -> Unit,
    onAddressBook: (() -> Unit)? = null
) {
    var query by rememberSaveable { mutableStateOf("") }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val membership = state.currentMembership
        if (state.signedIn && membership?.addressBook?.enabled == true && onAddressBook != null) {
            item {
                OutlinedCard(onClick = onAddressBook, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Default.Contacts, null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f)) {
                            Text("Adressbuch", style = MaterialTheme.typography.titleMedium)
                            Text(membership.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        item { SearchField(query, { query = it }) }
        if (state.selectedTenantId != null) {
            item { SectionTitle(state.memberships.firstOrNull { it.id == state.selectedTenantId }?.name ?: "Firmenadressbuch") }
            items(state.team.filter { teamMatches(query, it) }, key = { "team-${it.id}" }) { member -> ContactRow(member.name, "${member.number.ifBlank { "Keine interne Nummer" }} · ${telephonePresenceName(member.presence)}", member.picture, onClick = { onMember(member.id) }) }
        }
        item { SectionTitle("Gerätekontakte") }
        if (!state.contactsPermission) item { ContactPermission(onAction) }
        else {
            val filtered = state.contacts.filter { matches(query, it.name, *it.numbers.map { n -> n.number }.toTypedArray()) }
            if (filtered.isEmpty()) item { EmptyState(Icons.Default.Contacts, if (query.isBlank()) "Keine Kontakte" else "Kein Kontakt gefunden", "Deine freigegebenen Gerätekontakte erscheinen hier. Das Adressbuch wird nicht vollständig hochgeladen.") }
            items(filtered, key = { "device-${it.id}" }) { contact -> DeviceContactRow(contact, state, onAction, onContact) }
            item { Text("Deine Kontakte bleiben auf diesem Gerät. Nur als Favoriten gespeicherte Kontakte werden mit deinem Fonado-Konto synchronisiert.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item { TextButton({ onAction(AppAction.RequestContacts) }) { Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(8.dp)); Text("Kontakte aktualisieren") } }
        }
    }
}

@Composable
private fun DeviceContactRow(person: DeviceContact, state: AppState, onAction: (AppAction) -> Unit, onContact: (DeviceContact) -> Unit) {
    ContactRow(person.name, if (person.numbers.size == 1) person.numbers.first().number else "${person.numbers.size} Rufnummern", onClick = {
        if (person.numbers.size == 1) onAction(AppAction.Dial(person.numbers.first().number, person.name)) else onContact(person)
    }, trailing = {
        if (person.numbers.size == 1) FavoriteToggle(state, person.id + ":" + person.numbers.first().number, person.name, person.numbers.first().number, person.numbers.first().label, onAction)
        else IconButton({ onContact(person) }) { Icon(Icons.Default.ChevronRight, "Rufnummer auswählen") }
    })
}

@Composable
internal fun ContactPermission(onAction: (AppAction) -> Unit) {
    Surface(shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Gerätekontakte durchsuchen", style = MaterialTheme.typography.titleMedium)
            Text("Gib deine Kontakte frei, um sie in Fonado zu suchen und anzurufen. Das Firmenadressbuch funktioniert unabhängig davon.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            GreenButton("Kontakte freigeben", { onAction(AppAction.RequestContacts) }, icon = Icons.Default.Contacts)
        }
    }
}

@Composable
internal fun TeamScreen(state: AppState, onAction: (AppAction) -> Unit, onMember: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { CompanyPicker(state, onAction) }
        item { Text("Internes Firmenadressbuch", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { SearchField(query, { query = it }, "Name, E-Mail oder interne Nummer") }
        item { SectionTitle("Benutzer") }
        if (state.selectedTenantId == null) item { EmptyState(Icons.Default.Groups, if (state.memberships.isEmpty()) "Noch kein Team" else "Firma auswählen", if (state.memberships.isEmpty()) "Dein Team erscheint, sobald du im Kundenbereich einer Firma angehörst." else "Wähle oben die Firma, deren Team du sehen möchtest.") }
        else {
            val members = state.team.filter { teamMatches(query, it) }
            if (members.isEmpty()) item { EmptyState(Icons.Default.PersonSearch, "Kein Mitarbeiter gefunden", "Suche nach Name, E-Mail oder interner Nummer.") }
            items(members, key = { it.id }) { member ->
                Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().clickable { onMember(member.id) }.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(member.name, member.picture)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(member.name + if (member.isSelf) " · Du" else "", style = MaterialTheme.typography.titleMedium)
                            if (member.position.isNotBlank()) Text(member.position, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (member.mobile.isNotBlank()) Text("Mobil ${member.mobile}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (member.name != member.email) Text(member.email, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(if (member.number.isNotBlank()) "Intern ${member.number}" else "Keine interne Nummer", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Presence(member.presence, peerText(member, state))
                            if (member.availabilityText.isNotBlank()) Text(member.availabilityText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        item { SectionTitle("Endgeräte") }
        if (state.standaloneDevices.isEmpty()) item { Text("Noch keine eigenständigen Geräte eingerichtet. Persönliche Geräte bleiben beim Benutzer.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(state.standaloneDevices, key = { "device-${it.id}" }) { device -> ListItem(headlineContent = { Text(device.name) }, leadingContent = { Icon(Icons.Default.Phone, null) }) }
        item { SectionTitle("KI-Assistenten") }
        item { Surface(shape = RoundedCornerShape(18.dp)) { Text("Hier findest du später die KI-Assistenten deiner Firma.", Modifier.padding(18.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        item { TextButton({ onAction(AppAction.Refresh) }) { Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(8.dp)); Text("Team aktualisieren") } }
    }
}

@Composable
internal fun CompanyPicker(state: AppState, onAction: (AppAction) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val selected = state.memberships.firstOrNull { it.id == state.selectedTenantId }
    if (state.memberships.size > 1) Box {
        OutlinedButton({ expanded = true }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
            Text(selected?.name ?: "Firma auswählen", Modifier.weight(1f)); Icon(Icons.Default.ExpandMore, null)
        }
        DropdownMenu(expanded, { expanded = false }) {
            state.memberships.forEach { membership -> DropdownMenuItem(text = { Text(membership.name) }, onClick = { onAction(AppAction.SelectTenant(membership.id)); expanded = false }, leadingIcon = { if (membership.id == state.selectedTenantId) Icon(Icons.Default.Check, null) }) }
        }
    } else selected?.let { Text(it.name, style = MaterialTheme.typography.titleMedium) }
}

@Composable
internal fun TeamDetails(member: TeamMember, state: AppState, onAction: (AppAction) -> Unit) {
    var name by remember(member.id, member.name) { mutableStateOf(member.name.takeUnless { it == member.email }.orEmpty()) }
    LazyColumn(contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        item { Avatar(member.name, member.picture, large = true) }
        item { Text(member.name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center) }
        if (member.isSelf) item { Text("Du", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (member.position.isNotBlank()) item { Detail("Position", member.position) }
        item { Detail("E-Mail", member.email) }
        if (member.mobile.isNotBlank()) item { Detail("Mobilnummer", member.mobile) }
        if (member.availabilityText.isNotBlank()) item { Detail("Persönlicher Status", member.availabilityText) }
        item { Detail("Interne Nummer", member.number.ifBlank { "Noch nicht zugewiesen" }) }
        item { Presence(member.presence, peerText(member, state)) }
        if (member.peerNumber != null && resolvedPeerName(member, state) != member.peerNumber) item { Detail("Gesprächspartner", member.peerNumber) }
        if (member.devices.isNotEmpty()) {
            item { Detail("Persönliche Geräte (${member.devices.size})", member.devices.joinToString(" · ") { it.name }) }
            item { Text("Diese Geräte gehören zur Person. Anrufe gehen an die interne Nummer.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (!member.isSelf) {
            item { GreenButton("Anrufen", { onAction(AppAction.Dial(member.number, member.name)) }, Modifier.fillMaxWidth(), enabled = member.number.isNotBlank() && state.sipConfiguration != null, icon = Icons.Default.Phone) }
            item { Row(verticalAlignment = Alignment.CenterVertically) { FavoriteToggle(state, "team:${state.selectedTenantId}:${member.id}", member.name, member.number, member.position.ifBlank { "Team" }, onAction); Text("Als Favorit speichern", style = MaterialTheme.typography.bodyMedium) } }
        } else {
            item { OutlinedTextField(name, { name = it.take(120) }, Modifier.fillMaxWidth(), label = { Text("Vor- und Nachname") }, singleLine = true, shape = RoundedCornerShape(16.dp)) }
            item { GreenButton("Namen speichern", { onAction(AppAction.SaveOwnName(name.trim())) }, Modifier.fillMaxWidth(), enabled = name.isNotBlank() && !state.loading) }
        }
    }
}

@Composable
internal fun Detail(label: String, value: String) { Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) { Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(value, style = MaterialTheme.typography.bodyLarge) } }

internal fun presenceName(state: String) = when (state) { "available" -> "Verfügbar"; "busy" -> "Beschäftigt"; "away" -> "Abwesend"; "off_duty" -> "Nicht im Dienst"; "vacation" -> "Urlaub"; "do_not_disturb" -> "Nicht stören"; else -> state.ifBlank { "Status unbekannt" } }
private fun telephonePresenceName(state: String) = when (state) { "idle" -> "Frei"; "busy" -> "Telefoniert"; "ringing" -> "Klingelt"; "dialing" -> "Ruft an"; else -> "Telefonstatus unbekannt" }

@Composable
internal fun Presence(state: String, detail: String? = null) {
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val color = when (state) { "idle" -> if (dark) Color(0xFF8CC875) else Color(0xFF397529); "busy" -> MaterialTheme.colorScheme.error; "ringing", "dialing" -> if (dark) Color(0xFFFFC56B) else Color(0xFF946011); else -> MaterialTheme.colorScheme.onSurfaceVariant }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { Box(Modifier.size(7.dp).clip(RoundedCornerShape(4.dp)).background(color)); Text(telephonePresenceName(state), style = MaterialTheme.typography.bodySmall, color = color) }
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun favoriteMember(favorite: Favorite, state: AppState): TeamMember? = if (favorite.id.startsWith("team:")) {
    state.team.singleOrNull { favorite.id == "team:${state.selectedTenantId}:${it.id}" }
} else state.team.singleOrNull { it.number == favorite.number }

private fun normalizedPhone(value: String): String {
    val number = value.filter { it.isDigit() || it in "+*#" }
    return when { number.startsWith("00") -> "+" + number.drop(2); number.startsWith("0") && number.length > 6 -> "+43" + number.drop(1); else -> number }
}

private fun resolvedPeerName(member: TeamMember, state: AppState): String? {
    val number = member.peerNumber ?: return null
    member.peerUserId?.let { id -> state.team.singleOrNull { it.id == id }?.let { return it.name } }
    val exact = normalizedPhone(number)
    if (exact.isEmpty()) return number
    state.contacts.filter { person -> person.numbers.any { normalizedPhone(it.number) == exact } }.singleOrNull()?.let { return it.name }
    state.favorites.filter { normalizedPhone(it.number) == exact }.singleOrNull()?.let { return it.name }
    return number
}

private fun peerText(member: TeamMember, state: AppState): String? {
    if (member.presence != "busy") return null
    if (member.callCount > 1) return "${member.callCount} Gespräche"
    return resolvedPeerName(member, state)?.let { "Mit $it" } ?: "Rufnummer nicht verfügbar"
}

@Composable
internal fun DialpadScreen(state: AppState, onAction: (AppAction) -> Unit, onLogin: () -> Unit) {
    var number by rememberSaveable { mutableStateOf("") }
    var handledDialId by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(state.dialRequestId) {
        if (state.dialRequestId > handledDialId && state.pendingDialNumber != null) {
            number = state.pendingDialNumber.filter { it in "0123456789+*#" }.take(64)
            handledDialId = state.dialRequestId
        }
    }
    val clipboard = LocalClipboardManager.current
    var numberMenu by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(horizontal = 24.dp, vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
        item {
            Box(Modifier.widthIn(max = 340.dp).fillMaxWidth()) {
                Text(number.ifBlank { "Nummer eingeben" }, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center,
                    color = if (number.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(top = 10.dp)
                        .combinedClickable(onClick = { numberMenu = true }, onLongClick = { numberMenu = true })
                        .semantics { contentDescription = "Telefonnummer: " + number.ifBlank { "Noch keine Nummer" } })
                DropdownMenu(numberMenu, { numberMenu = false }) {
                    DropdownMenuItem(text = { Text("Nummer einfügen") }, onClick = { clipboard.getText()?.text?.let { number = it.filter { c -> c in "0123456789+*#" }.take(64) }; numberMenu = false })
                    if (number.isNotEmpty()) {
                        DropdownMenuItem(text = { Text("Nummer kopieren") }, onClick = { clipboard.setText(AnnotatedString(number)); numberMenu = false })
                        DropdownMenuItem(text = { Text("Nummer löschen") }, onClick = { number = ""; numberMenu = false })
                    }
                }
            }
        }
        item { Text("Intern oder extern anrufen", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { NumberKeys(Modifier.widthIn(max = 340.dp)) { if (number.length < 64) number += it } }
        item {
            Row(Modifier.widthIn(max = 340.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                TextButton({ if (number.isEmpty()) number = "+" }, Modifier.weight(1f).heightIn(min = 56.dp)) { Text("+", style = MaterialTheme.typography.headlineSmall) }
                Button({ onAction(AppAction.Dial(number)) }, Modifier.weight(1.4f).heightIn(min = 60.dp), enabled = number.isNotEmpty() && state.sipConfiguration != null && state.telephony.call == null, shape = RoundedCornerShape(24.dp), colors = ButtonDefaults.buttonColors(containerColor = FonadoGreen, contentColor = FonadoAnthracite)) { Icon(Icons.Default.Phone, "Nummer anrufen", Modifier.size(26.dp)) }
                IconButton({ number = number.dropLast(1) }, Modifier.weight(1f).heightIn(min = 56.dp), enabled = number.isNotEmpty()) { Icon(Icons.Default.Backspace, "Letzte Ziffer löschen") }
            }
        }
        if (!state.signedIn) item { TextButton(onLogin) { Text("Mit Fonado-Konto anmelden") } }
        else if (state.sipConfiguration == null) item { Text("Deine Telefonie wird eingerichtet. Prüfe deine Firma unter Fonado-Konto.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
    }
}

@Composable
internal fun NumberKeys(modifier: Modifier = Modifier, onKey: (String) -> Unit) {
    val keys = listOf("1" to "", "2" to "ABC", "3" to "DEF", "4" to "GHI", "5" to "JKL", "6" to "MNO", "7" to "PQRS", "8" to "TUV", "9" to "WXYZ", "*" to "", "0" to "+", "#" to "")
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        keys.chunked(3).forEach { row -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            row.forEach { (digit, letters) ->
                Surface(onClick = { onKey(digit) }, modifier = Modifier.weight(1f).heightIn(min = 67.dp).semantics { contentDescription = digit }, shape = RoundedCornerShape(25.dp), color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text(digit, style = MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp), color = MaterialTheme.colorScheme.primary)
                        Text(letters.ifBlank { " " }, style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, letterSpacing = 2.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } }
    }
}


@Composable
private fun ReorderHandle(name: String, index: Int, count: Int, onMove: (Int) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var distance by remember { mutableFloatStateOf(0f) }
    val step = with(LocalDensity.current) { 48.dp.toPx() }
    val latestIndex by rememberUpdatedState(index)
    val move by rememberUpdatedState(onMove)
    Box {
        IconButton(onClick = { menu = true }, modifier = Modifier.draggable(
            state = rememberDraggableState { delta ->
                distance += delta
                if (distance > step && latestIndex < count - 1) { move(latestIndex + 1); distance = 0f }
                else if (distance < -step && latestIndex > 0) { move(latestIndex - 1); distance = 0f }
            }, orientation = Orientation.Vertical, enabled = count > 1,
            onDragStopped = { distance = 0f }
        )) { Icon(Icons.Default.DragHandle, "$name verschieben") }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(text = { Text("Nach oben verschieben") }, enabled = index > 0, onClick = { onMove(index - 1); menu = false })
            DropdownMenuItem(text = { Text("Nach unten verschieben") }, enabled = index < count - 1, onClick = { onMove(index + 1); menu = false })
        }
    }
}


private fun teamMatches(query: String, member: TeamMember): Boolean = query.trim().split(Regex("\\s+")).filter(String::isNotBlank).all { word ->
    listOf(member.name, member.email, member.number, member.position, member.mobile).any { field ->
        java.text.Normalizer.normalize(field, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").lowercase(java.util.Locale.getDefault())
            .contains(java.text.Normalizer.normalize(word, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").lowercase(java.util.Locale.getDefault()))
    }
}
