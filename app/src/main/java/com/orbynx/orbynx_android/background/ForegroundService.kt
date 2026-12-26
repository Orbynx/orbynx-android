package com.orbynx.orbynx_android.background

import android.annotation.SuppressLint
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
import android.os.PowerManager
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.orbynx_android.background.services.BackgroundService
import com.orbynx.orbynx_android.background.services.FileService
import com.orbynx.orbynx_android.background.services.NotificationService
import com.orbynx.orbynx_android.background.services.PhotoService
import com.orbynx.orbynx_android.background.services.PresenceService
import com.orbynx.orbynx_android.background.services.ReportService
import com.orbynx.orbynx_android.background.services.TextService
import com.orbynx.orbynx_android.background.services.TransferService
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Runs one [BackgroundService] as an Android foreground service, so it goes on
 * when the app is closed. Each subclass decides which one, in the factory
 * method [createService]. Everything else is the same for all of them:
 *
 * - It runs while a Mac is linked, and stops by itself after the last one was
 *   removed.
 * - All of them share one notification, which says whether a Mac is connected.
 */
abstract class ForegroundService : Service() {
    protected val app get() = application as OrbynxApplication

    private val scope = MainScope()
    private var work: Job? = null
    private var lastStartId = 0
    private var status = connectionStatus(emptyList())

    /** The factory method. Called each time the work starts. */
    protected abstract fun createService(): BackgroundService

    final override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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
                launch {
                    app.devices.devices.first { it.isEmpty() }
                    finish()
                }
                createService().run()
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
        combine(app.devices.devices, app.sessions.connected, app.sessions.isSending) { macs, connected, isSending ->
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

    final override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "connection"
        private const val NOTIFICATION_ID = 1

        private val SERVICES = listOf(
            PresenceForegroundService::class, ReportForegroundService::class, FileForegroundService::class,
            TransferForegroundService::class, NotificationForegroundService::class, PhotoForegroundService::class,
            TextForegroundService::class,
        )

        /**
         * Starts all of them. Those that run already go on. Call it while the
         * app is on screen: the system refuses it otherwise.
         */
        fun startAll(context: Context) {
            try {
                for (service in SERVICES) {
                    context.startForegroundService(Intent(context, service.java))
                }
            } catch (_: ForegroundServiceStartNotAllowedException) {
                // The app left the screen just now. Opening it again starts them.
            }
        }
    }
}

class PresenceForegroundService : ForegroundService() {
    override fun createService() = PresenceService(app.announcer)
}

class ReportForegroundService : ForegroundService() {
    override fun createService() = ReportService(app.sessions, app.reports)
}

class FileForegroundService : ForegroundService() {
    override fun createService() = FileService(app.sessions, app.files)
}

class PhotoForegroundService : ForegroundService() {
    override fun createService() = PhotoService(app.sessions, app.photos)
}

class NotificationForegroundService : ForegroundService() {
    override fun createService() = NotificationService(app.sessions, app.notifications)
}

class TextForegroundService : ForegroundService() {
    override fun createService() = TextService(app.sessions, app.texts)
}

class TransferForegroundService : ForegroundService() {
    override fun createService() = TransferService(app.sessions, app.files, ::stayAwake)

    /** The screen can turn off, but the processor goes on. */
    @SuppressLint("WakelockTimeout") // A large file takes as long as it takes. A Mac that is gone ends the transfer.
    private suspend fun stayAwake() {
        val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "orbynx:transfer")
        lock.acquire()
        try {
            awaitCancellation()
        } finally {
            lock.release()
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
