package com.orbynx.orbynx_android.devices.session

import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.security.DeviceIdentity
import com.orbynx.orbynx_android.security.SecurityError
import com.orbynx.orbynx_android.shared.MessageFrame
import com.orbynx.orbynx_android.shared.TCPConnection
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

class PhoneAnnouncerTest {
    /** A blocked `accept` ignores coroutine timeouts. */
    @get:Rule
    val timeout: Timeout = Timeout.seconds(20)

    private val macs = MutableStateFlow<List<TrustedMac>>(emptyList())
    private val fingerprint = DeviceIdentity.fingerprint(ByteArray(32))

    /** The port of the current announcement. */
    private val port = MutableStateFlow<Int?>(null)
    private val names = mutableListOf<String>()
    private var failures = 0

    /** What the phone does with a visitor. */
    private var answer: suspend (TCPConnection) -> Unit = {}
    private val stopAnnouncing = Channel<Unit>()

    private val announcer = PhoneAnnouncer(macs, { fingerprint }, { answer(it) }, retryMillis = 10) { name, port ->
        names += name
        if (failures-- > 0) return@PhoneAnnouncer
        this.port.value = port
        try {
            stopAnnouncing.receive()
        } finally {
            this.port.value = null
        }
    }

    private fun mac(id: String) = TrustedMac(id, id, "Mac15,3", "macOS 27.2", ByteArray(32), id, 0)

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(10_000) { block() } }

    private fun connect(port: Int) = Socket().apply {
        soTimeout = 5_000
        connect(InetSocketAddress("127.0.0.1", port), 5_000)
    }

    @Test
    fun nameFollowsTheContract() {
        assertEquals("66687aadf862bd77", PhoneAnnouncer.serviceName(fingerprint))
        assertEquals("_orbynx._tcp", PhoneAnnouncer.SERVICE_TYPE)
    }

    @Test
    fun announcesOnlyWhileAMacIsLinked() = test {
        val job = launch { announcer.run() }
        repeat(20) { yield() }
        assertTrue(names.isEmpty())

        macs.value = listOf(mac("a"))
        val first = port.first { it != null }
        assertEquals(listOf("66687aadf862bd77"), names)
        macs.value = listOf(mac("a"), mac("b"))
        delay(50)
        assertEquals("another Mac changes nothing", first, port.value)

        macs.value = emptyList()
        port.first { it == null }
        job.cancelAndJoin()
        assertEquals(1, names.size)
    }

    @Test
    fun visitorsAreAnsweredAtTheSameTimeThenClosed() = test {
        answer = { visitor ->
            visitor.open()
            visitor.send(visitor.receive(5_000))
        }
        macs.value = listOf(mac("a"))
        val job = launch { announcer.run() }
        val port = port.first { it != null }!!
        connect(port).use { silent ->
            repeat(3) {
                connect(port).use { visitor ->
                    val hello = MessageFrame.encode("hello".toByteArray())
                    visitor.getOutputStream().write(hello)
                    assertArrayEquals(hello, visitor.getInputStream().readAllBytes()) // Until the phone closes it.
                }
            }
            job.cancelAndJoin()
            assertEquals("stopping ends the others", -1, silent.getInputStream().read())
        }
    }

    /** If the announcement fails, its visitors must not keep a new one from starting. */
    @Test
    fun aLostAnnouncementEndsItsVisitors() = test {
        answer = { awaitCancellation() }
        macs.value = listOf(mac("a"))
        val job = launch { announcer.run() }
        val first = port.first { it != null }!!
        connect(first).use { visitor ->
            stopAnnouncing.send(Unit)
            assertEquals(-1, visitor.getInputStream().read())
        }
        port.first { it != null && it != first }
        job.cancelAndJoin()
    }

    @Test
    fun stoppingClosesThePort() = test {
        macs.value = listOf(mac("a"))
        val job = launch { announcer.run() }
        val port = port.first { it != null }!!
        job.cancelAndJoin()
        assertThrows(ConnectException::class.java) { connect(port).close() }
    }

    @Test
    fun aFailureIsTriedAgain() = test {
        failures = 2
        macs.value = listOf(mac("a"))
        val job = launch { announcer.run() }
        port.first { it != null }
        assertEquals(3, names.size)
        job.cancelAndJoin()
    }

    @Test
    fun anUnreadableIdentityIsReported() {
        macs.value = listOf(mac("a"))
        val broken = PhoneAnnouncer(macs, { throw SecurityError.Unreadable() }, {}) { _, _ -> error("must not announce") }
        assertThrows(SecurityError.Unreadable::class.java) { test { broken.run() } }
    }
}
