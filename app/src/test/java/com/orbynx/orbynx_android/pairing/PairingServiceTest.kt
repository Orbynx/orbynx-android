package com.orbynx.orbynx_android.pairing

import com.orbynx.orbynx_android.communication.FakeMessageChannel
import com.orbynx.orbynx_android.communication.PAIR_ACCEPT
import com.orbynx.orbynx_android.communication.PAIR_CONFIRM
import com.orbynx.orbynx_android.communication.PAIR_STORED
import com.orbynx.orbynx_android.communication.PING
import com.orbynx.orbynx_android.communication.SecureChannelError
import com.orbynx.orbynx_android.communication.deviceDescription
import com.orbynx.orbynx_android.communication.pairRejected
import com.orbynx.orbynx_android.communication.pairRequested
import com.orbynx.orbynx_android.devices.storage.DeviceStorageManager
import com.orbynx.orbynx_android.devices.storage.FakeTrustedMacDao
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.pairing.PairingPayloadTest.Companion.GOLDEN
import com.orbynx.orbynx_android.security.SecurityError
import com.orbynx.orbynx_android.shared.NetworkError
import com.orbynx.protocol.DeviceDescription
import com.orbynx.protocol.PairReject
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.copy
import com.orbynx.protocol.peerMessage
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingServiceTest {
    private val mac = deviceDescription("mac-1", " Studio ", "Mac15,3", "macOS 27.2", DeviceDescription.Kind.KIND_COMPUTER)
    private val phone = deviceDescription("phone-1", "Pixel", "Google Pixel", "Android 17", DeviceDescription.Kind.KIND_PHONE)
    private val sessionId = UUID.fromString("6f1e2d3c-4b5a-4978-8a6b-5c4d3e2f1a0b")
    private val request = pairRequested(sessionId, phone)
    private val dao = FakeTrustedMacDao()
    private var channel = FakeMessageChannel()
    private var dialled = 0
    private var dialError: Exception? = null

    private val service = PairingService(
        PairingSessionValidator(nowMillis = { 1_797_999_999_000 }),
        DeviceStorageManager(dao) { 5 },
        { phone },
    ) {
        dialled += 1
        dialError?.let { error -> throw error }
        channel
    }

    private fun test(body: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(10_000) { body() } }

    private suspend inline fun <reified S : PairingState> state(): S = service.state.first { it is S } as S
    private suspend inline fun <reified E : PairingError> assertFailed(): E {
        val error = state<PairingState.Failed>().error
        assertTrue("$error", error is E)
        return error as E
    }

    /** Up to the point where both screens show the digits. */
    private suspend fun CoroutineScope.compare(): Job {
        val job = launch { service.connect(GOLDEN) }
        channel.says(peerMessage { pairDetails = mac })
        assertEquals(PairingState.Confirm("Studio", "048291"), state<PairingState.Confirm>())
        return job
    }

    /** Up to the point where this phone waits for the Mac's user. */
    private suspend fun CoroutineScope.confirm(): Job {
        val job = compare()
        service.decide(true)
        assertEquals(PairingState.WaitingForMac("Studio", "048291"), state<PairingState.WaitingForMac>())
        return job
    }

    // Linking

    @Test fun savesTheMacOnlyAfterBothUsersApproved() = test {
        val job = compare()
        assertEquals(listOf<PeerMessage>(request), channel.sent.value)
        service.decide(true)
        state<PairingState.WaitingForMac>()
        channel.sent.first { it.last() == PAIR_CONFIRM }
        assertTrue(dao.rows.value.isEmpty())

        channel.says(PAIR_ACCEPT)
        channel.sent.first { it.last() == PAIR_STORED }
        val saved = dao.rows.value.single()
        assertEquals(listOf("mac-1", "Studio", "Mac15,3", "macOS 27.2"), listOf(saved.id, saved.name, saved.model, saved.operatingSystem))
        assertEquals(channel.remotePublicKey.toHexString(), saved.publicKey.toHexString())
        assertTrue("linked only once the Mac is done", service.state.value is PairingState.WaitingForMac)

        channel.hangsUp()
        job.join()
        assertEquals(PairingState.Linked("Studio"), service.state.value)
        assertEquals(listOf(request, PAIR_CONFIRM, PAIR_STORED), channel.sent.value)
        assertTrue(channel.closed)
    }

    @Test fun theSameMacCanBeLinkedAgain() = test {
        repeat(2) {
            channel = FakeMessageChannel()
            service.reset()
            val job = confirm()
            channel.says(PAIR_ACCEPT)
            channel.hangsUp()
            job.join()
            assertEquals(PairingState.Linked("Studio"), service.state.value)
        }
        assertEquals(1, dao.rows.value.size)
    }

    // This phone's user decides

    @Test fun theMacCannotSkipThisPhonesUser() = test {
        val job = compare()
        channel.says(PAIR_ACCEPT)
        job.join()
        assertTrue(assertFailed<PairingError.Channel>().cause is SecureChannelError.UnexpectedMessage)
        service.decide(true)
        assertEquals(listOf<PeerMessage>(request), channel.sent.value)
        assertTrue(dao.rows.value.isEmpty())
        assertTrue(channel.closed)
    }

    @Test fun aDecisionBeforeTheDigitsAreShownIsIgnored() = test {
        val job = launch { service.connect(GOLDEN) }
        state<PairingState.Connecting>()
        service.decide(true)
        channel.says(peerMessage { pairDetails = mac })
        state<PairingState.Confirm>()
        repeat(20) { kotlinx.coroutines.yield() }
        assertTrue(service.state.value is PairingState.Confirm)
        job.cancelAndJoin()
    }

    @Test fun differentCodesAreDeclinedOnTheMacToo() = test {
        val job = compare()
        service.decide(false)
        job.join()
        assertFailed<PairingError.Declined>()
        assertEquals(pairRejected(PairReject.Reason.REASON_DECLINED), channel.sent.value.last())
        assertTrue(dao.rows.value.isEmpty())
        assertTrue(channel.closed)
    }

    @Test fun decliningWorksWhenTheMacIsGone() = test {
        channel.failsToSend = pairRejected(PairReject.Reason.REASON_DECLINED)
        val job = compare()
        service.decide(false)
        job.join()
        assertFailed<PairingError.Declined>()
    }

    // The Mac ends it

    /** Without a tap, both while comparing and while waiting. */
    @Test fun theUserFindsOutAtOnceWhenTheMacEndsIt() = test {
        for (waiting in listOf(false, true)) {
            suspend fun endsWith(end: suspend () -> Unit): PairingError {
                channel = FakeMessageChannel()
                service.reset()
                val job = if (waiting) confirm() else compare()
                end()
                job.join()
                assertTrue(channel.closed)
                assertTrue(dao.rows.value.isEmpty())
                return state<PairingState.Failed>().error
            }
            assertTrue(endsWith { channel.says(pairRejected(PairReject.Reason.REASON_DECLINED)) } is PairingError.Declined)
            assertTrue(endsWith { channel.says(pairRejected(PairReject.Reason.REASON_EXPIRED)) } is PairingError.ExpiredCode)
            assertTrue(endsWith { channel.says(pairRejected(PairReject.Reason.REASON_REFUSED)) } is PairingError.Refused)
            // From a newer Mac, or without a reason.
            val unknown = PairReject.newBuilder().setReasonValue(99).build()
            for (reject in listOf(unknown, PairReject.getDefaultInstance())) {
                assertTrue(endsWith { channel.says(peerMessage { pairReject = reject }) } is PairingError.Refused)
            }
            assertTrue(endsWith { channel.hangsUp() } is PairingError.Network)
            assertTrue(endsWith { channel.says(PAIR_CONFIRM) } is PairingError.Channel)
        }
    }

    /** The user taps just as the Mac's session expires: the reason must survive. */
    @Test fun theReasonIsShownWhenConfirmingTooLate() = test {
        channel.failsToSend = PAIR_CONFIRM
        val job = compare()
        service.decide(true)
        channel.says(pairRejected(PairReject.Reason.REASON_EXPIRED))
        job.join()
        assertFailed<PairingError.ExpiredCode>()
    }

    @Test fun theMacRefusesTheRequest() = test {
        channel.says(pairRejected(PairReject.Reason.REASON_EXPIRED))
        service.connect(GOLDEN)
        assertFailed<PairingError.ExpiredCode>()
        assertTrue(channel.closed)
    }

    // The last step

    @Test fun aMacThatDidNotSaveThisPhoneIsReported() = test {
        val endings = listOf<suspend () -> Unit>(
            { channel.says(pairRejected(PairReject.Reason.REASON_EXPIRED)) },
            { channel.hangsUp(NetworkError.TimedOut()) },
        )
        for (end in endings) {
            channel = FakeMessageChannel()
            service.reset()
            val job = confirm()
            channel.says(PAIR_ACCEPT)
            channel.sent.first { it.last() == PAIR_STORED }
            end()
            job.join()
            assertFailed<PairingError.NotFinished>()
            assertEquals("scanning again repairs it", 1, dao.rows.value.size)
        }
        channel = FakeMessageChannel().apply { failsToSend = PAIR_STORED }
        service.reset()
        val job = confirm()
        channel.says(PAIR_ACCEPT)
        job.join()
        assertFailed<PairingError.NotFinished>()
    }

    @Test fun aMacThatCannotBeSavedIsNotTold() = test {
        dao.beforeInsert = { error("disk full") }
        val job = confirm()
        channel.says(PAIR_ACCEPT)
        job.join()
        assertFailed<PairingError.Storage>()
        assertEquals(PAIR_CONFIRM, channel.sent.value.last())
        assertTrue(channel.closed)
    }

    // Untrusted Macs

    @Test fun aChangedIdentityIsRefusedBeforeAsking() = test {
        DeviceStorageManager(dao).trust(mac, ByteArray(32) { 1 })
        channel.says(peerMessage { pairDetails = mac })
        service.connect(GOLDEN)
        assertFailed<PairingError.Conflict>()
        assertEquals(listOf(request, pairRejected(PairReject.Reason.REASON_REFUSED)), channel.sent.value)
        assertEquals(1, dao.rows.value.single().publicKey[0].toInt())
    }

    @Test fun invalidDetailsAreRefused() = test {
        for (device in listOf(mac.copy { kind = DeviceDescription.Kind.KIND_PHONE }, mac.copy { clearKind() }, DeviceDescription.getDefaultInstance(), mac.copy { name = " " }, mac.copy { id = "a b" }, mac.copy { os = "a\u202Eb" })) {
            channel = FakeMessageChannel()
            channel.says(peerMessage { pairDetails = device })
            service.connect(GOLDEN)
            assertFailed<PairingError.Channel>()
            assertTrue(channel.closed)
        }
    }

    @Test fun messagesOutOfOrderAreRefused() = test {
        channel.says(PAIR_ACCEPT)
        service.connect(GOLDEN)
        assertFailed<PairingError.Channel>()
        assertTrue(dao.rows.value.isEmpty())
    }

    @Test fun sessionMessagesAreRefusedWhilePairing() = test {
        val job = compare()
        channel.says(PING)
        job.join()
        assertTrue(assertFailed<PairingError.Channel>().cause is SecureChannelError.UnexpectedMessage)
        assertTrue(dao.rows.value.isEmpty())
        assertTrue(channel.closed)
    }

    // Connecting

    @Test fun badCodesNeverConnect() = test {
        service.connect("https://example.com")
        assertFailed<PairingError.InvalidCode>()
        service.connect(GOLDEN.replace("1798000000", "1797999999"))
        assertFailed<PairingError.ExpiredCode>()
        service.connect(GOLDEN.replace("192.168.1.10", "8.8.8.8"))
        assertFailed<PairingError.NotLocal>()
        assertEquals(0, dialled)
    }

    @Test fun connectionProblemsKeepTheirOwnMessage() = test {
        suspend fun failsWith(error: Exception): PairingError {
            dialError = error
            service.connect(GOLDEN)
            return state<PairingState.Failed>().error
        }
        val refused = NetworkError.ConnectionRefused()
        assertEquals(refused.message, (failsWith(refused) as PairingError.Network).message)
        assertTrue(failsWith(IOException("EPERM")) is PairingError.Network)
        assertTrue(failsWith(SecureChannelError.HandshakeFailed()) is PairingError.Channel)
        assertTrue(failsWith(SecurityError.Unreadable()) is PairingError.PhoneIdentity)
    }

    // Leaving the screen

    @Test fun leavingClosesTheConnectionAndSavesNothing() = test {
        for (waiting in listOf(false, true)) {
            channel = FakeMessageChannel()
            val job = if (waiting) confirm() else compare()
            job.cancelAndJoin()
            service.reset()
            assertTrue(channel.closed)
            assertEquals(PairingState.Idle, service.state.value)
            assertTrue(dao.rows.value.isEmpty())
        }
    }

    /** Once the Mac accepted, saving and telling it belong together. The old attempt must not touch the new screen. */
    @Test fun leavingWhileSavingStillTellsTheMac() = test {
        val saving = CompletableDeferred<Unit>()
        val mayFinish = CompletableDeferred<Unit>()
        dao.beforeInsert = {
            saving.complete(Unit)
            mayFinish.await()
        }
        val job = confirm()
        channel.says(PAIR_ACCEPT)
        saving.await()
        job.cancel()
        service.reset()
        channel.hangsUp()
        mayFinish.complete(Unit)
        job.join()
        assertEquals(1, dao.rows.value.size)
        assertEquals(PAIR_STORED, channel.sent.value.last())
        assertTrue(channel.closed)
        assertEquals(PairingState.Idle, service.state.value)
    }
}
