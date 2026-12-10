package ai.fonado.android.telephony

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.telecom.CallAudioState
import android.telecom.Connection
import android.telecom.DisconnectCause
import androidx.annotation.MainThread
import ai.fonado.android.model.ActiveCall
import ai.fonado.android.model.AppAction
import ai.fonado.android.model.AudioRoute
import ai.fonado.android.model.AudioStatistics
import ai.fonado.android.model.DiagnosticEvent
import ai.fonado.android.model.SipConfiguration
import ai.fonado.android.model.SipTrace
import ai.fonado.android.model.TelephonyState
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.linphone.core.Account
import org.linphone.core.AudioDevice
import org.linphone.core.Call
import org.linphone.core.CallStats
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.Factory
import org.linphone.core.LogCollectionState
import org.linphone.core.LogLevel
import org.linphone.core.LoggingService
import org.linphone.core.LoggingServiceListenerStub
import org.linphone.core.MediaEncryption
import org.linphone.core.Reason
import org.linphone.core.RegistrationState
import org.linphone.core.StreamType
import org.linphone.core.TransportType

/**
 * The only owner of Liblinphone and its native objects. All access is serialized on
 * the main looper, including Android Telecom callbacks and connectivity changes.
 * The SDK uses an in-memory config: SIP/TURN passwords never enter its config file.
 */
class FonadoTelephony(context: Context) {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val mutableState = MutableStateFlow(TelephonyState())
    val state: StateFlow<TelephonyState> = mutableState.asStateFlow()
    internal data class IncomingCaller(val id: String, val number: String, val tenantId: String)

    private val mutableIncomingCaller = MutableStateFlow<IncomingCaller?>(null)
    internal val incomingCaller = mutableIncomingCaller.asStateFlow()
    private var resolvedIncomingCaller: Pair<IncomingCaller, String>? = null
    private var core: Core? = null
    private var activeAccount: Account? = null
    private var configuration: SipConfiguration? = null
    private var pendingConfiguration: SipConfiguration? = null
    private var hasPendingConfiguration = false
    private val calls = linkedMapOf<String, Call>()
    private val sessions = linkedMapOf<String, ActiveCall>()
    private val connections = mutableMapOf<String, FonadoConnection>()
    private val incomingPresentationAllowed = mutableSetOf<String>()
    private val incomingDeadlines = mutableMapOf<String, Long>()
    private val nativeIds = mutableMapOf<Long, String>()
    private val outgoing = mutableMapOf<String, Outgoing>()
    private val tombstones = linkedMapOf<String, Long>()
    private var pendingWake: IncomingWake? = null
    private var wakeReady = false
    private var pendingAnswer = false
    private var pendingConsultation: String? = null
    private var outgoingId: String? = null
    private var transferPending = false
    private var endingAll = false
    private var closed = false
    private var registered = false
    private var doNotDisturb = false
    @Volatile private var sipCaptureEnabled = false
    @Volatile private var sipCaptureGeneration = 0L
    private var sipLoggingListener: LoggingServiceListenerStub? = null
    private var networkAvailable = true
    private val telecom = FonadoTelecom(this.context, this)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    private data class Outgoing(val number: String, val name: String, val consultation: Boolean)
    private class PhoneFailure(message: String) : Exception(message)

