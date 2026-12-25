package com.orbynx.orbynx_android

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.communication.NOT_LINKED
import com.orbynx.orbynx_android.communication.PING
import com.orbynx.orbynx_android.communication.PONG
import com.orbynx.orbynx_android.communication.SecureChannel
import com.orbynx.orbynx_android.communication.deviceDescription
import com.orbynx.orbynx_android.devices.session.MacSessions
import com.orbynx.orbynx_android.devices.session.PhoneAnnouncer
import com.orbynx.orbynx_android.devices.storage.DeviceDatabase
import com.orbynx.orbynx_android.devices.storage.DeviceStorageManager
import com.orbynx.orbynx_android.security.DeviceIdentity
import com.orbynx.orbynx_android.shared.NetworkError
import com.orbynx.orbynx_android.shared.TCPConnection
import com.orbynx.protocol.DeviceDescription
import com.orbynx.protocol.peerMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** The phone's port, handshake, sessions and database together. Only the mDNS name is left out. */
@RunWith(AndroidJUnit4::class)
class MacSessionsDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = Room.inMemoryDatabaseBuilder(context, DeviceDatabase::class.java).build()
    private val devices = DeviceStorageManager(database.trustedMacs())
    private val phone = DeviceIdentity.generate()
    private val phoneDetails = deviceDescription("phone-1", "Pixel", "Google Pixel", "Android 17", DeviceDescription.Kind.KIND_PHONE)
    private val macKey = DeviceIdentity.generate()
    private val mac = deviceDescription("mac-1", "Studio", "Mac15,3", "macOS 27.2", DeviceDescription.Kind.KIND_COMPUTER)
    private val sessions = MacSessions(devices, { phoneDetails }) { SecureChannel.respond(it, phone) }
    private val port = MutableStateFlow<Int?>(null)
    private val announcer = PhoneAnnouncer(
        devices.devices, { phone.fingerprint }, sessions::answer, flowOf(Unit), settleMillis = 0,
    ) { _, port ->
        this.port.value = port
        try {
            awaitCancellation()
        } finally {
            this.port.value = null
        }
    }

    @After fun close() = database.close()

    private fun test(body: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) {
        withTimeout(30_000) {
            val job = launch { announcer.run() }
            body()
            job.cancelAndJoin()
        }
    }

    private suspend fun dial(identity: DeviceIdentity = macKey): SecureChannel =
        SecureChannel.initiate(TCPConnection("127.0.0.1", port.first { it != null }!!), identity, phone.publicKey)

    /** Many times, because closing a connection too early loses the answer only sometimes. */
    @Test fun theOnlyMacIsAlwaysToldThatItWasRemoved() = test {
        repeat(30) {
            devices.trust(mac, macKey.publicKey)
            val channel = dial()
            channel.send(peerMessage { hello = mac })
            assertEquals(peerMessage { hello = phoneDetails }, channel.receive(5_000))
            channel.send(PING)
            assertEquals(PONG, channel.receive(5_000))
            assertEquals(setOf("mac-1"), sessions.connected.first())

            sessions.unlink("mac-1")
            assertEquals(NOT_LINKED, channel.receive(5_000))
            sessions.connected.first { it.isEmpty() }
            port.first { it == null }
            channel.close()
        }
    }

    @Test fun aMacThatIsNotLinkedIsAlwaysTold() = test {
        devices.trust(mac, macKey.publicKey)
        repeat(30) {
            val channel = dial(DeviceIdentity.generate())
            channel.send(peerMessage { hello = mac })
            assertEquals(NOT_LINKED, channel.receive(5_000))
            channel.close()
        }
    }

    @Test fun leavingTheAppEndsTheSession() {
        lateinit var channel: SecureChannel
        test {
            devices.trust(mac, macKey.publicKey)
            channel = dial()
            channel.send(peerMessage { hello = mac })
            assertEquals(peerMessage { hello = phoneDetails }, channel.receive(5_000))
        }
        assertThrows(NetworkError.ConnectionClosed::class.java) { runBlocking { channel.receive(5_000) } }
    }
}
