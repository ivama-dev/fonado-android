package ai.fonado.android.telephony

/** Process-local bridge. No passwords or wake tickets are carried in Android intents. */
interface TelephonyHost {
    val telephony: FonadoTelephony
    fun onPushToken(token: String)
    fun onWake(payload: Map<String, String>)
    fun onWakeAction(callId: String, wakeToken: String, action: String)
}
