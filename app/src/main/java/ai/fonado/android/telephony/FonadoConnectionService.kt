package ai.fonado.android.telephony

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.telecom.CallAudioState
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import ai.fonado.android.model.AppAction

/** Built-in Telecom integration for headsets, watches and concurrency with SIM calls. */
internal class FonadoTelecom(private val context: Context, private val telephony: FonadoTelephony) {
    private val manager = context.getSystemService(TelecomManager::class.java)

    fun register() {
        try {
            manager?.registerPhoneAccount(PhoneAccount.builder(handle(context), "Fonado")
                .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED)
                .setSupportedUriSchemes(listOf(PhoneAccount.SCHEME_TEL, PhoneAccount.SCHEME_SIP))
                .setExtras(Bundle().apply { putBoolean(PhoneAccount.EXTRA_LOG_SELF_MANAGED_CALLS, true) })
                .setHighlightColor(0xFF96B914.toInt())
                .build())
        } catch (_: RuntimeException) { /* A call attempt reports an actionable error. */ }
    }

    fun incoming(id: String, number: String, name: String) {
        try {
            val extras = Bundle().apply {
                putString(CALL_ID, id)
                putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, Uri.fromParts("tel", number.ifBlank { "anonymous" }, null))
            }
            if (manager == null) telephony.connectionFailed(id, true)
            else manager.addNewIncomingCall(handle(context), extras)
        } catch (_: RuntimeException) { telephony.connectionFailed(id, true) }
    }

    fun outgoing(id: String, number: String) {
        try {
            val extras = Bundle().apply {
                putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle(context))
                putBundle(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS, Bundle().apply { putString(CALL_ID, id) })
            }
            if (manager == null) telephony.connectionFailed(id, false)
            else manager.placeCall(Uri.fromParts("tel", number, null), extras)
        } catch (_: SecurityException) { telephony.connectionFailed(id, false) }
        catch (_: RuntimeException) { telephony.connectionFailed(id, false) }
    }

    companion object {
        const val CALL_ID = "ai.fonado.android.CALL_ID"
        fun handle(context: Context) = PhoneAccountHandle(ComponentName(context, FonadoConnectionService::class.java), "fonado-voip")
        fun requestId(request: ConnectionRequest?): String? = request?.extras?.getString(CALL_ID)
            ?: request?.extras?.getBundle(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS)?.getString(CALL_ID)
    }
}

class FonadoConnectionService : ConnectionService() {
    private fun phone() = (application as? TelephonyHost)?.telephony

    override fun onCreateIncomingConnection(connectionManagerPhoneAccount: PhoneAccountHandle?, request: ConnectionRequest?): Connection {
        val id = FonadoTelecom.requestId(request)
        if (id == null || request?.accountHandle != FonadoTelecom.handle(this)) return failed()
        return phone()?.createIncomingConnection(id) ?: failed()
    }

    override fun onCreateOutgoingConnection(connectionManagerPhoneAccount: PhoneAccountHandle?, request: ConnectionRequest?): Connection {
        val id = FonadoTelecom.requestId(request)
        if (request?.accountHandle != FonadoTelecom.handle(this)) return failed()
        if (id != null) return phone()?.createOutgoingConnection(id) ?: failed()
        // A native Recents redial is routed by Android through this protected
        // service. Generic ACTION_DIAL intents still only open Fonado's dialpad.
        if (request.address?.scheme != PhoneAccount.SCHEME_TEL) return failed()
        val number = request.address?.schemeSpecificPart ?: return failed()
        return phone()?.createSystemOutgoingConnection(number) ?: failed()
    }

    override fun onCreateIncomingConnectionFailed(connectionManagerPhoneAccount: PhoneAccountHandle?, request: ConnectionRequest?) {
        FonadoTelecom.requestId(request)?.let { phone()?.connectionFailed(it, true) }
    }

    override fun onCreateOutgoingConnectionFailed(connectionManagerPhoneAccount: PhoneAccountHandle?, request: ConnectionRequest?) {
        FonadoTelecom.requestId(request)?.let { phone()?.connectionFailed(it, false) }
    }

    private fun failed() = Connection.createFailedConnection(DisconnectCause(DisconnectCause.CANCELED))
}

internal class FonadoConnection(
    private val telephony: FonadoTelephony, private val id: String, number: String, name: String
) : Connection() {
    init {
        connectionProperties = PROPERTY_SELF_MANAGED
        connectionCapabilities = CAPABILITY_HOLD or CAPABILITY_SUPPORT_HOLD or CAPABILITY_MUTE
        setAudioModeIsVoip(true)
        updateIdentity(number, name)
        setInitializing()
    }

    fun updateIdentity(number: String, name: String) {
        setAddress(Uri.fromParts("tel", number.ifBlank { "anonymous" }, null), if (number.isBlank()) TelecomManager.PRESENTATION_UNKNOWN else TelecomManager.PRESENTATION_ALLOWED)
        setCallerDisplayName(name, TelecomManager.PRESENTATION_ALLOWED)
    }

    override fun onAnswer() = telephony.connectionAction(id, AppAction.Answer)
    override fun onAnswer(videoState: Int) = onAnswer()
    override fun onReject() = telephony.connectionAction(id, AppAction.Decline)
    override fun onDisconnect() = telephony.connectionAction(id, AppAction.EndCall)
    override fun onAbort() = telephony.connectionAction(id, AppAction.EndCall)
    override fun onHold() = telephony.systemHold(id, true)
    override fun onUnhold() = telephony.systemHold(id, false)
    override fun onPlayDtmfTone(c: Char) = telephony.connectionAction(id, AppAction.Dtmf(c))
    override fun onStopDtmfTone() = Unit
    override fun onCallAudioStateChanged(state: CallAudioState) = telephony.systemAudioChanged(id, state)
    override fun onShowIncomingCallUi() = telephony.systemAudioAvailable(id)
    override fun onSilence() = telephony.silenceIncoming()

    fun finish(cause: Int) {
        setDisconnected(DisconnectCause(cause))
        destroy()
    }
}
