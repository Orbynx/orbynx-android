package com.orbynx.orbynx_android.shared

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import javax.net.SocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One TCP connection with a Mac, carrying [MessageFrame]s. Either side may
 * have opened it.
 *
 * Call [open] once, then [send] and [receive] whole messages.
 *
 * - Everything received is untrusted. A frame's length is checked before its
 *   payload is read.
 * - Cancelling a coroutine that waits here closes the connection, and so does
 *   a timeout. A closed connection stays closed: make a new one.
 * - Plain TCP: it does not encrypt or authenticate. `SecureChannel` does, on
 *   top of it.
 */
class TCPConnection private constructor(
    private val socket: Socket,
    /** Where to connect, or `null` if the Mac connected. */
    private val address: (() -> InetSocketAddress)?,
) {
    constructor(host: String, port: Int, socketFactory: SocketFactory = SocketFactory.getDefault()) :
        this(socketFactory.createSocket(), { InetSocketAddress(host, port) })

    /** A connection that a Mac opened. [open] only prepares it. */
    constructor(accepted: Socket) : this(accepted, null)

    private val sendLock = Mutex()
    private val receiveLock = Mutex()
    private lateinit var input: DataInputStream

    /** Connects, or throws a [NetworkError]. */
    suspend fun open(timeoutMillis: Long = 10_000) = blocking(timeoutMillis) {
        socket.tcpNoDelay = true
        socket.keepAlive = true
        address?.let { socket.connect(it(), timeoutMillis.toInt()) }
        // Not buffered: bytes left in a buffer could be read after a close.
        input = DataInputStream(socket.getInputStream())
    }

    /** Sends [payload] as one frame, in one write. */
    suspend fun send(payload: ByteArray, timeoutMillis: Long = 10_000) {
        val frame = MessageFrame.encode(payload)
        sendLock.withLock {
            blocking(timeoutMillis) { socket.getOutputStream().write(frame) }
        }
    }

    /**
     * Waits for the next frame and returns its payload. The whole frame must
     * arrive within [timeoutMillis], so a peer cannot hold the connection
     * open by sending a byte at a time.
     */
    suspend fun receive(timeoutMillis: Long): ByteArray = receiveLock.withLock {
        blocking(timeoutMillis) {
            val header = ByteArray(MessageFrame.HEADER_LENGTH)
            input.readFully(header)
            ByteArray(MessageFrame.payloadLength(header)).also(input::readFully)
        }
    }

    /** Closes the connection. Safe to call more than once, from any thread. */
    fun close() {
        try {
            socket.close()
        } catch (_: IOException) {
            // Nothing is left to release.
        }
    }

    /**
     * Runs blocking socket code on an IO thread. Socket calls ignore
     * coroutine cancellation, so cancelling or timing out closes the socket,
     * which makes the pending call return.
     */
    private suspend fun <T : Any> blocking(timeoutMillis: Long, block: () -> T): T {
        try {
            return withTimeoutOrNull(timeoutMillis) {
                suspendCancellableCoroutine { continuation ->
                    continuation.invokeOnCancellation { close() }
                    Dispatchers.IO.dispatch(continuation.context) {
                        continuation.resumeWith(runCatching(block))
                    }
                }
            } ?: throw NetworkError.TimedOut()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // No partial read or write can be resumed.
            close()
            throw networkError(e)
        }
    }

    private fun networkError(e: Exception): NetworkError = when {
        e is NetworkError -> e
        // The system reports blocked local network access as EPERM.
        e is SecurityException || e.message?.contains("EPERM") == true -> NetworkError.NotPermitted()
        e is SocketTimeoutException -> NetworkError.TimedOut()
        e is NoRouteToHostException || e.message?.contains("UNREACH") == true -> NetworkError.Unreachable()
        e is ConnectException -> NetworkError.ConnectionRefused()
        e is EOFException || e is SocketException -> NetworkError.ConnectionClosed()
        else -> NetworkError.Failed(e)
    }
}
