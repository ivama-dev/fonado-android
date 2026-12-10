package ai.fonado.android.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import ai.fonado.android.model.AddressBookContact
import ai.fonado.android.model.AddressBookDirectory
import ai.fonado.android.model.AddressBookResult
import ai.fonado.android.model.AddressBookStatus
import ai.fonado.android.model.AppAction
import ai.fonado.android.model.AppState
import ai.fonado.android.model.Membership
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
internal fun AddressBookScreen(state: AppState, membership: Membership, directory: AddressBookDirectory, onAction: (AppAction) -> Unit) {
    var query by remember { mutableStateOf("") }
    var status by remember(membership.addressBook) { mutableStateOf<Result<AddressBookStatus>?>(null) }
    var search by remember(membership.addressBook) { mutableStateOf<Pair<String, Result<AddressBookResult>>?>(null) }
    var retries by remember { mutableIntStateOf(0) }
    val term = query.trim()
    val hasQuery = term.codePointCount(0, term.length) >= 2
    val flags = status?.getOrNull()
    val available = flags?.enabled == true && flags.configured
    val result = search?.takeIf { it.first == term }?.second

    LaunchedEffect(membership.addressBook, retries) {
        status = try {
            Result.success(directory.addressBookStatus(state.userId, membership.id))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
    LaunchedEffect(available, term, retries) {
        if (available && hasQuery) {
            delay(300)
            search = term to try {
                Result.success(directory.searchAddressBook(state.userId, membership.id, term))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
        }
    }

    val retry: () -> Unit = {
        status = null
        search = null
        retries++
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 300.dp),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle(membership.name)
                if (available) SearchField(query, {
                    val next = it.take(128).filterNot(Char::isISOControl)
                    if (next.trim() != term) search = null
                    query = next
                }, "Name, E-Mail oder Telefonnummer")
            }
        }
        when {
            status == null || available && hasQuery && result == null -> item(span = { GridItemSpan(maxLineSpan) }) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            status?.isFailure == true || result?.isFailure == true -> item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(Icons.Default.Contacts, "Adressbuch nicht erreichbar", "Versuche es erneut.", action = {
                    TextButton(onClick = retry) { Text("Erneut versuchen") }
                })
            }
            !available -> item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(Icons.Default.Contacts, "Adressbuch nicht verfügbar", "Das Adressbuch muss im Fonado-Admin aktiviert und eingerichtet sein.")
            }
            !hasQuery -> item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(Icons.Default.Search, "Adressbuch durchsuchen", "Gib mindestens zwei Zeichen eines Namens, einer E-Mail-Adresse oder einer Telefonnummer ein.")
            }
            else -> result?.getOrNull()?.let { found ->
                if (found.contacts.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyState(Icons.Default.Search, "Keine Kontakte gefunden", "Versuche einen anderen Suchbegriff.")
                }
                if (found.truncated) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text("Verfeinere die Suche, um weitere Treffer zu finden.", style = MaterialTheme.typography.bodySmall)
                }
                items(found.contacts, key = { it.id }) { contact -> AddressBookCard(contact, state, onAction) }
            }
        }
    }
}

@Composable
private fun AddressBookCard(contact: AddressBookContact, state: AppState, onAction: (AppAction) -> Unit) {
    val context = LocalContext.current
    val name = remember(contact) { contact.cardName }
    val company = remember(contact) { contact.cardCompany }
    val email = remember(contact) { contact.emailUri }
    val website = remember(contact) { contact.websiteUri }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(name, contact.thumbnail)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(name, style = MaterialTheme.typography.titleMedium)
                    if (company.isNotEmpty()) Text(company, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (contact.position.isNotEmpty()) Text(contact.position, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (email != null) TextButton(
                onClick = { context.openContactLink(Intent.ACTION_SENDTO, email, "Kein E-Mail-Programm verfügbar.") },
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp)
            ) { Text(contact.email, color = MaterialTheme.colorScheme.primary) }
            else if (contact.email.isNotBlank()) Text(contact.email, style = MaterialTheme.typography.bodyMedium)
            if (contact.addressLines.isNotEmpty()) {
                Text(contact.addressLines.joinToString("\n"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            contact.phones.forEach { phone ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(phone.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(phone.number, style = MaterialTheme.typography.bodyMedium)
                    }
                    val dialName = contact.name.ifBlank { name }
                    FavoriteToggle(state, "ldap:${contact.id}:${phone.number}", dialName, phone.number, contact.company.ifBlank { "Adressbuch" }, onAction)
                    IconButton(onClick = { onAction(AppAction.Dial(phone.number, dialName)) }) {
                        Icon(Icons.Default.Call, "${phone.label} ${phone.number} anrufen", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            if (website != null) TextButton(
                onClick = { context.openContactLink(Intent.ACTION_VIEW, website.toASCIIString(), "Kein Browser verfügbar.") },
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (website.path?.matches(odooContactPath) == true) "In Odoo öffnen" else "Website öffnen")
            }
        }
    }
}

private val odooContactPath = Regex("/odoo/contacts/[0-9]+/?")

private fun Context.openContactLink(action: String, uri: String, noHandler: String) {
    try {
        startActivity(Intent(action, uri.toUri()))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, noHandler, Toast.LENGTH_SHORT).show()
    }
}
