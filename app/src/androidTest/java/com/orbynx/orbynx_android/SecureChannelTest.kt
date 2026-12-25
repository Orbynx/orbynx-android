package com.orbynx.orbynx_android

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.orbynx.orbynx_android.communication.PAIR_ACCEPT
import com.orbynx.orbynx_android.communication.PAIR_CONFIRM
import com.orbynx.orbynx_android.communication.PAIR_STORED
import com.orbynx.orbynx_android.communication.PING
import com.orbynx.orbynx_android.communication.PONG
import com.orbynx.orbynx_android.communication.SecureChannel
import com.orbynx.orbynx_android.communication.SecureChannelError
import com.orbynx.orbynx_android.communication.decodePeerMessage
import com.orbynx.orbynx_android.communication.pairRejected
import com.orbynx.orbynx_android.security.DeviceIdentity
import com.orbynx.orbynx_android.shared.MessageFrame
import com.orbynx.orbynx_android.shared.NetworkError
import com.orbynx.orbynx_android.shared.TCPConnection
import com.orbynx.protocol.PairReject
import com.orbynx.protocol.PeerMessage
import java.io.DataInputStream
import java.io.EOFException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.orbynx_noise.DeviceIdentity as NoiseIdentity
import uniffi.orbynx_noise.Handshake
import uniffi.orbynx_noise.NoiseException
import uniffi.orbynx_noise.NoiseSession
import uniffi.orbynx_noise.defaultNoiseConfig

/**
 * Needs a device: the native Noise library. The Mac is a bare Noise session on
 * a loopback socket, so it can send bytes that `SecureChannel` never would.
 */
@RunWith(AndroidJUnit4::class)
class SecureChannelTest {
    private val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
    private val macIdentity = NoiseIdentity.generate(defaultNoiseConfig())
    private val phone = DeviceIdentity.generate()
    private val macDevice = DeviceIdentity.generate()

    @After fun stop() = server.close()

    private class MacEnd(private val socket: Socket) {
        lateinit var session: NoiseSession
        lateinit var phoneKey: ByteArray
        lateinit var verificationCode: String
        private val input = DataInputStream(socket.getInputStream())

        init {
            socket.soTimeout = 5_000
        }

        fun send(payload: ByteArray) = socket.getOutputStream().write(MessageFrame.encode(payload))
        fun send(message: PeerMessage) = send(session.encrypt(message.toByteArray()))
        fun read(): ByteArray = ByteArray(input.readUnsignedShort()).also(input::readFully)
        fun receive() = decodePeerMessage(session.decrypt(read()))
        fun close() = socket.close()

        fun handshake(identity: NoiseIdentity) {
            Handshake.responder(identity, defaultNoiseConfig()).use {
                it.readMessage(read())
                send(it.writeMessage())
                it.readMessage(read())
                phoneKey = it.remotePublicKey()
                verificationCode = it.verificationCode()
                session = NoiseSession(it)
            }
        }

        /** Whether the phone closed the connection, possibly after more messages. */
        fun isClosed(): Boolean = try {
            while (true) read()
            @Suppress("UNREACHABLE_CODE") false
        } catch (e: Exception) {
            e is EOFException || e is SocketException // A timeout is neither.
        }
    }

    private fun test(body: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(30_000) { body() } }

    private suspend fun dial(macKey: ByteArray = macIdentity.publicKey(), timeoutMillis: Long = 10_000) =
        SecureChannel.initiate(TCPConnection("127.0.0.1", server.localPort), phone, macKey, timeoutMillis)

    private suspend fun CoroutineScope.connect(): Pair<SecureChannel, MacEnd> {
        val mac = async { MacEnd(server.accept()).apply { handshake(macIdentity) } }
        return dial() to mac.await()
    }

