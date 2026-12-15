package com.closecircle.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.closecircle.app.data.AlertItem
import com.closecircle.app.data.AlertNotifier

/**
 * Shows zone arrivals and departures as Android notifications. Each one is tagged with its notification ID,
 * so the same event is never stacked twice. Tapping it opens the app on the Alerte tab.
 * This only works while the app process is running (it polls, and the location sharing service keeps it running
 * while sharing is on); otherwise a closed app needs push (FCM), a later phase.
 */
class SystemAlertNotifier(private val context: Context) : AlertNotifier {
    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL, "Sosiri și plecări din zone", NotificationManager.IMPORTANCE_DEFAULT)
            channel.description = "Când un membru al grupului ajunge într-o zonă sau pleacă din ea."
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun show(alerts: List<AlertItem>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return // the user said no; the alerts are still in the app
        }
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).putExtra(EXTRA_OPEN_ALERTS, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val manager = NotificationManagerCompat.from(context)
        alerts.forEach { a ->
            val notification = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(a.sentence)
                // For a late one the text says "Primită 08:10 · eveniment real 07:40", and the time shown is the event's.
                .setContentText(if (a.delayed) "Întârziată ${a.delayMin} min · ${a.meta}" else a.meta)
                .setWhen(a.at)
                .setShowWhen(true)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true) // the open app and the sharing service may both post it
                .setCategory(NotificationCompat.CATEGORY_EVENT)
                .build()
            manager.notify(a.id, 0, notification)
        }
    }

    companion object {
        const val CHANNEL = "zone_events"
        const val EXTRA_OPEN_ALERTS = "open_alerts"
    }
}
