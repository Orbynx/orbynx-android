package com.orbynx.orbynx_android.app

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import android.webkit.MimeTypeMap
import androidx.room.Room
import com.orbynx.orbynx_android.calls.PhoneCalls
import com.orbynx.orbynx_android.calls.SystemCallLog
import com.orbynx.orbynx_android.calls.SystemCalls
import com.orbynx.orbynx_android.clipboard.PhoneClipboard
import com.orbynx.orbynx_android.communication.SecureChannel
import com.orbynx.orbynx_android.control.PhoneControl
import com.orbynx.orbynx_android.control.SavedStayUnlocked
import com.orbynx.orbynx_android.control.StayUnlocked
import com.orbynx.orbynx_android.control.isUnlocked
import com.orbynx.orbynx_android.devices.ThisPhone
import com.orbynx.orbynx_android.devices.monitoring.PhoneScreenTime
import com.orbynx.orbynx_android.devices.monitoring.batteryStatus
import com.orbynx.orbynx_android.devices.session.MacSessions
import com.orbynx.orbynx_android.devices.session.PhoneAnnouncer
import com.orbynx.orbynx_android.devices.session.announce
import com.orbynx.orbynx_android.devices.storage.DeviceDatabase
import com.orbynx.orbynx_android.devices.storage.DeviceStorageManager
import com.orbynx.orbynx_android.files.PhoneFiles
import com.orbynx.orbynx_android.files.mac.MacDownloads
import com.orbynx.orbynx_android.files.mac.MacOffers
import com.orbynx.orbynx_android.files.mac.PhoneDownloads
import com.orbynx.orbynx_android.files.mac.SavedOfferChoice
import com.orbynx.orbynx_android.messages.PhoneTexts
import com.orbynx.orbynx_android.messages.SavedReadMarks
import com.orbynx.orbynx_android.messages.SystemTexts
import com.orbynx.orbynx_android.messages.TextSender
import com.orbynx.orbynx_android.mirroring.MirrorConsent
import com.orbynx.orbynx_android.notifications.PhoneNotificationListener
import com.orbynx.orbynx_android.notifications.PhoneNotifications
import com.orbynx.orbynx_android.pairing.PairingService
import com.orbynx.orbynx_android.pairing.PairingSessionValidator
import com.orbynx.orbynx_android.photos.MediaStorePhotos
import com.orbynx.orbynx_android.photos.PhonePhotos
import com.orbynx.orbynx_android.security.DeviceIdentityManager
import com.orbynx.orbynx_android.security.KeystoreStorage
import com.orbynx.orbynx_android.sending.FileTray
import com.orbynx.orbynx_android.sending.PanelChoice
import com.orbynx.orbynx_android.sending.SharedFiles
import com.orbynx.orbynx_android.settings.PaymentPause
import com.orbynx.orbynx_android.settings.SavedPaymentPause
import com.orbynx.orbynx_android.settings.SharedFeature
import com.orbynx.orbynx_android.shared.LocalNetwork
import com.orbynx.orbynx_android.shared.TCPConnection
import com.orbynx.orbynx_android.shared.ThemeStore
import com.orbynx.protocol.BatteryStatus
import com.orbynx.protocol.Subscribe
import com.orbynx.protocol.peerMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Creates the app's services, one of each. */
class OrbynxApplication : Application() {
    val themes by lazy { ThemeStore(this) }
    val identity by lazy { DeviceIdentityManager(KeystoreStorage(noBackupFilesDir)) }
    val devices by lazy {
        val database = Room.databaseBuilder(this, DeviceDatabase::class.java, "devices.db")
            .addMigrations(DeviceDatabase.MIGRATION_1_2, DeviceDatabase.MIGRATION_2_3)
            .build()
        DeviceStorageManager(database.trustedMacs())
    }
    val screenTime by lazy { PhoneScreenTime(this) }
    val files by lazy {
        PhoneFiles(Environment.getExternalStorageDirectory(), Environment::isExternalStorageManager) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(it)
        }
    }
    val photos by lazy {
        val stored = MediaStorePhotos(contentResolver)
        PhonePhotos(Environment::isExternalStorageManager, stored::all, stored::thumbnail)
    }
    val notifications by lazy {
        PhoneNotifications(
            isAllowed = { PhoneNotificationListener.isAllowed(this) },
            requestListener = { NotificationListenerService.requestRebind(PhoneNotificationListener.component(this)) },
        )
    }

    val storedTexts by lazy { SystemTexts(this) }
    val texts by lazy { PhoneTexts(storedTexts, SavedReadMarks(this), TextSender(this)::send) }

    val systemCalls by lazy { SystemCalls(this) }
    val calls by lazy { PhoneCalls(SystemCallLog(this, storedTexts::contacts), systemCalls, systemCalls::canManageCalls, systemCalls::place) }

    val control = PhoneControl()
    val stayUnlocked by lazy {
        val isPluggedIn = batteryStatus().map { it.source != BatteryStatus.Source.SOURCE_UNSPECIFIED }
        StayUnlocked(SavedStayUnlocked(this), isPluggedIn, isUnlocked())
    }
    val clipboard by lazy { PhoneClipboard(isUnlocked()) }
    val paymentPause by lazy {
        PaymentPause(
            SavedPaymentPause(this),
            mapOf(
                SharedFeature.Control to PaymentPause.Switch(control.isAllowed, control::turnOff),
                SharedFeature.Clipboard to PaymentPause.Switch(clipboard.isAllowed, clipboard::turnOff),
            ),
        )
    }
    val mirrorConsent by lazy { MirrorConsent(this, control::isAllowedNow) }

    /** What Macs can subscribe to, by topic, except for what has a background service of its own. */
    val reports by lazy {
        mapOf(
            Subscribe.Topic.TOPIC_BATTERY to batteryStatus().map { peerMessage { battery = it } },
            Subscribe.Topic.TOPIC_SCREEN_TIME to screenTime.reports().map { peerMessage { this.screenTime = it } },
        )
    }
    val sessions by lazy {
        MacSessions(devices, thisPhone::describe) { visitor ->
            SecureChannel.respond(visitor, identity.loadOrCreate())
        }
    }
    val thisPhone by lazy { ThisPhone(this) }
    /** Whether the page of a Mac is on this phone's screen. */
    val isMacWatched = MutableStateFlow(false)
    /** What this phone's user downloads from their Macs. */
    val downloads by lazy { MacDownloads(sessions::download, sessions.answering, storedDownloads) }
    /** What Macs send to this phone. */
    val offers by lazy { MacOffers(storedDownloads, SavedOfferChoice(this)) }
    /** What this phone's user sends to a Mac. */
    val tray by lazy { FileTray(SharedFiles(this), devices.devices, sessions.connected, sessions.takingFiles, sessions::offer) }
    val panelChoice by lazy { PanelChoice(this) }
    private val storedDownloads by lazy { PhoneDownloads(this) }
    val announcer by lazy {
        PhoneAnnouncer(
            devices.devices, { identity.loadOrCreate().fingerprint }, sessions::answer, LocalNetwork.changes(this),
        ) { name, port ->
            // Without the permission, returning makes it try again later.
            if (canUseLocalNetwork()) getSystemService(NsdManager::class.java).announce(name, port)
        }
    }
    val pairing by lazy {
        PairingService(PairingSessionValidator(), devices, thisPhone::describe) { session ->
            val (phone, connection) = withContext(Dispatchers.IO) {
                identity.loadOrCreate() to
                    TCPConnection(session.host, session.port, LocalNetwork.socketFactory(this@OrbynxApplication, session.host))
            }
            SecureChannel.initiate(connection, phone, session.publicKey)
        }
    }

    /**
     * Whether the user exempted Orbynx from the battery optimization. Without
     * it, some phones freeze Orbynx soon after the screen turned off, also
     * with its foreground services.
     */
    fun runsWithScreenOff(): Boolean = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    /** Android 17 asks the user, when the scanner opens. Older versions always allow it. */
    private fun canUseLocalNetwork() = Build.VERSION.SDK_INT < 37 ||
        checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
}
