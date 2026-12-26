package com.orbynx.orbynx_android.devices.session

import com.orbynx.orbynx_android.communication.MessageChannel
import com.orbynx.orbynx_android.communication.SecureChannelError
import com.orbynx.orbynx_android.communication.isValid
import com.orbynx.orbynx_android.devices.storage.DeviceStorageManager
import com.orbynx.orbynx_android.shared.NetworkError
import com.orbynx.orbynx_android.shared.TCPConnection
import com.orbynx.protocol.DeviceDescription
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import com.orbynx.protocol.Subscribe
import com.orbynx.protocol.empty
import com.orbynx.protocol.helloOrNull
import com.orbynx.protocol.peerMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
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
    /** What Macs can use. No two of them take the same message or topic. */
    private val features: List<MacFeature> = emptyList(),
    /** Runs the handshake with a visitor. */
    private val openChannel: suspend (TCPConnection) -> MessageChannel,
) {
    private val lines = features.flatMap { it.lines }

    init {
        val types = lines.flatMap { it.types }
        val topics = features.flatMap { it.publishers.keys }
        require(types.size == types.toSet().size && topics.size == topics.toSet().size) { "Two features take the same" }
    }

    private class Session(val channel: MessageChannel, val queues: SessionQueues) {
        /** What the Mac subscribed to last. Not a state flow: asking for the same topics again sends them again. */
        val subscriptions = MutableSharedFlow<Set<Subscribe.Topic>>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }

    /** By the Mac's id. */
    private val sessions = MutableStateFlow<Map<String, Session>>(emptyMap())

    /** The ids of the Macs with an open session. */
    val connected: Flow<Set<String>> = sessions.map { it.keys }.distinctUntilChanged()

    /** Visitors that have not proven a linked key yet. */
    private val strangers = Semaphore(MAX_STRANGERS)

    /**
     * Runs the whole session with a visitor and returns when it is over. The
     * caller closes [visitor] then. Call it on an IO thread. It answers the
     * heartbeat, and lets the [features] answer what the Mac asks for.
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
        val session = Session(channel, SessionQueues(lines))
        // It replaces a session that this phone has not noticed is dead.
        sessions.getAndUpdate { it + (mac.id to session) }[mac.id]?.channel?.close()
        try {
            // Only now that `unlink` can find the session, so a Mac that is being removed never keeps one.
            if (!devices.describe(mac, channel.remotePublicKey)) return channel.send(NOT_LINKED)
            channel.send(peerMessage { hello = describeThisPhone() })
            serve(mac.id, session)
        } finally {
            forget(mac.id, session)
        }
    }

    /** Listens to the Mac, and does what it asks for meanwhile. If any of it fails, the session ends. */
    private suspend fun serve(macId: String, session: Session) = coroutineScope {
        // Each on its own, so that a feature never waits for another.
        for (feature in features) launch { publish(session, feature.publishers) }
        launch { session.queues.answer(session.channel::send) }
        try {
            listen(session)
        } finally {
            // At once: work that can't be cancelled, such as reading a slow folder, still has to end.
            forget(macId, session)
            session.channel.close()
        }
        coroutineContext.cancelChildren()
    }

    private fun forget(macId: String, session: Session) = sessions.update { if (it[macId] === session) it - macId else it }

    /** Answers the Mac until it says that it removed this phone. */
    private suspend fun listen(session: Session) {
        while (true) {
            val message = session.channel.receive(SILENCE_MILLIS)
            when (message.contentCase) {
                ContentCase.PING -> session.channel.send(PONG)
                ContentCase.SUBSCRIBE -> session.subscriptions.tryEmit(message.subscribe.topicsList.toSet())
                // The Mac stays listed until this phone's user removes it.
                ContentCase.NOT_LINKED -> return
                else -> requireContract(session.queues.add(message))
            }
        }
    }

    /** Ends the session with a Mac that doesn't follow the contract. */
    private fun requireContract(followsTheContract: Boolean) {
        if (!followsTheContract) throw SecureChannelError.UnexpectedMessage()
    }

    /**
     * Sends the Mac what it subscribed to. A new subscription stops the
     * old publishers but never a message on its way: cancelling `send` would
     * close the channel.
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
    }
}
