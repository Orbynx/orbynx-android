package com.orbynx.orbynx_android.communication

import com.orbynx.orbynx_android.security.DeviceIdentity
import com.orbynx.orbynx_android.shared.NetworkError
import com.orbynx.orbynx_android.shared.TCPConnection
import com.orbynx.protocol.PeerMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.orbynx_noise.DeviceIdentity as NoiseIdentity
import uniffi.orbynx_noise.Handshake
import uniffi.orbynx_noise.HandshakeState
import uniffi.orbynx_noise.NoiseSession
import uniffi.orbynx_noise.defaultNoiseConfig

/** Errors of the encrypted connection. The message can be shown to the user. */
sealed class SecureChannelError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** The peer does not hold the expected key, or a message was altered. */
    class HandshakeFailed(cause: Throwable? = null) :
        SecureChannelError("The Mac couldn't prove its identity, so Orbynx didn't connect.", cause)

    /** A message could not be encrypted or decrypted. */
    class SessionFailed(cause: Throwable) : SecureChannelError("The secure connection failed. Try again.", cause)

    /** Decrypted, but malformed or not allowed at this point. */
    class UnexpectedMessage(cause: Throwable? = null) :
        SecureChannelError("The Mac sent something unexpected. Update Orbynx on both devices.", cause)
}

/**
 * What services need from a channel. JVM unit tests use a fake, because the
 * native Noise library loads only on a device.
 */
interface MessageChannel {
    /** The key the peer proved in the handshake. */
    val remotePublicKey: ByteArray

    /** Six digits, the same on both devices. */
    val verificationCode: String

    suspend fun send(message: PeerMessage)
    suspend fun receive(timeoutMillis: Long): PeerMessage

    /** Safe to call more than once, from any thread. */
    fun close()
}

/**
 * An authenticated, encrypted connection to one Mac: a [NoiseSession] on a
 * [TCPConnection].
 *
 * - The handshake proves which key the peer holds. It does not make that key
 *   trusted.
 * - Several coroutines may send, and one receives. Noise numbers its
 *   messages, so [send] lets them leave in the order they were encrypted.
 * - Any error closes the channel, and so does cancelling a call: a message
 *   that was encrypted but not sent leaves a gap that Noise can't cross.
 */
class SecureChannel private constructor(
    private val connection: TCPConnection,
    private val session: NoiseSession,
    override val remotePublicKey: ByteArray,
    override val verificationCode: String,
) : MessageChannel {
    private val sendLock = Mutex()

    override suspend fun send(message: PeerMessage) = closingOnError(connection, SecureChannelError::SessionFailed) {
        sendLock.withLock { connection.send(session.encrypt(message.toByteArray())) }
    }

    override suspend fun receive(timeoutMillis: Long): PeerMessage =
        closingOnError(connection, SecureChannelError::SessionFailed) {
            decodePeerMessage(session.decrypt(connection.receive(timeoutMillis)))
        }

    /** The session's native memory is freed once nothing can use it any more. */
    override fun close() = connection.close()

    companion object {
        /**
         * Connects as the Noise initiator to the Mac that holds
         * [remotePublicKey]. Each step must finish within [timeoutMillis].
         */
        suspend fun initiate(
            connection: TCPConnection,
            identity: DeviceIdentity,
            remotePublicKey: ByteArray,
            timeoutMillis: Long = 10_000,
        ): SecureChannel = closingOnError(connection, SecureChannelError::HandshakeFailed) {
            connection.open(timeoutMillis)
            val config = defaultNoiseConfig()
            NoiseIdentity.fromPrivateKey(identity.privateKey, config)
                .use { Handshake.initiator(it, remotePublicKey, config) }
                .use { establish(connection, it, timeoutMillis) }
        }

        /**
         * Answers a Mac that connected, as the Noise responder. Who it is, is
         * known only now: the caller checks [remotePublicKey]. A stranger who
         * doesn't know this phone's key fails at the first message.
         */
        suspend fun respond(
            connection: TCPConnection,
            identity: DeviceIdentity,
            timeoutMillis: Long = 10_000,
        ): SecureChannel = closingOnError(connection, SecureChannelError::HandshakeFailed) {
            connection.open(timeoutMillis)
            val config = defaultNoiseConfig()
            NoiseIdentity.fromPrivateKey(identity.privateKey, config)
                .use { Handshake.responder(it, config) }
                .use { establish(connection, it, timeoutMillis) }
        }

        /** The three XK messages. `state()` says whose turn it is. */
        private suspend fun establish(connection: TCPConnection, handshake: Handshake, timeoutMillis: Long): SecureChannel {
            while (true) {
                when (handshake.state()) {
                    HandshakeState.READY_TO_WRITE -> connection.send(handshake.writeMessage(), timeoutMillis)
                    HandshakeState.AWAITING_MESSAGE -> handshake.readMessage(connection.receive(timeoutMillis))
                    HandshakeState.COMPLETE -> return SecureChannel(
                        connection, NoiseSession(handshake), handshake.remotePublicKey(), handshake.verificationCode(),
                    )
                    HandshakeState.FAILED -> throw SecureChannelError.HandshakeFailed()
                }
            }
        }

        /**
         * Runs [block] off the main thread. The `try` is outside
         * `withContext`, which can still throw when [block] has succeeded, if
         * the caller was cancelled meanwhile.
         */
        private suspend fun <T> closingOnError(
            connection: TCPConnection,
            wrap: (Exception) -> SecureChannelError,
            block: suspend () -> T,
        ): T = try {
            withContext(Dispatchers.Default) { block() }
        } catch (e: Exception) {
            connection.close()
            throw when (e) {
                is CancellationException, is NetworkError, is SecureChannelError -> e
                else -> wrap(e)
            }
        }
    }
}
