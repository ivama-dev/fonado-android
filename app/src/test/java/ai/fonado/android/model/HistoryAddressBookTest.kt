package ai.fonado.android.model

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class HistoryAddressBookTest {
    private fun call(number: String, name: String = number) = HistoryEntry("call-id", name, number, "outgoing", 1000)

    @Test fun lookupUsesServerCompatibleFormatsAndKeepsShortOrAlreadyNamedNumbers() {
        assertEquals("+431234567", call("00 43 1 234567").addressBookLookupNumber())
        assertEquals("+431234567", call("+43 1-234567", "").addressBookLookupNumber())
        assertEquals("+43 (0)1 234567", call("0043 (0)1 234567").addressBookLookupNumber())
        assertEquals("01234567", call("01 / 234567").addressBookLookupNumber())
        assertNull(call("100").addressBookLookupNumber())
        assertNull(call("Anonym").addressBookLookupNumber())
        assertNull(call("+43 1 234567", "Eigener Kontakt").addressBookLookupNumber())
        assertNull(call("1234+567").addressBookLookupNumber())
    }

    @Test fun accountAndTenantSelectionBoundTheLookupScope() {
        val flags = AddressBookStatus(enabled = true, configured = true)
        val account = AppState(signedIn = true, userId = "owner", selectedTenantId = "vienna",
            memberships = listOf(Membership("vienna", "Wien", addressBook = flags)), historyDirectoryGeneration = 3)
        assertEquals(HistoryAddressBookScope("owner", "vienna", 3), account.historyAddressBookScope)
        assertNotEquals(account.copy(historyDirectoryGeneration = 5).historyAddressBookScope, account.historyAddressBookScope)
        assertNull(account.copy(signedIn = false).historyAddressBookScope)
        assertNull(account.copy(memberships = listOf(Membership("vienna", "Wien"))).historyAddressBookScope)
    }

    @Test fun duplicateRowsShareOneLookupAndRetainOriginalNumberAndIdentity() = runBlocking {
        val resolver = HistoryAddressBookResolver(requestIntervalMillis = 0)
        val original = call("+43 1 234567")
        val alternate = call("00431234567")
        var requests = 0
        val fetch: suspend (String) -> String? = { requests++; "Anna Beispiel" }
        launch { resolver.resolve(original.addressBookLookupNumber()!!, fetch) }.join()
        launch { resolver.resolve(alternate.addressBookLookupNumber()!!, fetch) }.join()
        assertEquals(1, requests)
        assertEquals("Anna Beispiel", original.addressBookDisplayName(resolver.names.value))
        assertEquals("Anna Beispiel", alternate.addressBookDisplayName(resolver.names.value))
        assertEquals("+43 1 234567", original.number)
        assertEquals("call-id", original.id)
    }

    @Test fun noMatchIsCachedAndRateLimitedLookupRetries() = runBlocking {
        val resolver = HistoryAddressBookResolver(requestIntervalMillis = 0, retryIntervalMillis = 0)
        var requests = 0
        val number = "01234567"
        resolver.resolve(number) {
            requests++
            if (requests == 1) throw HistoryAddressBookRateLimited()
            null
        }
        resolver.resolve(number) { requests++; "Unerwarteter Treffer" }
        assertEquals(2, requests)
        assertEquals(number, call(number).addressBookDisplayName(resolver.names.value))
    }

    @Test fun cancelledLookupDoesNotExposeAResultEvenIfClientFinishes() = runBlocking {
        val resolver = HistoryAddressBookResolver(requestIntervalMillis = 0)
        val number = "01234567"
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val job = launch {
            resolver.resolve(number) {
                withContext(NonCancellable) {
                    started.complete(Unit)
                    finish.await()
                    "Alter Kontakt"
                }
            }
        }
        started.await()
        job.cancel()
        finish.complete(Unit)
        job.cancelAndJoin()
        assertTrue(resolver.names.value.isEmpty())
        resolver.resolve(number) { "Neuer Kontakt" }
        assertEquals("Neuer Kontakt", resolver.names.value[number])
    }
}
