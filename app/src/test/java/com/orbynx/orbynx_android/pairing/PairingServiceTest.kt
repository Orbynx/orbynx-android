package com.orbynx.orbynx_android.pairing

import com.orbynx.orbynx_android.communication.CommunicationService
import com.orbynx.orbynx_android.communication.ConnectionState
import com.orbynx.orbynx_android.devices.LinkedMac
import com.orbynx.orbynx_android.shared.MessageFrame
import com.orbynx.orbynx_android.shared.NetworkError
import com.orbynx.orbynx_android.shared.TCPConnection
import com.orbynx.orbynx_android.shared.TestServer
import java.net.ServerSocket
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingServiceTest {
    private val saved = mutableListOf<Pair<String, Int>>()
    private var saveFails = false

    private fun code(port: Int = 47000, host: String = "127.0.0.1") =
        PairingPayloadTest.GOLDEN.replace("192.168.1.10", host).replace("47000", "$port")

    private fun run(
        nowSeconds: Long = EXPIRY - 1,
        isLocalAddress: (String) -> Boolean = { true },
        test: suspend kotlinx.coroutines.CoroutineScope.(PairingService, CommunicationService) -> Unit,
    ) = runBlocking {
        val communication = CommunicationService(this, ::TCPConnection)
        val service = PairingService(
            communication = communication,
            saveConnectedMac = { host, port ->
                if (saveFails) error("disk full")
                saved += host to port
                LinkedMac("id", "Mac", host, port, LinkedMac.Status.CONNECTED, 1, 1)
            },
            nowMillis = { nowSeconds * 1000 },
            isLocalAddress = isLocalAddress,
        )
        test(service, communication)
        service.cancel()
        coroutineContext.cancelChildren()
    }

    private inline fun <reified E : PairingError> assertFailed(service: PairingService, communication: CommunicationService): E {
        val state = service.state.value
        assertTrue("$state", state is PairingState.Failed && state.error is E)
        assertTrue(communication.state.value is ConnectionState.Disconnected)
        assertTrue("nothing is saved after a failure", saved.isEmpty())
        return (state as PairingState.Failed).error as E
    }

    @Test fun connectsChecksTheEchoAndSaves() = TestServer.echo().use { server ->
        run { service, communication ->
            service.connect(code(server.port))
            assertTrue("${service.state.value}", service.state.value is PairingState.Connected)
            assertEquals(listOf("127.0.0.1" to server.port), saved)
            // The connection stays open for more messages.
            assertEquals("again", communication.exchange("again".toByteArray()).decodeToString())
        }
    }

    @Test fun rejectsOtherCodes() = run { service, communication ->
        service.connect("https://example.com")
        assertFailed<PairingError.InvalidCode>(service, communication)
    }

    @Test fun rejectsExpiredCodeWithoutConnecting() = run(nowSeconds = EXPIRY) { service, communication ->
        service.connect(code())
        assertFailed<PairingError.ExpiredCode>(service, communication)
        assertEquals(ConnectionState.Disconnected(null), communication.state.value)
    }

    @Test fun rejectsAddressOutsideTheLocalNetwork() = run(isLocalAddress = { false }) { service, communication ->
        service.connect(code(host = "8.8.8.8"))
        assertFailed<PairingError.NotLocal>(service, communication)
    }

    @Test fun reportsUnreachableMac() = run { service, communication ->
        service.connect(code(ServerSocket(0).use { it.localPort }))
        val error = assertFailed<PairingError.Network>(service, communication)
        assertTrue(error.cause is NetworkError.ConnectionRefused)
    }

    @Test fun rejectsAWrongReply() = TestServer { socket ->
        socket.getInputStream().read(ByteArray(100))
        socket.getOutputStream().write(MessageFrame.encode("something else".toByteArray()))
        Thread.sleep(1_000)
    }.use { server ->
        run { service, communication ->
            service.connect(code(server.port))
            assertFailed<PairingError.WrongReply>(service, communication)
        }
    }

    @Test fun reportsStorageFailure() = TestServer.echo().use { server ->
        saveFails = true
        run { service, communication ->
            service.connect(code(server.port))
            assertFailed<PairingError.Storage>(service, communication)
        }
    }

    @Test fun cancelReturnsToIdle() = TestServer { Thread.sleep(5_000) }.use { server ->
        run { service, communication ->
            val job = launch { service.connect(code(server.port)) }
            communication.state.first { it is ConnectionState.Connected }
            job.cancelAndJoin()
            service.cancel()
            assertEquals(PairingState.Idle, service.state.value)
            assertEquals(ConnectionState.Disconnected(null), communication.state.value)
        }
    }

    private companion object {
        const val EXPIRY = 1_798_000_000L
    }
}