    private suspend inline fun <reified E : Exception> assertFails(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            assertTrue("$e", e is E)
            return
        }
        fail("expected ${E::class.simpleName}")
    }

    @Test fun bothSidesAuthenticateAndExchangeMessages() = test {
        val (channel, mac) = connect()
        assertArrayEquals(macIdentity.publicKey(), channel.remotePublicKey)
        // The library derives the same public key as the platform's X25519.
        assertArrayEquals(phone.publicKey, mac.phoneKey)
        assertEquals(mac.verificationCode, channel.verificationCode)
        assertTrue(channel.verificationCode.matches(Regex("[0-9]{6}")))

        for (message in listOf(PAIR_CONFIRM, PAIR_STORED)) {
            channel.send(message)
            assertEquals(message, mac.receive())
        }
        for (message in listOf(PAIR_ACCEPT, pairRejected(PairReject.Reason.REASON_EXPIRED))) {
            mac.send(message)
            assertEquals(message, channel.receive(5_000))
        }
        channel.close()
        channel.close()
        assertTrue(mac.isClosed())
    }

    @Test fun messagesCrossInBothDirectionsAtOnce() = test {
        val (channel, mac) = connect()
        val count = 500
        val jobs = listOf(
            launch { repeat(count) { channel.send(PAIR_CONFIRM) } },
            launch { repeat(count) { mac.send(PAIR_ACCEPT) } },
            launch { repeat(count) { assertEquals(PAIR_ACCEPT, channel.receive(5_000)) } },
            launch { repeat(count) { assertEquals(PAIR_CONFIRM, mac.receive()) } },
        )
        jobs.forEach { it.join() }
        channel.close()
    }

    // This phone answers

    private suspend fun CoroutineScope.answer(phoneKey: ByteArray = phone.publicKey): Pair<SecureChannel, SecureChannel> {
        val answered = async { SecureChannel.respond(TCPConnection(server.accept()), phone) }
        val mac = SecureChannel.initiate(TCPConnection("127.0.0.1", server.localPort), macDevice, phoneKey)
        return answered.await() to mac
    }

    @Test fun aMacCanConnectToThisPhone() = test {
        val (channel, mac) = answer()
        assertArrayEquals(macDevice.publicKey, channel.remotePublicKey)
        assertArrayEquals(phone.publicKey, mac.remotePublicKey)
        assertEquals(mac.verificationCode, channel.verificationCode)
        mac.send(PING)
        assertEquals(PING, channel.receive(5_000))
        channel.send(PONG)
        assertEquals(PONG, mac.receive(5_000))
        mac.close()
        assertFails<NetworkError.ConnectionClosed> { channel.receive(5_000) }
    }

    @Test fun aStrangerWhoDoesNotKnowThisPhonesKeyIsRefused() = test {
        val answered = async { runCatching { SecureChannel.respond(TCPConnection(server.accept()), phone) } }
        assertFails<NetworkError.ConnectionClosed> {
            SecureChannel.initiate(TCPConnection("127.0.0.1", server.localPort), macDevice, DeviceIdentity.generate().publicKey)
        }
        val error = answered.await().exceptionOrNull()
        assertTrue("$error", error is SecureChannelError.HandshakeFailed)
    }

    /** Noise refuses messages that arrive in another order than they were encrypted. */
    @Test fun severalCoroutinesCanSend() = test {
        val (channel, mac) = answer()
        val senders = List(8) { launch(Dispatchers.Default) { repeat(200) { channel.send(PONG) } } }
        repeat(8 * 200) { assertEquals(PONG, mac.receive(5_000)) }
        senders.forEach { it.join() }
        channel.close()
    }

    /** Another computer at the same address cannot read even the first message. */
    @Test fun aDifferentMacCannotAnswer() = test {
        val scannedKey = NoiseIdentity.generate(defaultNoiseConfig()).publicKey()
        val mac = async {
            val end = MacEnd(server.accept())
            try {
                end.handshake(macIdentity)
                false
            } catch (_: NoiseException) {
                true
            } finally {
                end.close()
            }
        }
        assertFails<NetworkError.ConnectionClosed> { dial(scannedKey) }
        assertTrue(mac.await())
    }

    @Test fun aForgedAnswerIsRefused() = test {
        for (size in listOf(1, 48, 65_535)) {
            val closed = async {
                val mac = MacEnd(server.accept())
                mac.read()
                mac.send(ByteArray(size) { 7 })
                mac.isClosed()
            }
            assertFails<SecureChannelError.HandshakeFailed> { dial() }
            assertTrue("$size bytes", closed.await())
        }
    }

    @Test fun aSilentMacTimesOut() = test {
        val mac = async { MacEnd(server.accept()) }
        assertFails<NetworkError.TimedOut> { dial(timeoutMillis = 300) }
        assertTrue(mac.await().isClosed())

        val (channel, second) = connect()
        assertFails<NetworkError.TimedOut> { channel.receive(200) }
        assertTrue(second.isClosed())
        assertFails<NetworkError> { channel.send(PAIR_CONFIRM) }
    }

    @Test fun anAlteredMessageEndsTheChannel() = test {
        val (channel, mac) = connect()
        val ciphertext = mac.session.encrypt(PAIR_ACCEPT.toByteArray())
        ciphertext[0] = (ciphertext[0].toInt() xor 1).toByte()
        mac.send(ciphertext)
        assertFails<SecureChannelError.SessionFailed> { channel.receive(5_000) }
        assertTrue(mac.isClosed())
        channel.close() // Keeps it reachable until here: garbage collection closes sockets too.
    }

    @Test fun aReplayedMessageEndsTheChannel() = test {
        val (channel, mac) = connect()
        val ciphertext = mac.session.encrypt(PAIR_ACCEPT.toByteArray())
        mac.send(ciphertext)
        mac.send(ciphertext)
        assertEquals(PAIR_ACCEPT, channel.receive(5_000))
        assertFails<SecureChannelError.SessionFailed> { channel.receive(5_000) }
        assertTrue(mac.isClosed())
        channel.close()
    }

    @Test fun anUnknownMessageEndsTheChannel() = test {
        val (channel, mac) = connect()
        mac.send(mac.session.encrypt(byteArrayOf(0x7A, 0)))
        assertFails<SecureChannelError.UnexpectedMessage> { channel.receive(5_000) }
        assertTrue(mac.isClosed())
        channel.close()
    }

    /** Leaving the screen must free the Mac's only connection, whenever it happens. */
    @Test fun cancellingAlwaysClosesTheConnection() = test {
        var connections = 0
        repeat(60) {
            val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
            val mac = async {
                val end = try {
                    MacEnd(server.accept())
                } catch (_: SocketException) {
                    return@async null // Cancelled before the phone connected.
                }
                try {
                    end.handshake(macIdentity)
                    while (true) end.send(PAIR_ACCEPT)
                } catch (_: Exception) {
                    // The phone left, in the handshake or after it.
                }
                end.isClosed()
            }
            val phoneJob = launch {
                val channel = SecureChannel.initiate(TCPConnection("127.0.0.1", server.localPort), phone, macIdentity.publicKey())
                while (true) channel.receive(5_000)
            }
            delay(Random.nextLong(0, 25))
            phoneJob.cancelAndJoin()
            server.close()
            val closed = mac.await() ?: return@repeat
            assertTrue(closed)
            connections += 1
        }
        assertTrue("only $connections connections", connections > 20)
    }
}
