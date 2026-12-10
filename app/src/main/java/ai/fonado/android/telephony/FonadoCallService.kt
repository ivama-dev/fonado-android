package ai.fonado.android.telephony

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import ai.fonado.android.model.AppAction
import ai.fonado.android.model.TelephonyState
import org.linphone.core.tools.AndroidPlatformHelper
import org.linphone.core.tools.service.CoreService

/**
 * Extends the SDK CoreService so its AndroidPlatformHelper discovers this service
 * instead of trying to launch an undeclared default Linphone service.
 */
class FonadoCallService : CoreService() {
    private val handler = Handler(Looper.getMainLooper())
    private val host get() = application as? TelephonyHost

    override fun onCreate() {
        super.onCreate()
        createServiceNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val snapshot = host?.telephony?.state?.value ?: TelephonyState()
        if (snapshot.call == null && pendingWakeUntil <= System.currentTimeMillis()) {
            stopSelf()
            return START_NOT_STICKY
        }
        showForegroundServiceNotification(false)
        handler.removeCallbacks(expireWake)
        if (snapshot.call == null) handler.postDelayed(expireWake, (pendingWakeUntil - System.currentTimeMillis()).coerceIn(1L, 65_000L))
        return START_NOT_STICKY
    }

    private val expireWake = Runnable {
        if (host?.telephony?.state?.value?.call == null && pendingWakeUntil <= System.currentTimeMillis()) stopSelf()
    }

    override fun createServiceNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CALLS_CHANNEL, "Eingehende Anrufe", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Anrufe über Fonado annehmen oder ablehnen"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            enableVibration(true)
            setShowBadge(false)
        })
        manager.createNotificationChannel(NotificationChannel(ACTIVE_CHANNEL, "Laufende Gespräche", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Telefonie während eines Gesprächs im Hintergrund aufrechterhalten"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
    }

    override fun createServiceNotification() {
        mServiceNotification = buildNotification(host?.telephony?.state?.value ?: TelephonyState())
    }

    override fun showForegroundServiceNotification(isVideoCall: Boolean) {
        val state = host?.telephony?.state?.value ?: TelephonyState()
        val notification = buildNotification(state)
        mServiceNotification = notification
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
                if (Build.VERSION.SDK_INT >= 30 && (state.call?.connectedAt ?: 0L) > 0 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                startForeground(NOTIFICATION_ID, notification, types)
            } else startForeground(NOTIFICATION_ID, notification)
            mIsInForegroundMode = true
            state.call?.takeIf { it.incoming && it.connectedAt == 0L }?.let { lastAlertedCallId = it.id }
            if (AndroidPlatformHelper.isReady()) AndroidPlatformHelper.instance().setServiceRunningAsForeground(true)
        } catch (_: RuntimeException) {
            host?.telephony?.foregroundFailed()
            stopSelf()
        }
    }

    override fun hideForegroundServiceNotification() {
        if (pendingWakeUntil <= System.currentTimeMillis()) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    private fun buildNotification(state: TelephonyState): Notification {
        val call = state.consultation ?: state.call
        val incoming = call?.incoming == true && call.connectedAt == 0L
        val launch = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        } ?: Intent(Intent.ACTION_MAIN).setPackage(packageName)
        val content = PendingIntent.getActivity(this, 80, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val channel = if (incoming && !silenced) CALLS_CHANNEL else ACTIVE_CHANNEL
        val builder = Notification.Builder(this, channel)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle(call?.name?.ifBlank { "Fonado" } ?: "Fonado")
            .setContentText(call?.status ?: "Eingehender Anruf wird geprüft …")
            .setContentIntent(content)
            .setCategory(Notification.CATEGORY_CALL)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(!incoming || lastAlertedCallId == call?.id)
            .setColor(0xFF96B914.toInt())
            .setPublicVersion(Notification.Builder(this, ACTIVE_CHANNEL)
                .setSmallIcon(android.R.drawable.sym_call_incoming)
                .setContentTitle("Fonado").setContentText(if (incoming) "Eingehender Anruf" else "Telefonie aktiv")
                .build())
        if (call != null) {
            val end = action(this, call.id, CallActionReceiver.END, 81)
            if (Build.VERSION.SDK_INT >= 31) {
                val person = Person.Builder().setName(call.name.ifBlank { call.number.ifBlank { "Unbekannter Anrufer" } }).setImportant(true).build()
                val style = if (incoming) Notification.CallStyle.forIncomingCall(person, end, action(this, call.id, CallActionReceiver.ANSWER, 82))
                    else Notification.CallStyle.forOngoingCall(person, end)
                builder.setStyle(style)
            } else {
                builder.addAction(Notification.Action.Builder(null, if (incoming) "Ablehnen" else "Auflegen", end).build())
                if (incoming) builder.addAction(Notification.Action.Builder(null, "Annehmen", action(this, call.id, CallActionReceiver.ANSWER, 82)).build())
            }
            if (incoming && (Build.VERSION.SDK_INT < 34 || getSystemService(NotificationManager::class.java).canUseFullScreenIntent())) {
                builder.setFullScreenIntent(content, true)
            }
            if (call.connectedAt > 0) builder.setWhen(call.connectedAt).setUsesChronometer(true).setShowWhen(true)
        }
        return builder.build()
    }

    companion object {
        private const val NOTIFICATION_ID = 1061
        private const val CALLS_CHANNEL = "fonado.incoming.calls.v1"
        private const val ACTIVE_CHANNEL = "fonado.active.calls.v1"
        @Volatile private var pendingWakeUntil = 0L
        @Volatile private var silenced = false
        @Volatile private var lastAlertedCallId: String? = null

        fun beginWake(context: Context, expiresAt: Long) {
            pendingWakeUntil = expiresAt * 1000L
            silenced = false
            start(context)
        }

        fun clearWake(context: Context) {
            pendingWakeUntil = 0L
            if ((context.applicationContext as? TelephonyHost)?.telephony?.state?.value?.call == null) stop(context)
        }

        fun silence(context: Context) {
            silenced = true
            start(context)
        }

        fun update(context: Context, state: TelephonyState) {
            if (state.call == null) { stop(context); return }
            pendingWakeUntil = 0L
            if (state.call.connectedAt > 0) silenced = false
            start(context)
        }

        fun stop(context: Context) {
            pendingWakeUntil = 0L
            silenced = false
            lastAlertedCallId = null
            context.stopService(Intent(context, FonadoCallService::class.java))
        }

        private fun start(context: Context) {
            try { context.startForegroundService(Intent(context, FonadoCallService::class.java)) }
            catch (_: RuntimeException) { (context.applicationContext as? TelephonyHost)?.telephony?.foregroundFailed() }
        }

        private fun action(context: Context, id: String, action: String, code: Int): PendingIntent = PendingIntent.getBroadcast(context, code,
            Intent(context, CallActionReceiver::class.java).setAction(action).putExtra(FonadoTelecom.CALL_ID, id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}

class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(FonadoTelecom.CALL_ID) ?: return
        val phone = (context.applicationContext as? TelephonyHost)?.telephony ?: return
        when (intent.action) {
            ANSWER -> {
                phone.notificationAction(id, AppAction.Answer)
                if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        context.startActivity(it)
                    }
                }
            }
            END -> phone.notificationAction(id, AppAction.EndCall)
        }
    }

    companion object {
        const val ANSWER = "ai.fonado.android.ANSWER_CALL"
        const val END = "ai.fonado.android.END_CALL"
    }
}
