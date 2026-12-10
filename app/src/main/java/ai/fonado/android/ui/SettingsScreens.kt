@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package ai.fonado.android.ui

import androidx.compose.foundation.Image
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import ai.fonado.android.R
import ai.fonado.android.model.*
import java.util.UUID

@Composable
internal fun SettingsPage(page: String, state: AppState, onAction: (AppAction) -> Unit, navigate: (String) -> Unit) {
    when (page) {
        "Fonado-Konto" -> AccountScreen(state, onAction, navigate)
        "Konto löschen" -> DeletionScreen(state, onAction)
        "Anrufumleitung" -> ForwardingScreen(state, onAction, navigate)
        "Anrufprofile" -> ProfilesScreen(state, onAction, navigate)
        "Verbindungsdetails" -> ConnectionDetails(state, onAction, navigate)
        "SIP-Meldungen" -> SipMessagesScreen(state, onAction)
        else -> SettingsHome(state, onAction, navigate)
    }
}

@Composable
private fun SettingsHome(state: AppState, onAction: (AppAction) -> Unit, navigate: (String) -> Unit) {
    val uri = LocalUriHandler.current
    var expanded by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { SettingsLink("Fonado-Konto", Icons.Default.AccountCircle) { navigate("Fonado-Konto") } }
        item { SectionTitle("Telefonie") }
        item { SettingsCard {
            Detail("Status", state.telephony.registration)
            SettingsLink("Anrufprofile & Rufteams", Icons.Default.ManageAccounts) { navigate("Anrufprofile") }
            SettingsLink("Anrufumleitung", Icons.Default.CallSplit) { navigate("Anrufumleitung") }
            SettingsLink("Verbindungsdetails", Icons.Default.NetworkCheck) { navigate("Verbindungsdetails") }
        } }
        item { SettingsCard {
            Text("Startansicht", style = MaterialTheme.typography.titleMedium)
            Box {
                OutlinedButton({ expanded = true }, Modifier.fillMaxWidth()) { Text(state.startTab, Modifier.weight(1f)); Icon(Icons.Default.ExpandMore, null) }
                DropdownMenu(expanded, { expanded = false }) {
                    listOf("Favoriten", "Wählen", "Team").forEach { name -> DropdownMenuItem(text = { Text(name) }, onClick = { onAction(AppAction.SetStartTab(name)); expanded = false }) }
                }
            }
            Text("Gilt beim nächsten App-Start. Ohne Favoriten öffnet sich das Wählpad.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } }
        item { SectionTitle("Damit Gespräche mehr bewegen.") }
        item { SettingsCard {
            Image(painterResource(R.drawable.fonado_wordmark), "Fonado", Modifier.width(160.dp).height(60.dp))
            Text("Fonado v0.1 · Cloud-Telefonie", style = MaterialTheme.typography.bodyLarge)
            Text("Deine Favoriten und die letzten abgeschlossenen Anrufe werden mit deinem Fonado-Konto synchronisiert. Gerätekontakte bleiben auf diesem Android-Gerät.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } }
        item { SectionTitle("Datenschutz") }
        item { SettingsLink("Datenschutzerklärung", Icons.Default.PrivacyTip) { uri.openUri("https://fonado.ai/datenschutz/") } }
    }
}

@Composable
private fun AccountScreen(state: AppState, onAction: (AppAction) -> Unit, navigate: (String) -> Unit) {
    val uri = LocalUriHandler.current
    var email by rememberSaveable(state.email) { mutableStateOf(state.email) }
    var code by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordAgain by remember { mutableStateOf("") }
    var passwordLogin by rememberSaveable { mutableStateOf(false) }
    var rememberDevice by rememberSaveable { mutableStateOf(true) }
    var logout by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { SettingsCard {
            Image(painterResource(R.drawable.fonado_wordmark), "Fonado", Modifier.width(160.dp).height(60.dp))
            Text(if (state.deletionReceipt != null) "Deine Kontolöschung" else if (state.signedIn) "Dein Konto" else "Willkommen bei Fonado", style = MaterialTheme.typography.headlineSmall)
            Text(if (state.signedIn) state.email else "Erstelle dein Konto oder melde dich mit deiner E-Mail-Adresse an.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } }
        state.deletionReceipt?.let { receipt -> item { SettingsCard { Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary); Text("Löschanfrage eingegangen", style = MaterialTheme.typography.titleMedium); Text(receipt, style = MaterialTheme.typography.bodyMedium) } } }
        if (!state.signedIn && state.deletionReceipt == null) {
            item { SettingsCard {
                OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), label = { Text("E-Mail-Adresse") }, placeholder = { Text("name@firma.at") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), shape = RoundedCornerShape(16.dp))
                GreenButton(if (state.codeSent) "Neuen Code senden" else "Bestätigungscode senden", { password = ""; onAction(AppAction.RequestCode(email.trim())) }, Modifier.fillMaxWidth(), enabled = email.contains("@") && !state.loading)
                if (state.codeSent) {
                    OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(), label = { Text("Sechsstelliger Code") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), shape = RoundedCornerShape(16.dp))
                    GreenButton("Bestätigen und anmelden", { onAction(AppAction.SignInCode(email.trim(), code, rememberDevice)); code = "" }, Modifier.fillMaxWidth(), enabled = code.length == 6 && !state.loading)
                }
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(rememberDevice, { rememberDevice = it }); Text("Auf diesem Gerät angemeldet bleiben", style = MaterialTheme.typography.bodySmall) }
            } }
            item { SettingsCard {
                TextButton({ passwordLogin = !passwordLogin }) { Text("Mit Zugangsdaten anmelden", Modifier.weight(1f)); Icon(if (passwordLogin) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null) }
                if (passwordLogin) {
                    OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Passwort") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true, shape = RoundedCornerShape(16.dp))
                    GreenButton("Mit Passwort anmelden", { onAction(AppAction.SignInPassword(email.trim(), password, rememberDevice)); password = "" }, Modifier.fillMaxWidth(), enabled = email.contains("@") && password.isNotEmpty() && !state.loading)
                    Text("Für Konten, zu denen du ein Passwort erhalten oder eingerichtet hast.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } }
        } else if (state.signedIn) {
            item { SectionTitle("Dein Profilbild") }
            item { SettingsCard {
                val self = state.team.firstOrNull { it.isSelf }
                Avatar(self?.name ?: state.email, self?.picture, large = true)
                TextButton({ uri.openUri("https://konto.fonado.ai/kunden/?section=profile") }) { Text("Profilbild auswählen oder ändern") }
                Text("Im Kundenbereich kannst du dein Foto hochladen, vergrößern und zuschneiden.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } }
            item { SectionTitle("Cloud-Kundenbereich") }
            if (state.memberships.isEmpty()) item { SettingsCard { Text("Lege deine Firma im Kundenbereich an oder nimm dort eine Einladung an. Verwende dieselbe E-Mail-Adresse wie hier.", style = MaterialTheme.typography.bodyMedium) } }
            items(state.memberships, key = { it.id }) { membership ->
                SettingsCard {
                    Text(membership.name, style = MaterialTheme.typography.titleMedium)
                    Text(if (membership.extension.isBlank()) "Noch keine Nebenstelle zugewiesen" else "Deine Nebenstelle: ${membership.extension}", style = MaterialTheme.typography.bodyMedium)
                    when {
                        membership.id == state.selectedTenantId && state.sipConfiguration != null -> Text(state.telephony.registration, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        membership.extension.isBlank() -> Text("Dein Team-Admin muss dir noch eine Nebenstelle zuweisen.", style = MaterialTheme.typography.bodySmall)
                        !membership.ready -> Text("Telefonie wird vorbereitet. Die Einrichtung erfolgt automatisch, sobald alles bereit ist.", style = MaterialTheme.typography.bodySmall)
                        else -> GreenButton("Mit dieser Firma telefonieren", { onAction(AppAction.SelectTenant(membership.id)) }, enabled = !state.loading)
                    }
                }
            }
            item { SectionTitle("Erreichbarkeit") }
            item { SettingsCard {
                Detail("Hintergrundanrufe", if (state.backgroundCallsReady) "Aktiv" else "Noch nicht aktiviert")
                if (!state.backgroundCallsReady) Text("Die Erreichbarkeit bei geschlossener App ist noch nicht eingerichtet. Eingehende Hintergrundanrufe können derzeit nicht zugesichert werden.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } }
            item { SettingsCard {
                TextButton({ uri.openUri("https://konto.fonado.ai/kunden/") }) { Text("Firma und Benutzer verwalten") }
                TextButton({ onAction(AppAction.Refresh) }) { Text("Status aktualisieren") }
                SettingsLink("Diagnose und Verbindung", Icons.Default.NetworkCheck) { navigate("Verbindungsdetails") }
            } }
            if (!state.passwordManaged && !state.passwordConfigured) item { SettingsCard {
                Text("Passwort einrichten", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Neues Passwort") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                OutlinedTextField(passwordAgain, { passwordAgain = it }, Modifier.fillMaxWidth(), label = { Text("Passwort wiederholen") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                GreenButton("Passwort speichern", { onAction(AppAction.SetPassword(password)); password = ""; passwordAgain = "" }, enabled = password.length >= 15 && password == passwordAgain && !state.loading)
                Text("Verwende mindestens 15 Zeichen.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } }
            item { TextButton({ logout = true }, enabled = !state.loading && state.telephony.call == null) { Text("Vom Fonado-Konto abmelden") } }
            item { Text("Die Telefonie wird auf diesem Android-Gerät abgemeldet. Deine Firma und Benutzer bleiben bestehen.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item { TextButton({ navigate("Konto löschen") }, enabled = !state.loading && state.telephony.call == null) { Icon(Icons.Default.PersonRemove, null, tint = MaterialTheme.colorScheme.error); Spacer(Modifier.width(8.dp)); Text("Konto löschen", color = MaterialTheme.colorScheme.error) } }
        }
        item { TextButton({ uri.openUri("https://fonado.ai/datenschutz/") }) { Text("Datenschutzerklärung") } }
    }
    if (logout) AlertDialog(onDismissRequest = { logout = false }, title = { Text("Von Fonado abmelden?") }, text = { Text("Dieses Gerät ist danach nicht mehr über Fonado erreichbar. Deine Kontodaten bleiben bestehen.") }, confirmButton = { TextButton({ onAction(AppAction.SignOut); password = ""; code = ""; logout = false }) { Text("Abmelden") } }, dismissButton = { TextButton({ logout = false }) { Text("Abbrechen") } })
}

@Composable
private fun DeletionScreen(state: AppState, onAction: (AppAction) -> Unit) {
    var confirmation by remember { mutableStateOf("") }
    var finalConfirmation by remember { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (state.deletionReceipt != null) item { SettingsCard { Text("Löschanfrage eingegangen", style = MaterialTheme.typography.titleMedium); Text(state.deletionReceipt, style = MaterialTheme.typography.bodyMedium) } }
        else {
            item { SectionTitle("Dein persönliches Fonado-Konto") }
            item { SettingsCard {
                Text(state.email, style = MaterialTheme.typography.titleMedium)
                Text("Mit deiner Anfrage werden dein persönliches Konto und die zugehörigen personenbezogenen Daten zur Löschung vorgemerkt. Dein Zugang wird nach Eingang gesperrt und du wirst abgemeldet.")
                Text("Wir bearbeiten die Löschung innerhalb von 30 Tagen. Du erhältst eine Bestätigung an deine E-Mail-Adresse, sobald die Bearbeitung abgeschlossen ist.")
            } }
            item { SectionTitle("Firmendaten und Verträge") }
            item { SettingsCard {
                Text("Gemeinsam genutzte Firmendaten und Verträge werden durch diese Anfrage nicht gelöscht oder gekündigt. Gesetzlich aufzubewahrende Daten bleiben nur für diesen Zweck erhalten.")
                Text("Wenn du eine Firma verwaltest, stimmen wir die Übergabe oder Schließung mit dir ab. Die Anfrage betrifft dein persönliches Konto und löscht keine Konten anderer Personen.")
            } }
            item { SettingsCard {
                Text("Gib zur Bestätigung die E-Mail-Adresse deines angemeldeten Kontos ein.", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(confirmation, { confirmation = it }, Modifier.fillMaxWidth(), label = { Text("E-Mail-Adresse") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), singleLine = true)
                Button({ finalConfirmation = true }, enabled = state.signedIn && confirmation.trim().equals(state.email, ignoreCase = true) && confirmation.isNotBlank() && !state.loading && state.telephony.call == null, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error), modifier = Modifier.fillMaxWidth()) { Text("Kontolöschung beantragen") }
            } }
        }
        item { TextButton({ uri.openUri("https://fonado.ai/datenschutz/") }) { Text("Datenschutzerklärung") } }
    }
    if (finalConfirmation) AlertDialog(onDismissRequest = { finalConfirmation = false }, title = { Text("Löschung deines Fonado-Kontos beantragen?") }, text = { Text("Dein Zugang wird gesperrt. Die Anfrage betrifft ${state.email}. Firmenverträge bleiben bestehen.") }, confirmButton = { TextButton({ onAction(AppAction.DeleteAccount(confirmation.trim())); finalConfirmation = false }) { Text("Kontolöschung verbindlich beantragen", color = MaterialTheme.colorScheme.error) } }, dismissButton = { TextButton({ finalConfirmation = false }) { Text("Abbrechen") } })
}

@Composable
private fun ForwardingScreen(state: AppState, onAction: (AppAction) -> Unit, navigate: (String) -> Unit) {
    var mode by remember(state.selectedTenantId, state.forwarding.mode) { mutableStateOf(state.forwarding.mode) }
    var target by remember(state.selectedTenantId, state.forwarding.target) { mutableStateOf(state.forwarding.target) }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (state.selectedTenantId == null) item { EmptyState(Icons.Default.CallSplit, "Firma verbinden", "Bitte zuerst mit deinem Fonado-Konto anmelden und deine Firma verbinden.") { GreenButton("Zum Fonado-Konto", { navigate("Fonado-Konto") }) } }
        else {
            item { SettingsCard {
                Detail("Firma", state.memberships.firstOrNull { it.id == state.selectedTenantId }?.name.orEmpty())
                Detail("Deine Nebenstelle", state.memberships.firstOrNull { it.id == state.selectedTenantId }?.extension.orEmpty())
            } }
            item { SettingsCard {
                listOf("off" to "Aus", "always" to "Immer", "busy" to "Bei besetzt").forEach { (value, label) -> Row(Modifier.fillMaxWidth().clickable { mode = value }, verticalAlignment = Alignment.CenterVertically) { RadioButton(mode == value, { mode = value }); Text(label) } }
                if (mode != "off") OutlinedTextField(target, { target = it.take(64) }, Modifier.fillMaxWidth(), label = { Text("Nebenstelle oder +43 …") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), singleLine = true, shape = RoundedCornerShape(16.dp))
                Text(if (mode == "busy") "Leitet weiter, wenn deine Fonado-Nebenstelle bereits telefoniert oder Besetzt zurückmeldet. Nicht-Abheben löst keine Umleitung aus." else "Die Umleitung gilt auf der Telefonanlage, auch wenn die App geschlossen ist.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } }
            if (mode != "off") item { Text(if (state.forwarding.externalAvailable) "Externe Umleitungen laufen über euren Telefonanschluss. Dabei können Gesprächskosten entstehen." else "Externe Umleitungen benötigen einen aktiven Telefonanschluss. Interne Ziele müssen bereits eingerichtet sein.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item { GreenButton("Umleitung speichern", { onAction(AppAction.SaveForwarding(mode, target.trim())) }, Modifier.fillMaxWidth(), enabled = !state.loading && (mode == "off" || target.isNotBlank()) && (mode != state.forwarding.mode || target != state.forwarding.target), icon = Icons.Default.CheckCircle) }
            item { TextButton({ onAction(AppAction.Refresh) }) { Text("Status aktualisieren") } }
        }
    }
}

@Composable
private fun ProfilesScreen(state: AppState, onAction: (AppAction) -> Unit, navigate: (String) -> Unit) {
    var profileEditor by remember { mutableStateOf<CallProfile?>(null) }
    var createProfile by remember { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var presence by rememberSaveable { mutableStateOf("available") }
    var description by remember(state.presenceDescription) { mutableStateOf(state.presenceDescription) }
    var duration by rememberSaveable { mutableIntStateOf(3600) }
    val uri = LocalUriHandler.current
    LazyColumn(contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (!state.signedIn || state.selectedTenantId == null) item { EmptyState(Icons.Default.ManageAccounts, "Anrufprofile", "Melde dich an und verbinde deine Firma, um deine Anrufprofile zu verwalten.") { GreenButton("Zum Fonado-Konto", { navigate("Fonado-Konto") }) } }
        else {
            item { Text("Deine Anrufprofile", style = MaterialTheme.typography.headlineSmall) }
            item { Text("Wähle, auf welchen Geräten eingehende Anrufe klingeln. Dein Profil gilt auf allen Geräten dieser Firma.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(state.profiles, key = { it.id }) { profile ->
                SettingsCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(profile.active, { onAction(AppAction.SelectProfile(profile.id)) }, enabled = !state.loading)
                        Column(Modifier.weight(1f).clickable { onAction(AppAction.SelectProfile(profile.id)) }) {
                            Text(profile.name, style = MaterialTheme.typography.titleMedium)
                            Text(if (profile.id == "standard") "Alle Geräte · auch neue Geräte" else "${profile.deviceIds?.size ?: 0} Geräte ausgewählt", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (profile.id != "standard") TextButton({ profileEditor = profile }) { Text("Bearbeiten") }
                    }
                    val devices = state.ownDevices.filter { profile.deviceIds?.contains(it.id) ?: true }
                    Text(if (devices.isEmpty()) "Keine Geräte ausgewählt – eingehende Anrufe klingeln hier nicht." else devices.joinToString(" · ") { it.name }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item { GreenButton("Profil anlegen", { createProfile = true }, enabled = state.profiles.size < 20 && !state.loading, icon = Icons.Default.AddCircle) }
            item { TextButton({ advanced = !advanced }) { Text("Status, Arbeitszeiten und Rufteams", Modifier.weight(1f)); Icon(if (advanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null) } }
            if (advanced) {
                if (!state.availabilityEditable) item { Text("Status, Zeitpläne und Rufteams benötigen die Freigabe eurer Administration. Deine Anrufprofile funktionieren unabhängig davon.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                item { SettingsCard {
                    Text("Mein Status", style = MaterialTheme.typography.titleMedium)
                    Text(state.availabilityLabel, style = MaterialTheme.typography.bodyMedium)
                    listOf("available", "busy", "away", "off_duty", "vacation", "do_not_disturb").forEach { status -> Row(Modifier.fillMaxWidth().clickable { presence = status }, verticalAlignment = Alignment.CenterVertically) { RadioButton(presence == status, { presence = status }); Text(presenceName(status), style = MaterialTheme.typography.bodyMedium) } }
                    OutlinedTextField(description, { description = it.take(140) }, Modifier.fillMaxWidth(), label = { Text("Statustext") }, shape = RoundedCornerShape(16.dp))
                    var expiryMenu by remember { mutableStateOf(false) }
                    val durations = listOf(1800 to "30 Minuten", 3600 to "1 Stunde", 86400 to "Bis morgen", 0 to "Bis zur nächsten Änderung")
                    Box {
                        OutlinedButton({ expiryMenu = true }, Modifier.fillMaxWidth()) { Text(durations.firstOrNull { it.first == duration }?.second ?: "1 Stunde"); Icon(Icons.Default.ExpandMore, null) }
                        DropdownMenu(expiryMenu, { expiryMenu = false }) { durations.forEach { (value, label) -> DropdownMenuItem(text = { Text(label) }, onClick = { duration = value; expiryMenu = false }) } }
                    }
                    GreenButton("Status übernehmen", { onAction(AppAction.SavePresence(presence, description.trim(), if (duration == 0) null else System.currentTimeMillis() / 1000 + duration)) }, enabled = !state.loading)
                    TextButton({ onAction(AppAction.SetAvailability("auto")) }, enabled = !state.loading) { Text("Automatisch nach Zeitplan") }
                } }
                item { SettingsCard {
                    Text("Arbeitsmodus", style = MaterialTheme.typography.titleMedium)
                    listOf("office" to "Büro", "home_office" to "Homeoffice", "mobile" to "Unterwegs", "custom" to "Individuell").forEach { (mode, label) -> Row(Modifier.fillMaxWidth().clickable { onAction(AppAction.SetWorkMode(mode, state.scheduleId)) }, verticalAlignment = Alignment.CenterVertically) { RadioButton(state.workMode == mode, { onAction(AppAction.SetWorkMode(mode, state.scheduleId)) }, enabled = !state.loading); Text(label) } }
                    if (state.schedules.isNotEmpty()) {
                        Text("Arbeitszeitplan", style = MaterialTheme.typography.titleSmall)
                        state.schedules.forEach { schedule -> Row(Modifier.fillMaxWidth().clickable { onAction(AppAction.SetWorkMode(state.workMode, schedule.id)) }, verticalAlignment = Alignment.CenterVertically) { RadioButton(state.scheduleId == schedule.id, { onAction(AppAction.SetWorkMode(state.workMode, schedule.id)) }); Text(schedule.name) } }
                    }
                } }
                items(state.callTeams, key = { "callteam-${it.id}" }) { team -> SettingsCard {
                    Text(team.name, style = MaterialTheme.typography.titleMedium)
                    Text(if (team.paused) "Du bist für dieses Rufteam pausiert." else "Für dieses Rufteam erreichbar", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (team.canPause) TextButton({ onAction(AppAction.PauseCallTeamUntil(team.id, if (team.paused) null else System.currentTimeMillis() / 1000 + 3600)) }, enabled = !state.loading) { Text(if (team.paused) "Pause beenden" else "Für eine Stunde pausieren") }
                } }
                item { TextButton({ uri.openUri("https://konto.fonado.ai/kunden/?tenant_id=${state.selectedTenantId}&section=availability") }) { Text("Zeitpläne und Rufteams im Kundenbereich") } }
            }
        }
    }
    if (createProfile || profileEditor != null) ProfileEditor(profileEditor, state, onAction) { createProfile = false; profileEditor = null }
}

@Composable
private fun ProfileEditor(original: CallProfile?, state: AppState, onAction: (AppAction) -> Unit, dismiss: () -> Unit) {
    val newId = remember { "p" + UUID.randomUUID().toString().replace("-", "") }
    var name by remember(original?.id) { mutableStateOf(original?.name.orEmpty()) }
    var selected by remember(original?.id) { mutableStateOf(original?.deviceIds?.toSet() ?: if (original == null) state.ownDevices.map { it.id }.toSet() else emptySet()) }
    var deleteConfirmation by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (original == null) "Neues Profil" else "Profil bearbeiten") }, text = {
        LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { OutlinedTextField(name, { name = it.take(50) }, Modifier.fillMaxWidth(), label = { Text("Profilname") }, placeholder = { Text("Büro oder Unterwegs") }, singleLine = true) }
            item { Text("Hier sollen Anrufe klingeln", style = MaterialTheme.typography.titleSmall) }
            items(state.ownDevices, key = { it.id }) { device -> Row(Modifier.fillMaxWidth().clickable { selected = if (device.id in selected) selected - device.id else selected + device.id }, verticalAlignment = Alignment.CenterVertically) { Checkbox(device.id in selected, { selected = if (it) selected + device.id else selected - device.id }); Text(device.name + if (!device.enabled) " · Deaktiviert" else "", style = MaterialTheme.typography.bodyMedium) } }
            item { Text(if (selected.isEmpty()) "Ohne ausgewählte Geräte klingeln keine eingehenden Anrufe." else "Neue Geräte werden automatisch im Profil Standard aktiviert. Hier wählst du sie bei Bedarf dazu.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (original != null) item { TextButton({ deleteConfirmation = true }) { Text("Profil löschen", color = MaterialTheme.colorScheme.error) } }
        }
    }, confirmButton = { TextButton({
        val profile = CallProfile(original?.id ?: newId, name.trim(), original?.active ?: false, selected.sorted())
        onAction(AppAction.SaveProfiles(state.profiles.filter { it.id != profile.id } + profile, state.profiles.firstOrNull { it.active }?.id ?: "standard")); dismiss()
    }, enabled = name.isNotBlank() && !state.loading) { Text("Speichern") } }, dismissButton = { TextButton(dismiss) { Text("Abbrechen") } })
    if (deleteConfirmation && original != null) AlertDialog(onDismissRequest = { deleteConfirmation = false }, title = { Text("Profil „${original.name}“ löschen?") }, text = { Text("Ist dieses Profil aktiv, wird auf Standard mit allen Geräten umgeschaltet.") }, confirmButton = { TextButton({ onAction(AppAction.SaveProfiles(state.profiles.filter { it.id != original.id }, if (original.active) "standard" else state.profiles.firstOrNull { it.active }?.id ?: "standard")); dismiss() }) { Text("Profil löschen", color = MaterialTheme.colorScheme.error) } }, dismissButton = { TextButton({ deleteConfirmation = false }) { Text("Abbrechen") } })
}

@Composable
private fun ConnectionDetails(state: AppState, onAction: (AppAction) -> Unit, navigate: (String) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { SectionTitle("Protokolle") }
        item { SettingsLink("SIP-Meldungen", Icons.Default.Code) { navigate("SIP-Meldungen") } }
        item { SectionTitle("Verbindungsstatus") }
        item { SettingsCard {
            Detail("Registrierung", state.telephony.registration)
            Detail("Netzwerk", state.networkLabel)
            Detail("Hintergrundanrufe", if (state.backgroundCallsReady) "Aktiv" else "Noch nicht aktiviert")
            Detail("Gespräch", state.telephony.call?.status ?: "Kein laufendes Gespräch")
            state.telephony.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        } }
        item { SectionTitle("Gespeicherte Verbindung") }
        item { SettingsCard {
            val config = state.sipConfiguration
            if (config == null) Text("Noch kein Telefoniekonto eingerichtet.") else {
                Detail("Registrar / Proxy", config.server)
                Detail("SIP-Domain", config.domain)
                Detail("Transport / Port", "TLS · ${config.port}")
                Detail("Audio-Vorgabe", "SRTP verpflichtend")
                Detail("ICE", if (config.iceEnabled) "Aktiviert" else "Ausgeschaltet")
                Detail("Medienweg-Auswahl", if (config.forceTurn) "TURN erzwungen" else "Automatisch")
                if (config.turnEnabled) Detail("TURN-Server", "${config.turnServer}:${config.turnPort} · ${config.turnTransport}")
                else if (config.stunServer.isNotBlank()) Detail("STUN-Server", "${config.stunServer}:${config.stunPort}")
            }
        } }
        item { SectionTitle("Aktuelles Audio") }
        state.telephony.audioStatistics?.let { stats -> item { SettingsCard {
            Detail("Codec", stats.codec + if (stats.sampleRate > 0) " · ${stats.sampleRate} Hz" else "")
            Detail("Empfang", String.format(java.util.Locale.getDefault(), "%.1f kbit/s", stats.downloadKbps))
            Detail("Senden", String.format(java.util.Locale.getDefault(), "%.1f kbit/s", stats.uploadKbps))
            Detail("Jitter", String.format(java.util.Locale.getDefault(), "%.1f ms", stats.jitterMs))
            Detail("Paketverlust Empfang", String.format(java.util.Locale.getDefault(), "%.1f %%", stats.lossPercent))
        } } } ?: item { SettingsCard { Text(if (state.telephony.call == null) "Kein laufendes Gespräch" else "Noch keine Audiomesswerte"); Text("Codec, Datenrate und Paketverlust erscheinen, sobald die Telefonie-Engine Messwerte für ein Gespräch liefert.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        item { SectionTitle("Ereignisse · ${state.telephony.diagnostics.size}") }
        if (state.telephony.diagnostics.isEmpty()) item { Text("Noch keine Ereignisse. Registrierungsversuche, Netzwerkänderungen und Gespräche erscheinen hier.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(state.telephony.diagnostics.takeLast(300).asReversed()) { event -> SettingsCard {
            Text(event.message, style = MaterialTheme.typography.bodyMedium)
            Text(java.text.DateFormat.getTimeInstance().format(java.util.Date(epochMillis(event.timestamp))) + " · " + event.category, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } }
        item { Text("Nur dieser App-Lauf. Keine Zugangsdaten oder DTMF-Ziffern im Protokoll.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { TextButton({ onAction(AppAction.Refresh) }) { Text("Verbindung aktualisieren") } }
    }
}

@Composable
internal fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
    }
}

@Composable
private fun SettingsLink(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
