package com.orbynx.orbynx_android.devices.session

import com.orbynx.orbynx_android.communication.AlbumListRequest
import com.orbynx.orbynx_android.communication.DeviceDescription
import com.orbynx.orbynx_android.communication.FileDownloadRequest
import com.orbynx.orbynx_android.communication.FileListRequest
import com.orbynx.orbynx_android.communication.MessageChannel
import com.orbynx.orbynx_android.communication.NotificationCommand
import com.orbynx.orbynx_android.communication.NotificationImage
import com.orbynx.orbynx_android.communication.NotificationResult
import com.orbynx.orbynx_android.communication.PeerMessage
import com.orbynx.orbynx_android.communication.PhotoListRequest
import com.orbynx.orbynx_android.communication.SecureChannelError
import com.orbynx.orbynx_android.communication.MarkReadRequest
import com.orbynx.orbynx_android.communication.SendTextRequest
import com.orbynx.orbynx_android.communication.SendTextResult
import com.orbynx.orbynx_android.communication.Thumbnail
import com.orbynx.orbynx_android.communication.ThumbnailRequest
import com.orbynx.orbynx_android.devices.storage.DeviceStorageManager
import com.orbynx.orbynx_android.shared.NetworkError
import com.orbynx.orbynx_android.shared.TCPConnection
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
    private class Session(val channel: MessageChannel) {
        /** What the Mac subscribed to last. Not a state flow: asking for the same topics again sends them again. */
        val subscriptions = MutableSharedFlow<Set<String>>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

        /** Folders the Mac asked for and has not got yet. The newest matter most: its user has moved on from the others. */
        val fileRequests = Channel<FileListRequest>(MAX_FILE_REQUESTS, BufferOverflow.DROP_OLDEST)

        /** Files the Mac asked for, in this order. The first is being sent, and the first urgent one. One that the Mac cancels disappears. */
        val downloads = MutableStateFlow<List<FileDownloadRequest>>(emptyList())

        /** What the Mac wants with the notifications: a [PeerMessage.Command] or [PeerMessage.LoadImage], in its order. */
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
    }

    /** By the Mac's id. */
    private val sessions = MutableStateFlow<Map<String, Session>>(emptyMap())

    /** The ids of the Macs with an open session. */
    val connected: Flow<Set<String>> = sessions.map { it.keys }.distinctUntilChanged()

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
     * [sendFiles] the files it downloads, and [answerNotifications] does what
     * it wants with the notifications.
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
        val hello = channel.receive(HELLO_MILLIS) as? PeerMessage.Hello ?: throw SecureChannelError.UnexpectedMessage()
        val mac = devices.find(channel.remotePublicKey)
        if (mac == null) {
            channel.send(PeerMessage.NotLinked)
            return null
        }
        if (hello.device.id != mac.id || !hello.device.isValid(expectedKind = "computer")) {
            throw SecureChannelError.UnexpectedMessage()
        }
        return hello.device to channel
    }

    private suspend fun hold(mac: DeviceDescription, channel: MessageChannel) {
        val session = Session(channel)
        // It replaces a session that this phone has not noticed is dead.
        sessions.getAndUpdate { it + (mac.id to session) }[mac.id]?.channel?.close()
        try {
            // Only now that `unlink` can find the session, so a Mac that is being removed never keeps one.
            if (!devices.describe(mac, channel.remotePublicKey)) return channel.send(PeerMessage.NotLinked)
            channel.send(PeerMessage.Hello(describeThisPhone()))
            listen(session)
        } finally {
            sessions.update { if (it[mac.id] === session) it - mac.id else it }
        }
    }

    /** Answers the Mac until it says that it removed this phone. */
    private suspend fun listen(session: Session) {
        while (true) {
            when (val message = session.channel.receive(SILENCE_MILLIS)) {
                PeerMessage.Ping -> session.channel.send(PeerMessage.Pong)
                is PeerMessage.Subscribe -> session.subscriptions.tryEmit(message.topics.toSet())
                is PeerMessage.ListFiles -> session.fileRequests.trySend(message.request)
                is PeerMessage.Download -> {
                    val open = session.downloads.value
                    if (open.size >= FileDownloadRequest.MAX_OPEN || open.any { it.id == message.request.id }) {
                        throw SecureChannelError.UnexpectedMessage()
                    }
                    session.downloads.update { it + message.request }
                }
                is PeerMessage.CancelDownload -> session.downloads.update { all -> all.filter { it.id != message.id } }
                is PeerMessage.Command -> {
                    if (!message.command.isValid) throw SecureChannelError.UnexpectedMessage()
                    session.request(message)
                }
                is PeerMessage.LoadImage -> session.request(message)
                is PeerMessage.ListPhotos -> session.photoRequests.trySend(message.request)
                is PeerMessage.ListAlbums -> session.albumRequests.trySend(message.request)
                is PeerMessage.LoadThumbnail -> {
                    if (session.openThumbnailRequests.incrementAndGet() > ThumbnailRequest.MAX_OPEN) throw SecureChannelError.UnexpectedMessage()
                    session.thumbnailRequests.trySend(message.request)
                }
                is PeerMessage.ListConversations, is PeerMessage.ListTexts, is PeerMessage.ListContacts -> session.textRequests.trySend(message)
                is PeerMessage.MarkRead -> {
                    if (!message.request.isValid) throw SecureChannelError.UnexpectedMessage()
                    session.readMarks.trySend(message.request)
                }
                is PeerMessage.SendText -> {
                    if (!message.request.isValid || session.openOutgoingTexts.incrementAndGet() > SendTextRequest.MAX_OPEN) {
                        throw SecureChannelError.UnexpectedMessage()
                    }
                    session.outgoingTexts.trySend(message.request)
                }
                // The Mac stays listed until this phone's user removes it.
                PeerMessage.NotLinked -> return
                else -> throw SecureChannelError.UnexpectedMessage()
            }
        }
    }

    private fun Session.request(message: PeerMessage) {
        if (openNotificationRequests.incrementAndGet() > NotificationCommand.MAX_OPEN) throw SecureChannelError.UnexpectedMessage()
        notificationRequests.trySend(message)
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
    suspend fun publish(publishers: Map<String, Flow<PeerMessage>>) = forEachSession { publish(it, publishers) }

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
                        session.channel.send(PeerMessage.Preview(answer))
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
                        val request = session.downloads.mapNotNull { all -> all.find { it.urgent == isUrgent } }.first()
                        // Stops between two messages, never during one: that would close the channel.
                        read(request).takeWhile { request in session.downloads.value }.collect { session.channel.send(it) }
                        session.downloads.update { it - request }
                    }
                }
            }
        }
    }

    /**
     * Does what every connected Mac wants with the notifications, one after the
     * other, until cancelled. [perform] and [image] always have an answer.
     * Otherwise the same rules as [publish].
     */
    suspend fun answerNotifications(
        perform: suspend (NotificationCommand) -> NotificationResult,
        image: suspend (String) -> NotificationImage,
    ) = forEachSession { session ->
        for (request in session.notificationRequests) {
            val answer = when (request) {
                is PeerMessage.Command -> PeerMessage.NotificationAnswer(perform(request.command))
                is PeerMessage.LoadImage -> PeerMessage.Image(image(request.request.id))
                else -> continue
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
                session.channel.send(PeerMessage.TextResult(result))
            }
        }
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
    private suspend fun publish(session: Session, publishers: Map<String, Flow<PeerMessage>>) = session.subscriptions
        .flatMapLatest { topics -> publishers.filterKeys { it in topics }.values.merge() }
        .collect { session.channel.send(it) }

    /** Stops trusting a Mac, and tells it if it is connected. */
    suspend fun unlink(macId: String) = withContext(NonCancellable) {
        // Told first: without a linked Mac, the announcement ends, and every session with it.
        dismiss(macId)
        devices.revoke(macId)
        // It may have connected again in between.
        dismiss(macId)
    }

    private suspend fun dismiss(macId: String) {
        val channel = sessions.value[macId]?.channel ?: return
        try {
            withTimeoutOrNull(GOODBYE_MILLIS) { channel.send(PeerMessage.NotLinked) }
        } catch (_: NetworkError) {
            // It is gone already.
        } catch (_: SecureChannelError) {
            // The same.
        } finally {
            channel.close()
        }
    }

    private companion object {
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
