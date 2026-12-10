@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package ai.fonado.android.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.provider.ContactsContract
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.fonado.android.R
import ai.fonado.android.model.*
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

internal data class HomeTab(val name: String, val icon: ImageVector)
internal val homeTabs = listOf(
    HomeTab("Favoriten", Icons.Default.Star), HomeTab("Anrufliste", Icons.Default.Schedule),
    HomeTab("Wählen", Icons.Default.Dialpad), HomeTab("Kontakte", Icons.Default.Contacts),
    HomeTab("Team", Icons.Default.Groups)
)

@Composable
fun FonadoApp(state: AppState, onAction: (AppAction) -> Unit, directory: AddressBookDirectory? = null) {
    FonadoTheme {
        var tab by rememberSaveable { mutableStateOf("") }
        val initialStartTab = remember { state.startTab }
        var userChoseTab by rememberSaveable { mutableStateOf(false) }
        var page by rememberSaveable { mutableStateOf<String?>(null) }
        var previousPages by rememberSaveable { mutableStateOf(emptyList<String>()) }
        fun navigate(next: String) { page?.let { previousPages = previousPages + it }; page = next }
        fun leavePage() { page = previousPages.lastOrNull(); previousPages = previousPages.dropLast(1) }
        var selectedMember by remember { mutableStateOf<String?>(null) }
        var selectedContact by remember { mutableStateOf<DeviceContact?>(null) }
        var editFavorites by rememberSaveable { mutableStateOf(false) }
        var profileMenu by remember { mutableStateOf(false) }
        val tabState = rememberSaveableStateHolder()
        var handledDialId by rememberSaveable { mutableLongStateOf(0L) }
        LaunchedEffect(state.dialRequestId) {
            if (state.dialRequestId > handledDialId && state.pendingDialNumber != null) {
                handledDialId = state.dialRequestId
                userChoseTab = true; tab = "Wählen"; page = null; previousPages = emptyList()
                selectedMember = null; selectedContact = null; editFavorites = false; profileMenu = false
            }
        }
        LaunchedEffect(state.favorites.isEmpty(), state.favoriteGroups.size) {
            if (tab.isEmpty() || (!userChoseTab && initialStartTab == "Favoriten")) {
                tab = if (initialStartTab == "Favoriten" && state.favorites.isEmpty() && state.favoriteGroups.size <= 1) "Wählen" else initialStartTab
            }
        }
        LaunchedEffect(state.userId, state.selectedTenantId) {
            selectedMember = null; selectedContact = null; editFavorites = false
        }
        LaunchedEffect(state.telephony.call?.id) {
            if (state.telephony.call != null) { selectedMember = null; selectedContact = null; editFavorites = false; profileMenu = false; previousPages = emptyList(); page = null }
        }
        BackHandler(page != null || selectedMember != null || editFavorites) {
            when { editFavorites -> editFavorites = false; selectedMember != null -> selectedMember = null; else -> leavePage() }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                topBar = {
                    Column {
                        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 8.dp).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (page != null || selectedMember != null || editFavorites) {
                                IconButton(onClick = { when { editFavorites -> editFavorites = false; selectedMember != null -> selectedMember = null; else -> leavePage() } }) {
                                    Icon(Icons.Default.ArrowBack, "Zurück")
                                }
                                Text(when { editFavorites -> "Favoriten bearbeiten"; selectedMember != null -> "Teammitglied"; else -> page.orEmpty() }, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            } else {
                                Image(painterResource(R.drawable.fonado_wordmark), "Fonado", Modifier.width(160.dp).height(58.dp))
                                Spacer(Modifier.weight(1f))
                                Box {
                                    IconButton(onClick = { profileMenu = true }) { Icon(Icons.Default.AccountCircle, "Anrufprofil auswählen", tint = MaterialTheme.colorScheme.primary) }
                                    DropdownMenu(expanded = profileMenu, onDismissRequest = { profileMenu = false }) {
                                        if (state.profiles.isEmpty()) DropdownMenuItem(text = { Text("Anrufprofile & Rufteams") }, onClick = { page = "Anrufprofile"; profileMenu = false })
                                        state.profiles.forEach { profile ->
                                            DropdownMenuItem(text = { Text(profile.name) }, leadingIcon = { Icon(if (profile.active) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, null) }, onClick = { onAction(AppAction.SelectProfile(profile.id)); profileMenu = false })
                                        }
                                        if (state.profiles.isNotEmpty()) {
                                            HorizontalDivider()
                                            DropdownMenuItem(text = { Text("Profile bearbeiten") }, onClick = { page = "Anrufprofile"; profileMenu = false })
                                        }
                                    }
                                }
                                IconButton(onClick = { page = "Einstellungen" }) { Icon(Icons.Default.Settings, "Einstellungen", tint = MaterialTheme.colorScheme.primary) }
                            }
                        }
                        if (page == null && selectedMember == null && !editFavorites) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
                                Text(tab.ifEmpty { "Wählen" }, style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() })
                                Text("${state.telephony.registration} · ${state.networkLabel}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                    }
                },
                bottomBar = {
                    if (page == null && selectedMember == null && !editFavorites) {
                        Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 5.dp)) {
                                homeTabs.forEach { item ->
                                    val selected = item.name == tab
                                    Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable { userChoseTab = true; tab = item.name }.padding(vertical = 8.dp).semantics { contentDescription = item.name + if (selected) ", ausgewählt" else "" }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Icon(item.icon, null, tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(23.dp))
                                        Text(item.name, style = MaterialTheme.typography.labelSmall, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            ) { padding ->
                Column(Modifier.fillMaxSize().padding(padding)) {
                    state.message?.takeIf { it.isNotBlank() }?.let { message ->
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(vertical = 12.dp))
                            IconButton(onClick = { onAction(AppAction.ClearMessage) }) { Icon(Icons.Default.Close, "Hinweis schließen", Modifier.size(18.dp)) }
                        }
                    }
                    val member = state.team.firstOrNull { it.id == selectedMember }
                    when {
                        selectedMember != null -> if (member != null) TeamDetails(member, state, onAction) else EmptyState(Icons.Default.Person, "Mitarbeiter nicht verfügbar", "Bitte öffne den Mitarbeiter erneut aus der Liste.")
                        editFavorites -> FavoriteEditor(state, onAction)
                        page == "Adressbuch" -> {
                            val membership = state.currentMembership?.takeIf { state.signedIn && it.addressBook.enabled }
                            if (membership != null && directory != null) key(state.userId, membership.id) {
                                AddressBookScreen(state, membership, directory, onAction)
                            } else EmptyState(Icons.Default.Contacts, "Adressbuch nicht verfügbar", "Deine Firma hat das Adressbuch nicht freigeschaltet.")
                        }
                        page != null -> SettingsPage(page.orEmpty(), state, onAction, navigate = { navigate(it) })
                        else -> tabState.SaveableStateProvider(tab.ifEmpty { "Wählen" }) {
                            when (tab) {
                                "Favoriten" -> FavoritesScreen(state, onAction, onEdit = { editFavorites = true }, onContact = { selectedContact = it })
                                "Anrufliste" -> HistoryScreen(state, onAction, directory as? HistoryAddressBook)
                                "Kontakte" -> ContactsScreen(state, onAction, onContact = { selectedContact = it }, onMember = { selectedMember = it },
                                    onAddressBook = if (directory != null) ({ navigate("Adressbuch") }) else null)
                                "Team" -> TeamScreen(state, onAction, onMember = { selectedMember = it })
                                else -> DialpadScreen(state, onAction, onLogin = { page = "Fonado-Konto" })
                            }
                        }
                    }
                }
            }
        }
        selectedContact?.let { contact ->
            ModalBottomSheet(onDismissRequest = { selectedContact = null }, containerColor = MaterialTheme.colorScheme.background) {
                Column(Modifier.padding(24.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(contact.name, style = MaterialTheme.typography.headlineSmall)
                    contact.numbers.forEach { number ->
                        ContactRow(contact.name, "${number.label} · ${number.number}", onClick = { onAction(AppAction.Dial(number.number, contact.name)); selectedContact = null }, trailing = {
                            FavoriteToggle(state, contact.id + ":" + number.number, contact.name, number.number, number.label, onAction)
                        })
                    }
                }
            }
        }
        if (state.telephony.call != null) CallScreen(state, onAction)
    }
}

@Composable
internal fun EmptyState(icon: ImageVector, title: String, description: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(42.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        action?.invoke()
    }
}

@Composable
internal fun SectionTitle(text: String) { Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp).semantics { heading() }) }

