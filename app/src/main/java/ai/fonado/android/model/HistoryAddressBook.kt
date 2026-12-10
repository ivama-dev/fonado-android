package ai.fonado.android.model

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.TimeMark
import kotlin.time.TimeSource

interface HistoryAddressBook {
    suspend fun lookupHistoryAddressBook(scope: HistoryAddressBookScope, number: String): String?
}

data class HistoryAddressBookScope(val userId: String, val tenantId: String, val selection: Long)

internal class HistoryAddressBookRateLimited : Exception()

internal val AppState.historyAddressBookScope: HistoryAddressBookScope?
    get() {
        val membership = currentMembership ?: return null
        if (!signedIn || userId.isBlank() || !membership.addressBook.enabled || !membership.addressBook.configured) return null
        return HistoryAddressBookScope(userId, membership.id, historyDirectoryGeneration)
    }

private val internationalTrunk = Regex("^(?:\\+|00)[1-9][0-9]{0,2}\\s*\\(0\\)")

internal fun HistoryEntry.addressBookLookupNumber(): String? {
    val original = number.trim()
    if (name.isNotBlank() && name.trim() != original) return null
    if (original.any { it !in "0123456789+ ()-./\u00a0" }) return null
    val cleaned = original.filter { it in '0'..'9' || it == '+' }
    val canonical = if (cleaned.startsWith("00")) "+" + cleaned.drop(2) else cleaned
    val digits = canonical.removePrefix("+")
    if (digits.length !in 7..20 || digits.any { it !in '0'..'9' }) return null
    // Keep an optional international trunk marker for the tenant-aware server normalization.
    if (internationalTrunk.containsMatchIn(original)) {
        return if (original.startsWith("00")) "+" + original.drop(2) else original
    }
    return canonical
}

internal fun HistoryEntry.addressBookDisplayName(names: Map<String, String?>): String {
    val match = addressBookLookupNumber()?.let(names::get)
    return match ?: name.ifBlank { number }
}

/** One on-screen history lookup session. Only visible rows ask for names, without modifying history. */
internal class HistoryAddressBookResolver(
    private val requestIntervalMillis: Long = 1_000,
    private val retryIntervalMillis: Long = 60_000
) {
    private val gate = Mutex()
    private val matches = MutableStateFlow<Map<String, String?>>(emptyMap())
    val names = matches.asStateFlow()
    private var lastRequest: TimeMark? = null
    private var rateLimited: TimeMark? = null

    suspend fun resolve(number: String, lookup: suspend (String) -> String?) = gate.withLock {
        while (number !in matches.value) {
            val spacing = lastRequest?.let { requestIntervalMillis - it.elapsedNow().inWholeMilliseconds } ?: 0
            val backoff = rateLimited?.let { retryIntervalMillis - it.elapsedNow().inWholeMilliseconds } ?: 0
            delay(maxOf(spacing, backoff))
            currentCoroutineContext().ensureActive()
            lastRequest = TimeSource.Monotonic.markNow()
            try {
                val name = lookup(number)
                currentCoroutineContext().ensureActive()
                matches.value += number to name?.takeIf(String::isNotBlank)
            } catch (error: CancellationException) {
                throw error
            } catch (_: HistoryAddressBookRateLimited) {
                rateLimited = TimeSource.Monotonic.markNow()
            } catch (_: Exception) {
                // A failed request can be retried on row re-entry or explicit refresh.
                return@withLock
            }
        }
    }
}
