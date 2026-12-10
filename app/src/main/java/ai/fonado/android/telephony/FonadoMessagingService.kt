package ai.fonado.android.telephony

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** Receives only real, bounded call events. The repository authorizes device scope. */
class FonadoMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        (application as? TelephonyHost)?.onPushToken(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val payload = IncomingWake.flatten(message.data)
        val wake = IncomingWake.parse(payload) ?: return
        val host = application as? TelephonyHost ?: return
        // Starting during the high-priority FCM execution window is required on
        // Android 12+. No sensitive caller information is shown before validation.
        FonadoCallService.beginWake(this, wake.expiresAt)
        host.onWake(payload)
    }
}
