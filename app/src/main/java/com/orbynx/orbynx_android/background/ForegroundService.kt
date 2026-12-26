package com.orbynx.orbynx_android.background

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.app.OrbynxApplication
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keeps the app's background services running when the app is closed: the
 * [ServiceProvider] creates them, and this Android service runs them.
 *
 * - It runs while a Mac is linked, and stops by itself after the last one was
 *   removed.
 * - Its notification says whether a Mac is connected.
 */
class ForegroundService : Service() {
    private val app get() = application as OrbynxApplication

    private val scope = MainScope()
    private var work: Job? = null
    private var lastStartId = 0
    private var status = connectionStatus(emptyList())

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (_: ForegroundServiceStartNotAllowedException) {
            // The system restarted it, but doesn't allow it now. Opening the app starts it again.
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (work?.isActive != true) {
            val previous = work
            work = scope.launch {
                previous?.join()
                launch { followStatus() }
                for (service in app.services.backgroundServices) launch { service.run() }
                app.devices.devices.first { it.isEmpty() }
                finish()
            }
        }
        return START_STICKY
    }

    /** A start that arrives from now on begins new work: `stopSelf` does nothing if there is a newer one. */
    private fun finish() {
        work?.cancel()
        stopSelf(lastStartId)
    }

    private suspend fun followStatus() =
        combine(app.devices.devices, app.sessions.connected, app.services.isSending) { macs, connected, isSending ->
            connectionStatus(macs.filter { it.id in connected }.map { it.name }, isSending)
        }.distinctUntilChanged().collect {
            status = it
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
        }

    private fun notification(): Notification {
        // Low: no sound, and nothing in the status bar's way.
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Connection to your Macs", NotificationManager.IMPORTANCE_LOW),
        )
        val openApp = PendingIntent.getActivity(
            this, 0, packageManager.getLaunchIntentForPackage(packageName), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(status.title)
            .setContentText(status.text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "connection"
        private const val NOTIFICATION_ID = 1

        /**
         * Starts it, or only shows its notification again if it runs already.
         * Call it while the app is on screen: the system refuses it otherwise.
         */
        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, ForegroundService::class.java))
            } catch (_: ForegroundServiceStartNotAllowedException) {
                // The app left the screen just now. Opening it again starts it.
            }
        }
    }
}

/** What the notification says. */
internal data class ConnectionStatus(val title: String, val text: String)

internal fun connectionStatus(connectedMacs: List<String>, isSending: Boolean = false) = when (connectedMacs.size) {
    0 -> ConnectionStatus("Not connected", "This phone connects when Orbynx is open on your Mac.")
    1 -> ConnectionStatus(
        "Connected to ${connectedMacs.single()}", if (isSending) "Sending files…" else "Directly over your local network.",
    )
    else -> ConnectionStatus(
        "Connected to ${connectedMacs.size} Macs", if (isSending) "Sending files…" else connectedMacs.joinToString(", "),
    )
}
