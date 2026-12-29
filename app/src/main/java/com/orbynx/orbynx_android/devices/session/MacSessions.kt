package com.orbynx.orbynx_android.devices.session

import com.orbynx.orbynx_android.communication.CallLimits
import com.orbynx.orbynx_android.communication.ControlLimits
import com.orbynx.orbynx_android.communication.FileLimits
import com.orbynx.orbynx_android.communication.MessageChannel
import com.orbynx.orbynx_android.communication.NotificationLimits
import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.PhotoLimits
import com.orbynx.orbynx_android.communication.SecureChannelError
import com.orbynx.orbynx_android.communication.TextLimits
import com.orbynx.orbynx_android.communication.downloadFailedMessage
import com.orbynx.orbynx_android.communication.isValid
import com.orbynx.orbynx_android.communication.withdrawOfferMessage
import com.orbynx.orbynx_android.devices.storage.DeviceStorageManager
import com.orbynx.orbynx_android.shared.NetworkError
import com.orbynx.orbynx_android.shared.TCPConnection
import com.orbynx.protocol.AlbumListRequest
import com.orbynx.protocol.CallListRequest
import com.orbynx.protocol.CallResult
import com.orbynx.protocol.ComputerState
import com.orbynx.protocol.DeviceDescription
import com.orbynx.protocol.FileDownloadFailure
import com.orbynx.protocol.FileDownloadRequest
import com.orbynx.protocol.FileEntry
import com.orbynx.protocol.FileListRequest
import com.orbynx.protocol.FileOffer
import com.orbynx.protocol.MarkReadRequest
import com.orbynx.protocol.MirrorFrameReceived
import com.orbynx.protocol.NotificationImage
import com.orbynx.protocol.NotificationResult
import com.orbynx.protocol.OfferEnded
import com.orbynx.protocol.PageRequest
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import com.orbynx.protocol.PhotoListRequest
import com.orbynx.protocol.SendTextRequest
import com.orbynx.protocol.SendTextResult
import com.orbynx.protocol.Subscribe
import com.orbynx.protocol.Thumbnail
import com.orbynx.protocol.ThumbnailRequest
import com.orbynx.protocol.empty
import com.orbynx.protocol.helloOrNull
import com.orbynx.protocol.peerMessage
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A Mac wants to see this phone's screen. */
class MirrorRequest(val id: Int, /** Its name. */ val mac: String) {
    private val _received = MutableStateFlow<MirrorFrameReceived>(MirrorFrameReceived.getDefaultInstance())
    /** The last frame that the Mac has got. Its number is 0 before the first. */
    val received: StateFlow<MirrorFrameReceived> = _received.asStateFlow()

    fun received(frame: MirrorFrameReceived) {
        _received.value = frame
    }
}

/** A Mac wants to send files to this phone, which loads them one by one. */
class MacOffer(
    val macId: String,
    /** Its name. */
    val mac: String,
    val offer: FileOffer,
    /** Loads the file with this number, from 1 on, like [MacSessions.download]. */
    val load: suspend (number: Int, offset: Long, FileReceiver) -> Unit,
) {
    /** The Mac's user took it back. Otherwise, one that is cancelled comes again with the next session. */
    @Volatile var isWithdrawn = false
}

/** Files of this phone for a Mac, which loads them one by one. */
class OfferedFiles(
    val offer: FileOffer,
    /** The whole answer to a request for one of them. Never fails. */
    val read: (FileDownloadRequest) -> Flow<PeerMessage>,
)

/**
 * The open sessions with linked Macs. A Mac always opens them: this phone only
 * answers. A finished handshake proves which key the Mac holds, and only a key
 * that is stored here gets a session.
 */
