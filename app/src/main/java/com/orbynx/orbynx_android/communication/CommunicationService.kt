package com.orbynx.orbynx_android.communication

import com.orbynx.orbynx_android.shared.NetworkError
import com.orbynx.orbynx_android.shared.TCPConnection
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

sealed interface ConnectionState {
    /** [error] tells why the last connection ended, if this side did not end it. */
    data class Disconnected(val error: NetworkError? = null) : ConnectionState
    data object Connecting : ConnectionState

    /** Connected is not trusted: nothing has authenticated the peer yet. */
    data class Connected(val host: String, val port: Int) : ConnectionState
}

/**
 * Owns the single connection to a Mac and exchanges messages on it. The rest
 * of the app never touches a [TCPConnection].
 *
 * Messages are plain bytes for now. The Noise session will encrypt them here,
 * without changing the callers.
 *
 * @param scope runs the read loop. Use a scope confined to one thread (the
 *   app uses the main thread); all functions must be called on it.
 * @param connectionTo makes an unopened connection to a host and port.
 */
class CommunicationService(
    private val scope: CoroutineScope,
    private val connectionTo: (host: String, port: Int) -> TCPConnection,
) {
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected())
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private class Link(val connection: TCPConnection) {
        /** Received messages. Closed with the error that ended the connection. */
        val incoming = Channel<ByteArray>(capacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }

    private var link: Link? = null
    private val exchangeLock = Mutex()

    /** Connects, replacing any open connection. Throws a [NetworkError]. */
    suspend fun connect(host: String, port: Int) {
        disconnect()
        _state.value = ConnectionState.Connecting
        val link = try {
            Link(connectionTo(host, port))
        } catch (e: IOException) {
            val error = NetworkError.Failed(e)
            _state.value = ConnectionState.Disconnected(error)
            throw error
        }
        this.link = link
        try {
            link.connection.open()
        } catch (e: NetworkError) {
            end(link, e)
            throw e
        } catch (e: CancellationException) {
            end(link, null)
            throw e
        }
        // `disconnect` or another `connect` ran while this one was opening.
        if (this.link !== link) {
            link.connection.close()
            throw NetworkError.ConnectionClosed()
        }
        _state.value = ConnectionState.Connected(host, port)
        scope.launch { readLoop(link) }
    }

    /**
     * Sends [message] and returns the next message from the Mac. One exchange
     * runs at a time. Any error ends the connection, because a late reply
     * would be taken for the answer to the next message.
     */
    suspend fun exchange(message: ByteArray, timeoutMillis: Long = 10_000): ByteArray = exchangeLock.withLock {
        val link = link ?: throw NetworkError.ConnectionClosed()
        // Nobody asked for what arrived before this message.
        while (link.incoming.tryReceive().isSuccess) { /* drop it */ }
        try {
            link.connection.send(message)
            withTimeoutOrNull(timeoutMillis) { link.incoming.receive() } ?: throw NetworkError.TimedOut()
        } catch (e: NetworkError.EmptyFrame) {
            throw e // Refused before anything was sent.
        } catch (e: NetworkError.FrameTooLarge) {
            throw e
        } catch (e: NetworkError) {
            end(link, e)
            throw e
        } catch (e: CancellationException) {
            end(link, null)
            throw e
        }
    }

    /** Closes the connection, if any. Safe to call at any time. */
    fun disconnect() {
        link?.let { end(it, null) }
    }

    private suspend fun readLoop(link: Link) {
        try {
            while (true) link.incoming.trySend(link.connection.receive(IDLE_TIMEOUT_MILLIS))
        } catch (e: NetworkError) {
            end(link, e)
        }
    }

    private fun end(link: Link, error: NetworkError?) {
        link.connection.close()
        link.incoming.close(error ?: NetworkError.ConnectionClosed())
        // An older connection must not change the state of a newer one.
        if (this.link !== link) return
        this.link = null
        _state.value = ConnectionState.Disconnected(error)
    }

    private companion object {
        /** Longer than the Mac's 30 s, so the Mac decides when to hang up. */
        const val IDLE_TIMEOUT_MILLIS = 45_000L
    }
}
