package com.closecircle.app

import android.content.Context
import com.closecircle.app.data.alertFromPush
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** This phone's FCM token, or null when Firebase is not configured (no google-services.json) or Google services fail. */
suspend fun fcmToken(context: Context): String? {
    if (FirebaseApp.getApps(context).isEmpty()) return null
    return suspendCancellableCoroutine { cont ->
        FirebaseMessaging.getInstance().token.addOnCompleteListener { cont.resume(if (it.isSuccessful) it.result else null) }
    }
}

/**
 * Receives pushes. A push is a data message with the stored notification's ID, so showing it here and showing
 * the polled alert use the same notification tag: the user sees each event once. Polling stays as the fallback.
 */
class CloseCircleMessagingService : FirebaseMessagingService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onMessageReceived(message: RemoteMessage) {
        val alert = alertFromPush(message.data) ?: return
        (application as CloseCircleApp).notifier.show(listOf(alert))
    }

    /** FCM rotated the token: tell the server, but only for a signed-in user (the next sign-in registers otherwise). */
    override fun onNewToken(token: String) {
        val app = application as CloseCircleApp
        scope.launch {
            app.session.load()
            if (app.session.token != null) {
                try {
                    app.api.registerDevice(token)
                } catch (_: Exception) {
                }
            }
        }
    }
}