    private val iterate = object : Runnable {
        override fun run() {
            if (closed) return
            core?.iterate()
            expireWake()
            main.postDelayed(this, 20L)
        }
    }
    private val connectivityCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onMain {
            networkAvailable = true
            core?.isNetworkReachable = true
            if (configuration != null) core?.refreshRegisters()
        }
        override fun onLost(network: Network) = onMain {
            networkAvailable = connectivity?.activeNetwork != null
            core?.isNetworkReachable = networkAvailable
            if (!networkAvailable) {
                registered = false
                mutableState.value = mutableState.value.copy(registration = "Kein Netzwerk")
            }
        }
    }

    private val listener = object : CoreListenerStub() {
        override fun onAccountRegistrationStateChanged(core: Core, account: Account, state: RegistrationState, message: String) {
            if (account.nativePointer != activeAccount?.nativePointer) return
            registered = state == RegistrationState.Ok && configuration != null
            val label = when (state) {
                RegistrationState.Ok -> "Verbunden"
                RegistrationState.Progress, RegistrationState.Refreshing -> "Verbinden …"
                RegistrationState.Failed -> "Verbindung fehlgeschlagen"
                RegistrationState.Cleared -> "Nicht verbunden"
                else -> "Nicht verbunden"
            }
            mutableState.value = mutableState.value.copy(registration = label,
                error = if (state == RegistrationState.Failed) "Die Anmeldung am Telefonieserver wurde nicht bestätigt. Bitte Netzwerk und Konto prüfen." else mutableState.value.error)
            record("Verbindung", "SIP-Status: ${state.name}")
            if (registered) announceWakeReady()
        }

        override fun onCallStateChanged(core: Core, call: Call, state: Call.State, message: String) {
            handleCall(call, state)
        }

        override fun onCallStatsUpdated(core: Core, call: Call, callStats: CallStats) {
            if (callStats.type != StreamType.Audio || call.state != Call.State.StreamsRunning) return
            if (nativeIds[call.nativePointer] != sessions.keys.lastOrNull()) return
            val payload = call.currentParams?.usedAudioPayloadType
            val codec = payload?.mimeType?.takeIf { it.matches(Regex("[A-Za-z0-9_.-]{1,24}")) }.orEmpty()
            mutableState.value = mutableState.value.copy(audioStatistics = AudioStatistics(
                codec, payload?.clockRate ?: 0, finite(callStats.downloadBandwidth), finite(callStats.uploadBandwidth),
                finite(callStats.localLossRate), finite(callStats.jitterBufferSizeMs)))
        }

        override fun onTransferStateChanged(core: Core, transferred: Call, callState: Call.State) {
            val id = nativeIds[transferred.nativePointer] ?: return
            if (!transferPending || sessions.keys.firstOrNull() != id) return
            when (callState) {
                Call.State.Connected, Call.State.StreamsRunning -> {
                    transferPending = false
                    endAll()
                }
                Call.State.Error -> {
                    transferPending = false
                    fail("Die Vermittlung wurde abgelehnt. Das Gespräch bleibt verfügbar.")
                }
                else -> Unit
            }
        }

        override fun onAudioDeviceChanged(core: Core, audioDevice: AudioDevice) = updateRoutes()
        override fun onAudioDevicesListUpdated(core: Core) = updateRoutes()
    }

    init {
        onMain {
            telecom.register()
            try { connectivity?.registerDefaultNetworkCallback(connectivityCallback) }
            catch (_: Exception) { /* SDK still receives Android connectivity callbacks. */ }
            main.post(iterate)
        }
    }

    fun configure(configuration: SipConfiguration?) = onMain {
        if (configuration == null) configureSipCapture(false, clear = true)
        if (this.configuration == configuration && !hasPendingConfiguration) return@onMain
        configureSipCapture(false, clear = true)
        if (calls.isNotEmpty()) {
            if (configuration == null) {
                // Signing out always stops the calls and removes credentials.
                pendingConfiguration = null
                hasPendingConfiguration = true
                endAll()
            } else {
                pendingConfiguration = configuration
                hasPendingConfiguration = true
                fail("Die neue Telefoniekonfiguration wird nach dem Gespräch übernommen.")
            }
            return@onMain
        }
        guarded { applyConfiguration(configuration) }
    }

    fun dispatch(action: AppAction) = onMain {
        guarded {
            when (action) {
                is AppAction.Dial -> dial(action.number, action.name, false)
                AppAction.Answer -> answer()
                AppAction.Decline -> endAll(declined = true)
                AppAction.EndCall -> endAll()
                AppAction.ToggleMute -> setMuted(!(controlledSession()?.muted ?: false))
                AppAction.ToggleHold -> {
                    checkPhone(!transferPending && pendingConsultation == null && calls.size == 1, "Halten ist während einer Rückfrage nicht verfügbar.")
                    val call = controlledCall() ?: throw PhoneFailure("Kein Gespräch verfügbar.")
                    if (call.state == Call.State.Paused) checkResult(call.resume(), "Das Gespräch konnte nicht fortgesetzt werden.")
                    else checkResult(call.pause(), "Das Gespräch konnte nicht gehalten werden.")
                }
                AppAction.ToggleSpeaker -> selectDefaultRoute(!mutableState.value.speaker)
                is AppAction.SelectAudioRoute -> selectAudioRoute(action.id)
                is AppAction.Dtmf -> if (action.digit in "0123456789*#") {
                    checkResult(controlledCall()?.sendDtmf(action.digit) ?: -1, "Der Tastenton konnte nicht gesendet werden.")
                }
                is AppAction.Transfer -> if (action.attended) beginConsultation(action.number) else transferDirect(action.number)
                AppAction.CompleteTransfer -> completeTransfer()
                AppAction.CancelTransfer -> cancelConsultation()
                is AppAction.SetSipCapture -> configureSipCapture(action.enabled)
                AppAction.ClearSipMessages -> configureSipCapture(sipCaptureEnabled, clear = true)
                AppAction.ClearMessage -> mutableState.value = mutableState.value.copy(error = null)
                else -> Unit
            }
        }
    }

    /** Call only after the repository checked tenant, device, endpoint and session. */
    fun prepareIncomingWake(payload: Map<String, String>) = onMain {
        guarded {
            val wake = IncomingWake.parse(payload) ?: throw PhoneFailure("Ungültige Anrufbenachrichtigung.")
            if (doNotDisturb) {
                host()?.onWakeAction(wake.callId, wake.wakeToken, "decline")
                FonadoCallService.clearWake(context)
                return@guarded
            }
            val config = configuration ?: throw PhoneFailure("Bitte zuerst bei Fonado anmelden.")
            checkPhone(wake.tenantId == config.tenantId && wake.deviceId == config.deviceId, "Der Anruf gehört nicht zu diesem Konto.")
            if (pendingWake?.callId == wake.callId) return@guarded
            if (calls.isNotEmpty() || pendingWake != null || tombstones[wake.callId]?.let { it > now() } == true) {
                host()?.onWakeAction(wake.callId, wake.wakeToken, "decline")
                return@guarded
            }
            pendingWake = wake
            wakeReady = false
            pendingAnswer = false
            sessions[wake.callId] = ActiveCall(wake.callId, wake.callerNumber.ifEmpty { "Unbekannter Anrufer" }, wake.callerNumber,
                true, "Eingehender Anruf", tenantId = wake.tenantId)
            incomingDeadlines[wake.callId] = wake.expiresAt
            publish()
            telecom.incoming(wake.callId, wake.callerNumber, sessions.getValue(wake.callId).name)
            if (pendingWake?.callId != wake.callId) return@guarded
            // A previous successful REGISTER may refer to a dead background
            // connection. Only the new SDK Ok callback may release the PBX INVITE.
            registered = false
            mutableState.value = mutableState.value.copy(registration = "Verbinden …")
            record("Verbindung", "Hintergrundanruf: frische SIP-Registrierung wird bestätigt.")
            core?.isNetworkReachable = networkAvailable
            core?.refreshRegisters()
        }
    }

    /** Stop status polling once SIP owns cancellation, or setup has ended. */
    @MainThread
    fun isAwaitingInvite(callId: String): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Wake status is confined to the main looper" }
        return pendingWake?.callId == callId && calls[callId] == null
    }

    fun endWake(callId: String) = onMain {
        if (pendingWake?.callId == callId) {
            val call = calls[callId]
            if (call != null && call.state !in terminalStates) call.terminate()
            finishSession(callId, DisconnectCause.REMOTE, notifyWake = false)
        }
    }

    fun refreshRegistration() = onMain { if (configuration != null) core?.refreshRegisters() }

    fun rejectIncomingWake() = onMain { FonadoCallService.clearWake(context) }

    fun clearSipDiagnostics() = onMain { configureSipCapture(false, clear = true) }

    fun setDoNotDisturb(enabled: Boolean) = onMain {
        if (doNotDisturb == enabled) return@onMain
        doNotDisturb = enabled
        record("Erreichbarkeit", if (enabled) "Nicht stören eingeschaltet." else "Nicht stören ausgeschaltet.")
        if (enabled && sessions.values.any { it.incoming && it.connectedAt == 0L }) endAll(true)
    }

    fun close() = onMain {
        if (closed) return@onMain
        configureSipCapture(false, clear = true)
        closed = true
        main.removeCallbacksAndMessages(null)
        try { connectivity?.unregisterNetworkCallback(connectivityCallback) } catch (_: Exception) { }
        pendingWake?.let { host()?.onWakeAction(it.callId, it.wakeToken, "decline") }
        calls.values.toList().forEach { runCatching { it.terminate() } }
        calls.clear(); sessions.clear(); nativeIds.clear(); outgoing.clear()
        incomingPresentationAllowed.clear(); incomingDeadlines.clear()
        connections.values.toList().forEach { it.finish(DisconnectCause.LOCAL) }
        connections.clear()
        core?.let {
            it.removeListener(listener)
            it.clearAccounts()
            it.clearAllAuthInfo()
            it.stop()
        }
        core = null; activeAccount = null; configuration = null; pendingConfiguration = null
        mutableIncomingCaller.value = null
        resolvedIncomingCaller = null
        mutableState.value = TelephonyState()
        FonadoCallService.stop(context)
    }

    internal fun createIncomingConnection(id: String): Connection {
        if (sessions[id]?.incoming != true || connections.containsKey(id)) {
            return Connection.createFailedConnection(DisconnectCause(DisconnectCause.CANCELED))
        }
        return makeConnection(id, true)
    }

    internal fun updateIncomingCallerName(caller: IncomingCaller, resolvedName: String) = onMain {
        val session = sessions[caller.id] ?: return@onMain
        if (caller != incomingCaller.value || !session.incoming || session.number != caller.number ||
            caller.tenantId != configuration?.tenantId || caller.tenantId != session.tenantId) return@onMain
        val name = clean(resolvedName, 128).trim()
        if (name.isEmpty()) return@onMain
        resolvedIncomingCaller = caller to name
        if (session.name != name) {
            sessions[caller.id] = session.copy(name = name)
            connections[caller.id]?.updateIdentity(session.number, name)
            publish()
        }
    }

    internal fun createOutgoingConnection(id: String): Connection {
        if (outgoing[id] == null || connections.containsKey(id)) {
            return Connection.createFailedConnection(DisconnectCause(DisconnectCause.CANCELED))
        }
        val connection = makeConnection(id, false)
        // Defer so Telecom owns the returned Connection before state changes arrive.
        main.post { guarded { invite(id) } }
        return connection
    }

    internal fun createSystemOutgoingConnection(rawNumber: String): Connection {
        return try {
            checkPhone(Looper.myLooper() == Looper.getMainLooper(), "Der Systemanruf konnte nicht zugeordnet werden.")
            val number = normalizedNumber(rawNumber)
            checkPhone(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
                "Für einen Rückruf bitte Fonado öffnen und den Mikrofonzugriff erlauben.")
            checkPhone(configuration != null && registered,
                "Für einen Rückruf bitte Fonado öffnen und die Telefonieverbindung abwarten.")
            checkPhone(calls.isEmpty() && sessions.isEmpty() && outgoing.isEmpty(), "Bitte zuerst das bestehende Gespräch beenden.")
            val id = UUID.randomUUID().toString()
            outgoing[id] = Outgoing(number, number, false)
            createOutgoingConnection(id)
        } catch (error: PhoneFailure) {
            fail(error.message ?: "Rückruf derzeit nicht verfügbar.")
            Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR))
        } catch (_: Exception) {
            fail("Der Rückruf aus der System-Anrufliste konnte nicht gestartet werden.")
            Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR))
        }
    }

    private fun makeConnection(id: String, incoming: Boolean): FonadoConnection {
        val session = sessions[id]
        val request = outgoing[id]
        val connection = FonadoConnection(this, id, session?.number ?: request?.number.orEmpty(), session?.name ?: request?.name.orEmpty())
        connections[id] = connection
        if (incoming) connection.setRinging() else connection.setDialing()
        return connection
    }

    internal fun connectionFailed(id: String, incoming: Boolean) = onMain {
        if (incoming) {
            calls[id]?.decline(Reason.Busy)
            finishSession(id, DisconnectCause.BUSY)
        } else {
            outgoing.remove(id)
            fail("Android hat den Anruf derzeit nicht zugelassen. Bitte zuerst andere Gespräche beenden.")
            if (pendingConsultation != null || sessions.size == 1) resumeOriginal()
        }
    }

    internal fun connectionAction(id: String, action: AppAction) = onMain {
        if (id !in sessions && id !in outgoing) return@onMain
        guarded {
            when (action) {
                AppAction.Answer -> if (sessions[id]?.incoming == true) answer()
                AppAction.EndCall, AppAction.Decline -> {
                    if (sessions.keys.firstOrNull() == id) endAll(action == AppAction.Decline)
                    else { calls[id]?.terminate(); outgoing.remove(id) }
                }
                AppAction.ToggleHold -> calls[id]?.let { call ->
                    if (call.state == Call.State.Paused) checkResult(call.resume(), "Fortsetzen fehlgeschlagen.")
                    else checkResult(call.pause(), "Halten fehlgeschlagen.")
                }
                is AppAction.Dtmf -> if (action.digit in "0123456789*#") calls[id]?.sendDtmf(action.digit)
                else -> Unit
            }
        }
    }

    internal fun systemAudioChanged(id: String, audio: CallAudioState) = onMain {
        if (id !in sessions) return@onMain
        guarded {
            setMuted(audio.isMuted)
            val desired = when (audio.route) {
                CallAudioState.ROUTE_SPEAKER -> AudioDevice.Type.Speaker
                CallAudioState.ROUTE_BLUETOOTH -> AudioDevice.Type.Bluetooth
                CallAudioState.ROUTE_WIRED_HEADSET -> AudioDevice.Type.Headset
                else -> AudioDevice.Type.Earpiece
            }
            core?.extendedAudioDevices?.firstOrNull { it.type == desired && it.hasCapability(AudioDevice.Capabilities.CapabilityPlay) }?.let(::applySdkRoute)
            updateRoutes()
        }
    }

    internal fun systemAudioAvailable(id: String) = onMain {
        if (id !in sessions) return@onMain
        incomingPresentationAllowed += id
        publish()
    }

    internal fun systemHold(id: String, held: Boolean) = onMain {
        guarded {
            val call = calls[id] ?: return@guarded
            if (held && call.state != Call.State.Paused && call.state != Call.State.Pausing) {
                checkResult(call.pause(), "Das Gespräch konnte nicht gehalten werden.")
            } else if (!held && call.state == Call.State.Paused) {
                checkResult(call.resume(), "Das Gespräch konnte nicht fortgesetzt werden.")
            }
        }
    }

    internal fun silenceIncoming() = onMain { FonadoCallService.silence(context) }

    internal fun notificationAction(id: String, action: AppAction) = onMain {
        if (id !in sessions && id !in outgoing) return@onMain
        if (action == AppAction.EndCall || action == AppAction.Decline) endAll(action == AppAction.Decline)
        else connectionAction(id, action)
    }

    internal fun foregroundFailed() = onMain {
        fail("Android hat den Hintergrunddienst für das Gespräch nicht zugelassen. Bitte Fonado öffnen und den Anruf erneut starten.")
        if (sessions.isNotEmpty()) endAll(true)
    }

    private fun ensureCore(): Core {
        core?.let { return it }
        val factory = Factory.instance()
        factory.enableLogcatLogs(false)
        factory.loggingService.setLogLevel(LogLevel.Fatal)
        val config = factory.createConfigFromString("[sip]\nstore_auth_info=0\n[storage]\nuri=null\ncall_logs_db_uri=null\n[rtp]\njitter_buffer_max_size=200\n[audio]\nandroid_disable_audio_focus_requests=1\n")
        val value = factory.createCoreWithConfig(config, context)
        value.isAutoIterateEnabled = false
        value.isPushNotificationEnabled = false
        value.isVideoCaptureEnabled = false
        value.isVideoDisplayEnabled = false
        value.maxCalls = 2
        value.setUserAgent("Fonado", "0.1.0")
        value.enableLogCollection(LogCollectionState.Disabled)
        value.isAudioAdaptiveJittcompEnabled = true
        value.audioJittcomp = 60
        value.isAdaptiveRateControlEnabled = true
        value.adaptiveRateAlgorithm = "advanced"
        value.uploadBandwidth = 0
        value.downloadBandwidth = 0
        value.uploadPtime = 0
        value.downloadPtime = 20
        value.isAgcEnabled = false
        value.isEchoLimiterEnabled = false
        value.isNoiseSuppressionEnabled = false
        value.isEchoCancellationEnabled = true
        value.micGainDb = 0f
        value.playbackGainDb = 0f
        value.isNativeRingingEnabled = false
        value.ring = null
        value.isMediaEncryptionMandatory = true
        checkResult(value.setMediaEncryption(MediaEncryption.SRTP), "Die Telefonie-Engine unterstützt kein SRTP.")
        value.verifyServerCertificates(true)
        value.verifyServerCn(true)
        // SDK constructor copies its version-pinned trust bundle into filesDir.
        val ca = File(context.filesDir, "share/linphone/rootca.pem")
        val source = "org.linphone.core/share/linphone/rootca.pem"
        if (!ca.isFile || !ca.readText().contains("-----BEGIN CERTIFICATE-----")) {
            ca.parentFile?.mkdirs()
            context.assets.open(source).use { input -> ca.outputStream().use(input::copyTo) }
        }
        checkPhone(ca.isFile && ca.readText().contains("-----BEGIN CERTIFICATE-----"), "Der TLS-Zertifikatsspeicher fehlt. Bitte Fonado neu installieren.")
        value.rootCa = ca.absolutePath
        value.audioPayloadTypes.forEach { payload ->
            val mime = payload.mimeType.lowercase()
            // Same voice codec family as iOS; video and chat are never enabled.
            val enabled = mime in setOf("opus", "pcma", "pcmu", "g722", "telephone-event")
            checkResult(payload.enable(enabled), "Audio-Codecs konnten nicht eingestellt werden.")
            if (mime == "opus") payload.recvFmtp = "useinbandfec=1;stereo=0;sprop-stereo=0;usedtx=0;maxaveragebitrate=40000"
        }
        value.useRfc2833ForDtmf = true
        value.useInfoForDtmf = false
        value.addListener(listener)
        checkResult(value.start(), "Die Telefonie-Engine konnte nicht gestartet werden.")
        value.isNetworkReachable = networkAvailable
        core = value
        record("Sicherheit", "Liblinphone 5.5.23: TLS-Zertifikate und Servernamen werden geprüft; SRTP ist Pflicht.")
        updateRoutes()
        return value
    }

    private fun applyConfiguration(newConfiguration: SipConfiguration?) {
        // A trace never survives an account/device configuration change.
        configureSipCapture(false, clear = true)
        val value = if (newConfiguration != null) ensureCore() else core
        activeAccount = null
        registered = false
        value?.clearAccounts()
        value?.clearAllAuthInfo()
        configuration = null
        mutableState.value = mutableState.value.copy(registration = "Nicht verbunden", error = null)
        if (newConfiguration == null) {
            pendingWake?.let { finishSession(it.callId, DisconnectCause.LOCAL) }
            return
        }
        val c = newConfiguration
        checkPhone(c.port == 5061 && c.server == c.domain && c.password.isNotEmpty(), "Unsichere oder unvollständige Telefoniekonfiguration.")
        checkPhone(c.server.matches(Regex("[A-Za-z0-9.-]{1,253}")) && c.username.matches(Regex("[A-Za-z0-9_.+-]{1,128}")), "Ungültige Telefonieadresse.")
        checkPhone(!c.forceTurn || (c.iceEnabled && c.turnEnabled), "Erzwungenes TURN benötigt ICE und TURN.")
        checkPhone(!c.turnEnabled || c.iceEnabled, "TURN benötigt eine aktivierte ICE-Verbindung.")
        checkPhone(!c.turnEnabled || c.turnTransport.uppercase() in setOf("UDP", "TCP", "TLS"), "Unbekannter TURN-Transport.")
        checkPhone(!c.turnEnabled || (c.turnServer.isNotBlank() && c.turnUsername.isNotBlank() && c.turnPassword.isNotEmpty()), "TURN-Zugangsdaten fehlen.")
        val engine = value ?: throw PhoneFailure("Telefonie-Engine fehlt.")
        val factory = Factory.instance()
        engine.isForcedIceRelayEnabled = c.forceTurn
        val nat = engine.createNatPolicy()
        nat.isIceEnabled = c.iceEnabled
        nat.isStunEnabled = c.iceEnabled && !c.turnEnabled
        nat.isTurnEnabled = c.iceEnabled && c.turnEnabled
        nat.stunServer = if (c.turnEnabled) "${c.turnServer}:${c.turnPort}" else if (c.stunServer.isNotBlank()) "${c.stunServer}:${c.stunPort}" else null
        nat.stunServerUsername = if (c.turnEnabled) c.turnUsername else null
        nat.isUdpTurnTransportEnabled = c.turnEnabled && c.turnTransport.equals("UDP", true)
        nat.isTcpTurnTransportEnabled = c.turnEnabled && c.turnTransport.equals("TCP", true)
        nat.isTlsTurnTransportEnabled = c.turnEnabled && c.turnTransport.equals("TLS", true)
        val identity = factory.createAddress("sip:${c.username}@${c.domain}") ?: throw PhoneFailure("Ungültige SIP-Identität.")
        val server = factory.createAddress("sip:${c.server}:${c.port}") ?: throw PhoneFailure("Ungültiger SIP-Server.")
        checkResult(server.setTransport(TransportType.Tls), "TLS-Transport konnte nicht eingerichtet werden.")
        val params = engine.createAccountParams()
        checkResult(params.setIdentityAddress(identity), "SIP-Identität konnte nicht übernommen werden.")
        checkResult(params.setServerAddress(server), "SIP-Server konnte nicht übernommen werden.")
        checkResult(params.setRoutesAddresses(arrayOf(server)), "SIP-Route konnte nicht übernommen werden.")
        params.natPolicy = nat
        params.isRegisterEnabled = true
        params.expires = 600
        params.pushNotificationAllowed = false
        params.remotePushNotificationAllowed = false
        engine.addAuthInfo(factory.createAuthInfo(c.username, c.authenticationName.ifBlank { c.username }, c.password, null, null, c.domain))
        if (c.turnEnabled) engine.addAuthInfo(factory.createAuthInfo(c.turnUsername, null, c.turnPassword, null, null, c.turnServer))
        val account = engine.createAccount(params)
        configuration = c
        activeAccount = account
        mutableState.value = mutableState.value.copy(registration = "Verbinden …")
        if (engine.addAccount(account) != 0) {
            activeAccount = null; configuration = null
            engine.clearAllAuthInfo()
            throw PhoneFailure("Das Telefoniekonto konnte nicht registriert werden.")
        }
        engine.defaultAccount = account
    }

    private fun dial(raw: String, name: String, consultation: Boolean) {
        val number = normalizedNumber(raw)
        checkPhone(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED, "Bitte den Mikrofonzugriff für Fonado erlauben.")
        checkPhone(registered && configuration != null, "Bitte warten, bis Fonado mit dem Telefonieserver verbunden ist.")
        checkPhone(outgoing.isEmpty(), "Ein Anruf wird bereits aufgebaut.")
        checkPhone(calls.isEmpty() || (consultation && calls.size == 1 && calls.values.first().state == Call.State.Paused), "Bitte zuerst das bestehende Gespräch halten.")
        val id = UUID.randomUUID().toString()
        outgoing[id] = Outgoing(number, name.ifBlank { number }, consultation)
        telecom.outgoing(id, number)
        main.postDelayed({
            if (outgoing.remove(id) != null) {
                connections.remove(id)?.finish(DisconnectCause.ERROR)
                fail("Android hat den Anrufaufbau nicht bestätigt. Bitte erneut versuchen.")
                guarded { resumeOriginal() }
            }
        }, 15_000L)
    }

    private fun invite(id: String) {
        val request = outgoing[id] ?: return
        val engine = core ?: throw PhoneFailure("Die Telefonie-Engine ist nicht bereit.")
        val config = configuration ?: throw PhoneFailure("Telefoniekonto fehlt.")
        val address = Factory.instance().createAddress("sip:${config.username}@${config.domain}") ?: throw PhoneFailure("Ungültige SIP-Identität.")
        checkResult(address.setUsername(request.number), "Ungültige Zielrufnummer.")
        val params = engine.createCallParams(null) ?: throw PhoneFailure("Anrufparameter konnten nicht angelegt werden.")
        params.isAudioEnabled = true
        params.isVideoEnabled = false
        params.mediaEncryption = MediaEncryption.SRTP
        engine.isMicEnabled = true
        sessions[id] = ActiveCall(id, request.name, request.number, false, "Anrufen …")
        outgoingId = id
        try {
            val call = engine.inviteAddressWithParams(address, params) ?: throw PhoneFailure("Der Anruf konnte nicht aufgebaut werden.")
            if (call.state !in terminalStates) {
                nativeIds[call.nativePointer] = id
                calls[id] = call
            }
        } catch (error: Exception) {
            finishSession(id, DisconnectCause.ERROR)
            throw error
        } finally {
            outgoingId = null
            outgoing.remove(id)
        }
        publish()
    }

    private fun handleCall(call: Call, callState: Call.State) {
        var id = nativeIds[call.nativePointer]
        if (id == null && callState in setOf(Call.State.IncomingReceived, Call.State.IncomingEarlyMedia)) {
            if (doNotDisturb) { call.decline(Reason.DoNotDisturb); return }
            val signal = call.remoteParams?.getCustomHeader("X-Fonoo-Call-ID")?.takeIf { it.matches(Regex("[0-9a-f]{32}")) }
                ?: call.callLog?.callId.orEmpty()
            val wake = pendingWake
            if (calls.isNotEmpty() || (wake != null && signal != wake.callId) || tombstones[signal]?.let { it > now() } == true) {
                call.decline(Reason.Busy)
                return
            }
            id = wake?.callId ?: UUID.randomUUID().toString()
            nativeIds[call.nativePointer] = id
            calls[id] = call
            val number = clean(call.remoteAddress.username.orEmpty(), 64)
            val tenantId = wake?.tenantId ?: configuration?.tenantId
            val name = resolvedIncomingCaller?.takeIf { it.first == IncomingCaller(id, number, tenantId.orEmpty()) }?.second
                ?: clean(call.remoteAddress.displayName.orEmpty(), 128).ifBlank { number.ifBlank { "Unbekannter Anrufer" } }
            sessions[id] = ActiveCall(id, name, number, true, "Eingehender Anruf", tenantId = tenantId)
            incomingDeadlines[id] = wake?.expiresAt ?: (now() + 60)
            if (wake == null) telecom.incoming(id, number, name)
            else connections[id]?.updateIdentity(number, name)
        } else if (id == null && outgoingId != null) {
            id = outgoingId
            nativeIds[call.nativePointer] = id!!
            calls[id] = call
        }
        id ?: return
        val old = sessions[id] ?: return
        record("Gespräch", "Anrufstatus: ${callState.name}")
        when (callState) {
            Call.State.IncomingReceived, Call.State.IncomingEarlyMedia -> {
                sessions[id] = old.copy(status = "Eingehender Anruf")
                if (pendingAnswer) guarded { answer() }
            }
            Call.State.OutgoingInit, Call.State.OutgoingProgress -> sessions[id] = old.copy(status = "Anrufen …")
            Call.State.OutgoingRinging, Call.State.OutgoingEarlyMedia -> sessions[id] = old.copy(status = "Es klingelt …")
            Call.State.Connected, Call.State.StreamsRunning -> {
                sessions[id] = old.copy(status = "Verbunden", held = false,
                    connectedAt = old.connectedAt.takeIf { it > 0 } ?: System.currentTimeMillis())
                connections[id]?.setActive()
            }
            Call.State.Pausing -> sessions[id] = old.copy(status = "Wird gehalten …")
            Call.State.Paused -> {
                sessions[id] = old.copy(status = "Gehalten", held = true)
                connections[id]?.setOnHold()
                pendingConsultation?.let { number ->
                    pendingConsultation = null
                    guarded { dial(number, number, true) }
                }
            }
            Call.State.PausedByRemote -> sessions[id] = old.copy(status = "Gegenstelle hält")
            Call.State.Resuming -> sessions[id] = old.copy(status = "Fortsetzen …")
            Call.State.Error, Call.State.End, Call.State.Released -> {
                val wasOriginal = sessions.keys.firstOrNull() == id
                finishSession(id, if (callState == Call.State.Error) DisconnectCause.ERROR else DisconnectCause.REMOTE)
                if (callState == Call.State.Error) fail("Der Anruf wurde nicht erfolgreich aufgebaut oder die Verbindung ist abgebrochen.")
                if (!endingAll && !transferPending && !wasOriginal) guarded { resumeOriginal() }
                if (calls.isEmpty()) {
                    endingAll = false
                    transferPending = false
                    if (hasPendingConfiguration) {
                        hasPendingConfiguration = false
                        val pending = pendingConfiguration
                        pendingConfiguration = null
                        guarded { applyConfiguration(pending) }
                    }
                }
                return
            }
            else -> Unit
        }
        publish()
    }

    private fun answer() {
        checkPhone(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED, "Zum Annehmen bitte Fonado öffnen und Mikrofonzugriff erlauben.")
        val session = sessions.values.firstOrNull { it.incoming } ?: throw PhoneFailure("Der Anruf ist nicht mehr verfügbar.")
        val call = calls[session.id]
        if (call == null && pendingWake?.callId == session.id) {
            pendingAnswer = true
            sessions[session.id] = session.copy(status = "Anruf wird verbunden …")
            publish()
            return
        }
        checkPhone(call != null && call.state in setOf(Call.State.IncomingReceived, Call.State.IncomingEarlyMedia), "Der Anruf ist nicht mehr verfügbar.")
        val engine = core ?: throw PhoneFailure("Telefonie-Engine fehlt.")
        val params = engine.createCallParams(call) ?: throw PhoneFailure("Anrufparameter konnten nicht angelegt werden.")
        params.isAudioEnabled = true
        params.isVideoEnabled = false
        params.mediaEncryption = MediaEncryption.SRTP
        engine.isMicEnabled = true
        pendingAnswer = false
        checkResult(call!!.acceptWithParams(params), "Der Anruf konnte nicht angenommen werden.")
    }

    private fun setMuted(muted: Boolean) {
        if (calls.isEmpty()) return
        core?.isMicEnabled = !muted
        controlledSession()?.let { sessions[it.id] = it.copy(muted = muted) }
        publish()
    }

    private fun beginConsultation(raw: String) {
        checkPhone(!transferPending && pendingConsultation == null && calls.size == 1 && outgoing.isEmpty(), "Eine Rückfrage ist gerade nicht möglich.")
        val original = calls.values.first()
        checkPhone(original.state in setOf(Call.State.StreamsRunning, Call.State.Connected, Call.State.Paused), "Das Gespräch ist noch nicht verbunden.")
        val target = normalizedNumber(raw)
        if (original.state == Call.State.Paused) dial(target, target, true)
        else {
            pendingConsultation = target
            if (original.pause() != 0) {
                pendingConsultation = null
                throw PhoneFailure("Das Gespräch konnte für die Rückfrage nicht gehalten werden.")
            }
            main.postDelayed({
                if (pendingConsultation != null) fail("Halten wurde noch nicht bestätigt. Du kannst die Rückfrage abbrechen.")
            }, 10_000L)
        }
    }

    private fun transferDirect(raw: String) {
        checkPhone(!transferPending && calls.size == 1, "Eine Vermittlung ist gerade nicht möglich.")
        val call = calls.values.first()
        checkPhone(call.state in setOf(Call.State.StreamsRunning, Call.State.Connected, Call.State.Paused), "Das Gespräch ist noch nicht verbunden.")
        val config = configuration ?: throw PhoneFailure("Telefoniekonto fehlt.")
        val target = Factory.instance().createAddress("sip:${config.username}@${config.domain}") ?: throw PhoneFailure("Ungültige SIP-Identität.")
        checkResult(target.setUsername(normalizedNumber(raw)), "Ungültige Zielrufnummer.")
        transferPending = true
        if (call.transferTo(target) != 0) {
            transferPending = false
            throw PhoneFailure("Die Vermittlung konnte nicht gestartet werden.")
        }
        watchTransfer()
    }

    private fun completeTransfer() {
        checkPhone(!transferPending && calls.size == 2, "Keine vollständige Rückfrage verfügbar.")
        val original = calls.values.first()
        val consultation = calls.values.last()
        checkPhone(original.state == Call.State.Paused && consultation.state == Call.State.StreamsRunning, "Bitte warten, bis die Rückfrage verbunden ist.")
        transferPending = true
        if (original.transferToAnother(consultation) != 0) {
            transferPending = false
            throw PhoneFailure("Die Rückfragevermittlung konnte nicht gestartet werden.")
        }
        watchTransfer()
    }

    private fun watchTransfer() {
        main.postDelayed({
            if (transferPending) fail("Die Anlage hat die Vermittlung noch nicht bestätigt. Du kannst die Gespräche beenden.")
        }, 25_000L)
    }

    private fun cancelConsultation() {
        checkPhone(!transferPending, "Bitte die Bestätigung der Vermittlung abwarten.")
        pendingConsultation = null
        val consultation = calls.entries.drop(1).firstOrNull()
        if (consultation != null) checkResult(consultation.value.terminate(), "Die Rückfrage konnte nicht beendet werden.")
        else resumeOriginal()
    }

    private fun resumeOriginal() {
        if (endingAll || transferPending) return
        val original = calls.values.firstOrNull() ?: return
        if (original.state == Call.State.Paused) {
            core?.isMicEnabled = !(sessions.values.firstOrNull()?.muted ?: false)
            checkResult(original.resume(), "Das ursprüngliche Gespräch konnte nicht fortgesetzt werden.")
        }
    }

    private fun endAll(declined: Boolean = false) {
        endingAll = true
        pendingAnswer = false
        pendingConsultation = null
        outgoing.keys.toList().forEach { id ->
            outgoing.remove(id)
            if (id !in calls) finishSession(id, DisconnectCause.CANCELED)
        }
        pendingWake?.let { wake ->
            host()?.onWakeAction(wake.callId, wake.wakeToken, "decline")
            if (wake.callId !in calls) finishSession(wake.callId, if (declined) DisconnectCause.REJECTED else DisconnectCause.LOCAL, false)
        }
        calls.values.toList().reversed().forEach { call ->
            if (call.state in setOf(Call.State.IncomingReceived, Call.State.IncomingEarlyMedia)) call.decline(Reason.Declined)
            else if (call.state !in terminalStates) call.terminate()
        }
        if (calls.isEmpty()) endingAll = false
        publish()
    }

    private fun finishSession(id: String, cause: Int, notifyWake: Boolean = true) {
        val removed = calls.remove(id)
        removed?.let { nativeIds.remove(it.nativePointer) }
        sessions.remove(id)
        incomingPresentationAllowed.remove(id)
        incomingDeadlines.remove(id)
        outgoing.remove(id)
        connections.remove(id)?.finish(cause)
        pendingWake?.takeIf { it.callId == id }?.let { wake ->
            if (notifyWake) host()?.onWakeAction(wake.callId, wake.wakeToken, "decline")
            pendingWake = null
            wakeReady = false
            pendingAnswer = false
            tombstones[wake.callId] = now() + 600
        }
        publish()
    }

    private fun announceWakeReady() {
        val wake = pendingWake ?: return
        if (!registered || wakeReady || wake.expiresAt <= now()) return
        wakeReady = true
        host()?.onWakeAction(wake.callId, wake.wakeToken, "ready")
    }

    private fun expireWake() {
        val expired = tombstones.filterValues { it <= now() }.keys
        expired.forEach(tombstones::remove)
        while (tombstones.size > 128) tombstones.remove(tombstones.keys.first())
        incomingDeadlines.filter { (id, deadline) -> deadline <= now() && sessions[id]?.connectedAt == 0L }
            .keys.toList().forEach { id ->
                calls[id]?.terminate()
                finishSession(id, DisconnectCause.MISSED)
            }
        val wake = pendingWake ?: return
        // The wake expiry limits setup, never an already connected conversation.
        if (wake.expiresAt <= now() && sessions[wake.callId]?.connectedAt == 0L) {
            calls[wake.callId]?.terminate()
            finishSession(wake.callId, DisconnectCause.MISSED)
        }
    }

    private fun selectDefaultRoute(speaker: Boolean) {
        val type = if (speaker) AudioDevice.Type.Speaker else AudioDevice.Type.Earpiece
        val device = core?.extendedAudioDevices?.firstOrNull { it.type == type && it.hasCapability(AudioDevice.Capabilities.CapabilityPlay) }
            ?: throw PhoneFailure("Dieses Audiogerät ist nicht verfügbar.")
        selectAudioRoute(device.id)
    }

    private fun selectAudioRoute(id: String) {
        val device = core?.extendedAudioDevices?.firstOrNull { it.id == id && it.hasCapability(AudioDevice.Capabilities.CapabilityPlay) }
            ?: throw PhoneFailure("Das Audiogerät ist nicht mehr verbunden.")
        val route = when (device.type) {
            AudioDevice.Type.Speaker -> CallAudioState.ROUTE_SPEAKER
            AudioDevice.Type.Bluetooth, AudioDevice.Type.BluetoothA2DP -> CallAudioState.ROUTE_BLUETOOTH
            AudioDevice.Type.Headset, AudioDevice.Type.Headphones -> CallAudioState.ROUTE_WIRED_HEADSET
            else -> CallAudioState.ROUTE_EARPIECE
        }
        connections.values.lastOrNull()?.setAudioRoute(route)
        applySdkRoute(device)
        updateRoutes()
    }

    private fun applySdkRoute(device: AudioDevice) {
        val engine = core ?: return
        engine.outputAudioDevice = device
        engine.defaultOutputAudioDevice = device
        val input = engine.extendedAudioDevices.firstOrNull {
            it.hasCapability(AudioDevice.Capabilities.CapabilityRecord) &&
                (it.id == device.id || it.type == device.type)
        }
        if (input != null) {
            engine.inputAudioDevice = input
            engine.defaultInputAudioDevice = input
        }
    }

    private fun updateRoutes() {
        val engine = core ?: return
        val selected = engine.outputAudioDevice?.id
        val routes = engine.extendedAudioDevices
            .filter { it.hasCapability(AudioDevice.Capabilities.CapabilityPlay) }
            .filter { it.type != AudioDevice.Type.BluetoothA2DP }
            .distinctBy { it.id }
            .map { AudioRoute(it.id, when (it.type) {
                AudioDevice.Type.Earpiece -> "Telefon"
                AudioDevice.Type.Speaker -> "Lautsprecher"
                AudioDevice.Type.Headset, AudioDevice.Type.Headphones -> "Kabel-Headset"
                else -> clean(it.deviceName, 100)
            }, it.id == selected) }
        mutableState.value = mutableState.value.copy(audioRoutes = routes, speaker = engine.outputAudioDevice?.type == AudioDevice.Type.Speaker)
    }

    private fun publish() {
        val tenantId = configuration?.tenantId.orEmpty()
        val caller = sessions.values.firstOrNull { it.incoming && it.number.isNotBlank() && it.tenantId == tenantId }
            ?.let { IncomingCaller(it.id, it.number, tenantId) }
        if (resolvedIncomingCaller?.first != caller) resolvedIncomingCaller = null
        mutableIncomingCaller.value = caller
        // Telecom must first permit the app's incoming-call UI. Until that
        // callback, retain only a silent, generic wake foreground notification.
        val all = sessions.values.filter { !it.incoming || it.connectedAt > 0 || it.id in incomingPresentationAllowed }
        mutableState.value = mutableState.value.copy(call = all.firstOrNull(), consultation = all.getOrNull(1))
        if (sessions.isEmpty()) FonadoCallService.stop(context)
        else if (all.isEmpty()) FonadoCallService.beginWake(context, incomingDeadlines.values.minOrNull() ?: (now() + 60))
        else FonadoCallService.update(context, mutableState.value)
    }

    private fun controlledCall(): Call? = calls.values.lastOrNull()
    private fun controlledSession(): ActiveCall? = sessions.values.lastOrNull()

    private fun configureSipCapture(enabled: Boolean, clear: Boolean = false) {
        sipCaptureGeneration += 1
        sipCaptureEnabled = enabled
        val generation = sipCaptureGeneration
        // Avoid loading the native SDK solely to clear an unused trace at startup.
        if (sipLoggingListener == null && core == null && !enabled) {
            mutableState.value = mutableState.value.copy(sipCaptureEnabled = false,
                sipMessages = if (clear) emptyList() else mutableState.value.sipMessages)
            return
        }
        val factory = Factory.instance()
        val logging = factory.loggingService
        // Disable every default sink BEFORE raising native logging verbosity.
        // The listener below is the only consumer of raw diagnostic messages.
        factory.enableLogcatLogs(false)
        core?.enableLogCollection(LogCollectionState.Disabled)
        logging.setLogLevel(LogLevel.Fatal)
        sipLoggingListener?.let { logging.removeListener(it) }
        sipLoggingListener = null
        mutableState.value = mutableState.value.copy(sipCaptureEnabled = enabled,
            sipMessages = if (clear) emptyList() else mutableState.value.sipMessages)
        if (!enabled) return
        val callback = object : LoggingServiceListenerStub() {
            override fun onLogMessageWritten(logService: LoggingService, domain: String, level: LogLevel, message: String) {
                if (!sipCaptureEnabled || sipCaptureGeneration != generation) return
                // Sanitization is synchronous. Neither raw message nor SDK domain
                // is captured by the task that crosses into observable UI state.
                val packet = SipTraceSanitizer.sanitized(message)
                val media = SipTraceSanitizer.mediaEvent(message)
                if (packet == null && media == null) return
                val trace = packet?.let { SipTrace(System.currentTimeMillis(), it.direction, it.text) }
                main.post {
                    if (!closed && sipCaptureEnabled && sipCaptureGeneration == generation) {
                        if (trace != null) mutableState.value = mutableState.value.copy(
                            sipMessages = (mutableState.value.sipMessages + trace).takeLast(150))
                        if (media != null) record("Medien", media)
                    }
                }
            }
        }
        sipLoggingListener = callback
        logging.addListener(callback)
        logging.setLogLevel(LogLevel.Message)
        record("Diagnose", "Bereinigte SIP-Aufzeichnung eingeschaltet; nur im Arbeitsspeicher.")
    }

    private fun host(): TelephonyHost? = context as? TelephonyHost
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) { if (!closed) block() }
        else main.post { if (!closed) block() }
    }
    private inline fun guarded(block: () -> Unit) {
        try { block() }
        catch (error: PhoneFailure) { fail(error.message ?: "Telefoniefehler.") }
        catch (_: SecurityException) { fail("Android hat den Zugriff auf Telefonie oder Mikrofon verweigert. Bitte die App-Berechtigungen prüfen.") }
        catch (_: Exception) { fail("Die Telefonieaktion konnte nicht abgeschlossen werden. Bitte Verbindung prüfen und erneut versuchen.") }
    }
    private fun fail(message: String) {
        mutableState.value = mutableState.value.copy(error = message)
        record("Hinweis", message)
    }
    private fun record(category: String, message: String) {
        // Deliberately records state labels only, never SDK message strings,
        // SIP addresses, contacts, network addresses, passwords or wake tokens.
        mutableState.value = mutableState.value.copy(diagnostics = (mutableState.value.diagnostics +
            DiagnosticEvent(System.currentTimeMillis(), category, message)).takeLast(200))
    }
    private fun checkPhone(condition: Boolean, message: String) { if (!condition) throw PhoneFailure(message) }
    private fun checkResult(result: Int, message: String) = checkPhone(result == 0, message)

    companion object {
        private val terminalStates = setOf(Call.State.End, Call.State.Error, Call.State.Released)
        private fun now() = System.currentTimeMillis() / 1000L
        private fun finite(value: Float) = if (value.isFinite()) value.coerceAtLeast(0f) else 0f
        private fun clean(value: String, maximum: Int) = value.filterNot { it.isISOControl() }.take(maximum)
        internal fun normalizedNumber(raw: String): String {
            val input = raw.trim()
            if (input.any(Char::isISOControl)) throw PhoneFailure("Bitte eine gültige Rufnummer eingeben.")
            val number = input.replace(Regex("[\\s()/.\\-]"), "")
            if (!number.matches(Regex("\\+?[0-9*#]{1,32}"))) throw PhoneFailure("Bitte eine gültige Rufnummer eingeben.")
            return number
        }
    }
}
