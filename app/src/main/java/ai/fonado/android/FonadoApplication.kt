package ai.fonado.android

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import ai.fonado.android.data.FonadoRepository
import ai.fonado.android.model.*
import ai.fonado.android.telephony.FonadoTelephony
import ai.fonado.android.telephony.FonadoTelephony.IncomingCaller
import ai.fonado.android.telephony.TelephonyHost
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class FonadoApplication : Application(), TelephonyHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var repository: FonadoRepository
        private set
    override lateinit var telephony: FonadoTelephony
        private set
    private val network = MutableStateFlow("Netzwerk prüfen")
    private var wakePolling: Job? = null
    lateinit var state: StateFlow<AppState>
        private set

    override fun onCreate() {
        super.onCreate()
        repository = FonadoRepository(this)
        telephony = FonadoTelephony(this)
        state = combine(repository.state, telephony.state, network) { app, calls, connection ->
            app.copy(telephony = calls, networkLabel = connection)
        }.stateIn(scope, SharingStarted.Eagerly, repository.state.value)
        scope.launch {
            repository.state.map { it.sipConfiguration to it.doNotDisturb }.distinctUntilChanged().collect { (configuration, dnd) ->
                telephony.configure(configuration)
                telephony.setDoNotDisturb(dnd)
            }
        }
        scope.launch {
            repository.state.map { it.userId }.distinctUntilChanged().collect { telephony.clearSipDiagnostics() }
        }
        scope.launch {
            combine(telephony.incomingCaller, repository.state) { caller, account ->
                val flags = account.currentMembership?.addressBook
                caller?.takeIf {
                    account.signedIn && account.userId.isNotEmpty() && account.selectedTenantId == it.tenantId &&
                        flags?.enabled == true && flags.configured && flags.resolveIncoming
                }?.let { account.userId to it }
            }.distinctUntilChanged().collectLatest { match ->
                if (match != null) resolveIncomingCaller(match.first, match.second)
            }
        }
        scope.launch { repository.restore() }
        val connectivity = getSystemService(ConnectivityManager::class.java)
        fun updateNetwork() {
            val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            network.value = when {
                capabilities == null -> "Offline"
                !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> "Keine Internetverbindung"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WLAN"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobilfunk"
                else -> "Online"
            }
        }
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { scope.launch { updateNetwork() } }
            override fun onLost(network: Network) { scope.launch { updateNetwork() } }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { scope.launch { updateNetwork() } }
        })
        updateNetwork()
        if (FirebaseApp.getApps(this).isNotEmpty()) {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { onPushToken(it) }
        }
    }

    private suspend fun resolveIncomingCaller(owner: String, caller: IncomingCaller) {
        fun normalize(number: String) = runCatching { FonadoTelephony.normalizedNumber(number) }.getOrNull()
        val number = normalize(caller.number)?.takeIf { it.any(Char::isDigit) } ?: return
        val current = repository.state.value
        val localName = withContext(Dispatchers.Default) {
            current.team.firstOrNull { normalize(it.number) == number }?.name
                ?: current.favorites.firstOrNull { normalize(it.number) == number }?.name
                ?: current.contacts.firstOrNull { contact -> contact.numbers.any { normalize(it.number) == number } }?.name
        }
        val name = localName?.takeIf(String::isNotBlank) ?: try {
            withTimeoutOrNull(5_000) { repository.lookupAddressBook(owner, caller.tenantId, number) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // SIP presentation and call handling continue using the original caller identity.
        }
        val refreshed = repository.state.value
        val flags = refreshed.currentMembership?.addressBook
        if (name != null && refreshed.userId == owner && refreshed.selectedTenantId == caller.tenantId &&
            flags?.enabled == true && flags.configured && flags.resolveIncoming) {
            telephony.updateIncomingCallerName(caller, name)
        }
    }

    fun dispatch(action: AppAction) {
        when (action) {
            is AppAction.Dial, AppAction.Answer, AppAction.Decline, AppAction.EndCall,
            AppAction.ToggleMute, AppAction.ToggleHold, AppAction.ToggleSpeaker,
            is AppAction.Dtmf, is AppAction.Transfer, AppAction.CompleteTransfer,
            AppAction.CancelTransfer, is AppAction.SelectAudioRoute, is AppAction.SetSipCapture, AppAction.ClearSipMessages -> telephony.dispatch(action)
            AppAction.ClearMessage -> { telephony.dispatch(action); scope.launch { repository.dispatch(action) } }
            else -> scope.launch { repository.dispatch(action) }
        }
    }

    override fun onPushToken(token: String) { scope.launch { repository.registerPush(token) } }
    override fun onWake(payload: Map<String, String>) {
        scope.launch {
            try {
                if (repository.handleWake(payload)) {
                    telephony.configure(repository.state.value.sipConfiguration)
                    telephony.prepareIncomingWake(payload)
                    val callId = payload.getValue("call_id")
                    val wakeToken = payload.getValue("wake_token")
                    val expiresAt = payload.getValue("expires_at").toLong() * 1000
                    wakePolling?.cancel()
                    wakePolling = scope.launch {
                        while (isActive && System.currentTimeMillis() < expiresAt && telephony.isAwaitingInvite(callId)) {
                            delay(1_000)
                            if (!telephony.isAwaitingInvite(callId)) break
                            if (!repository.updateWakeState(callId, wakeToken, "status")) {
                                telephony.endWake(callId)
                                break
                            }
                        }
                        if (System.currentTimeMillis() >= expiresAt && telephony.isAwaitingInvite(callId)) telephony.endWake(callId)
                    }
                } else telephony.rejectIncomingWake()
            } catch (cancelled: CancellationException) {
                telephony.rejectIncomingWake()
                throw cancelled
            } catch (_: Exception) { telephony.rejectIncomingWake() }
        }
    }
    override fun onWakeAction(callId: String, wakeToken: String, action: String) {
        scope.launch {
            if (!repository.updateWakeState(callId, wakeToken, action)) telephony.endWake(callId)
        }
    }
}
