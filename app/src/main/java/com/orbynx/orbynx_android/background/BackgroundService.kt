package com.orbynx.orbynx_android.background

import com.orbynx.orbynx_android.calls.PhoneCalls
import com.orbynx.orbynx_android.clipboard.PhoneClipboard
import com.orbynx.orbynx_android.communication.callStateMessage
import com.orbynx.orbynx_android.communication.controlStateMessage
import com.orbynx.orbynx_android.communication.offerReadyMessage
import com.orbynx.orbynx_android.communication.watchComputerMessage
import com.orbynx.orbynx_android.control.PhoneControl
import com.orbynx.orbynx_android.control.StayUnlocked
import com.orbynx.orbynx_android.devices.session.MacSessions
import com.orbynx.orbynx_android.devices.session.PhoneAnnouncer
import com.orbynx.orbynx_android.files.PhoneFiles
import com.orbynx.orbynx_android.files.mac.MacDownloads
import com.orbynx.orbynx_android.files.mac.MacOffers
import com.orbynx.orbynx_android.messages.PhoneTexts
import com.orbynx.orbynx_android.mirroring.PhoneMirror
import com.orbynx.orbynx_android.notifications.PhoneNotifications
import com.orbynx.orbynx_android.photos.PhonePhotos
import com.orbynx.orbynx_android.security.SecurityError
import com.orbynx.orbynx_android.sending.EdgePanel
import com.orbynx.orbynx_android.sending.FileTray
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.Subscribe
import com.orbynx.protocol.empty
import com.orbynx.protocol.peerMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Work for linked Macs that goes on when the app is closed. It knows nothing
 * about Android services: [ForegroundService] creates it and keeps it alive.
 */
interface BackgroundService {
    /**
     * Works until cancelled. Returns early only if this phone can't serve Macs
     * at all, because that ends all other services too.
     */
    suspend fun run()
}

/**
 * Keeps this phone online: linked Macs find it, open a session and get an
 * answer to each heartbeat.
 */
class PresenceService(private val announcer: PhoneAnnouncer) : BackgroundService {
    override suspend fun run() = try {
        announcer.run()
    } catch (_: SecurityError) {
        // The home screen already says that the identity can't be read.
    }
}

/** Sends the battery and the screen time to the connected Macs that subscribed to them. */
class ReportService(
    private val sessions: MacSessions,
    /** By topic. */
    private val reports: Map<Subscribe.Topic, Flow<PeerMessage>>,
) : BackgroundService {
    override suspend fun run() = sessions.publish(reports)
}

/** Lists this phone's folders for the connected Macs that ask for them. */
class FileService(private val sessions: MacSessions, private val files: PhoneFiles) : BackgroundService {
    override suspend fun run() = sessions.answerFiles { withContext(Dispatchers.IO) { files.list(it) } }
}

/** Lists this phone's albums and photos for the connected Macs, and sends small pictures of them. */
class PhotoService(private val sessions: MacSessions, private val photos: PhonePhotos) : BackgroundService {
    override suspend fun run() = sessions.answerPhotos(
        albums = { withContext(Dispatchers.IO) { photos.albums(it) } },
        list = { withContext(Dispatchers.IO) { photos.list(it) } },
        thumbnail = { withContext(Dispatchers.IO) { photos.thumbnail(it) } },
    )
}

/**
 * Sends this phone's notifications to the connected Macs that subscribed to
 * them, and does what their users want with them: clear, reply and more.
 */
class NotificationService(
    private val sessions: MacSessions,
    private val notifications: PhoneNotifications,
) : BackgroundService {
    override suspend fun run(): Unit = coroutineScope {
        launch { notifications.keepListening() }
        launch { sessions.publish(mapOf(Subscribe.Topic.TOPIC_NOTIFICATIONS to notifications.updates().flowOn(Dispatchers.Default))) }
        sessions.answerNotifications(
            perform = { withContext(Dispatchers.Default) { notifications.perform(it) } },
            image = { withContext(Dispatchers.Default) { notifications.image(it) } },
        )
    }
}

/**
 * Lists this phone's texts and contacts for the connected Macs, tells them when
 * something changed, and sends the texts that their users write.
 */
class TextService(private val sessions: MacSessions, private val texts: PhoneTexts) : BackgroundService {
    override suspend fun run(): Unit = coroutineScope {
        val changes = texts.changes().map { peerMessage { textsChanged = it } }.flowOn(Dispatchers.IO)
        launch { sessions.publish(mapOf(Subscribe.Topic.TOPIC_TEXTS to changes)) }
        sessions.answerTexts(
            list = { withContext(Dispatchers.IO) { texts.answer(it) } },
            markRead = { withContext(Dispatchers.IO) { texts.markRead(it) } },
            send = { withContext(Dispatchers.IO) { texts.send(it) } },
        )
    }
}

/**
 * Tells the connected Macs who calls this phone and what else goes on with its
 * calls, lists the history, and does what their users want: answer, decline,
 * end, call someone, and more.
 */
class CallService(private val sessions: MacSessions, private val calls: PhoneCalls) : BackgroundService {
    override suspend fun run(): Unit = coroutineScope {
        launch(Dispatchers.IO) { calls.run() }
        launch { sessions.publish(mapOf(Subscribe.Topic.TOPIC_CALLS to calls.states().map(::callStateMessage).flowOn(Dispatchers.IO))) }
        sessions.answerCalls(
            list = { withContext(Dispatchers.IO) { calls.list(it) } },
            perform = { withContext(Dispatchers.Default) { calls.perform(it) } },
        )
    }
}