class MacSessions(
    private val devices: DeviceStorageManager,
    /** Blocking. */
    private val describeThisPhone: () -> DeviceDescription,
    /** Runs the handshake with a visitor. */
    private val openChannel: suspend (TCPConnection) -> MessageChannel,
) {
    private class Session(val macName: String, val channel: MessageChannel) {
        /** What the Mac subscribed to last. Not a state flow: asking for the same topics again sends them again. */
        val subscriptions = MutableSharedFlow<Set<Subscribe.Topic>>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

        /** Folders the Mac asked for and has not got yet. The newest matter most: its user has moved on from the others. */
        val fileRequests = Channel<FileListRequest>(MAX_FILE_REQUESTS, BufferOverflow.DROP_OLDEST)

        /** Files the Mac asked for, in this order. The first is being sent, and the first urgent one. One that the Mac cancels disappears. */
        val downloads = MutableStateFlow<List<FileDownloadRequest>>(emptyList())

        /** What the Mac wants with the notifications: a command or a request for a picture, in its order. */
        val notificationRequests = Channel<PeerMessage>(Channel.UNLIMITED)

        /** Those without an answer yet. */
        val openNotificationRequests = AtomicInteger()

        /** Pages of the photos, like [fileRequests]. */
        val photoRequests = Channel<PhotoListRequest>(MAX_FILE_REQUESTS, BufferOverflow.DROP_OLDEST)

        /** Pages of the albums, like [fileRequests]. */
        val albumRequests = Channel<AlbumListRequest>(MAX_FILE_REQUESTS, BufferOverflow.DROP_OLDEST)

        val thumbnailRequests = Channel<ThumbnailRequest>(Channel.UNLIMITED)

        /** Those without an answer yet. */
        val openThumbnailRequests = AtomicInteger()

        /** Pages of the conversations, the texts in one, or the contacts, like [fileRequests]. */
        val textRequests = Channel<PeerMessage>(MAX_FILE_REQUESTS, BufferOverflow.DROP_OLDEST)

        /** What the Mac's user has seen, like [fileRequests]. */
        val readMarks = Channel<MarkReadRequest>(MAX_FILE_REQUESTS, BufferOverflow.DROP_OLDEST)

        /** Texts to send, in the Mac's order. None may get lost. */
        val outgoingTexts = Channel<SendTextRequest>(Channel.UNLIMITED)

        /** Those without an answer yet. */
        val openOutgoingTexts = AtomicInteger()

        /** Pages of the calls, like [fileRequests]. */
        val callListRequests = Channel<CallListRequest>(MAX_FILE_REQUESTS, BufferOverflow.DROP_OLDEST)

        /** What the Mac's user wants with calls, in this order. None may get lost. */
        val callRequests = Channel<PeerMessage>(Channel.UNLIMITED)

        /** Those without an answer yet. */
        val openCallRequests = AtomicInteger()

        /** `null` while the Mac doesn't want to see the screen. */
        val mirror = MutableStateFlow<MirrorRequest?>(null)

        /** The files that the Mac wants to send. `null` after it took them back. Only `listen` changes it. */
        val offer = MutableStateFlow<MacOffer?>(null)

        /** Whether the Mac can take files. An older one never says so, and would end the session. */
        val takesFiles = MutableStateFlow(false)

        /** The files that this phone wants to send. `null` when that is over. */
        val sending = MutableStateFlow<Sending?>(null)

        /** There is one at a time. */
        val sendingTurn = Mutex()

        /** What this phone asks the Mac for. */
        val requests = MacRequests()

        /** What the Mac's user does with the screen of a request: touch, keys and text, in this order. None may get lost. */
        val inputs = Channel<Pair<MirrorRequest, PeerMessage>>(ControlLimits.MAX_WAITING)
    }

    private class Sending(val files: OfferedFiles) {
        val end = CompletableDeferred<OfferEnded>()
    }

    /** By the Mac's id. */
    private val sessions = MutableStateFlow<Map<String, Session>>(emptyMap())

    /** The ids of the Macs with an open session. */
    val connected: Flow<Set<String>> = sessions.map { it.keys }.distinctUntilChanged()

    private val _computers = MutableStateFlow<Map<String, ComputerState>>(emptyMap())

    /** What the Macs said last about themselves, by id. It stays after they left, until they are removed. */
    val computers: StateFlow<Map<String, ComputerState>> = _computers.asStateFlow()

    /**
     * The ids of the Macs that can be asked for files now. An older Mac app
     * says nothing about itself, and would end the session.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val answering: Flow<Set<String>> = sessions
        .flatMapLatest { open ->
            if (open.isEmpty()) flowOf(emptySet())
            else combine(open.map { (id, session) -> session.requests.isAllowed.map { if (it) id else null } }) { it.filterNotNull().toSet() }
        }
        .distinctUntilChanged()

    /** The ids of the Macs that can take files from this phone now. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val takingFiles: Flow<Set<String>> = sessions
        .flatMapLatest { open ->
            if (open.isEmpty()) flowOf(emptySet())
            else combine(open.map { (id, session) -> session.takesFiles.map { if (it) id else null } }) { it.filterNotNull().toSet() }
        }
        .distinctUntilChanged()

    /** Whether a Mac waits for the rest of a file. It stays `true` for a moment, so that it doesn't flicker between files. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val isSending: Flow<Boolean> = sessions
        .flatMapLatest { open ->
            if (open.isEmpty()) flowOf(false)
            else combine(open.values.map { it.downloads }) { all -> all.any { it.isNotEmpty() } }
        }
        .distinctUntilChanged()
        .transformLatest {
            if (!it) delay(SENDING_LINGER_MILLIS)
            emit(it)
        }
        .onStart { emit(false) }
        .distinctUntilChanged()

    /** Visitors that have not proven a linked key yet. */
    private val strangers = Semaphore(MAX_STRANGERS)

    /**
     * Runs the whole session with a visitor and returns when it is over. The
     * caller closes [visitor] then. Call it on an IO thread. It answers the
     * heartbeat. [publish] sends what the Mac subscribed to, [answerFiles] the
     * folders it asks for, [answerPhotos] the photos, [answerTexts] the texts,
     * [sendFiles] the files it downloads, [answerMirroring] shows it the
     * screen, [answerControl] does what its user does there, [answerCalls]
     * handles calls, and
     * [answerNotifications] does what it wants with the notifications.
     * [sendRequests] asks it for something in turn, [answerOffers] takes
     * the files that it sends, and [sendOffered] sends it those of [offer].
     */
    suspend fun answer(visitor: TCPConnection) {
        if (!strangers.tryAcquire()) return
        try {
            val (mac, channel) = try {
                meet(visitor)
            } finally {
                strangers.release()
            } ?: return
            hold(mac, channel)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // It left, could not prove who it is, broke the protocol, or could
            // not be saved. Only this session ends, and a Mac tries again.
        }
    }

    /** The Mac behind [visitor] and what it says about itself, or `null` if it is not linked. */
    private suspend fun meet(visitor: TCPConnection): Pair<DeviceDescription, MessageChannel>? {
        val channel = openChannel(visitor)
        // Read first in any case: closing with unread data could destroy the answer on its way.
        val hello = channel.receive(HELLO_MILLIS).helloOrNull ?: throw SecureChannelError.UnexpectedMessage()
        val mac = devices.find(channel.remotePublicKey)
        if (mac == null) {
            channel.send(NOT_LINKED)
            return null
        }
        requireContract(hello.id == mac.id && hello.isValid(expectedKind = DeviceDescription.Kind.KIND_COMPUTER))
        return hello to channel
    }

    private suspend fun hold(mac: DeviceDescription, channel: MessageChannel) {
        val session = Session(mac.name, channel)
        // It replaces a session that this phone has not noticed is dead.
        sessions.getAndUpdate { it + (mac.id to session) }[mac.id]?.channel?.close()
        try {
            // Only now that `unlink` can find the session, so a Mac that is being removed never keeps one.
            if (!devices.describe(mac, channel.remotePublicKey)) return channel.send(NOT_LINKED)
            channel.send(peerMessage { hello = describeThisPhone() })
            listen(mac.id, session)
        } finally {
            session.requests.end()
            session.sending.value?.end?.completeExceptionally(MacFileError.Disconnected())
            sessions.update { if (it[mac.id] === session) it - mac.id else it }
        }
    }

    /** Answers the Mac until it says that it removed this phone. */
    private suspend fun listen(macId: String, session: Session) {
        while (true) {
            val message = session.channel.receive(SILENCE_MILLIS)
            when (message.contentCase) {
                ContentCase.PING -> session.channel.send(PONG)
                ContentCase.SUBSCRIBE -> {
                    val topics = message.subscribe.topicsList.toSet()
                    session.subscriptions.tryEmit(topics)
                    // Nothing to publish: it only says that the Mac can do it.
                    session.takesFiles.value = Subscribe.Topic.TOPIC_PHONE_OFFERS in topics
                }
                ContentCase.LIST_FILES -> {
                    requireContract(message.listFiles.hasPage())
                    session.fileRequests.trySend(message.listFiles)
                }
                ContentCase.DOWNLOAD_FILE -> {
                    val open = session.downloads.value
                    val request = message.downloadFile
                    // Offered files have a line of their own.
                    requireContract(open.count { it.hasOffered() == request.hasOffered() } < FileLimits.MAX_OPEN && open.none { it.id == request.id })
                    val offer = session.sending.value?.files?.offer
                    if (request.hasOffered() && request.offered.offer == offer?.id) {
                        requireContract(request.offered.number in 1..offer.files && request.offset >= 0)
                    }
                    session.downloads.update { it + request }
                }
                ContentCase.CANCEL_DOWNLOAD -> session.downloads.update { all -> all.filter { it.id != message.cancelDownload.id } }
                ContentCase.DISMISS_NOTIFICATIONS -> {
                    requireContract(message.dismissNotifications.isValid)
                    session.request(message)
                }
                ContentCase.PRESS_NOTIFICATION -> {
                    requireContract(message.pressNotification.isValid)
                    session.request(message)
                }
                ContentCase.SNOOZE_NOTIFICATION -> {
                    requireContract(message.snoozeNotification.isValid)
                    session.request(message)
                }
                ContentCase.LOAD_IMAGE -> session.request(message)
                ContentCase.LIST_PHOTOS -> {
                    requireContract(message.listPhotos.hasPage())
                    session.photoRequests.trySend(message.listPhotos)
                }
                ContentCase.LIST_ALBUMS -> {
                    requireContract(message.listAlbums.hasPage())
                    session.albumRequests.trySend(message.listAlbums)
                }
                ContentCase.LOAD_THUMBNAIL -> {
                    requireContract(session.openThumbnailRequests.incrementAndGet() <= PhotoLimits.MAX_OPEN_THUMBNAILS)
                    session.thumbnailRequests.trySend(message.loadThumbnail)
                }
                ContentCase.LIST_CONVERSATIONS -> {
                    requireContract(message.listConversations.hasPage())
                    session.textRequests.trySend(message)
                }
                ContentCase.LIST_TEXTS -> {
                    requireContract(message.listTexts.hasPage())
                    session.textRequests.trySend(message)
                }
                ContentCase.LIST_CONTACTS -> {
                    requireContract(message.listContacts.hasPage())
                    session.textRequests.trySend(message)
                }
                ContentCase.MARK_READ -> {
                    requireContract(message.markRead.isValid)
                    session.readMarks.trySend(message.markRead)
                }
                ContentCase.SEND_TEXT -> {
                    requireContract(message.sendText.isValid && session.openOutgoingTexts.incrementAndGet() <= TextLimits.MAX_OPEN)
                    session.outgoingTexts.trySend(message.sendText)
                }
                ContentCase.START_MIRROR -> session.mirror.value = MirrorRequest(message.startMirror.id, session.macName)
                ContentCase.STOP_MIRROR -> session.mirror.update { if (it?.id == message.stopMirror.id) null else it }
                // One that is over still gets a few answers.
                ContentCase.MIRROR_FRAME_RECEIVED -> session.mirror.value?.let {
                    if (it.id == message.mirrorFrameReceived.id) it.received(message.mirrorFrameReceived)
                }
                ContentCase.TOUCH_SCREEN -> {
                    requireContract(message.touchScreen.isValid)
                    session.control(message.touchScreen.id, message)
                }
                ContentCase.PRESS_KEY -> session.control(message.pressKey.id, message)
                ContentCase.TYPE_TEXT -> {
                    requireContract(message.typeText.isValid)
                    session.control(message.typeText.id, message)
                }
                ContentCase.LIST_CALLS -> {
                    requireContract(message.listCalls.hasPage())
                    session.callListRequests.trySend(message.listCalls)
                }
                ContentCase.PLACE_CALL -> {
                    requireContract(message.placeCall.isValid)
                    session.handleCall(message)
                }
                ContentCase.CONTROL_CALL -> {
                    requireContract(message.controlCall.isValid)
                    session.handleCall(message)
                }
                ContentCase.CHANGE_CALL_AUDIO -> {
                    requireContract(message.changeCallAudio.isValid)
                    session.handleCall(message)
                }
                ContentCase.COMPUTER_STATE -> {
                    requireContract(message.computerState.isValid)
                    // Not after `unlink`, which forgets it.
                    if (sessions.value[macId] === session) _computers.update { it + (macId to message.computerState) }
                    session.requests.allow()
                }
                ContentCase.OFFER_FILES -> {
                    val offer = message.offerFiles
                    requireContract(offer.isValid)
                    // There is one at a time, so an earlier one is over.
                    session.offer.value?.isWithdrawn = true
                    session.offer.value = MacOffer(macId, session.macName, offer) { number, offset, receiver ->
                        session.requests.collect(offer.id, number, offset, receiver)
                    }
                }
                ContentCase.WITHDRAW_OFFER -> session.offer.value?.let {
                    if (it.offer.id == message.withdrawOffer.id) {
                        it.isWithdrawn = true
                        session.offer.value = null
                    }
                }
                ContentCase.OFFER_ENDED -> {
                    requireContract(message.offerEnded.skipped >= 0)
                    // One about an older offer is ignored.
                    session.sending.value?.takeIf { it.files.offer.id == message.offerEnded.id }?.let {
                        session.endSending(it)
                        it.end.complete(message.offerEnded)
                    }
                }
                // Blocking: while a part is written, nothing more is read. So the network slows the Mac down to the speed of the storage.
                ContentCase.FILES, ContentCase.FILES_FAILED, ContentCase.FILE_START, ContentCase.FILE_DATA, ContentCase.FILE_END,
                ContentCase.DOWNLOAD_FAILED -> requireContract(session.requests.handle(message))
                // The Mac stays listed until this phone's user removes it.
                ContentCase.NOT_LINKED -> return
                else -> throw SecureChannelError.UnexpectedMessage()
            }
        }
    }

    /** @return whether it was still open. What the Mac asked for and has not got yet is not sent any more. */
    private fun Session.endSending(files: Sending): Boolean {
        if (!sending.compareAndSet(files, null)) return false
        downloads.update { all -> all.filterNot { it.hasOffered() && it.offered.offer == files.files.offer.id } }
        return true
    }

    private fun Session.request(message: PeerMessage) {
        requireContract(openNotificationRequests.incrementAndGet() <= NotificationLimits.MAX_OPEN)
        notificationRequests.trySend(message)
    }

    private fun Session.handleCall(message: PeerMessage) {
        requireContract(openCallRequests.incrementAndGet() <= CallLimits.MAX_OPEN)
        callRequests.trySend(message)
    }

    /** One for a screen that the Mac has stopped, or never asked for, is ignored. */
    private fun Session.control(screen: Int, message: PeerMessage) {
        val request = mirror.value?.takeIf { it.id == screen } ?: return
        requireContract(inputs.trySend(request to message).isSuccess)
    }

    /** Ends the session with a Mac that doesn't follow the contract. */
    private fun requireContract(followsTheContract: Boolean) {
        if (!followsTheContract) throw SecureChannelError.UnexpectedMessage()
    }

    /**
     * Sends every connected Mac what it subscribed to, until cancelled. Without
     * it, sessions stay open but carry no data. Cancelling it can end a
     * session, if a message is on its way.
     *
     * [publishers] are flows by topic. Each starts with the current value and
     * never fails, because that would end the session. More than one can
     * publish at a time, with different topics.
     */
    suspend fun publish(publishers: Map<Subscribe.Topic, Flow<PeerMessage>>) = forEachSession { publish(it, publishers) }

    /**
     * Answers every connected Mac that asks for a folder, until cancelled.
     * [list] always has an answer. Apart from [answer], because a slow folder
     * must not hold up the heartbeat. Otherwise the same rules as [publish].
     */
    suspend fun answerFiles(list: suspend (FileListRequest) -> PeerMessage) = forEachSession { session ->
        for (request in session.fileRequests) session.channel.send(list(request))
    }

    /**
     * Answers every connected Mac that asks for albums or photos, until
     * cancelled. [albums], [list] and [thumbnail] always have an answer.
     * Several thumbnails are made at a time. Otherwise the same rules as
     * [publish].
     */
    suspend fun answerPhotos(
        albums: suspend (AlbumListRequest) -> PeerMessage,
        list: suspend (PhotoListRequest) -> PeerMessage,
        thumbnail: suspend (ThumbnailRequest) -> Thumbnail,
    ) = forEachSession { session ->
        coroutineScope {
            launch { for (request in session.albumRequests) session.channel.send(albums(request)) }
            launch { for (request in session.photoRequests) session.channel.send(list(request)) }
            repeat(THUMBNAILS_AT_ONCE) {
                launch {
                    for (request in session.thumbnailRequests) {
                        val answer = thumbnail(request)
                        // Before the answer, because the Mac may ask for the next one at once.
                        session.openThumbnailRequests.decrementAndGet()
                        session.channel.send(peerMessage { this.thumbnail = answer })
                    }
                }
            }
        }
    }

    /**
     * Sends every connected Mac the files it asks for, one after the other,
     * until cancelled. The urgent ones have a line of their own. [read] is the whole answer to a request, and never
     * fails. The heartbeat and other answers go in between its messages.
     * Otherwise the same rules as [publish].
     */
    suspend fun sendFiles(read: (FileDownloadRequest) -> Flow<PeerMessage>) = forEachSession { session ->
        coroutineScope {
            for (isUrgent in listOf(true, false)) {
                launch {
                    while (true) {
                        val request = session.downloads.mapNotNull { all -> all.find { !it.hasOffered() && it.urgent == isUrgent } }.first()
                        session.answerDownload(request, read(request))
                    }
                }
            }
        }
    }

    /** Stops between two messages if the Mac cancels it, never during one: that would close the channel. */
    private suspend fun Session.answerDownload(request: FileDownloadRequest, answer: Flow<PeerMessage>) {
        answer.takeWhile { request in downloads.value }.collect { channel.send(it) }
        downloads.update { it - request }
    }

    /**
     * Offers files to a Mac, and returns how that ended. Only one that is in
     * [takingFiles] can take them. Cancelling it takes the files back. After
     * [MacFileError.Disconnected], offer the same ones again: the Mac goes on
     * where it was. It needs [sendRequests] and [sendOffered].
     */
    @Throws(MacFileError::class)
    suspend fun offer(macId: String, files: OfferedFiles): OfferEnded {
        val session = sessions.value[macId]?.takeIf { it.takesFiles.value } ?: throw MacFileError.Offline()
        return session.sendingTurn.withLock {
            val sending = Sending(files)
            session.sending.value = sending
            try {
                // `listen` ends the session's requests first, and then what is in `sending`. So one of both notices it.
                if (session.requests.outgoing.trySend(peerMessage { offerFiles = files.offer }).isFailure) throw MacFileError.Disconnected()
                sending.end.await()
            } finally {
                // Still open: the user stopped it, or the session is over. Then nobody hears this.
                if (session.endSending(sending)) session.requests.outgoing.trySend(withdrawOfferMessage(files.offer.id))
            }
        }
    }

    /** Sends every connected Mac the files of [offer] that it asks for, one after the other, until cancelled. Otherwise the same rules as [publish]. */
    suspend fun sendOffered() = forEachSession { session ->
        while (true) {
            val request = session.downloads.mapNotNull { all -> all.find { it.hasOffered() } }.first()
            val files = session.sending.value?.files?.takeIf { it.offer.id == request.offered.offer }
            // It was on its way when the offer ended.
            val answer = files?.read(request) ?: flowOf(downloadFailedMessage(request.id, FileDownloadFailure.Reason.REASON_NOT_FOUND))
            session.answerDownload(request, answer)
        }
    }

    /**
     * Does what every connected Mac wants with the notifications, one after the
     * other, until cancelled. [perform] and [image] always have an answer.
     * Otherwise the same rules as [publish].
     */
    suspend fun answerNotifications(
        perform: suspend (PeerMessage) -> NotificationResult,
        image: suspend (String) -> NotificationImage,
    ) = forEachSession { session ->
        for (request in session.notificationRequests) {
            val answer = if (request.hasLoadImage()) {
                val picture = image(request.loadImage.id)
                peerMessage { this.image = picture }
            } else {
                val result = perform(request)
                peerMessage { notificationResult = result }
            }
            // Before the answer, because the Mac may use it for the next request at once.
            session.openNotificationRequests.decrementAndGet()
            session.channel.send(answer)
        }
    }

    /**
     * Answers every connected Mac that asks for conversations, texts or
     * contacts, remembers what its user has seen ([markRead]), and sends the
     * texts that they write, one after the other, until cancelled. [list] and
     * [send] always have an answer. Sending can
     * take long, so it holds up nothing else. Otherwise the same rules as
     * [publish].
     */
    suspend fun answerTexts(
        list: suspend (PeerMessage) -> PeerMessage,
        markRead: suspend (MarkReadRequest) -> Unit,
        send: suspend (SendTextRequest) -> SendTextResult,
    ) = forEachSession { session ->
        coroutineScope {
            launch { for (request in session.textRequests) session.channel.send(list(request)) }
            launch { for (request in session.readMarks) markRead(request) }
            for (request in session.outgoingTexts) {
                val result = send(request)
                // Before the answer, because the Mac may send the next one at once.
                session.openOutgoingTexts.decrementAndGet()
                session.channel.send(peerMessage { textResult = result })
            }
        }
    }

    /**
     * Shows the screen to every connected Mac that asks for it, until
     * cancelled. [show] is the whole answer to a request, and never fails. It
     * is cancelled when the Mac wants to stop, or asks again. Other messages go
     * in between the frames. Otherwise the same rules as [publish].
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun answerMirroring(show: (MirrorRequest) -> Flow<PeerMessage>) = forEachSession { session ->
        session.mirror
            // Stops [show], but never a message on its way: that would close the channel.
            .flatMapLatest { request -> if (request == null) emptyFlow() else show(request) }
            // Otherwise frames would wait here, where nobody counts them.
            .buffer(Channel.RENDEZVOUS)
            .collect { session.channel.send(it) }
    }

    /**
     * Hands over what the users of the connected Macs do with this phone's
     * screen, in their order, until cancelled. [perform] never fails, and
     * decides whether the request's screen is shown at all. Otherwise the same
     * rules as [publish].
     */
    suspend fun answerControl(perform: suspend (MirrorRequest, PeerMessage) -> Unit) = forEachSession { session ->
        for ((request, message) in session.inputs) perform(request, message)
    }

    /**
     * Answers every connected Mac that asks for the history of calls, and
     * carries out what its user wants with calls, one after the other, until
     * cancelled. [list] and [perform] always have an answer. The history can
     * be long, so it holds up nothing else. Otherwise the same rules as
     * [publish].
     */
    suspend fun answerCalls(
        list: suspend (CallListRequest) -> PeerMessage,
        perform: suspend (PeerMessage) -> CallResult,
    ) = forEachSession { session ->
        coroutineScope {
            launch { for (request in session.callListRequests) session.channel.send(list(request)) }
            for (request in session.callRequests) {
                val result = perform(request)
                // Before the answer, because the Mac may use it for the next request at once.
                session.openCallRequests.decrementAndGet()
                session.channel.send(peerMessage { callResult = result })
            }
        }
    }

    /** One page of a folder that a Mac shares. */
    @Throws(MacFileError::class)
    suspend fun files(macId: String, path: String, page: PageRequest): Page<FileEntry> =
        (sessions.value[macId]?.requests ?: throw MacFileError.Offline()).list(path, page)

    /** Loads a file of a Mac, from [offset] on. Returns once [receiver] has all of it. Cancelling it tells the Mac to stop. */
    @Throws(MacFileError::class)
    suspend fun download(macId: String, path: String, offset: Long, receiver: FileReceiver) =
        (sessions.value[macId]?.requests ?: throw MacFileError.Offline()).download(path, offset, receiver)

    /** Sends what [files] and [download] ask for, until cancelled. Otherwise the same rules as [publish]. */
    suspend fun sendRequests() = forEachSession { session ->
        for (request in session.requests.outgoing) session.channel.send(request)
    }

    /**
     * Takes the files that connected Macs offer, until cancelled. [receive]
     * loads them and returns how that ended. It never fails, and is cancelled
     * when the Mac takes the offer back or leaves. It needs [sendRequests].
     * Otherwise the same rules as [publish].
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun answerOffers(receive: suspend (MacOffer) -> OfferEnded) = forEachSession { session ->
        session.offer
            // Stops [receive], but never a message on its way: that would close the channel.
            .mapLatest { offer -> offer?.let { receive(it) } }
            .filterNotNull()
            .buffer(Channel.RENDEZVOUS)
            .collect { session.channel.send(peerMessage { offerEnded = it }) }
    }

    /** Runs [work] for each session while it is open. If it fails, only that session ends. */
    private suspend fun forEachSession(work: suspend (Session) -> Unit): Unit = coroutineScope {
        val jobs = HashMap<Session, Job>()
        sessions.collect { current ->
            val open = current.values.toSet()
            (jobs.keys - open).forEach { jobs.remove(it)?.cancel() }
            open.forEach { session ->
                jobs.getOrPut(session) {
                    launch {
                        try {
                            work(session)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // `listen` fails now. A Mac tries again.
                            session.channel.close()
                        }
                    }
                }
            }
        }
    }

    /**
     * A new subscription stops the old publishers but never a message on its
     * way: cancelling `send` would close the channel.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun publish(session: Session, publishers: Map<Subscribe.Topic, Flow<PeerMessage>>) = session.subscriptions
        .flatMapLatest { topics -> publishers.filterKeys { it in topics }.values.merge() }
        .collect { session.channel.send(it) }

    /** Stops trusting a Mac, and tells it if it is connected. */
    suspend fun unlink(macId: String) = withContext(NonCancellable) {
        // Told first: without a linked Mac, the announcement ends, and every session with it.
        dismiss(macId)
        devices.revoke(macId)
        // It may have connected again in between.
        dismiss(macId)
        _computers.update { it - macId }
    }

    private suspend fun dismiss(macId: String) {
        val channel = sessions.value[macId]?.channel ?: return
        try {
            withTimeoutOrNull(GOODBYE_MILLIS) { channel.send(NOT_LINKED) }
        } catch (_: NetworkError) {
            // It is gone already.
        } catch (_: SecureChannelError) {
            // The same.
        } finally {
            channel.close()
        }
    }

    private companion object {
        val PONG = peerMessage { pong = empty { } }
        val NOT_LINKED = peerMessage { notLinked = empty { } }

        const val HELLO_MILLIS = 10_000L

        /** The Mac sends something every 10 seconds. Shared contract. */
        const val SILENCE_MILLIS = 25_000L

        /** A Mac that no longer answers must not delay its removal. */
        const val GOODBYE_MILLIS = 1_000L
        const val MAX_STRANGERS = 4
        const val MAX_FILE_REQUESTS = 8
        const val THUMBNAILS_AT_ONCE = 4
        const val SENDING_LINGER_MILLIS = 1_000L
    }
}
