package com.orbynx.orbynx_android.communication

import com.orbynx.orbynx_android.shared.MessageFrame
import com.orbynx.orbynx_android.shared.NetworkError
import com.orbynx.orbynx_android.shared.TCPConnection
import com.orbynx.orbynx_android.shared.TestServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunicationServiceTest {
    private fun run(server: TestServer, test: suspend CoroutineScope.(CommunicationService) -> Unit) = server.use {
        runBlocking {
            val service = CommunicationService(this, ::TCPConnection)
            withTimeout(20_000) { test(service) }
            service.disconnect()
            coroutineContext.cancelChildren()
        }
    }

    @Test fun exchangesMessagesInOrder() {
        val server = TestServer.echo()
        run(server) { service ->
            service.connect("127.0.0.1", server.port)
            assertEquals(ConnectionState.Connected("127.0.0.1", server.port), service.state.value)
            // Started together: each caller still gets the reply to its own message.
            val replies = (1..20).map { async { service.exchange("message $it".toByteArray()).decodeToString() } }.awaitAll()
            assertEquals((1..20).map { "message $it" }, replies)
        }
    }

    @Test fun reportsAPeerThatHangsUpWhileIdle() {
        val server = TestServer { Thread.sleep(100) }
        run(server) { service ->
            service.connect("127.0.0.1", server.port)
            val ended = service.state.first { it is ConnectionState.Disconnected } as ConnectionState.Disconnected
            assertTrue(ended.error is NetworkError.ConnectionClosed)
        }
    }

    @Test fun closesWhenNoReplyArrives() {
        val server = TestServer { Thread.sleep(5_000) }
        run(server) { service ->
            service.connect("127.0.0.1", server.port)
            val error = runCatching { service.exchange(byteArrayOf(1), timeoutMillis = 200) }.exceptionOrNull()
            assertTrue("$error", error is NetworkError.TimedOut)
            assertTrue(service.state.value is ConnectionState.Disconnected)
        }
    }

    @Test fun ignoresMessagesThatArrivedBeforeTheQuestion() {
        val server = TestServer { socket ->
            socket.getOutputStream().write(MessageFrame.encode("unasked".toByteArray()))
            socket.getInputStream().read(ByteArray(100))
            socket.getOutputStream().write(MessageFrame.encode("answer".toByteArray()))
            Thread.sleep(1_000)
        }
        run(server) { service ->
            service.connect("127.0.0.1", server.port)
            kotlinx.coroutines.delay(300)
            assertEquals("answer", service.exchange("question".toByteArray()).decodeToString())
        }
    }

    @Test fun disconnectAndReconnect() {
        val server = TestServer.echo()
        run(server) { service ->
            repeat(3) {
                service.connect("127.0.0.1", server.port)
                assertEquals("hi", service.exchange("hi".toByteArray()).decodeToString())
            }
            service.disconnect()
            assertEquals(ConnectionState.Disconnected(null), service.state.value)
            assertTrue(runCatching { service.exchange(byteArrayOf(1)) }.exceptionOrNull() is NetworkError.ConnectionClosed)
        }
    }
}