/** Sends the text that is copied on this phone to the connected Macs that subscribed to it. */
class ClipboardService(private val sessions: MacSessions, private val clipboard: PhoneClipboard) : BackgroundService {
    override suspend fun run(): Unit = coroutineScope {
        launch(Dispatchers.Default) { clipboard.run() }
        sessions.publish(mapOf(Subscribe.Topic.TOPIC_CLIPBOARD to clipboard.updates()))
    }
}

/**
 * Asks the connected Macs how they are doing, sends them this phone's requests
 * for files, and downloads those that its user picked.
 */
class ComputerService(
    private val sessions: MacSessions,
    private val downloads: MacDownloads,
    /** Whether someone looks at a Mac here. Then it also tells what changes all the time. */
    private val isWatched: Flow<Boolean>,
    /** Keeps the phone from sleeping until cancelled. */
    private val stayAwake: suspend () -> Unit,
) : BackgroundService {
    override suspend fun run(): Unit = coroutineScope {
        launch { sessions.publish(mapOf(Subscribe.Topic.TOPIC_COMPUTER to isWatched.map(::watchComputerMessage))) }
        launch { sessions.sendRequests() }
        launch { downloads.isRunning.collectLatest { if (it) stayAwake() } }
        withContext(Dispatchers.IO) { downloads.run() }
    }
}

/**
 * Takes the files that connected Macs send, and shows how far they are. [ComputerService] sends the requests for them.
 */
class OfferService(
    private val sessions: MacSessions,
    private val offers: MacOffers,
    private val notifications: OfferNotifications,
    /** Keeps the phone from sleeping until cancelled. */
    private val stayAwake: suspend () -> Unit,
) : BackgroundService {
    override suspend fun run(): Unit = coroutineScope {
        // Tells Macs that this version can do it. An older one would end the session when it is offered files.
        launch { sessions.publish(mapOf(Subscribe.Topic.TOPIC_OFFERS to flowOf(offerReadyMessage()))) }
        launch { offers.isRunning.collectLatest { if (it) stayAwake() } }
        launch(Dispatchers.Default) { notifications.follow(offers.all) }
        launch(Dispatchers.IO) { offers.run(sessions.connected) }
        sessions.answerOffers { withContext(Dispatchers.IO) { offers.receive(it) } }
    }
}

/**
 * Sends the files that this phone's user collected for a Mac, and shows how far
 * they are. [ComputerService] sends the offers of them, and [TransferService]
 * keeps the phone awake.
 */
class SendService(
    private val sessions: MacSessions,
    private val tray: FileTray,
    private val notifications: SendingNotifications,
) : BackgroundService {
    override suspend fun run(): Unit = coroutineScope {
        launch { sessions.sendOffered() }
        launch(Dispatchers.Default) { notifications.follow(tray.sendings) }
        withContext(Dispatchers.IO) { tray.run() }
    }
}

/** Shows the panel at the edge of the screen, over other apps, while the user allows and wants it. */
class PanelService(private val isWanted: Flow<Boolean>, private val panel: EdgePanel) : BackgroundService {
    override suspend fun run() = isWanted.collectLatest { if (it) panel.show() }
}

/** Sends this phone's files to the connected Macs that download them. */
class TransferService(
    private val sessions: MacSessions,
    private val files: PhoneFiles,
    /** Keeps the phone from sleeping until cancelled. */
    private val stayAwake: suspend () -> Unit,
) : BackgroundService {
    override suspend fun run() = coroutineScope {
        // Only during a transfer: a phone that never sleeps is soon empty.
        launch { sessions.isSending.collectLatest { if (it) stayAwake() } }
        sessions.sendFiles(files::read)
    }
}

/**
 * Shows this phone's screen on a connected Mac that asks for it, once the
 * phone's user allowed it.
 */
class MirrorService(
    private val sessions: MacSessions,
    private val mirror: PhoneMirror,
    /** Keeps the screen on until cancelled. */
    private val keepScreenOn: suspend () -> Unit,
) : BackgroundService {
    override suspend fun run(): Unit = coroutineScope {
        // Tells Macs that this version can do it. An older one would end the session when it is asked.
        val ready = flowOf(peerMessage { mirrorReady = empty { } })
        launch { sessions.publish(mapOf(Subscribe.Topic.TOPIC_MIRRORING to ready)) }
        // Nobody touches the phone meanwhile. When its screen turns off, it locks, and Android ends the recording.
        launch { mirror.watcher.map { it != null }.collectLatest { if (it) keepScreenOn() } }
        withContext(Dispatchers.Default) { sessions.answerMirroring(mirror::show) }
    }
}

/** Keeps this phone unlocked while its user wants that. See [StayUnlocked]. */
class UnlockedService(private val stayUnlocked: StayUnlocked, private val control: PhoneControl) : BackgroundService {
    override suspend fun run() = stayUnlocked.isActive.collectLatest { if (it) control.keepUnlocked() }
}

/**
 * Does on this phone what the user of a Mac does with its screen there. Only the
 * Mac that sees the screen can, and only while it does: the phone's user allowed
 * exactly that.
 */
class ControlService(
    private val sessions: MacSessions,
    private val control: PhoneControl,
    private val mirror: PhoneMirror,
) : BackgroundService {
    override suspend fun run(): Unit = coroutineScope {
        launch { sessions.publish(mapOf(Subscribe.Topic.TOPIC_CONTROL to control.isAllowed.map(::controlStateMessage))) }
        launch(Dispatchers.Default) { control.run() }
        // Otherwise a finger could stay down when the connection is lost.
        launch { mirror.shown.map { it?.request }.distinctUntilChanged().collect { control.release() } }
        sessions.answerControl { request, input ->
            mirror.shown.value?.let { if (it.request === request) control.handle(input, it.size) }
        }
    }
}
