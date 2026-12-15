package com.closecircle.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.closecircle.app.ui.AppRoot
import com.closecircle.app.ui.AppViewModel
import com.closecircle.app.ui.theme.CloseCircleTheme

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels { AppViewModel.Factory }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        openAlertsIfAsked(intent)
        setContent {
            val ui by vm.ui.collectAsStateWithLifecycle()
            CloseCircleTheme(elder = ui.elder) { AppRoot(vm) }
        }
    }

    /** The app was already open when a notification was tapped. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openAlertsIfAsked(intent)
    }

    private fun openAlertsIfAsked(intent: Intent?) {
        intent?.data?.takeIf { it.scheme == "closecircle" && it.host == "invite" }?.getQueryParameter("code")?.let {
            intent.data = null
            vm.openInvite(it)
        }
        if (intent?.getBooleanExtra(SystemAlertNotifier.EXTRA_OPEN_ALERTS, false) == true) {
            intent.removeExtra(SystemAlertNotifier.EXTRA_OPEN_ALERTS)
            vm.openAlerts()
        }
    }
}
