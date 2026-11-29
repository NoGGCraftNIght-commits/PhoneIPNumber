package de.phoneipnumber

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Admin app shows passwords and API keys: no screenshots, no preview in recent apps.
        if (BuildConfig.ADMIN) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        lockScreen(Phone.call.value.phase != Phase.Idle)
        handle(intent)
        setContent {
            val inCall = Phone.call.collectAsState().value.phase != Phase.Idle
            LaunchedEffect(inCall) { lockScreen(inCall) }
            AppTheme { Root() }
        }
    }

    /** Show over the lock screen only while a call rings or runs, never the rest of the app. */
    private fun lockScreen(inCall: Boolean) {
        setShowWhenLocked(inCall)
        setTurnScreenOn(inCall)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        if (Store.token.isNotEmpty()) PhoneService.start(this)
    }

    private fun handle(i: Intent?) {
        if (i?.action == PhoneService.ACTION_ACCEPT && i.component?.className == ACCEPT_ALIAS) {
            PhoneService.micMode(this)
            Phone.accept()
        }
    }

    companion object {
        const val ACCEPT_ALIAS = "de.phoneipnumber.AcceptCall"
    }
}
