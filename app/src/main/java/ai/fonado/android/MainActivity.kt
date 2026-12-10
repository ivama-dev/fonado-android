package ai.fonado.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.SideEffect
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import ai.fonado.android.model.AppAction
import ai.fonado.android.ui.FonadoApp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val app get() = application as FonadoApplication
    private var pendingCallAction: AppAction? = null
    private val callPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val pending = pendingCallAction
        pendingCallAction = null
        if (pending != null && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) app.dispatch(pending)
    }
    private val contactsPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        lifecycleScope.launch { app.repository.loadContacts() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val current = app.state.collectAsStateWithLifecycle().value
            SideEffect {
                setShowWhenLocked(current.telephony.call != null)
                setTurnScreenOn(current.telephony.call?.incoming == true && current.telephony.call.connectedAt == 0L)
            }
            FonadoApp(current, ::handleAction, app.repository)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.repository.refresh()
                while (true) { delay(5_000); app.repository.poll() }
            }
        }
        handleDialIntent(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handleDialIntent(intent) }

    override fun onResume() {
        super.onResume()
        if (app.telephony.state.value.call == null) lifecycleScope.launch { app.repository.loadContacts() }
    }

    private fun handleDialIntent(intent: Intent?) {
        // External tel: intents never place a call without a tap in Fonado.
        if (intent?.action == Intent.ACTION_DIAL && intent.data?.scheme == "tel") {
            val number = intent.data?.schemeSpecificPart.orEmpty()
            if (number.matches(Regex("[+0-9*#(). -]{1,128}"))) app.dispatch(AppAction.PrepareDial(number))
        }
    }

    private fun handleAction(action: AppAction) {
        if (action == AppAction.RequestContacts) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) lifecycleScope.launch { app.repository.loadContacts() }
            else contactsPermission.launch(Manifest.permission.READ_CONTACTS)
            return
        }
        if (action is AppAction.Dial || action == AppAction.Answer) {
            val permissions = buildList {
                add(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
            }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
            if (permissions.isNotEmpty()) {
                pendingCallAction = action
                callPermissions.launch(permissions.toTypedArray())
                return
            }
        }
        app.dispatch(action)
    }
}
