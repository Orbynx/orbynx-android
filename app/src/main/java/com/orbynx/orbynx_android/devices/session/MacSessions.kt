package com.orbynx.orbynx_android.devices.session

import com.orbynx.orbynx_android.communication.DeviceDescription
import com.orbynx.orbynx_android.communication.MessageChannel
import com.orbynx.orbynx_android.communication.PeerMessage
import com.orbynx.orbynx_android.communication.SecureChannelError
import com.orbynx.orbynx_android.devices.storage.DeviceStorageManager
import com.orbynx.orbynx_android.shared.NetworkError
import com.orbynx.orbynx_android.shared.TCPConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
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
    /**
     * What Macs can subscribe to, by topic. Each flow starts with the current
     * value and never fails, because that would end the session.
     */
    private val publishers: Map<String, Flow<PeerMessage>> = emptyMap(),
    /** Runs the handshake with a visitor. */
    private val openChannel: suspend (TCPConnection) -> MessageChannel,
) {
    /** By the Mac's id. */
    private val sessions = MutableStateFlow<Map<String, MessageChannel>>(emptyMap())

    /** The ids of the Macs with an open session. */
    val connected: Flow<Set<String>> = sessions.map { it.keys }.distinctUntilChanged()

    /** Visitors that have not proven a linked key yet. */
    private val strangers = Semaphore(MAX_STRANGERS)

    /**
     * Runs the whole session with a visitor and returns when it is over. The
     * caller closes [visitor] then. Call it on an IO thread.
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
        // It replaces a session that this phone has not noticed is dead.
        sessions.getAndUpdate { it + (mac.id to channel) }[mac.id]?.close()
        try {
            // Only now that `unlink` can find the session, so a Mac that is being removed never keeps one.
            if (!devices.describe(mac, channel.remotePublicKey)) return channel.send(PeerMessage.NotLinked)
            channel.send(PeerMessage.Hello(describeThisPhone()))
            coroutineScope {
                // Not a state flow: asking for the same topics again sends them again.
                val subscriptions = MutableSharedFlow<Set<String>>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
                val publishing = launch { publish(subscriptions, channel) }
                listen(channel) { subscriptions.tryEmit(it) }
                publishing.cancel()
            }
        } finally {
            sessions.update { if (it[mac.id] === channel) it - mac.id else it }
        }
    }

    /** Answers the Mac until it says that it removed this phone. */
    private suspend fun listen(channel: MessageChannel, onSubscribe: (Set<String>) -> Unit) {
        while (true) {
            when (val message = channel.receive(SILENCE_MILLIS)) {
                PeerMessage.Ping -> channel.send(PeerMessage.Pong)
                is PeerMessage.Subscribe -> onSubscribe(message.topics.toSet())
                // The Mac stays listed until this phone's user removes it.
                PeerMessage.NotLinked -> return
                else -> throw SecureChannelError.UnexpectedMessage()
            }
        }
    }

    /**
     * Sends what the Mac subscribed to last. A new subscription stops the old
     * publishers but never a message on its way: cancelling `send` would close
     * the channel.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun publish(subscriptions: Flow<Set<String>>, channel: MessageChannel) = subscriptions
        .flatMapLatest { topics -> publishers.filterKeys { it in topics }.values.merge() }
        .collect { channel.send(it) }

    /** Stops trusting a Mac, and tells it if it is connected. */
    suspend fun unlink(macId: String) = withContext(NonCancellable) {
        // Told first: without a linked Mac, the announcement ends, and every session with it.
        dismiss(macId)
        devices.revoke(macId)
        // It may have connected again in between.
        dismiss(macId)
    }

    private suspend fun dismiss(macId: String) {
        val channel = sessions.value[macId] ?: return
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
    }
}
