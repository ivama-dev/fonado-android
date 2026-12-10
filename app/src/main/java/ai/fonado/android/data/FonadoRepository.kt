package ai.fonado.android.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.ContactsContract
import ai.fonado.android.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Account and cloud APIs shared with iOS. No endpoint receives the complete device address book. */
class FonadoRepository(context: Context) : AddressBookDirectory, HistoryAddressBook {
    private val app = context.applicationContext
    private val secure = SecureStore(app)
    private val preferences = app.getSharedPreferences("fonado.preferences", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
    private val mutableState = MutableStateFlow(AppState(startTab = preferences.getString("start_tab", "Favoriten") ?: "Favoriten"))
    val state: StateFlow<AppState> = mutableState.asStateFlow()
    private val generation = AtomicLong()
    private val identityLock = Any()
    private var tenantSelection = 0L // Protected by identityLock, including A → B → A switches.
    private val actions = Mutex(); private val refreshLock = Mutex(); private val renewalLock = Mutex()
    private val favoritesLock = Mutex(); private val favoriteSyncLock = Mutex()
    private val pollLock = Mutex()
    @Volatile private var token = ""
    private var remembered: JSONObject? = null
    private var challenge = ""
    private var favoriteCache: FavoriteCache? = null
    private var favoritesReadOnly = false
    private var availability: JSONObject? = null
    private var teamRevision = 0
    private var historyRevision: Long? = null
    private var pendingPushToken: String? = null
    private var restoreDone = false
    private var persistSession = false
    private var pollCount = 0
    private val deviceId: String = preferences.getString("device_id", null)?.takeIf { validUuid(it) }
        ?: UUID.randomUUID().toString().also { check(preferences.edit().putString("device_id", it).commit()) }

    suspend fun restore() = withContext(Dispatchers.IO) { restoreInternal() }
    private suspend fun restoreInternal(refreshNetwork: Boolean = true) {
        actions.withLock {
            if (restoreDone) return
            try {
                secure.read("deletion_receipt")?.let { receipt ->
                    mutableState.update { it.copy(deletionReceipt = JSONObject(receipt).optString("message")) }
                }
                secure.read("deletion_pending")?.let { pending ->
                    // Recover only an already confirmed request with its original receipt ID and bearer.
                    try { deleteAccount(JSONObject(pending).getString("email")); return }
                    catch (error: CancellationException) { throw error }
                    catch (_: Exception) { mutableState.update { it.copy(message = "Die bereits bestätigte Löschanfrage ist noch nicht eindeutig abgeschlossen. Bitte erneut prüfen.") } }
                }
                val saved = secure.read("session") ?: return
                val value = JSONObject(saved)
                require(value.getString("device_id") == deviceId && value.getString("token").length in 32..128)
                if (value.has("device_expires_at")) require(value.getLong("device_expires_at") > System.currentTimeMillis() / 1000)
                token = value.getString("token")
                persistSession = true
                remembered = value.takeIf { it.has("refresh_token") }
                generation.incrementAndGet()
                mutableState.update { it.copy(signedIn = true, email = value.optString("email"), userId = value.optString("user_id")) }
                value.optString("user_id").takeIf { it.isNotEmpty() }?.let { owner ->
                    loadFavoriteCache(owner)
                    restoreCloudCache(owner)
                }
            } catch (error: Exception) {
                clearSession()
                mutableState.update { it.copy(message = "Die gespeicherte Anmeldung konnte nicht gelesen werden. Bitte erneut anmelden.") }
            } finally { restoreDone = true }
        }
        if (refreshNetwork && token.isNotEmpty()) refresh()
    }

    suspend fun dispatch(action: AppAction) = withContext(Dispatchers.IO) { dispatchInternal(action) }
    private suspend fun dispatchInternal(action: AppAction) {
        if (action is AppAction.PrepareDial) {
            val number = action.number.filter { it in '0'..'9' || it in "+*#" }
            if (number.isEmpty() || number.length > 64 || number.count { it == '+' } > 1 || ('+' in number && number.first() != '+')) {
                mutableState.update { it.copy(message = "Diese Rufnummer konnte nicht übernommen werden.") }
            } else {
                mutableState.update { it.copy(pendingDialNumber = number, dialRequestId = it.dialRequestId + 1) }
            }
            return
        }
        if (action is AppAction.ClearMessage) { mutableState.update { it.copy(message = null) }; return }
        if (action is AppAction.Refresh) { refresh(); return }
        if (action is AppAction.RequestContacts) { loadContacts(); return }
        if (isFavoriteAction(action)) {
            try { changeFavorites(action); scope.launch { syncFavoritesSafely() } }
            catch (error: Exception) { mutableState.update { it.copy(message = error.safeMessage()) } }
            return
        }
        actions.withLock {
            mutableState.update { it.copy(loading = true, message = null) }
            try {
                when (action) {
                    is AppAction.RequestCode -> {
                        val email = action.email.trim()
                        require(email.isNotEmpty()) { "Bitte eine E-Mail-Adresse eingeben." }
                        val response = request("account/code", json("email" to email), authenticated = false)
                        challenge = response.getString("challenge")
                        mutableState.update { it.copy(email = email, codeSent = true, message = "Wir haben dir einen Code geschickt. Er gilt zehn Minuten.") }
                    }
                    is AppAction.SignInCode -> {
                        require(challenge.isNotEmpty()) { "Bitte zuerst einen neuen E-Mail-Code anfordern." }
                        val response = if (action.remember) request("account/device/verify", json("challenge" to challenge, "code" to action.code.trim(),
                            "device_id" to deviceId, "device_name" to "Fonado auf ${Build.MANUFACTURER} ${Build.MODEL}".take(80)), authenticated = false)
                        else request("account/verify", json("challenge" to challenge, "code" to action.code.trim()), authenticated = false)
                        beginLogin(response, action.email.trim(), action.remember)
                        loadSummary()
                    }
                    is AppAction.SignInPassword -> {
                        val response = request("account/password", json("email" to action.email.trim(), "password" to action.password), authenticated = false,
                            explicitToken = token.takeIf { it.isNotEmpty() })
                        // Password login returns an access token, never a device refresh grant.
                        beginLogin(response, action.email.trim(), action.remember)
                        loadSummary()
                    }
                    is AppAction.SetPassword -> {
                        require(action.password.codePointCount(0, action.password.length) >= 15 && action.password.toByteArray(Charsets.UTF_8).size <= 256) {
                            "Bitte mindestens 15 Zeichen wählen (maximal 256 UTF-8-Bytes)."
                        }
                        val response = request("account/password/set", json("password" to action.password))
                        mutableState.update { it.copy(passwordConfigured = response.optBoolean("password_configured"), message = "Dein Kennwort ist hinterlegt.") }
                    }
                    AppAction.SignOut -> signOut()
                    is AppAction.SelectTenant -> {
                        require(state.value.memberships.any { it.id == action.id }) { "Diese Firma ist nicht verfügbar." }
                        val owner = state.value.userId
                        secure.write("selection:$owner", action.id)
                        availability = null; teamRevision = 0; historyRevision = null
                        updateTenantSelection(action.id) { it.copy(selectedTenantId = action.id, team = emptyList(), history = emptyList(), profiles = emptyList(),
                            callTeams = emptyList(), ownDevices = emptyList(), standaloneDevices = emptyList(), schedules = emptyList(), sipConfiguration = null, backgroundCallsReady = false) }
                        configureSelectedTenant(); refreshTenantData()
                    }
                    is AppAction.SaveForwarding -> {
                        val result = request("cloud/call-forwarding", json("tenant_id" to tenant(), "mode" to action.mode, "target" to action.target,
                            "expected_revision" to state.value.forwarding.revision))
                        applyForwarding(result)
                    }
                    is AppAction.SelectProfile -> {
                        require(state.value.profiles.any { it.id == action.id })
                        saveAvailability(json("active_profile_id" to action.id))
                    }
                    is AppAction.SaveProfiles -> {
                        validateProfiles(action.profiles, action.activeProfileId)
                        saveAvailability(json("device_profiles" to JSONArray(action.profiles.map { profile ->
                            json("id" to profile.id, "name" to profile.name, "device_ids" to (profile.deviceIds?.let(::JSONArray) ?: JSONObject.NULL))
                        }), "active_profile_id" to action.activeProfileId))
                    }
                    is AppAction.SetAvailability -> savePresence(action.mode, "", null)
                    is AppAction.SavePresence -> savePresence(action.state, action.description, action.validUntil)
                    is AppAction.SetWorkMode -> {
                        require(action.mode in setOf("office", "home_office", "mobile", "custom")) { "Ungültiger Arbeitsmodus." }
                        require(action.scheduleId == null || state.value.schedules.any { it.id == action.scheduleId })
                        saveAvailability(json("work_mode" to action.mode, "schedule_id" to (action.scheduleId ?: JSONObject.NULL)))
                    }
                    is AppAction.PauseCallTeam -> pauseTeam(action.id, if (action.paused) System.currentTimeMillis() / 1000 + 3600 else null)
                    is AppAction.PauseCallTeamUntil -> pauseTeam(action.id, action.until)
                    is AppAction.SaveOwnName -> {
                        require(action.name.trim().isNotEmpty()) { "Bitte einen Namen eingeben." }
                        val result = request("cloud/team/name", json("tenant_id" to tenant(), "name" to action.name.trim(), "expected_revision" to teamRevision))
                        applyTeam(result)
                    }
                    is AppAction.DeleteHistory -> {
                        val body = json("tenant_id" to tenant())
                        if (action.clearAll) body.put("clear_all", true) else body.put("ids", JSONArray(action.ids))
                        applyHistory(request("cloud/call-history/delete", body))
                    }
                    is AppAction.SetStartTab -> {
                        require(action.tab in setOf("Favoriten", "Anrufliste", "Wählen", "Kontakte", "Team"))
                        check(preferences.edit().putString("start_tab", action.tab).commit())
                        mutableState.update { it.copy(startTab = action.tab) }
                    }
                    is AppAction.DeleteAccount -> deleteAccount(action.emailConfirmation)
                    else -> Unit // The application routes telephone actions to its SIP service.
                }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { mutableState.update { it.copy(message = error.safeMessage()) } }
            finally { mutableState.update { it.copy(loading = false) } }
        }
    }

    suspend fun refresh() = withContext(Dispatchers.IO) { refreshInternal() }
    private suspend fun refreshInternal() {
        if (token.isEmpty() || !refreshLock.tryLock()) return
        try {
            loadSummary()
            syncFavoritesSafely()
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) { mutableState.update { it.copy(message = error.safeMessage()) } }
        finally { refreshLock.unlock() }
    }

    /** Foreground only: personal changes every five seconds, availability/team every fifteen. */
    suspend fun poll() = withContext(Dispatchers.IO) {
        if (token.isEmpty() || refreshLock.isLocked || !pollLock.tryLock()) return@withContext
        try {
            syncFavoritesSafely()
            if (state.value.selectedTenantId == null) return@withContext
            val tenant = tenant()
            try { applyPresence(request("cloud/team/presence", json("tenant_id" to tenant))) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { clearPresence() }
            val body = json("tenant_id" to tenant)
            historyRevision?.let { body.put("revision", it) }
            applyHistory(request("cloud/call-history/read", body))
            pollCount++
            if (pollCount % 6 == 0) {
                try { withTimeoutOrNull(3_000) { addressBookStatus(state.value.userId, tenant) } }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { /* Keep the last known flags until the next status check. */ }
            }
            if (pollCount % 3 == 0) {
                applyTeam(request("cloud/team/read", json("tenant_id" to tenant)))
                applyAvailability(request("cloud/availability/read", json("tenant_id" to tenant)))
                applyPresence(request("cloud/team/presence", json("tenant_id" to tenant)))
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { /* Keep the last confirmed account data during a transient outage. */ }
        finally { pollLock.unlock() }
    }

    private suspend fun beginLogin(response: JSONObject, email: String, persist: Boolean) {
        synchronized(identityLock) {
        val effectiveResponse = if (persist && !response.has("refresh_token") && response.optString("token") == token &&
            remembered?.optString("email")?.equals(email, ignoreCase = true) == true) requireNotNull(remembered) else response
        val access = effectiveResponse.getString("token")
        require(access.length in 32..128) { "Ungültige Antwort vom Kontodienst." }
        if (effectiveResponse.has("refresh_token")) validateDeviceSession(effectiveResponse)
        generation.incrementAndGet()
        val startTab = state.value.startTab
        mutableState.value = AppState(loading = true, signedIn = true, email = email, startTab = startTab)
        favoriteCache = null; favoritesReadOnly = false; availability = null; teamRevision = 0; historyRevision = null
        token = access; challenge = ""
        remembered = effectiveResponse.takeIf { it.has("refresh_token") }
        persistSession = persist
        if (persist) secure.write("session", JSONObject(effectiveResponse.toString()).put("device_id", deviceId).put("email", email).toString()) else secure.remove("session")
        }
    }

    private suspend fun loadSummary() {
        if (token.isEmpty()) return
        val expectedGeneration = generation.get()
        val summary = request("account/me")
        val owner = summary.getString("id")
        require(owner.isNotBlank() && summary.getString("email").isNotBlank()) { "Ungültige Kontodaten." }
        synchronized(identityLock) {
        if (expectedGeneration != generation.get() || token.isEmpty()) throw CancellationException("Account changed")
        if (state.value.userId.isNotEmpty() && state.value.userId != owner) error("Das Konto wurde zwischenzeitlich gewechselt.")
        mutableState.update { it.copy(signedIn = true, userId = owner, email = summary.getString("email"), accountName = summary.optString("company"),
            passwordConfigured = summary.optBoolean("password_configured"), passwordManaged = summary.optBoolean("password_managed")) }
        if (persistSession) {
            val saved = remembered?.let { JSONObject(it.toString()) } ?: json("token" to token, "device_id" to deviceId)
            saved.put("email", summary.getString("email")).put("user_id", owner)
            secure.write("session", saved.toString())
        }
        }
        if (favoriteCache?.owner != owner && !favoritesReadOnly) loadFavoriteCache(owner)
        val cloud = request("cloud/me")
        require(cloud.getJSONObject("user").getString("id") == owner) { "Die Firmendaten gehören zu einem anderen Konto." }
        secure.write("cloud:$owner", cloud.toString())
        val memberships = parseMemberships(cloud)
        require(memberships.map { it.id }.distinct().size == memberships.size)
        val current = state.value.selectedTenantId
        val saved = secure.read("selection:$owner")
        val selected = current?.takeIf { id -> memberships.any { it.id == id } }
            ?: saved?.takeIf { id -> memberships.any { it.id == id } }
            ?: memberships.singleOrNull()?.id
        updateTenantSelection(selected) {
            if (expectedGeneration != generation.get()) throw CancellationException("Account changed")
            it.copy(memberships = memberships, selectedTenantId = selected)
        }
        if (selected == null) {
            mutableState.update { it.copy(sipConfiguration = null, team = emptyList(), history = emptyList(), profiles = emptyList(), callTeams = emptyList()) }
        } else {
            configureSelectedTenant()
            refreshTenantData()
        }
    }

    private suspend fun configureSelectedTenant() {
        val membership = state.value.memberships.firstOrNull { it.id == state.value.selectedTenantId } ?: return
        if (!membership.ready || membership.extension.isBlank()) {
            mutableState.update { it.copy(sipConfiguration = null, message = "Deine Firma und Nebenstelle müssen zuerst freigeschaltet sein.") }; return
        }
        val current = state.value.sipConfiguration
        if (current != null && current.tenantId == membership.id && current.deviceId == deviceId) {
            pendingPushToken?.let { registerPush(it) }
            return
        }
        val body = json("tenant_id" to membership.id, "device_id" to deviceId, "device_name" to "Fonado auf Android",
            "device_type" to "mobile_app", "capabilities" to JSONArray(listOf("fonado.cloud.v1", "srtp.required")))
        for (attempt in 0 until 10) {
            val response = request("cloud/device-configuration", body)
            require(response.getString("tenant_id") == membership.id && response.getString("device_id") == deviceId) { "Die Telefoniekonfiguration gehört zu einem anderen Gerät." }
            if (response.getString("status") == "provisioning") {
                mutableState.update { it.copy(message = "Deine Nebenstelle wird eingerichtet …") }
                if (attempt < 9) delay(3000)
                continue
            }
            require(response.getString("status") == "ready" && response.getInt("schema_version") == 1 && response.getString("backend") == "asterisk" && response.getInt("revision") > 0)
            val configuration = parseSip(response, membership.id)
            secure.write("selection:${state.value.userId}", membership.id)
            secure.write("sip:${state.value.userId}:${membership.id}", response.toString())
            mutableState.update { it.copy(sipConfiguration = configuration, backgroundCallsReady = false, message = "Nebenstelle ${membership.extension} eingerichtet.") }
            pendingPushToken?.let { runCatching { registerPush(it) } }
            return
        }
        error("Die Einrichtung dauert noch etwas. Bitte erneut versuchen.")
    }

    private fun parseSip(response: JSONObject, tenantId: String): SipConfiguration {
        require(response.getString("tenant_id") == tenantId && response.getString("device_id") == deviceId &&
            response.getString("status") == "ready" && response.getInt("schema_version") == 1 && response.getString("backend") == "asterisk")
        val c = response.getJSONObject("configuration")
        require(c.getString("transport") == "TLS" && c.getInt("port") == 5061 && c.getString("server") == c.getString("domain") &&
            c.getString("media_encryption") == "SRTP" && c.getBoolean("media_encryption_mandatory")) { "Die Telefoniekonfiguration erfüllt die Sicherheitsanforderungen nicht." }
        require(c.getString("server").isNotBlank() && c.getString("username").isNotBlank() && c.getString("password").isNotEmpty())
        return SipConfiguration(c.getString("server"), c.getString("domain"), c.getString("username"), c.getString("authentication_name"), c.getString("password"),
            c.getInt("port"), c.optString("stun_server"), c.optInt("stun_port", 3478), c.optString("turn_server"), c.optInt("turn_port", 3478),
            c.optString("turn_username"), c.optString("turn_password"), c.optString("turn_transport", "TCP"), c.optBoolean("ice_enabled", true),
            c.optBoolean("turn_enabled"), c.optBoolean("force_turn"), tenantId, deviceId)
    }

    private fun restoreCloudCache(owner: String) {
        // Cached registration credentials allow a cold-start call wake without waiting for every directory endpoint.
        val cloud = secure.read("cloud:$owner")?.let(::JSONObject) ?: return
        require(cloud.getJSONObject("user").getString("id") == owner)
        val memberships = parseMemberships(cloud)
        val selected = secure.read("selection:$owner")?.takeIf { id -> memberships.any { it.id == id } } ?: memberships.singleOrNull()?.id
        updateTenantSelection(selected) { it.copy(memberships = memberships, selectedTenantId = selected) }
        if (selected != null) {
            secure.read("sip:$owner:$selected")?.let { saved ->
                val configuration = parseSip(JSONObject(saved), selected)
                mutableState.update { it.copy(sipConfiguration = configuration) }
            }
            secure.read("history:$owner:$selected")?.let { saved -> applyHistory(JSONObject(saved)) }
        }
    }

    private fun parseMemberships(cloud: JSONObject): List<Membership> =
        cloud.getJSONArray("tenants").objects().map { raw ->
            val trial = raw.getJSONObject("trial")
            Membership(raw.getString("id"), raw.getString("name"), raw.getString("role"), raw.nullableString("extension") ?: "",
                !trial.getBoolean("expired") && trial.getString("telephony_status") == "internal_ready",
                raw.optJSONObject("addressbook")?.let(::parseAddressBookStatus) ?: AddressBookStatus())
        }

    private fun updateTenantSelection(selected: String?, transform: (AppState) -> AppState) {
        synchronized(identityLock) {
            val changed = state.value.selectedTenantId != selected
            if (changed) {
                tenantSelection++
                historyRevision = null
            }
            mutableState.update {
                val updated = transform(it)
                if (changed) updated.copy(history = emptyList(), historyDirectoryGeneration = tenantSelection) else updated
            }
        }
    }

    override suspend fun addressBookStatus(userId: String, tenantId: String): AddressBookStatus = withContext(Dispatchers.IO) {
        val scope = addressBookScope(userId, tenantId, DirectoryOperation.Status)
        val response = request("cloud/addressbook/status", json("tenant_id" to tenantId), directoryScope = scope)
        val status = parseAddressBookStatus(response)
        synchronized(identityLock) {
            checkAddressBookScope(scope)
            mutableState.update { current ->
                current.copy(memberships = current.memberships.map { membership ->
                    if (membership.id == tenantId) membership.copy(addressBook = status) else membership
                })
            }
        }
        status
    }

    override suspend fun searchAddressBook(userId: String, tenantId: String, query: String): AddressBookResult = withContext(Dispatchers.IO) {
        val scope = addressBookScope(userId, tenantId, DirectoryOperation.Search)
        val term = query.trim()
        require(term.codePointCount(0, term.length) in 2..128 && term.none(Char::isISOControl))
        val response = request("cloud/addressbook/search", json("tenant_id" to tenantId, "query" to term), directoryScope = scope)
        val contacts = response.getJSONArray("contacts")
        require(contacts.length() <= 100) { "Ungültige Antwort vom Adressbuch." }
        val results = contacts.objects().map(::parseAddressBookContact)
        require(results.distinctBy { it.id }.size == results.size) { "Ungültige Antwort vom Adressbuch." }
        AddressBookResult(results, response.getBoolean("truncated"))
    }

    suspend fun lookupAddressBook(userId: String, tenantId: String, number: String): String? = withContext(Dispatchers.IO) {
        val scope = addressBookScope(userId, tenantId, DirectoryOperation.Lookup)
        val response = request("cloud/addressbook/lookup", json("tenant_id" to tenantId, "number" to number), directoryScope = scope)
        response.optJSONObject("contact")?.optString("name")?.takeIf(String::isNotBlank)
    }

    override suspend fun lookupHistoryAddressBook(scope: HistoryAddressBookScope, number: String): String? = withContext(Dispatchers.IO) {
        val requestScope = addressBookScope(scope.userId, scope.tenantId, DirectoryOperation.HistoryLookup)
        if (requestScope.selection != scope.selection) throw CancellationException("History session changed")
        val response = try {
            request("cloud/addressbook/lookup", json("tenant_id" to scope.tenantId, "number" to number), directoryScope = requestScope)
        } catch (error: ApiError) {
            if (error.status == 429) throw HistoryAddressBookRateLimited()
            throw error
        }
        response.optJSONObject("contact")?.let(::parseAddressBookContact)
            ?.takeIf { it.name.isNotBlank() || it.company.isNotBlank() }
            ?.cardName
    }

    private enum class DirectoryOperation { Status, Search, Lookup, HistoryLookup }

    private data class AddressBookScope(
        val userId: String, val tenantId: String, val session: Long, val selection: Long, val operation: DirectoryOperation
    )

    private fun addressBookScope(userId: String, tenantId: String, operation: DirectoryOperation): AddressBookScope = synchronized(identityLock) {
        AddressBookScope(userId, tenantId, generation.get(), tenantSelection, operation).also(::checkAddressBookScope)
    }

    private fun checkAddressBookScope(scope: AddressBookScope) {
        val current = state.value
        val flags = current.currentMembership?.addressBook
        if (token.isEmpty() || !current.signedIn || scope.userId.isEmpty() || current.userId != scope.userId ||
            current.selectedTenantId != scope.tenantId || flags == null || scope.session != generation.get() || scope.selection != tenantSelection ||
            (scope.operation != DirectoryOperation.Status && (!flags.enabled || !flags.configured)) ||
            (scope.operation == DirectoryOperation.Lookup && !flags.resolveIncoming)
        ) throw CancellationException("Address book session changed")
    }

    private fun parseAddressBookStatus(value: JSONObject) = AddressBookStatus(
        enabled = value.optBoolean("enabled"), configured = value.optBoolean("configured"),
        resolveIncoming = value.optBoolean("resolve_incoming")
    )

    private fun parseAddressBookContact(value: JSONObject): AddressBookContact {
        val id = value.getString("id")
        require(id.isNotBlank()) { "Ungültige Antwort vom Adressbuch." }
        val phones = value.getJSONArray("phones").objects().mapNotNull { phone ->
            val number = phone.getString("value").trim()
            val label = when (phone.getString("label").trim().lowercase()) {
                "phone", "telephonenumber" -> "Festnetz"
                "mobile", "mobilephone" -> "Handy"
                "homephone" -> "Privat"
                "fax", "facsimiletelephonenumber" -> "Fax"
                else -> "Telefon"
            }
            number.takeIf(String::isNotEmpty)?.let { ContactNumber(label, it) }
        }.distinctBy { it.number }
        fun field(key: String) = value.nullableString(key).orEmpty().trim()
        return AddressBookContact(id, field("name"), field("email"), field("company"), phones,
            field("first_name"), field("last_name"), field("function"), field("street"), field("street2"), field("city"),
            field("zip"), field("country_code"), field("website"), field("thumbnail").takeIf { it.isNotEmpty() && it.length <= 16_384 })
    }

    private suspend fun refreshTenantData() {
        val tenant = tenant()
        // Separate failures preserve already confirmed data, rather than emptying an account on a transient outage.
        var firstError: Exception? = null
        suspend fun section(block: suspend () -> Unit) {
            try { block() } catch (error: CancellationException) { throw error } catch (error: Exception) { if (firstError == null) firstError = error }
        }
        section { applyTeam(request("cloud/team/read", json("tenant_id" to tenant))) }
        section { applyAvailability(request("cloud/availability/read", json("tenant_id" to tenant))) }
        section {
            try { applyPresence(request("cloud/team/presence", json("tenant_id" to tenant))) }
            catch (error: Exception) { clearPresence(); throw error }
        }
        section { applyForwarding(request("cloud/call-forwarding/read", json("tenant_id" to tenant))) }
        section {
            val body = json("tenant_id" to tenant)
            historyRevision?.let { body.put("revision", it) }
            applyHistory(request("cloud/call-history/read", body))
        }
        firstError?.let { mutableState.update { value -> value.copy(message = it.safeMessage()) } }
    }

    private fun validateTenantResponse(response: JSONObject, user: Boolean = true) {
        require(response.getInt("schema_version") == 1 && response.getString("tenant_id") == tenant() &&
            (!user || response.getString("self_user_id") == state.value.userId)) { "Die Antwort gehört nicht zu deiner Firma oder deinem Konto." }
    }
    private fun applyTeam(response: JSONObject) {
        validateTenantResponse(response)
        val owner = state.value.userId
        val members = response.getJSONArray("members").objects().map { m ->
            val number = m.nullableString("extension") ?: ""
            require(m.getString("id").isNotBlank() && m.getString("name").isNotBlank() && (number.isEmpty() || number.matches(Regex("[1-9][0-9]{1,5}"))))
            val availability = m.optJSONObject("availability")
            val personalStatus = mapOf("available" to "Verfügbar", "busy" to "Beschäftigt", "away" to "Abwesend", "off_duty" to "Nicht im Dienst", "vacation" to "Urlaub", "do_not_disturb" to "Nicht stören")[availability?.optString("state")]
            TeamMember(m.getString("id"), m.getString("name"), m.getString("email"), number,
                availability?.optString("state") ?: "unknown", m.nullableString("picture"), m.optString("position"), m.getString("id") == owner,
                mobile = m.nullableString("mobile_number") ?: "", position = m.nullableString("position") ?: "", availabilityText = listOfNotNull(personalStatus, availability?.optString("description")?.takeIf { it.isNotBlank() }).joinToString(" · "),
                devices = m.getJSONArray("personal_devices").objects().map { PersonalDevice(it.getString("id"), it.getString("name")) })
        }
        require(members.map { it.id }.distinct().size == members.size)
        teamRevision = response.getInt("revision")
        mutableState.update { it.copy(team = members, accountName = members.firstOrNull { member -> member.isSelf }?.name ?: it.accountName) }
    }
    private fun applyPresence(response: JSONObject) {
        validateTenantResponse(response)
        val now = System.currentTimeMillis() / 1000.0
        val observed = response.optDouble("observed_at", Double.NaN)
        val expires = response.optDouble("expires_at", Double.NaN)
        val fresh = response.optBoolean("collector_available") && observed.isFinite() && expires.isFinite() &&
            expires >= observed && expires - observed <= 15 && observed <= now + 30 && expires > now
        if (!fresh) { clearPresence(); return }
        val rows = response.getJSONArray("members").objects()
        val ids = rows.map { it.getString("user_id") }.toSet()
        require(rows.size <= 1000 && ids.size == rows.size && state.value.userId in ids && ids.none { it.isBlank() }) { "Ungültiger Telefonstatus." }
        rows.forEach { row ->
            val status = row.getString("state"); val count = row.getInt("call_count")
            val peer = row.nullableString("peer_number"); val peerId = row.nullableString("peer_user_id"); val direction = row.nullableString("direction")
            require(status in setOf("idle", "busy", "ringing", "dialing", "unknown") && count in 0..1000 &&
                (peer == null || peer.matches(Regex("\\+?[0-9]{2,32}"))) && (peerId == null || (peer != null && peerId in ids))) { "Ungültiger Telefonstatus." }
            require(if (status != "busy") count == 0 && peer == null && peerId == null && direction == null
                else if (count == 1) direction in setOf("incoming", "outgoing")
                else count > 1 && peer == null && peerId == null && direction == null) { "Ungültiger Telefonstatus." }
        }
        val presence = rows.associateBy { it.getString("user_id") }
        mutableState.update { value -> value.copy(team = value.team.map { member ->
            val row = presence[member.id]
            member.copy(presence = row?.getString("state") ?: "unknown", callCount = row?.getInt("call_count") ?: 0,
                peerNumber = row?.nullableString("peer_number"), peerUserId = row?.nullableString("peer_user_id"))
        }) }
    }
    private fun clearPresence() { mutableState.update { value -> value.copy(team = value.team.map { it.copy(presence = "unknown", callCount = 0, peerNumber = null, peerUserId = null) }) } }
    private fun applyAvailability(response: JSONObject) {
        validateTenantResponse(response)
        require(response.getString("user_id") == state.value.userId)
        val settings = response.getJSONObject("settings")
        val active = settings.optString("active_profile_id", "standard")
        val profiles = (settings.optJSONArray("device_profiles") ?: JSONArray().put(json("id" to "standard", "name" to "Standard", "device_ids" to JSONObject.NULL))).objects().map { p ->
            CallProfile(p.getString("id"), p.getString("name"), p.getString("id") == active,
                p.optJSONArray("device_ids")?.strings())
        }
        fun devices(key: String) = response.getJSONArray(key).objects().map { d -> PersonalDevice(d.getString("id"), d.getString("name"), d.optBoolean("enabled", true), d.optString("technical_status")) }
        val ownIds = response.getJSONArray("personal_devices").objects().filter { it.nullableString("user_id") == state.value.userId }.map { it.getString("id") }.toSet()
        val own = devices("personal_devices").filter { it.id in ownIds }
        validateProfiles(profiles, active, own.map { it.id }.toSet())
        val teams = response.getJSONArray("call_teams").objects().mapNotNull { team ->
            val member = team.getJSONArray("members").objects().firstOrNull { it.optString("target_type") == "user" && it.optString("target_id") == state.value.userId }
                ?: return@mapNotNull null
            CallTeam(team.getString("id"), team.getString("name"), member.optDouble("temporary_pause_until", 0.0) > System.currentTimeMillis() / 1000.0,
                canPause = team.optBoolean("allow_self_pause"))
        }
        val presence = response.getJSONObject("effective").optJSONObject("presence")
        val names = mapOf("available" to "Verfügbar", "busy" to "Beschäftigt", "away" to "Abwesend", "off_duty" to "Nicht im Dienst", "vacation" to "Urlaub", "do_not_disturb" to "Nicht stören")
        availability = response
        mutableState.update { value -> value.copy(profiles = profiles, callTeams = teams, ownDevices = own, standaloneDevices = devices("standalone_devices"),
            schedules = response.getJSONArray("schedules").objects().map { WorkSchedule(it.getString("id"), it.getString("name")) },
            availabilityLabel = names[presence?.optString("state")] ?: "Verfügbar", availabilityEditable = response.getJSONObject("company").getBoolean("routing_enabled"),
            workMode = settings.optString("work_mode", "office"), scheduleId = settings.nullableString("schedule_id"),
            presenceDescription = presence?.optString("description") ?: "", presenceValidUntil = presence?.let { if (it.isNull("valid_until")) null else it.optLong("valid_until").takeIf { n -> n > 0 } }) }
        mutableState.update { it.copy(doNotDisturb = presence?.optString("state") == "do_not_disturb") }
    }
    private fun validateProfiles(profiles: List<CallProfile>, active: String, own: Set<String> = state.value.ownDevices.map { it.id }.toSet()) {
        require(profiles.size in 1..20 && profiles.map { it.id }.distinct().size == profiles.size && profiles.any { it.id == active }) { "Ungültige Anrufprofile." }
        require(profiles.count { it.id == "standard" && it.name == "Standard" && it.deviceIds == null } == 1)
        profiles.forEach { p -> require(p.name.isNotBlank() && p.name.length <= 50 && (p.id == "standard" ||
            (p.deviceIds != null && p.deviceIds.distinct().size == p.deviceIds.size && own.containsAll(p.deviceIds)))) { "Das Profil enthält fremde oder doppelte Geräte." } }
    }
    private fun applyForwarding(response: JSONObject) {
        require(response.getString("tenant_id") == tenant() && response.nullableString("extension") == state.value.memberships.first { it.id == tenant() }.extension)
        mutableState.update { it.copy(forwarding = Forwarding(response.getString("mode"), response.getString("target"), response.getBoolean("external_available"), response.getInt("revision"))) }
    }
    private fun applyHistory(response: JSONObject) = synchronized(identityLock) {
        validateTenantResponse(response)
        if (!response.optBoolean("not_modified")) {
            val rows = response.getJSONArray("entries").objects().map { e ->
                val number = e.getString("number")
                HistoryEntry(e.getString("id"), state.value.team.firstOrNull { it.number == number }?.name ?: number, number,
                    if (e.getBoolean("incoming")) "incoming" else "outgoing", e.getLong("started_at") * 1000,
                    e.getInt("duration_seconds"), e.getString("outcome") == "missed")
            }
            require(rows.size <= 500 && rows.map { it.id }.distinct().size == rows.size)
            mutableState.update { it.copy(history = rows) }
            secure.write("history:${state.value.userId}:${tenant()}", response.toString())
        }
        historyRevision = response.getLong("revision")
    }
    private suspend fun saveAvailability(changes: JSONObject) {
        val current = availability ?: error("Bitte zuerst deine Anrufprofile laden.")
        require(state.value.availabilityEditable) { "Diese Funktion muss zuerst von deiner Firma freigegeben werden." }
        request("cloud/availability/user", json("tenant_id" to tenant(), "expected_revision" to current.getInt("revision"), "changes" to changes))
        applyAvailability(request("cloud/availability/read", json("tenant_id" to tenant())))
    }
    private suspend fun savePresence(mode: String, description: String, until: Long?) {
        require(mode in setOf("auto", "available", "busy", "away", "off_duty", "vacation", "do_not_disturb"))
        require(until == null || until > System.currentTimeMillis() / 1000) { "Bitte einen zukünftigen Zeitpunkt wählen." }
        val presence = if (mode == "auto") JSONObject.NULL else json("state" to mode, "description" to description, "valid_until" to (until ?: JSONObject.NULL))
        saveAvailability(json("presence" to presence, "override_schedule_until" to (if (mode == "available") until ?: JSONObject.NULL else JSONObject.NULL)))
    }
    private suspend fun pauseTeam(id: String, until: Long?) {
        val current = availability ?: error("Bitte zuerst die Rufteams laden.")
        val team = current.getJSONArray("call_teams").objects().firstOrNull { it.getString("id") == id } ?: error("Rufteam nicht verfügbar.")
        require(team.getBoolean("allow_self_pause")) { "Deine Firma erlaubt keine eigenen Rufteam-Pausen." }
        val member = team.getJSONArray("members").objects().firstOrNull { it.getString("target_type") == "user" && it.getString("target_id") == state.value.userId }
            ?: error("Du bist diesem Rufteam nicht zugeordnet.")
        request("cloud/availability/pause", json("tenant_id" to tenant(), "team_id" to id, "expected_revision" to member.getInt("revision"), "until" to (until ?: JSONObject.NULL)))
        applyAvailability(request("cloud/availability/read", json("tenant_id" to tenant())))
    }

    private suspend fun loadFavoriteCache(owner: String) = favoritesLock.withLock {
        if (!state.value.signedIn || state.value.userId != owner || token.isEmpty()) return
        try {
            val loaded = secure.read("favorites:${hash(owner)}")?.let { FavoriteCache.fromJson(JSONObject(it), owner) } ?: FavoriteCache(owner)
            if (!state.value.signedIn || state.value.userId != owner || token.isEmpty()) return
            favoriteCache = loaded
            favoritesReadOnly = false; publishFavorites()
        } catch (error: Exception) {
            favoritesReadOnly = true; favoriteCache = null
            mutableState.update { it.copy(favorites = emptyList(), favoriteGroups = FavoriteLibrary.empty.groups, favoriteSyncMessage = "Favoriten konnten nicht gelesen werden. Die gespeicherte Datei bleibt erhalten.") }
        }
    }
    private suspend fun changeFavorites(action: AppAction) = favoritesLock.withLock {
        require(state.value.signedIn && state.value.userId.isNotEmpty()) { "Bitte zuerst anmelden, um Favoriten zu speichern." }
        require(!favoritesReadOnly) { "Favoriten sind wegen eines Lesefehlers vorübergehend schreibgeschützt." }
        val cache = favoriteCache ?: error("Favoriten werden noch geladen.")
        require(cache.owner == state.value.userId)
        var groups = cache.library.groups.toMutableList(); var contacts = cache.library.contacts.toMutableList()
        fun canonical(id: String): String = if (id == "general") GENERAL_GROUP else id
        when (action) {
            is AppAction.AddFavorite, is AppAction.SaveFavorite -> {
                val favorite = (if (action is AppAction.AddFavorite) action.favorite else (action as AppAction.SaveFavorite).favorite).let { it.copy(groupId = canonical(it.groupId)) }
                require(groups.any { it.id == favorite.groupId })
                val index = contacts.indexOfFirst { it.id == favorite.id }
                if (index < 0) contacts += favorite else contacts[index] = favorite
                cache.deletedContacts.remove(favorite.id)
            }
            is AppAction.RemoveFavorite -> { contacts.removeAll { it.id == action.id }; cache.deletedContacts += action.id }
            is AppAction.MoveFavorite -> {
                val favorite = contacts.firstOrNull { it.id == action.id } ?: error("Favorit nicht verfügbar.")
                val groupId = canonical(action.groupId); require(groups.any { it.id == groupId })
                contacts.removeAll { it.id == action.id }
                val target = contacts.filter { it.groupId == groupId }.toMutableList()
                target.add(action.index.coerceIn(0, target.size), favorite.copy(groupId = groupId))
                contacts.removeAll { it.groupId == groupId }; contacts.addAll(target)
            }
            is AppAction.AddGroup -> groups += FavoriteGroup(UUID.randomUUID().toString(), FavoriteLibrary.cleanName(action.name))
            is AppAction.RenameGroup -> { require(action.id != GENERAL_GROUP); groups = groups.map { if (it.id == action.id) it.copy(name = FavoriteLibrary.cleanName(action.name)) else it }.toMutableList() }
            is AppAction.DeleteGroup -> {
                require(action.id != GENERAL_GROUP); groups.removeAll { it.id == action.id }
                contacts = contacts.map { if (it.groupId == action.id) it.copy(groupId = GENERAL_GROUP) else it }.toMutableList()
                cache.deletedGroups += action.id
            }
            is AppAction.MoveGroup -> {
                val group = groups.firstOrNull { it.id == action.id } ?: error("Gruppe nicht verfügbar.")
                groups.removeAll { it.id == action.id }; groups.add(action.index.coerceIn(0, groups.size), group)
            }
            else -> Unit
        }
        val changed = FavoriteLibrary(groups, contacts).checked()
        cache.library = changed; cache.dirty = true
        persistFavorites(cache); publishFavorites()
    }
    private suspend fun syncFavoritesSafely() {
        if (!favoriteSyncLock.tryLock()) return
        try {
            if (token.isEmpty() || favoritesReadOnly) return
            val owner = state.value.userId
            if (owner.isEmpty()) return
            val remote = request("cloud/favorites")
            favoritesLock.withLock {
                val cache = favoriteCache?.takeIf { it.owner == owner && state.value.userId == owner } ?: return
                cache.observe(remote); persistFavorites(cache); publishFavorites()
            }
            repeat(3) {
                val upload = favoritesLock.withLock {
                    val cache = favoriteCache?.takeIf { it.owner == owner && state.value.userId == owner && it.dirty } ?: return
                    cache.attempt = cache.library; persistFavorites(cache)
                    Pair(cache.revision ?: 0, cache.library)
                }
                try {
                    val accepted = request("cloud/favorites", json("expected_revision" to upload.first, "library" to upload.second.toJson()))
                    favoritesLock.withLock {
                        val cache = favoriteCache?.takeIf { it.owner == owner && state.value.userId == owner } ?: return
                        cache.acknowledged(accepted, upload.second); persistFavorites(cache); publishFavorites()
                    }
                } catch (error: ApiError) {
                    if (error.status != 409) throw error
                    val latest = request("cloud/favorites")
                    favoritesLock.withLock {
                        val cache = favoriteCache?.takeIf { it.owner == owner && state.value.userId == owner } ?: return
                        cache.observe(latest); persistFavorites(cache); publishFavorites()
                    }
                }
            }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            mutableState.update { it.copy(favoriteSyncMessage = if (favoriteCache?.dirty == true) "Änderungen sind auf diesem Gerät gespeichert und werden bei der nächsten Verbindung synchronisiert." else "Favoriten konnten noch nicht synchronisiert werden.") }
        } finally { favoriteSyncLock.unlock() }
    }
    private fun persistFavorites(cache: FavoriteCache) { secure.write("favorites:${hash(cache.owner)}", cache.toJson().toString()) }
    private fun publishFavorites() {
        val cache = favoriteCache ?: return
        if (!state.value.signedIn || state.value.userId != cache.owner) return
        mutableState.update { it.copy(favorites = cache.library.contacts, favoriteGroups = cache.library.groups,
            favoriteSyncMessage = if (cache.dirty) "Änderungen werden synchronisiert …" else null) }
    }

    suspend fun loadContacts() = withContext(Dispatchers.IO) {
        if (app.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            mutableState.update { it.copy(contactsPermission = false, contacts = emptyList()) }; return@withContext
        }
        val contacts = linkedMapOf<String, Pair<String, MutableList<ContactNumber>>>()
        val columns = arrayOf(ContactsContract.CommonDataKinds.Phone.CONTACT_ID, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.LABEL)
        try {
            app.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, columns, null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE LOCALIZED ASC")?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0); val name = cursor.getString(1) ?: "Unbekannt"; val number = cursor.getString(2) ?: continue
                    val label = ContactsContract.CommonDataKinds.Phone.getTypeLabel(app.resources, cursor.getInt(3), cursor.getString(4)).toString()
                    val entry = contacts.getOrPut(id) { name to mutableListOf() }
                    if (entry.second.none { it.number == number }) entry.second += ContactNumber(label, number)
                }
            }
        } catch (_: SecurityException) {
            mutableState.update { it.copy(contactsPermission = false, contacts = emptyList()) }
            return@withContext
        } catch (_: Exception) {
            mutableState.update { it.copy(message = "Die Kontakte konnten nicht geladen werden. Bitte erneut versuchen.") }
            return@withContext
        }
        mutableState.update { it.copy(contactsPermission = true, contacts = contacts.map { (id, entry) -> DeviceContact(id, entry.first, entry.second) }) }
    }

    suspend fun registerPush(token: String) {
        require(token.length in 16..4096 && token.none { it.isWhitespace() }) { "Ungültiges Android-Push-Token." }
        if (pendingPushToken != token) mutableState.update { it.copy(backgroundCallsReady = false) }
        pendingPushToken = token
        val configuration = state.value.sipConfiguration ?: return
        if (this.token.isEmpty()) return
        try {
            val response = request("cloud/push/device", json("tenant_id" to configuration.tenantId, "device_id" to deviceId, "endpoint_id" to configuration.username,
                "provider" to "fcm", "push_token" to token, "environment" to "production", "app_bundle" to "ai.fonado.android", "capability" to "fonado.cloud.push.v2", "enabled" to true))
            if (state.value.sipConfiguration == configuration && pendingPushToken == token) {
                mutableState.update { it.copy(backgroundCallsReady = response.optString("status") == "registered" && response.optBoolean("enabled")) }
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { mutableState.update { it.copy(backgroundCallsReady = false, message = "Android-Hintergrundanrufe konnten noch nicht aktiviert werden. Bitte später erneut versuchen.") } }
    }

    suspend fun handleWake(payload: Map<String, String>): Boolean {
        if (!restoreDone) withContext(Dispatchers.IO) { restoreInternal(refreshNetwork = false) }
        val configuration = state.value.sipConfiguration ?: return false
        val now = System.currentTimeMillis() / 1000
        if (payload["tenant_id"] != configuration.tenantId || payload["device_id"] != deviceId || payload["endpoint_id"] != configuration.username ||
            (payload["expires_at"]?.toLongOrNull() ?: 0) <= now || payload["call_id"].isNullOrBlank() || payload["wake_token"].isNullOrBlank()) return false
        return updateWakeState(payload.getValue("call_id"), payload.getValue("wake_token"), "status")
    }
    suspend fun updateWakeState(callId: String, wakeToken: String, action: String): Boolean {
        require(action in setOf("status", "ready", "decline") && callId.length in 1..150 && wakeToken.length in 1..128)
        return try {
            val response = request("cloud/push/wake", json("call_id" to callId, "wake_token" to wakeToken, "action" to action), authenticated = false)
            response.optString("state") in setOf("waiting", "ready") && response.optLong("expires_at") > System.currentTimeMillis() / 1000
        } catch (error: CancellationException) { throw error } catch (_: Exception) { false }
    }

    private suspend fun signOut() {
        val oldToken = token; val oldGeneration = generation.get()
        // Stop local registration and clear the screen immediately, including when the network is offline.
        clearSession(oldGeneration)
        if (oldToken.isNotEmpty()) scope.launch {
            runCatching { request("account/logout", json("device_id" to deviceId), authenticated = false, explicitToken = oldToken) }
        }
    }
    private suspend fun clearSession(expectedGeneration: Long? = null) {
        val old = synchronized(identityLock) {
            if (expectedGeneration != null && expectedGeneration != generation.get()) throw CancellationException("Account changed")
            val previous = state.value
            generation.incrementAndGet(); token = ""; remembered = null; persistSession = false; challenge = ""; availability = null; historyRevision = null; teamRevision = 0
            try { secure.remove("session") }
            finally { mutableState.value = AppState(startTab = previous.startTab, deletionReceipt = previous.deletionReceipt) }
            previous
        }
        favoritesLock.withLock { favoriteCache = null; favoritesReadOnly = false }
        if (old.userId.isNotEmpty()) {
            old.memberships.forEach { secure.remove("sip:${old.userId}:${it.id}") }
            secure.remove("selection:${old.userId}"); secure.remove("cloud:${old.userId}")
        }
    }
    private suspend fun deleteAccount(confirmation: String) {
        val pending = secure.read("deletion_pending")?.let(::JSONObject) ?: run {
            require(state.value.signedIn && confirmation.trim().equals(state.value.email, ignoreCase = true)) { "Bitte bestätige die E-Mail-Adresse deines angemeldeten Kontos." }
            json("request_id" to UUID.randomUUID().toString(), "email" to state.value.email, "owner" to state.value.userId, "token" to token).also {
                secure.write("deletion_pending", it.toString())
            }
        }
        val receipt = try { request("account/deletion", json("request_id" to pending.getString("request_id"), "confirmation" to pending.getString("email")),
            authenticated = false, explicitToken = pending.getString("token")) }
        catch (error: ApiError) {
            if (error.status == 401 && error.response?.optBoolean("deletion_not_accepted") == true && error.response?.optString("request_id") == pending.getString("request_id")) {
                secure.remove("deletion_pending")
            }
            throw error
        }
        require(receipt.getString("status") == "deletion_requested" && receipt.getString("request_id") == pending.getString("request_id") &&
            receipt.getLong("requested_at") > 0 && receipt.getLong("complete_by") >= receipt.getLong("requested_at") && receipt.getString("message").isNotEmpty()) { "Die Löschanfrage wurde noch nicht eindeutig bestätigt. Bitte erneut versuchen." }
        secure.write("deletion_receipt", receipt.toString())
        mutableState.update { it.copy(deletionReceipt = receipt.getString("message")) }
        val owner = pending.getString("owner")
        state.value.memberships.forEach { secure.remove("sip:$owner:${it.id}"); secure.remove("history:$owner:${it.id}") }
        secure.remove("cloud:$owner")
        secure.remove("favorites:${hash(owner)}"); secure.remove("selection:$owner"); secure.remove("deletion_pending")
        clearSession()
    }

    private suspend fun request(
        path: String, body: JSONObject? = null, authenticated: Boolean = true, retry: Boolean = true,
        explicitToken: String? = null, directoryScope: AddressBookScope? = null
    ): JSONObject {
        val (expectedGeneration, sentToken) = synchronized(identityLock) {
            directoryScope?.let(::checkAddressBookScope)
            generation.get() to (explicitToken ?: if (authenticated) token else "")
        }
        val expectedTenant = body?.nullableString("tenant_id")
        val request = Request.Builder().url("https://api.fonado.ai/v1/$path").header("Accept", "application/json").header("Cache-Control", "no-store")
        if (sentToken.isNotEmpty()) request.header("Authorization", "Bearer $sentToken")
        body?.let { request.post(it.toString().toRequestBody("application/json; charset=utf-8".toMediaType())) }
        val call = client.newCall(request.build())
        val (status, text) = if (directoryScope != null) awaitDirectoryResponse(call) else withContext(Dispatchers.IO) {
            call.execute().use { response -> response.code to (response.body?.string() ?: "{}") }
        }
        currentCoroutineContext().ensureActive()
        if (expectedGeneration != generation.get()) throw CancellationException("Account changed")
        if (expectedTenant != null && path.startsWith("cloud/") && expectedTenant != state.value.selectedTenantId) throw CancellationException("Company changed")
        if (directoryScope != null) synchronized(identityLock) { checkAddressBookScope(directoryScope) }
        require(text.length <= 4_000_000) { "Die Antwort vom Kontodienst ist zu groß." }
        val response = try { JSONObject(text) } catch (_: Exception) { throw ApiError(status, "Ungültige Antwort vom Kontodienst.") }
        if (status !in 200..299) {
            if (status == 401 && authenticated && explicitToken == null) {
                if (retry && remembered != null) {
                    renewDevice(expectedGeneration, sentToken)
                    return request(path, body, authenticated, retry = false, directoryScope = directoryScope)
                }
                clearSession(expectedGeneration)
            }
            throw ApiError(status, response.optString("error").takeIf { it.isNotBlank() } ?: "Kontodienst vorübergehend nicht erreichbar.", response)
        }
        if (directoryScope != null) require(response.getString("tenant_id") == directoryScope.tenantId) {
            "Die Antwort gehört zu einem anderen Adressbuch."
        }
        return response
    }

    private suspend fun awaitDirectoryResponse(call: Call): Pair<Int, String> = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                try {
                    continuation.resume(response.use { it.code to (it.body?.string() ?: "{}") })
                } catch (error: IOException) {
                    continuation.resumeWithException(error)
                }
            }
        })
    }
    private suspend fun renewDevice(expectedGeneration: Long, rejectedToken: String) = renewalLock.withLock {
        if (expectedGeneration != generation.get()) throw CancellationException("Account changed")
        if (token != rejectedToken) return
        val saved = remembered ?: error("Bitte erneut anmelden.")
        val requestId = saved.nullableString("pending_request_id") ?: UUID.randomUUID().toString().also { saved.put("pending_request_id", it) }
        synchronized(identityLock) {
            if (expectedGeneration != generation.get()) throw CancellationException("Account changed")
            secure.write("session", saved.toString())
        }
        val response = try { request("account/device/refresh", json("device_id" to deviceId, "refresh_token" to saved.getString("refresh_token"), "request_id" to requestId), authenticated = false) }
        catch (error: ApiError) { if (error.status == 401) clearSession(expectedGeneration); throw error }
        synchronized(identityLock) {
            if (expectedGeneration != generation.get()) throw CancellationException("Account changed")
            validateDeviceSession(response)
            require(response.getString("user_id") == saved.getString("user_id")) { "Die Geräteanmeldung gehört zu einem anderen Konto." }
            secure.write("session", response.toString()); remembered = response; token = response.getString("token")
        }
    }
    private fun validateDeviceSession(value: JSONObject) {
        require(value.getString("device_id") == deviceId && value.getString("token").length in 32..128 && value.getString("refresh_token").length in 32..128 &&
            value.getString("user_id").isNotBlank() && value.getString("email").isNotBlank() && value.getLong("expires_at") <= value.getLong("device_expires_at")) { "Ungültige Geräteanmeldung vom Kontodienst." }
    }
    private fun tenant(): String = state.value.selectedTenantId ?: error("Bitte zuerst eine Firma auswählen.")
    fun close() { scope.cancel(); client.dispatcher.cancelAll(); client.connectionPool.evictAll() }
    private class ApiError(val status: Int, message: String, val response: JSONObject? = null) : Exception(message)
    companion object {
        private fun json(vararg pairs: Pair<String, Any?>): JSONObject = JSONObject().apply { pairs.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) } }
        private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
        private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
        private fun JSONObject.nullableString(key: String): String? = if (isNull(key) || !has(key)) null else getString(key)
        private fun validUuid(value: String): Boolean = runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
        private fun hash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
        private fun Exception.safeMessage(): String = when (this) {
            is java.net.UnknownHostException, is java.net.ConnectException -> "Keine Verbindung zum Kontodienst. Bitte deine Internetverbindung prüfen."
            is java.net.SocketTimeoutException -> "Der Kontodienst antwortet gerade nicht. Bitte erneut versuchen."
            is org.json.JSONException -> "Die Antwort vom Kontodienst konnte nicht sicher gelesen werden."
            else -> message?.takeIf { it.isNotBlank() } ?: "Die Aktion konnte nicht abgeschlossen werden. Bitte erneut versuchen."
        }
        private fun isFavoriteAction(action: AppAction): Boolean = action is AppAction.AddFavorite || action is AppAction.SaveFavorite || action is AppAction.RemoveFavorite ||
            action is AppAction.MoveFavorite || action is AppAction.AddGroup || action is AppAction.RenameGroup || action is AppAction.DeleteGroup || action is AppAction.MoveGroup
    }
}
