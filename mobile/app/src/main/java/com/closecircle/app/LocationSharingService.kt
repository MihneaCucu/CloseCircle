package com.closecircle.app

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.closecircle.app.data.SharingTick
import com.closecircle.app.data.api.LocationDto
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val FIX_MS = 15_000L
private const val SEND_MS = 30_000L

/** The server refuses a recording from its future, so allow for a phone clock that runs slightly ahead. */
private const val CLOCK_MARGIN_MS = 2_000L

/**
 * Sends the phone's position while sharing is on, also with the app in the background. It stops itself when
 * sharing ends. It is not restarted after the system kills it: that would need the background location permission.
 */
class LocationSharingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loop: Job? = null
    private var last: Location? = null

    // onStatusChanged and the provider callbacks are abstract before Android 11.
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            last = location
        }

        @Deprecated("Required before Android 11")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

        override fun onProviderEnabled(provider: String) = Unit

        override fun onProviderDisabled(provider: String) = Unit
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!hasLocationPermission(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0,
        )
        if (loop == null) {
            listen()
            val app = application as CloseCircleApp
            val tick = SharingTick(app.api, app.repository, app.notifier)
            loop = scope.launch {
                delay(FIX_MS / 3) // give the first fix a moment to arrive
                while (tick.run(last?.toDto())) delay(SEND_MS)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        getSystemService(LocationManager::class.java).removeUpdates(listener)
        scope.cancel()
    }

    @SuppressLint("MissingPermission") // checked in onStartCommand
    private fun listen() {
        val manager = getSystemService(LocationManager::class.java)
        val available = manager.allProviders
        // Before Android 12 the GPS provider throws when only approximate location was allowed, hence runCatching.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LocationManager.FUSED_PROVIDER in available) {
            // The default (balanced) quality never turns the GPS on, which is too coarse for zones.
            val request = LocationRequest.Builder(FIX_MS).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
            manager.requestLocationUpdates(LocationManager.FUSED_PROVIDER, request, mainExecutor, listener)
        } else {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { it in available }.forEach {
                runCatching { manager.requestLocationUpdates(it, FIX_MS, 0f, listener, Looper.getMainLooper()) }
            }
        }
    }

    private fun Location.toDto() = LocationDto(
        latitude, longitude, if (hasAccuracy()) accuracy.toDouble() else null,
        Instant.ofEpochMilli(minOf(time, System.currentTimeMillis()) - CLOCK_MARGIN_MS).toString(),
    )

    private fun notification() = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle("Partajezi locația")
        .setContentText("Membrii grupurilor alese îți văd poziția.")
        .setOngoing(true)
        .setContentIntent(
            PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
        )
        .build()
        .also {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                getSystemService(NotificationManager::class.java).createNotificationChannel(
                    NotificationChannel(CHANNEL, "Partajarea locației", NotificationManager.IMPORTANCE_LOW),
                )
            }
        }

    companion object {
        private const val CHANNEL = "location_sharing"
        private const val NOTIFICATION_ID = 1

        fun hasLocationPermission(context: Context): Boolean =
            listOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)
                .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, LocationSharingService::class.java))

        fun stop(context: Context) = context.stopService(Intent(context, LocationSharingService::class.java))
    }
}
