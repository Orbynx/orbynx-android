package com.orbynx.orbynx_android.shared

import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TCPConnectionTest {
    private fun withServer(handler: (Socket) -> Unit, test: suspend (TCPConnection) -> Unit) =
        TestServer(handler).use { server ->
            runBlocking {
                val connection = TCPConnection("127.0.0.1", server.port)
                try {
                    connection.open()
                    test(connection)
                } finally {
                    connection.close()
                }
            }
        }

    private inline fun <reified E : NetworkError> assertFails(block: () -> Unit) {
        val error = runCatching(block).exceptionOrNull()
        assertTrue("expected ${E::class.simpleName}, got $error", error is E)
    }

    @Test fun exchangesFramesOfEverySize() = TestServer.echo().use { server ->
        runBlocking {
            val connection = TCPConnection("127.0.0.1", server.port)
            connection.open()
            for (size in listOf(1, 18, 255, 256, 65535)) {
                val message = ByteArray(size) { (it * 7).toByte() }
                connection.send(message)
                assertArrayEquals(message, connection.receive(5_000))
            }
            connection.close()
        }
    }

    @Test fun readsFrameArrivingOneByteAtATime() = withServer({ socket ->
        for (byte in MessageFrame.encode("hello".toByteArray())) {
            socket.getOutputStream().write(byteArrayOf(byte))
            Thread.sleep(5)
        }
    }) { assertEquals("hello", it.receive(5_000).decodeToString()) }

    @Test fun readsTwoFramesArrivingTogether() = withServer({ socket ->
        socket.getOutputStream().write(MessageFrame.encode("one".toByteArray()) + MessageFrame.encode("two".toByteArray()))
    }) {
        assertEquals("one", it.receive(5_000).decodeToString())
        assertEquals("two", it.receive(5_000).decodeToString())
    }

    @Test fun failsWhenPeerClosesInTheMiddleOfAFrame() = withServer({ socket ->
        socket.getOutputStream().write(byteArrayOf(0, 5, 'h'.code.toByte()))
    }) { connection -> assertFails<NetworkError.ConnectionClosed> { connection.receive(5_000) } }

    @Test fun closesAfterAnEmptyFrame() = withServer({ socket ->
        socket.getOutputStream().write(byteArrayOf(0, 0) + MessageFrame.encode("next".toByteArray()))
        Thread.sleep(500)
    }) { connection ->
        assertFails<NetworkError.EmptyFrame> { connection.receive(5_000) }
        assertFails<NetworkError.ConnectionClosed> { connection.receive(5_000) }
    }

    @Test fun deadlineCoversTheWholeFrame() = withServer({ socket ->
        // Each byte arrives in time, the frame does not.
        for (byte in MessageFrame.encode(ByteArray(100) { 1 })) {
            socket.getOutputStream().write(byteArrayOf(byte))
            Thread.sleep(50)
        }
    }) { connection ->
        assertFails<NetworkError.TimedOut> { connection.receive(300) }
        assertFails<NetworkError.ConnectionClosed> { connection.send(byteArrayOf(1)) }
    }

    @Test fun cancellingAReceiveClosesTheConnection() {
        val peerSawClose = CountDownLatch(1)
        withServer({ socket ->
            if (runCatching { socket.getInputStream().read() }.getOrDefault(-1) == -1) peerSawClose.countDown()
        }) { connection ->
            val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Default)
            val job = scope.launch(start = CoroutineStart.UNDISPATCHED) { connection.receive(60_000) }
            job.cancelAndJoin()
            assertTrue(peerSawClose.await(5, TimeUnit.SECONDS))
        }
    }

    @Test fun reportsRefusedConnection() {
        val freePort = ServerSocket(0).use { it.localPort }
        runBlocking { assertFails<NetworkError.ConnectionRefused> { TCPConnection("127.0.0.1", freePort).open() } }
    }

    @Test fun refusesToSendInvalidPayloadsButStaysOpen() = TestServer.echo().use { server ->
        runBlocking {
            val connection = TCPConnection("127.0.0.1", server.port)
            connection.open()
            assertFails<NetworkError.EmptyFrame> { connection.send(ByteArray(0)) }
            assertFails<NetworkError.FrameTooLarge> { connection.send(ByteArray(65536)) }
            connection.send("ok".toByteArray())
            assertEquals("ok", connection.receive(5_000).decodeToString())
            connection.close()
        }
    }
}
