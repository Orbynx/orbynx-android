package com.orbynx.orbynx_android.background

import android.Manifest
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.os.Build
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.orbynx_android.background.services.BackgroundService
import com.orbynx.orbynx_android.background.services.FileService
import com.orbynx.orbynx_android.background.services.NotificationService
import com.orbynx.orbynx_android.background.services.PhotoService
import com.orbynx.orbynx_android.background.services.PresenceService
import com.orbynx.orbynx_android.background.services.ReportService
import com.orbynx.orbynx_android.background.services.TextService
import com.orbynx.orbynx_android.background.services.TransferService
import com.orbynx.orbynx_android.communication.SecureChannel
import com.orbynx.orbynx_android.devices.ThisPhone
import com.orbynx.orbynx_android.devices.monitoring.batteryStatus
import com.orbynx.orbynx_android.devices.session.MacFeature
import com.orbynx.orbynx_android.devices.session.MacSessions
import com.orbynx.orbynx_android.devices.session.PhoneAnnouncer
import com.orbynx.orbynx_android.devices.session.announce
import com.orbynx.orbynx_android.shared.LocalNetwork
import kotlinx.coroutines.flow.Flow

/**
 * Creates the services with what they need. To add one, write it in `services/`
 * and add it here.
 */
class ServiceProvider(private val app: OrbynxApplication) {
    // In both lists, so created once.
    private val transfers = TransferService(app.files::read, app::stayAwake)
    private val notifications = NotificationService(app.notifications)

    /** What connected Macs can use. For [MacSessions]. */
    private val features: List<MacFeature> = listOf(
        ReportService(app.batteryStatus(), app.screenTime.reports()),
        FileService(app.files),
        PhotoService(app.photos),
        TextService(app.texts),
        transfers,
        notifications,
    )

    val sessions = MacSessions(app.devices, ThisPhone(app)::describe, features) { visitor ->
        SecureChannel.respond(visitor, app.identity.loadOrCreate())
    }

    private val announcer = PhoneAnnouncer(
        app.devices.devices, { app.identity.loadOrCreate().fingerprint }, sessions::answer, LocalNetwork.changes(app),
    ) { name, port ->
        // Without the permission, returning makes it try again later.
        if (canUseLocalNetwork()) app.getSystemService(NsdManager::class.java).announce(name, port)
    }

    /** What runs by itself. For [ForegroundService]. */
    val backgroundServices: List<BackgroundService> = listOf(PresenceService(announcer), transfers, notifications)

    /** Whether files are being sent to a Mac. */
    val isSending: Flow<Boolean> = transfers.isSending

    /** Android 17 asks the user, when the scanner opens. Older versions always allow it. */
    private fun canUseLocalNetwork() = Build.VERSION.SDK_INT < 37 ||
        app.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
}
