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
import android.graphics.drawable.Icon
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.orbynx_android.mirroring.PhoneMirror
import com.orbynx.orbynx_android.mirroring.ScreenCapture
import com.orbynx.orbynx_android.mirroring.ScreenSource
import com.orbynx.orbynx_android.mirroring.ScreenUnavailable
import com.orbynx.orbynx_android.sending.EdgePanel
import com.orbynx.orbynx_android.settings.PaymentPause
import com.orbynx.protocol.MirrorEnded
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Runs every [BackgroundService] in one Android foreground service, so they go
 * on when the app is closed. To add another, add it to [createServices].
 *
 * - It runs while a Mac is linked, and stops by itself after the last one was
 *   removed.
 * - Its notification says whether a Mac is connected, and whether one sees the
 *   screen.
 * - It has the type `mediaProjection` only while the screen is recorded:
 *   Android allows that only after the user said yes, and wants it before the
 *   recording starts.
 */
class ForegroundService : Service() {
    private val app get() = application as OrbynxApplication

    private val scope = MainScope()
    private var work: Job? = null
    private var lastStartId = 0
    private var status = connectionStatus(emptyList())
    private val mirror = PhoneMirror(::openScreen)
    @Volatile private var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE

    /** Called each time the work starts. */
    private fun createServices() = listOf(
        PresenceService(app.announcer),
        ReportService(app.sessions, app.reports),
        FileService(app.sessions, app.files),
        PhotoService(app.sessions, app.photos),
        TransferService(app.sessions, app.files, ::stayAwake),
        ComputerService(app.sessions, app.downloads, app.isMacWatched, ::stayAwake),
        OfferService(app.sessions, app.offers, OfferNotifications(this), ::stayAwake),
        SendService(app.sessions, app.tray, SendingNotifications(this)),
        PanelService(app.panelChoice.isWanted, EdgePanel(this, app.tray, app.themes.palette, app.panelChoice)),
        NotificationService(app.sessions, app.notifications),
        TextService(app.sessions, app.texts),
        CallService(app.sessions, app.calls),
        ClipboardService(app.sessions, app.clipboard),
        MirrorService(app.sessions, mirror, ::keepScreenOn),
        ControlService(app.sessions, app.control, mirror),
        UnlockedService(app.stayUnlocked, app.control),
    )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_STOP_MIRRORING -> mirror.stop()
            ACTION_PAUSE -> app.paymentPause.pause()
            ACTION_ACCEPT_OFFER -> app.offers.accept(intent.getLongExtra(EXTRA_OFFER, 0))
            ACTION_REMOVE_OFFER -> app.offers.remove(intent.getLongExtra(EXTRA_OFFER, 0))
            ACTION_STOP_SENDING -> app.tray.dismiss(intent.getLongExtra(EXTRA_OFFER, 0))
        }
        try {
            showNotification()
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
                for (service in createServices()) {
                    launch {
                        service.run()
                        // This phone can't serve Macs. After this, opening the app tries all of them again.
                        finish()
                    }
                }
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
        combine(
            app.devices.devices, app.sessions.connected, combine(app.sessions.isSending, app.downloads.isRunning, app.offers.isRunning) { sends, loads, takes -> sends to (loads || takes) }, mirror.watcher,
            app.control.isAllowed,
        ) { macs, connected, (isSending, isReceiving), watcher, canControl ->
            connectionStatus(macs.filter { it.id in connected }.map { it.name }, isSending, watcher, canControl, isReceiving)
        }.combine(combine(app.stayUnlocked.isActive, app.control.isAllowed, Boolean::and)) { status, staysUnlocked ->
            // Nobody should forget it.
            status.copy(note = if (staysUnlocked) "Stays unlocked" else null)
        }.combine(app.paymentPause.state) { status, payments ->
            status.copy(payments = payments, note = status.note ?: if (payments == PaymentPause.State.Paused) "Paused for payments" else null)
        }.distinctUntilChanged().collect {
            try {
                showNotification { status = it }
            } catch (_: SecurityException) {
                // The recording ended just now, and its type isn't allowed any more. `recordsScreen` shows the new status.
            }
        }

    /**
     * The only way to show it. `NotificationManager.notify` can overtake an
     * earlier `startForeground`, and then the older text would stay.
     */
    @Synchronized
    private fun showNotification(change: () -> Unit = {}) {
        change()
        startForeground(NOTIFICATION_ID, notification(), types)
    }

    private fun notification(): Notification {
        // Low: no sound, and nothing in the status bar's way.
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Connection to your Macs", NotificationManager.IMPORTANCE_LOW),
        )
        val openApp = PendingIntent.getActivity(
            this, 0, packageManager.getLaunchIntentForPackage(packageName), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(status.title)
            .setContentText(status.text)
            .setSubText(status.note)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
        if (mirror.watcher.value != null) {
            val stop = PendingIntent.getService(
                this, 0, Intent(this, ForegroundService::class.java).setAction(ACTION_STOP_MIRRORING), PendingIntent.FLAG_IMMUTABLE,
            )
            notification.addAction(Notification.Action.Builder(null as Icon?, "Stop Mirroring", stop).build())
            if (!app.control.isAllowedNow) notification.addAction(openAccessibility("Allow Control"))
        }
        when (status.payments) {
            PaymentPause.State.CanPause -> {
                val pause = PendingIntent.getService(
                    this, 0, Intent(this, ForegroundService::class.java).setAction(ACTION_PAUSE), PendingIntent.FLAG_IMMUTABLE,
                )
                notification.addAction(Notification.Action.Builder(null as Icon?, "Pause for Payments", pause).build())
            }
            // While a Mac sees the screen, Allow Control opens the same page.
            PaymentPause.State.Paused -> if (mirror.watcher.value == null) notification.addAction(openAccessibility("Turn On Again"))
            PaymentPause.State.Off -> Unit
        }
        return notification.build()
    }

    private fun openAccessibility(title: String): Notification.Action {
        val open = PendingIntent.getActivity(this, 1, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Action.Builder(null as Icon?, title, open).build()
    }

    /** Asks the user, then starts to record. */
    private suspend fun openScreen(mac: String): ScreenSource {
        val consent = app.mirrorConsent.ask(mac)
        return try {
            recordsScreen(true)
            val projection = getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(consent.resultCode, checkNotNull(consent.data))
            ScreenCapture(this, checkNotNull(projection)) { recordsScreen(false) }
        } catch (e: RuntimeException) {
            // Android doesn't let the service record after all.
            recordsScreen(false)
            throw ScreenUnavailable(MirrorEnded.Reason.REASON_FAILED, e)
        }
    }

    private fun recordsScreen(isRecording: Boolean) {
        showNotification {
            types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                if (isRecording) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        }
    }

    /** The screen can turn off, but the processor goes on. */
    private suspend fun stayAwake() = hold(PowerManager.PARTIAL_WAKE_LOCK, "orbynx:transfer")

    /** The screen can get darker, but it stays on. */
    @Suppress("DEPRECATION") // What replaces it needs a window.
    private suspend fun keepScreenOn() = hold(PowerManager.SCREEN_DIM_WAKE_LOCK, "orbynx:mirroring")

    @SuppressLint("WakelockTimeout") // It takes as long as it takes. A Mac that is gone ends it.
    private suspend fun hold(level: Int, name: String) {
        val lock = getSystemService(PowerManager::class.java).newWakeLock(level, name)
        lock.acquire()
        try {
            awaitCancellation()
        } finally {
            lock.release()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "connection"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP_MIRRORING = "com.orbynx.orbynx_android.STOP_MIRRORING"
        private const val ACTION_PAUSE = "com.orbynx.orbynx_android.PAUSE_FOR_PAYMENTS"
        /** With [EXTRA_OFFER], the id of files that a Mac sends, or this phone. */
        const val ACTION_ACCEPT_OFFER = "com.orbynx.orbynx_android.ACCEPT_OFFER"
        const val ACTION_REMOVE_OFFER = "com.orbynx.orbynx_android.REMOVE_OFFER"
        const val ACTION_STOP_SENDING = "com.orbynx.orbynx_android.STOP_SENDING"
        const val EXTRA_OFFER = "offer"

        /**
         * Starts it. If it runs already, it goes on and only shows its
         * notification again. Call it while the app is on screen: the system
         * refuses it otherwise.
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
internal data class ConnectionStatus(val title: String, val text: String, val note: String? = null, val payments: PaymentPause.State = PaymentPause.State.Off)

/**
 * @param watcher the Mac that sees the screen.
 * @param canControl whether it can also use it.
 */
internal fun connectionStatus(
    connectedMacs: List<String>, isSending: Boolean = false, watcher: String? = null, canControl: Boolean = false,
    isReceiving: Boolean = false,
) = when {
    watcher != null -> ConnectionStatus(
        "Showing this screen on $watcher",
        if (canControl) "Your Mac sees and controls this phone." else "Everything you see here is visible there. Allow Control lets your Mac use this phone too.",
    )
    connectedMacs.isEmpty() -> ConnectionStatus("Not connected", "This phone connects when Orbynx is open on your Mac.")
    connectedMacs.size == 1 -> ConnectionStatus(
        "Connected to ${connectedMacs.single()}", transfers(isSending, isReceiving) ?: "Directly over your local network.",
    )
    else -> ConnectionStatus(
        "Connected to ${connectedMacs.size} Macs", transfers(isSending, isReceiving) ?: connectedMacs.joinToString(", "),
    )
}

private fun transfers(isSending: Boolean, isReceiving: Boolean) = when {
    isSending && isReceiving -> "Sending and downloading files…"
    isSending -> "Sending files…"
    isReceiving -> "Downloading files…"
    else -> null
}