@Composable
internal fun SearchField(value: String, onChange: (String) -> Unit, placeholder: String = "Name oder Nummer") {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), placeholder = { Text(placeholder, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }, leadingIcon = { Icon(Icons.Default.Search, null) }, trailingIcon = { if (value.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Default.Close, "Suche löschen") } }, singleLine = true, shape = RoundedCornerShape(16.dp), textStyle = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun Avatar(name: String, picture: String? = null, large: Boolean = false) {
    val size = if (large) 88.dp else 48.dp
    val bitmap = remember(picture) {
        if (picture != null && picture.length <= 40000) runCatching {
            val data = Base64.decode(picture, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap()
        }.getOrNull() else null
    }
    Box(Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = .10f)), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        else Text(name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase(Locale.getDefault()) }.ifEmpty { "?" }, style = if (large) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun ContactRow(name: String, subtitle: String, picture: String? = null, onClick: () -> Unit, trailing: (@Composable () -> Unit)? = null) {
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 78.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clickable(onClick = onClick).padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Avatar(name, picture)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (trailing != null) trailing() else Icon(Icons.Default.ChevronRight, null, Modifier.padding(end = 12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun FavoriteToggle(state: AppState, id: String, name: String, number: String, role: String, onAction: (AppAction) -> Unit) {
    val found = state.favorites.firstOrNull { it.id == id || (it.number == number && it.name == name) }
    IconButton(onClick = {
        if (found != null) onAction(AppAction.RemoveFavorite(found.id))
        else onAction(AppAction.AddFavorite(Favorite(id, name, number, role, state.favoriteGroups.firstOrNull()?.id ?: "ungrouped")))
    }, enabled = state.signedIn, modifier = Modifier.semantics { contentDescription = if (found != null) "$name aus Favoriten entfernen" else "$name zu Favoriten hinzufügen" }) {
        Icon(if (found != null) Icons.Default.Star else Icons.Default.StarBorder, null, tint = MaterialTheme.colorScheme.primary)
    }
}

internal fun matches(query: String, vararg values: String): Boolean {
    if (query.isBlank()) return true
    fun normalized(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").lowercase(Locale.getDefault())
    val q = normalized(query.trim())
    val phoneLike = query.all { it in "+0123456789 ()-./\t\n" }
    val digits = if (phoneLike) query.filter(Char::isDigit) else ""
    return values.any { normalized(it).contains(q) || (digits.isNotEmpty() && it.filter(Char::isDigit).contains(digits)) }
}

@Composable
internal fun GreenButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null) {
    Button(onClick, modifier.heightIn(min = 52.dp), enabled = enabled, shape = RoundedCornerShape(24.dp), colors = ButtonDefaults.buttonColors(containerColor = FonadoGreen, contentColor = FonadoAnthracite)) {
        if (icon != null) { Icon(icon, null); Spacer(Modifier.width(10.dp)) }
        Text(text)
    }
}

@Composable
internal fun NativeContactButton(name: String, number: String) {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    TextButton(onClick = {
        val intent = Intent(Intent.ACTION_INSERT_OR_EDIT).apply {
            type = ContactsContract.Contacts.CONTENT_ITEM_TYPE
            putExtra(ContactsContract.Intents.Insert.NAME, name.takeUnless { it == number }.orEmpty())
            putExtra(ContactsContract.Intents.Insert.PHONE, number)
        }
        runCatching { context.startActivity(intent) }.onFailure { failed = true }
    }) { Icon(Icons.Default.PersonAdd, null); Spacer(Modifier.width(8.dp)); Text("In Kontakten speichern") }
    if (failed) AlertDialog(onDismissRequest = { failed = false }, title = { Text("Kontakte-App nicht verfügbar") }, text = { Text("Auf diesem Gerät ist kein Kontakteditor verfügbar. Du kannst die Rufnummer weiterhin anrufen oder als Fonado-Favorit speichern.") }, confirmButton = { TextButton({ failed = false }) { Text("Schließen") } })
}
