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
import com.orbynx.orbynx_android.devices.session.MacSessions
import com.orbynx.orbynx_android.devices.session.PhoneAnnouncer
import com.orbynx.orbynx_android.devices.session.announce
import com.orbynx.orbynx_android.shared.LocalNetwork
import com.orbynx.protocol.Subscribe
import com.orbynx.protocol.peerMessage
import kotlinx.coroutines.flow.map

/**
 * Creates the services with what they need. To add one, write it in `services/`
 * and add it here.
 */
class ServiceProvider(private val app: OrbynxApplication) {
    val sessions = MacSessions(app.devices, ThisPhone(app)::describe) { visitor ->
        SecureChannel.respond(visitor, app.identity.loadOrCreate())
    }

    private val announcer = PhoneAnnouncer(
        app.devices.devices, { app.identity.loadOrCreate().fingerprint }, sessions::answer, LocalNetwork.changes(app),
    ) { name, port ->
        // Without the permission, returning makes it try again later.
        if (canUseLocalNetwork()) app.getSystemService(NsdManager::class.java).announce(name, port)
    }

    /** What Macs can subscribe to, by topic, except for the notifications and texts. */
    private val reports = mapOf(
        Subscribe.Topic.TOPIC_BATTERY to app.batteryStatus().map { peerMessage { battery = it } },
        Subscribe.Topic.TOPIC_SCREEN_TIME to app.screenTime.reports().map { peerMessage { this.screenTime = it } },
    )

    /** What runs by itself. For [ForegroundService]. */
    val backgroundServices: List<BackgroundService> = listOf(
        PresenceService(announcer),
        ReportService(sessions, reports),
        FileService(sessions, app.files),
        TransferService(sessions, app.files, app::stayAwake),
        NotificationService(sessions, app.notifications),
        PhotoService(sessions, app.photos),
        TextService(sessions, app.texts),
    )

    /** Android 17 asks the user, when the scanner opens. Older versions always allow it. */
    private fun canUseLocalNetwork() = Build.VERSION.SDK_INT < 37 ||
        app.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
}
