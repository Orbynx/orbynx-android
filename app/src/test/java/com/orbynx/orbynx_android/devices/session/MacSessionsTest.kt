package com.orbynx.orbynx_android.devices.session

import com.orbynx.orbynx_android.communication.COMPUTER
import com.orbynx.orbynx_android.communication.FakeMessageChannel
import com.orbynx.orbynx_android.communication.MessageChannel
import com.orbynx.orbynx_android.communication.NOT_LINKED
import com.orbynx.orbynx_android.communication.PAIR_ACCEPT
import com.orbynx.orbynx_android.communication.PAIR_CONFIRM
import com.orbynx.orbynx_android.communication.PING
import com.orbynx.orbynx_android.communication.PONG
import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.SecureChannelError
import com.orbynx.orbynx_android.communication.TextLimits
import com.orbynx.orbynx_android.communication.albumList
import com.orbynx.orbynx_android.communication.albumListRequest
import com.orbynx.orbynx_android.communication.batteryStatus
import com.orbynx.orbynx_android.communication.deviceDescription
import com.orbynx.orbynx_android.communication.dismissNotifications
import com.orbynx.orbynx_android.communication.downloadCancelled
import com.orbynx.orbynx_android.communication.fileData
import com.orbynx.orbynx_android.communication.fileDownloadRequest
import com.orbynx.orbynx_android.communication.fileEnded
import com.orbynx.orbynx_android.communication.fileList
import com.orbynx.orbynx_android.communication.CallLimits
import com.orbynx.orbynx_android.communication.callAudioChanged
import com.orbynx.orbynx_android.communication.callControlled
import com.orbynx.orbynx_android.communication.callListRequest
import com.orbynx.orbynx_android.communication.callPlaced
import com.orbynx.orbynx_android.communication.callResult
import com.orbynx.orbynx_android.communication.fileListFailure
import com.orbynx.orbynx_android.communication.fileListRequest
import com.orbynx.orbynx_android.communication.fileStart
import com.orbynx.orbynx_android.communication.imageRequest
import com.orbynx.orbynx_android.communication.keyPressed
import com.orbynx.orbynx_android.communication.markReadRequest
import com.orbynx.orbynx_android.communication.mirrorFrameReceived
import com.orbynx.orbynx_android.communication.mirrorStarted
import com.orbynx.orbynx_android.communication.mirrorStopped
import com.orbynx.orbynx_android.communication.notificationImage
import com.orbynx.orbynx_android.communication.notificationResult
import com.orbynx.orbynx_android.communication.offerEnd
import com.orbynx.orbynx_android.communication.pageRequest
import com.orbynx.orbynx_android.communication.pairRequested
import com.orbynx.orbynx_android.communication.photoList
import com.orbynx.orbynx_android.communication.photoListRequest
import com.orbynx.orbynx_android.communication.pressNotification
import com.orbynx.orbynx_android.communication.sendTextRequest
import com.orbynx.orbynx_android.communication.sendTextResult
import com.orbynx.orbynx_android.communication.snoozeNotification
import com.orbynx.orbynx_android.communication.subscribed
import com.orbynx.orbynx_android.communication.textListRequest
import com.orbynx.orbynx_android.communication.thumbnail
import com.orbynx.orbynx_android.communication.thumbnailRequest
import com.orbynx.orbynx_android.communication.touch
import com.orbynx.orbynx_android.communication.typed
import com.orbynx.orbynx_android.devices.storage.DeviceStorageManager
import com.orbynx.orbynx_android.devices.storage.FakeTrustedMacDao
import com.orbynx.orbynx_android.shared.TCPConnection
import com.orbynx.protocol.AlbumListRequest
import com.orbynx.protocol.BatteryStatus
import com.orbynx.protocol.ContactListRequest
import com.orbynx.protocol.ConversationListRequest
import com.orbynx.protocol.CallAction
import com.orbynx.protocol.DeviceDescription
import com.orbynx.protocol.FileDownloadFailure
import com.orbynx.protocol.FileDownloadRequest
import com.orbynx.protocol.FileListFailure
import com.orbynx.protocol.FileStart
import com.orbynx.protocol.OfferEnded
import com.orbynx.protocol.MarkReadRequest
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PhotoListRequest
import com.orbynx.protocol.PressKey
import com.orbynx.protocol.ScreenTime
import com.orbynx.protocol.Subscribe
import com.orbynx.protocol.TouchScreen
import com.orbynx.protocol.copy
import com.orbynx.protocol.fileOffer
import com.orbynx.protocol.offeredFile
import com.orbynx.protocol.withdrawOffer
import com.orbynx.protocol.peerMessage
import com.orbynx.protocol.pressKey
import com.google.protobuf.ByteString
import java.net.Socket
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The test plays the Macs. Time is virtual. */
@OptIn(ExperimentalCoroutinesApi::class)
class MacSessionsTest {
    private val mac = deviceDescription("mac-1", "Studio", "Mac15,3", "macOS 27.2", DeviceDescription.Kind.KIND_COMPUTER)
    private val phone = deviceDescription("phone-1", "Pixel", "Google Pixel", "Android 17", DeviceDescription.Kind.KIND_PHONE)
    private val key = ByteArray(32) { 7 }
    private val dao = FakeTrustedMacDao()
    private val devices = DeviceStorageManager(dao) { 5 }

    /** What the handshake with the next visitor gives. */
    private var handshake: suspend () -> MessageChannel = { error("no visitor expected") }
    private var handshakes = 0
    private val battery = MutableStateFlow<PeerMessage>(battery(50))
    private val screenTime = MutableStateFlow<PeerMessage>(peerMessage { screenTime = ScreenTime.getDefaultInstance() })
    private val publishers = mapOf(Subscribe.Topic.TOPIC_BATTERY to battery, Subscribe.Topic.TOPIC_SCREEN_TIME to screenTime)
    private val sessions = MacSessions(devices, { phone }) {
        handshakes += 1
        handshake()
    }

    /** With both background services: one answers the Macs, the other publishes to them. */
    private fun test(body: suspend TestScope.() -> Unit) = runTest {
        backgroundScope.launch { sessions.publish(publishers) }
        body()
    }

    private suspend fun connected() = sessions.connected.first()

    /** A visitor that finished the handshake. The job ends when the phone is done with it. */
    private fun TestScope.visit(channel: FakeMessageChannel = FakeMessageChannel()): Pair<FakeMessageChannel, Job> {
        handshake = { channel }
        val job = launch { sessions.answer(TCPConnection(Socket())) }
        runCurrent()
        return channel to job
    }

    /** A linked Mac with an open session. */
    private suspend fun TestScope.connect(): Pair<FakeMessageChannel, Job> {
        devices.trust(mac, key)
        val (channel, job) = visit()
        channel.says(peerMessage { hello = mac })
        runCurrent()
        assertEquals(listOf(peerMessage { hello = phone }), channel.sent.value)
        assertEquals(setOf("mac-1"), connected())
        return channel to job
    }

    // Opening

    @Test fun aLinkedMacGetsASession() = test {
        devices.trust(mac.copy { name = "Old name"; os = "macOS 26.0" }, key)
        val (channel, job) = visit()
        assertTrue("this phone says nothing first", channel.sent.value.isEmpty())
        assertTrue(connected().isEmpty())

        channel.says(peerMessage { hello = mac.copy { name = " New name " } })
        runCurrent()
        assertEquals(setOf("mac-1"), connected())
        val stored = dao.rows.value.single()
        assertEquals(listOf("New name", "Mac15,3", "macOS 27.2"), listOf(stored.name, stored.model, stored.operatingSystem))

        channel.says(PING)
        channel.says(PING)
        runCurrent()
        assertEquals(listOf(peerMessage { hello = phone }, PONG, PONG), channel.sent.value)

        channel.hangsUp()
        job.join()
        assertTrue(connected().isEmpty())
        assertEquals("it stays linked", 1, dao.rows.value.size)
    }

    @Test fun aMacThatIsNotLinkedIsToldSoAfterItsHello() = test {
        devices.trust(mac, ByteArray(32) { 9 }) // The same id with another key.
        val (channel, job) = visit()
        assertTrue(channel.sent.value.isEmpty())
        channel.says(peerMessage { hello = mac.copy { name = "Imposter" } })
        job.join()
        assertEquals(listOf(NOT_LINKED), channel.sent.value)
        assertTrue(connected().isEmpty())
        assertEquals("Studio", dao.rows.value.single().name)
    }

    @Test fun aLinkedKeyNeedsItsOwnIdAndAValidDescription() = test {
        devices.trust(mac, key)
        for (device in listOf(mac.copy { id = "mac-2" }, mac.copy { kind = DeviceDescription.Kind.KIND_PHONE }, mac.copy { clearKind() }, mac.copy { name = " " }, mac.copy { name = "a\u202Eb" })) {
            val (channel, job) = visit()
            channel.says(peerMessage { hello = device })
            job.join()
            assertTrue("$device", channel.sent.value.isEmpty())
            assertTrue(connected().isEmpty())
            assertEquals("Studio", dao.rows.value.single().name)
        }
    }

    @Test fun helloMustComeFirst() = test {
        devices.trust(mac, key)
        val others = listOf(
            PING, NOT_LINKED, PAIR_CONFIRM, pairRequested(UUID.randomUUID(), mac),
        )
        for (message in others) {
            val (channel, job) = visit()
            channel.says(message)
            job.join()
            assertTrue("$message", channel.sent.value.isEmpty())
        }
    }

    @Test fun aFailedHandshakeEndsOnlyThatVisit() = test {
        handshake = { throw SecureChannelError.HandshakeFailed() }
        sessions.answer(TCPConnection(Socket()))
        connect().second.cancel()
    }

    @Test fun aFailureToSaveEndsOnlyThatSession() = test {
        devices.trust(mac, key)
        dao.beforeDescribe = { throw IllegalStateException("disk full") }
        val (channel, job) = visit()
        channel.says(peerMessage { hello = mac })
        job.join()
        assertTrue(connected().isEmpty())
        dao.beforeDescribe = {}
        val (second, secondJob) = visit()
        second.says(peerMessage { hello = mac })
        runCurrent()
        assertEquals(setOf("mac-1"), connected())
        secondJob.cancel()
    }

    // What this phone asks for

    @Test fun aMacTellsHowItIsAndIsAskedForFilesOnlyThen() = test {
        backgroundScope.launch { sessions.sendRequests() }
        val (channel, job) = connect()
        val page = pageRequest(10)
        assertTrue(sessions.answering.first().isEmpty())
        assertTrue(runCatching { sessions.files("mac-1", "", page) }.exceptionOrNull() is MacFileError.Offline)
        channel.says(peerMessage { computerState = COMPUTER })
        runCurrent()
        assertEquals(mapOf("mac-1" to COMPUTER), sessions.computers.value)
        assertEquals(setOf("mac-1"), sessions.answering.first())

        val answer = launch { assertEquals(3, sessions.files("mac-1", "", page).total) }
        runCurrent()
        assertEquals(peerMessage { listFiles = fileListRequest(1, "", page) }, channel.sent.value.last())
        channel.says(peerMessage { files = fileList(1, Page(emptyList(), null, 3)) })
        answer.join()

        channel.hangsUp()
        job.join()
        assertTrue(sessions.answering.first().isEmpty())
        assertEquals("the last state stays", 1, sessions.computers.value.size)
        sessions.unlink("mac-1")
        assertTrue("until it is removed", sessions.computers.value.isEmpty())
    }

    @Test fun aStateThatMakesNoSenseEndsTheSession() = test {
        val (channel, job) = connect()
        channel.says(peerMessage { computerState = COMPUTER.copy { processorLoad = 101 } })
        job.join()
        assertTrue(sessions.computers.value.isEmpty())
    }

    // What it offers

    private fun offered(id: Long, count: Int = 2) = peerMessage { offerFiles = fileOffer { this.id = id; files = count; size = 10; title = "a.jpg" } }

    @Test fun anOfferIsTakenAndAnswered() = test {
        backgroundScope.launch { sessions.sendRequests() }
        backgroundScope.launch {
            sessions.answerOffers {
                assertEquals(listOf("mac-1", "Studio"), listOf(it.macId, it.mac))
                it.load(1, 0, object : FileReceiver {
                    override fun start(file: FileStart) = assertEquals("a.jpg", file.path)
                    override fun write(content: ByteString) = Unit
                })
                offerEnd(it.offer.id, OfferEnded.Reason.REASON_COMPLETE, skipped = 1)
            }
        }
        val (channel, job) = connect()
        channel.says(offered(9))
        runCurrent()
        val request = channel.sent.value.last().downloadFile
        assertEquals(9L to 1, request.offered.offer to request.offered.number)
        channel.says(PING)
        channel.says(peerMessage { fileStart = fileStart(request.id, 1, 1).copy { path = "a.jpg" } })
        channel.says(peerMessage { fileData = fileData(request.id, ByteArray(1)) })
        channel.says(fileEnded(request.id))
        runCurrent()
        assertEquals(listOf(PONG, peerMessage { offerEnded = offerEnd(9, OfferEnded.Reason.REASON_COMPLETE, 1) }), channel.sent.value.takeLast(2))
        channel.hangsUp()
        job.join()
    }

    @Test fun anOfferCanBeTakenBackOrReplaced() = test {
        val seen = mutableListOf<MacOffer>()
        val open = mutableListOf<Long>()
        backgroundScope.launch {
            sessions.answerOffers {
                seen += it
                open += it.offer.id
                try {
                    awaitCancellation()
                } finally {
                    open -= it.offer.id
                }
            }
        }
        val (channel, job) = connect()
        channel.says(offered(1))
        channel.says(peerMessage { withdrawOffer = withdrawOffer { id = 7 } })
        runCurrent()
        assertEquals("another one was taken back", listOf(1L), open)
        channel.says(peerMessage { withdrawOffer = withdrawOffer { id = 1 } })
        runCurrent()
        assertTrue(open.isEmpty() && seen.single().isWithdrawn)
        channel.says(offered(2))
        runCurrent()
        channel.says(offered(3))
        runCurrent()
        assertEquals(listOf(3L), open)
        assertEquals(listOf(true, true, false), seen.map { it.isWithdrawn })
        channel.hangsUp()
        job.join()
        runCurrent()
        assertTrue(open.isEmpty())
        assertFalse("it can come again", seen.last().isWithdrawn)
    }

    @Test fun anOfferOutsideTheContractEndsTheSession() = test {
        for (offer in listOf(offered(0), offered(-1), offered(1, 0), offered(1, 100_001))) {
            val (channel, job) = connect()
            channel.says(offer)
            job.join()
            assertTrue(connected().isEmpty())
        }
    }

    // What this phone offers

    private fun offeredFiles(id: Long, count: Int = 2) = OfferedFiles(fileOffer { this.id = id; files = count; size = 10; title = "a.jpg" }) { request ->
        flow {
            emit(peerMessage { fileStart = fileStart(request.id, 5, 1).copy { path = "${request.offered.number}.jpg" } })
            // The first one never ends.
            while (request.offered.number == 1) {
                delay(10)
                emit(data(request.id, 1))
            }
            emit(fileEnded(request.id))
        }
    }

    private fun collect(id: Int, offerId: Long, number: Int, from: Long = 0) = peerMessage {
        downloadFile = fileDownloadRequest(id, "", from).copy { offered = offeredFile { offer = offerId; this.number = number } }
    }

    private fun TestScope.offer(files: OfferedFiles) = async { runCatching { sessions.offer("mac-1", files) } }.also { runCurrent() }

    private fun withServices(body: suspend TestScope.() -> Unit) = test {
        backgroundScope.launch { sessions.sendRequests() }
        backgroundScope.launch { sessions.sendOffered() }
        body()
    }

    @Test fun aMacCollectsWhatThisPhoneOffers() = withServices {
        val (channel, _) = connect()
        assertTrue("an older Mac would end the session", offer(offeredFiles(7)).await().exceptionOrNull() is MacFileError.Offline)
        assertTrue(sessions.takingFiles.first().isEmpty())
        channel.says(subscribed(Subscribe.Topic.TOPIC_PHONE_OFFERS))
        runCurrent()
        assertEquals(setOf("mac-1"), sessions.takingFiles.first())

        val end = offer(offeredFiles(7))
        assertEquals(offeredFiles(7).offer, channel.sent.value.last().offerFiles)
        channel.says(collect(1, 7, 2))
        runCurrent()
        assertEquals("2.jpg", channel.sent.value[channel.sent.value.size - 2].fileStart.path)
        assertEquals(fileEnded(1), channel.sent.value.last())
        channel.says(peerMessage { offerEnded = offerEnd(6, OfferEnded.Reason.REASON_DECLINED) })
        runCurrent()
        assertTrue("that was an older one", end.isActive)
        channel.says(peerMessage { offerEnded = offerEnd(7, OfferEnded.Reason.REASON_COMPLETE, 1) })
        assertEquals(offerEnd(7, OfferEnded.Reason.REASON_COMPLETE, 1), end.await().getOrThrow())

        val sent = channel.sent.value.size
        channel.says(collect(2, 7, 2))
        runCurrent()
        assertEquals("it is over", FileDownloadFailure.Reason.REASON_NOT_FOUND, channel.sent.value.drop(sent).single().downloadFailed.reason)
    }

    @Test fun stoppingTakesTheFilesBack() = withServices {
        val (channel, _) = connect()
        channel.says(subscribed(Subscribe.Topic.TOPIC_PHONE_OFFERS))
        runCurrent()
        val end = offer(offeredFiles(7))
        channel.says(collect(1, 7, 1))
        runCurrent()
        end.cancel()
        runCurrent()
        assertEquals(peerMessage { withdrawOffer = withdrawOffer { id = 7 } }, channel.sent.value.last())
        // The line is free again.
        offer(offeredFiles(8))
        channel.says(collect(2, 8, 2))
        advanceTimeBy(100)
        assertEquals(fileEnded(2), channel.sent.value.last())
    }

    @Test fun aLostConnectionEndsNoOffer() = withServices {
        val (channel, _) = connect()
        channel.says(subscribed(Subscribe.Topic.TOPIC_PHONE_OFFERS))
        runCurrent()
        val end = offer(offeredFiles(7))
        channel.hangsUp()
        assertTrue(end.await().exceptionOrNull() is MacFileError.Disconnected)
        assertTrue(sessions.takingFiles.first().isEmpty())
    }

    @Test fun collectingOutsideTheContractEndsTheSession() = withServices {
        val wrong = listOf(
            listOf(collect(1, 7, 0)), listOf(collect(1, 7, 3)), listOf(collect(1, 7, 1, -1)), listOf(collect(1, 7, 1), collect(1, 7, 2)),
            List(17) { collect(it, 7, 1) }, listOf(peerMessage { offerEnded = offerEnd(7, OfferEnded.Reason.REASON_COMPLETE, -1) }),
        )
        for (messages in wrong) {
            val (channel, job) = connect()
            channel.says(subscribed(Subscribe.Topic.TOPIC_PHONE_OFFERS))
            runCurrent()
            offer(offeredFiles(7))
            messages.forEach(channel::says)
            job.join()
            assertTrue(connected().isEmpty())
        }
    }

    // While it is open

    @Test fun otherMessagesEndTheSession() = test {
        for (message in listOf(peerMessage { hello = mac }, PONG, PAIR_ACCEPT, files(1), start(1), data(1, 1), fileEnded(1))) {
            val (channel, job) = connect()
            channel.says(message)
            job.join()
            assertEquals("$message", listOf(peerMessage { hello = phone }), channel.sent.value)
            assertTrue(connected().isEmpty())
        }
    }

    @Test fun silenceEndsTheSession() = test {
        val (channel, job) = connect()
        repeat(10) {
            advanceTimeBy(24_000)
            channel.says(PING)
            runCurrent()
        }
        assertEquals(setOf("mac-1"), connected())
        val lastPing = currentTime
        job.join()
        assertEquals(25_000, currentTime - lastPing)
        assertTrue(connected().isEmpty())
    }

    @Test fun aNewSessionReplacesTheOldOne() = test {
        val (old, oldJob) = connect()
        val (new, newJob) = connect()
        oldJob.join()
        assertTrue(old.closed)
        assertFalse(new.closed)
        assertEquals("the old one must not take the new one with it", setOf("mac-1"), connected())
        newJob.cancel()
    }

    @Test fun twoMacsCanBeConnected() = test {
        val (_, firstJob) = connect()
        val otherKey = ByteArray(32) { 8 }
        devices.trust(mac.copy { id = "mac-2" }, otherKey)
        val (second, secondJob) = visit(FakeMessageChannel(otherKey))
        second.says(peerMessage { hello = mac.copy { id = "mac-2" } })
        runCurrent()
        assertEquals(setOf("mac-1", "mac-2"), connected())
        firstJob.cancel()
        runCurrent()
        assertEquals(setOf("mac-2"), connected())
        secondJob.cancel()
    }

    // Subscriptions

    private fun battery(level: Int) = peerMessage { battery = batteryStatus(level, BatteryStatus.State.STATE_DISCHARGING) }

    @Test fun aMacGetsOnlyWhatItSubscribedTo() = test {
        val (channel, job) = connect()
        battery.value = battery(49)
        runCurrent()
        assertEquals("nothing before it asks", 1, channel.sent.value.size)

        channel.says(peerMessage { subscribe = Subscribe.newBuilder().addTopics(Subscribe.Topic.TOPIC_BATTERY).addTopicsValue(99).build() })
        runCurrent()
        battery.value = battery(48)
        runCurrent()
        assertEquals(listOf(battery(49), battery(48)), channel.sent.value.drop(1))

        channel.says(PING)
        runCurrent()
        assertEquals("the session goes on", PONG, channel.sent.value.last())
        job.cancel()
        runCurrent()
        assertEquals("nobody listens any more", 0, battery.subscriptionCount.value)
    }

    @Test fun subscribingAgainReplacesAndRefreshes() = test {
        val (channel, job) = connect()
        val both = subscribed(Subscribe.Topic.TOPIC_BATTERY, Subscribe.Topic.TOPIC_SCREEN_TIME)
        repeat(2) {
            channel.says(both)
            runCurrent()
        }
        val current = listOf(battery.value, screenTime.value)
        assertEquals(current + current, channel.sent.value.drop(1))
        assertEquals(1, battery.subscriptionCount.value)

        channel.says(subscribed())
        runCurrent()
        battery.value = battery(12)
        runCurrent()
        assertEquals(5, channel.sent.value.size)
        job.cancel()
    }

    @Test fun aMacThatLeavesEndsItsSubscription() = test {
        for (leaves in listOf<(FakeMessageChannel) -> Unit>({ it.hangsUp() }, { it.says(NOT_LINKED) })) {
            val (channel, job) = connect()
            channel.says(subscribed(Subscribe.Topic.TOPIC_BATTERY))
            runCurrent()
            assertEquals(1, battery.subscriptionCount.value)
            leaves(channel)
            job.join()
            runCurrent()
            assertEquals(0, battery.subscriptionCount.value)
            assertTrue(connected().isEmpty())
        }
    }

    @Test fun aReportThatCannotBeSentEndsTheSession() = test {
        val (channel, job) = connect()
        channel.failsToSend = battery.value
        channel.says(subscribed(Subscribe.Topic.TOPIC_BATTERY))
        job.join()
        assertTrue(connected().isEmpty())
    }

    @Test fun theHeartbeatDoesNotNeedThePublisher() = runTest {
        val (channel, job) = connect()
        channel.says(subscribed(Subscribe.Topic.TOPIC_BATTERY))
        channel.says(PING)
        runCurrent()
        assertEquals(listOf(peerMessage { hello = phone }, PONG), channel.sent.value)

        val publishing = launch { sessions.publish(publishers) }
        runCurrent()
        assertEquals("the subscription was kept", battery.value, channel.sent.value.last())

        publishing.cancel()
        runCurrent()
        assertEquals(0, battery.subscriptionCount.value)
        assertEquals("the session goes on", setOf("mac-1"), connected())
        job.cancel()
    }

    @Test fun oneBrokenSessionDoesNotStopTheOthers() = test {
        val (broken, brokenJob) = connect()
        val otherKey = ByteArray(32) { 8 }
        devices.trust(mac.copy { id = "mac-2" }, otherKey)
        val (healthy, healthyJob) = visit(FakeMessageChannel(otherKey))
        healthy.says(peerMessage { hello = mac.copy { id = "mac-2" } })
        broken.failsToSend = battery(49)
        for (channel in listOf(broken, healthy)) channel.says(subscribed(Subscribe.Topic.TOPIC_BATTERY))
        runCurrent()

        battery.value = battery(49)
        brokenJob.join()
        battery.value = battery(48)
        runCurrent()
        assertEquals(setOf("mac-2"), connected())
        assertEquals(battery(48), healthy.sent.value.last())
        healthyJob.cancel()
    }

    // Files

    private fun listFiles(id: Int) = peerMessage { listFiles = fileListRequest(id, "DCIM", pageRequest(100)) }
    private fun files(id: Int) = peerMessage { files = fileList(id, Page(emptyList(), total = 0)) }

    @Test fun aMacGetsTheFoldersItAsksFor() = test {
        val (channel, job) = connect()
        channel.says(listFiles(1)) // Kept until the service runs.
        runCurrent()
        assertEquals(1, channel.sent.value.size)

        val service = launch { sessions.answerFiles { files(it.id) } }
        channel.says(listFiles(2))
        runCurrent()
        assertEquals(listOf(files(1), files(2)), channel.sent.value.drop(1))
        service.cancel()
        runCurrent()
        assertEquals("the session goes on", setOf("mac-1"), connected())
        job.cancel()
    }

    @Test fun aSlowFolderDoesNotHoldUpTheHeartbeat() = test {
        val (channel, job) = connect()
        val service = launch { sessions.answerFiles { awaitCancellation() } }
        channel.says(listFiles(0))
        runCurrent()
        for (id in 1..100) channel.says(listFiles(id))
        channel.says(PING)
        runCurrent()
        assertEquals(PONG, channel.sent.value.last())
        service.cancel()

        // Only the newest are still worth an answer.
        val next = launch { sessions.answerFiles { files(it.id) } }
        runCurrent()
        assertEquals((93..100).map(::files), channel.sent.value.drop(2))
        next.cancel()
        job.cancel()
    }

    @Test fun anAnswerThatCannotBeSentEndsOnlyThatSession() = test {
        val service = launch { sessions.answerFiles { files(it.id) } }
        val (channel, job) = connect()
        channel.failsToSend = files(1)
        channel.says(listFiles(1))
        job.join()
        assertTrue(connected().isEmpty())
        val (again, againJob) = connect()
        again.says(listFiles(2))
        runCurrent()
        assertEquals(files(2), again.sent.value.last())
        service.cancel()
        againJob.cancel()
    }

    /** Protocol Buffers read a request without its page like any other. */
    @Test fun aRequestWithoutItsPageEndsTheSession() = test {
        val requests = listOf(
            peerMessage { listFiles = listFiles(1).listFiles.copy { clearPage() } },
            peerMessage { listPhotos = PhotoListRequest.getDefaultInstance() },
            peerMessage { listAlbums = AlbumListRequest.getDefaultInstance() },
            peerMessage { listConversations = ConversationListRequest.getDefaultInstance() },
            peerMessage { listTexts = listTexts(1).listTexts.copy { clearPage() } },
            peerMessage { listContacts = ContactListRequest.getDefaultInstance() },
        )
        for (request in requests) {
            val (channel, job) = connect()
            channel.says(request)
            job.join()
            assertEquals("${request.contentCase}", 1, channel.sent.value.size)
            assertTrue(connected().isEmpty())
        }
    }

    // Photos

    private fun photos(id: Int) = peerMessage { photos = photoList(id, Page(emptyList(), total = 0)) }
    private fun albums(id: Int) = peerMessage { albums = albumList(id, Page(emptyList(), total = 0)) }
    private fun loadThumbnail(id: Int) = peerMessage { loadThumbnail = thumbnailRequest(id, "$id") }
    private fun preview(id: Int) = peerMessage { thumbnail = thumbnail(id, byteArrayOf(1)) }

    @Test fun aMacGetsThePhotosItAsksFor() = test {
        val (channel, job) = connect()
        channel.says(peerMessage { listAlbums = albumListRequest(2, pageRequest(100)) }) // Kept until the service runs.
        channel.says(peerMessage { listPhotos = photoListRequest(1, pageRequest(100), "DCIM") })
        val service = launch { sessions.answerPhotos({ albums(it.id) }, { photos(it.id) }, { preview(it.id).thumbnail }) }
        runCurrent()
        repeat(40) {
            channel.says(loadThumbnail(it))
            runCurrent()
        }
        assertEquals(listOf(albums(2), photos(1)) + (0..39).map(::preview), channel.sent.value.drop(1))
        service.cancel()
        runCurrent()
        assertEquals("the session goes on", setOf("mac-1"), connected())
        job.cancel()
    }

    @Test fun aSlowAnswerHoldsUpNothingElseAndTooManyEndTheSession() = test {
        val service = launch {
            sessions.answerPhotos({ awaitCancellation() }, { photos(it.id) }) { if (it.id == 1) awaitCancellation() else preview(it.id).thumbnail }
        }
        val (channel, job) = connect()
        channel.says(peerMessage { listAlbums = albumListRequest(4, pageRequest(100)) })
        for (id in 1..2) channel.says(loadThumbnail(id))
        channel.says(peerMessage { listPhotos = photoListRequest(3, pageRequest(100)) })
        channel.says(PING)
        runCurrent()
        assertEquals(setOf(preview(2), photos(3), PONG), channel.sent.value.drop(1).toSet())
        service.cancel()
        runCurrent()
        for (id in 4..18) channel.says(loadThumbnail(id))
        runCurrent()
        assertEquals("16 are open", setOf("mac-1"), connected())
        channel.says(loadThumbnail(19))
        job.join()
        assertTrue(connected().isEmpty())
    }

    // Calls

    private fun listCalls(id: Int) = peerMessage { listCalls = callListRequest(id, pageRequest(100)) }
    private fun noCalls(id: Int) = peerMessage { filesFailed = fileListFailure(id, FileListFailure.Reason.REASON_UNREADABLE) }
    private fun callDone(request: Int) = peerMessage { callResult = callResult(request, null) }

    @Test fun listsAndHandlesCalls() = test {
        val (channel, job) = connect()
        val requests = listOf(callPlaced(1, "+15550100"), callControlled(2, "c1", CallAction.CALL_ACTION_END), callAudioChanged(3, muted = true))
        requests.forEach(channel::says) // Kept until the service runs.
        channel.says(listCalls(1))
        val performed = ArrayList<PeerMessage>()
        val service = launch {
            sessions.answerCalls({ noCalls(it.id) }) {
                performed += it
                callResult(performed.size, null)
            }
        }
        runCurrent()
        assertEquals("in this order", requests, performed)
        assertEquals(setOf(noCalls(1), callDone(1), callDone(2), callDone(3)), channel.sent.value.drop(1).toSet())
        service.cancel()
        runCurrent()
        assertEquals("the session goes on", setOf("mac-1"), connected())
        job.cancel()
    }

    @Test fun tooManyRequestsForCallsEndTheSession() = test {
        val service = launch { sessions.answerCalls({ noCalls(it.id) }) { awaitCancellation() } }
        val (channel, job) = connect()
        for (request in 1..CallLimits.MAX_OPEN) channel.says(callAudioChanged(request, muted = true))
        channel.says(listCalls(9))
        channel.says(PING)
        runCurrent()
        assertEquals("the history doesn't wait", setOf(noCalls(9), PONG), channel.sent.value.drop(1).toSet())
        channel.says(callAudioChanged(17, muted = true))
        job.join()
        assertTrue(connected().isEmpty())
        service.cancel()
    }

    @Test fun aCallOutsideTheContractIsNeverMade() = test {
        val service = launch { sessions.answerCalls({ noCalls(it.id) }) { error("performed") } }
        val refused = listOf("", "12", "*100#", "+1 555", "tel:911", "1".repeat(21)).map { callPlaced(1, it) } +
            callControlled(1, "", CallAction.CALL_ACTION_END) + callControlled(1, "a".repeat(65), CallAction.CALL_ACTION_END) +
            callAudioChanged(1) + callAudioChanged(1, device = "")
        for (message in refused) {
            val (channel, job) = connect()
            channel.says(message)
            job.join()
            assertTrue(message.toString(), connected().isEmpty())
        }
        service.cancel()
    }

    // Texts

    private fun listTexts(id: Int) = peerMessage { listTexts = textListRequest(id, "3", pageRequest(100)) }
    private fun noTexts(id: Int) = peerMessage { filesFailed = fileListFailure(id, FileListFailure.Reason.REASON_UNREADABLE) }
    private fun sendText(request: Int, to: String = "+15550100") = peerMessage { sendText = sendTextRequest(request, to, "Hi") }
    private fun textSent(request: Int) = peerMessage { textResult = sendTextResult(request, "3") }

    @Test fun listsAndSendsTexts() = test {
        val (channel, job) = connect()
        channel.says(listTexts(1)) // Kept until the service runs, like the next one.
        channel.says(sendText(1))
        runCurrent()
        assertEquals(1, channel.sent.value.size)
        val service = launch { sessions.answerTexts({ noTexts(it.listTexts.id) }, {}, { sendTextResult(it.request, "3") }) }
        runCurrent()
        repeat(40) {
            channel.says(sendText(2 + it))
            runCurrent()
        }
        assertEquals(setOf(noTexts(1), textSent(1)), channel.sent.value.drop(1).take(2).toSet())
        assertEquals((2..41).map(::textSent), channel.sent.value.drop(3))
        service.cancel()
        runCurrent()
        assertEquals("the session goes on", setOf("mac-1"), connected())
        job.cancel()
    }

    /** Sending waits for the mobile network. */
    @Test fun aSlowTextHoldsUpOnlyOtherTextsAndTooManyEndTheSession() = test {
        val started = ArrayList<Int>()
        val service = launch {
            sessions.answerTexts({ noTexts(9) }, {}) {
                started += it.request
                awaitCancellation()
            }
        }
        val (channel, job) = connect()
        for (request in 1..TextLimits.MAX_OPEN) channel.says(sendText(request))
        channel.says(listTexts(9))
        channel.says(PING)
        runCurrent()
        assertEquals(setOf(noTexts(9), PONG), channel.sent.value.drop(1).toSet())
        assertEquals("one after the other", listOf(1), started)
        channel.says(sendText(17))
        job.join()
        assertTrue(connected().isEmpty())
        service.cancel()
    }

    @Test fun aTextOutsideTheContractIsNeverSent() = test {
        val service = launch { sessions.answerTexts({ noTexts(1) }, {}) { error("sent") } }
        for (to in listOf("", "12", "AD-MYBANK", "+1 555", "*123#", "1".repeat(21))) {
            val (channel, job) = connect()
            channel.says(sendText(1, to))
            job.join()
            assertTrue(to, connected().isEmpty())
        }
        service.cancel()
    }

    /** Without this, a conversation that was read on a Mac stays unread. */
    @Test fun remembersWhatAMacsUserHasSeen() = test {
        val seen = ArrayList<MarkReadRequest>()
        val service = launch { sessions.answerTexts({ noTexts(1) }, { seen += it }) { awaitCancellation() } }
        val (channel, job) = connect()
        channel.says(sendText(1)) // Waits for the mobile network, and must not hold it up.
        channel.says(peerMessage { markRead = markReadRequest("3", "42") })
        channel.says(peerMessage { markRead = markReadRequest("4", "43") })
        runCurrent()
        assertEquals(listOf(markReadRequest("3", "42"), markReadRequest("4", "43")), seen)
        assertEquals("it has no answer", 1, channel.sent.value.size)

        channel.says(peerMessage { markRead = markReadRequest("3", "") })
        job.join()
        assertEquals("outside the contract", 2, seen.size)
        assertTrue(connected().isEmpty())
        service.cancel()
    }

    // Notifications

    private fun clear(request: Int) = peerMessage { dismissNotifications = dismissNotifications(request, listOf("a".repeat(32))) }
    private fun done(request: Int) = peerMessage { notificationResult = notificationResult(request) }

    @Test fun commandsAndPicturesAreAnsweredInOrder() = test {
        val (channel, job) = connect()
        channel.says(clear(1)) // Kept until the service runs.
        channel.says(peerMessage { loadImage = imageRequest("x") })
        runCurrent()
        assertEquals(1, channel.sent.value.size)
        val service = launch { sessions.answerNotifications({ notificationResult(it.dismissNotifications.request) }, { notificationImage(it) }) }
        repeat(40) {
            channel.says(clear(2 + it))
            runCurrent()
        }
        assertEquals(listOf(done(1), peerMessage { image = notificationImage("x") }) + (2..41).map(::done), channel.sent.value.drop(1))
        assertEquals(setOf("mac-1"), connected())
        service.cancel()
        job.cancel()
    }

    @Test fun aSlowCommandDoesNotHoldUpTheHeartbeatAndTooManyEndTheSession() = test {
        val service = launch { sessions.answerNotifications({ awaitCancellation() }, { notificationImage(it) }) }
        val (channel, job) = connect()
        for (request in 1..16) channel.says(clear(request))
        channel.says(PING)
        runCurrent()
        assertEquals(PONG, channel.sent.value.last())
        channel.says(clear(17))
        job.join()
        assertTrue(connected().isEmpty())
        service.cancel()
    }

    @Test fun aCommandOutsideTheContractEndsTheSession() = test {
        val commands = listOf(
            peerMessage { dismissNotifications = dismissNotifications(1, emptyList()) },
            peerMessage { pressNotification = pressNotification(1, "", "", 0) },
            peerMessage { snoozeNotification = snoozeNotification(1, "a".repeat(32), 0) },
        )
        for (command in commands) {
            val (channel, job) = connect()
            channel.says(command)
            job.join()
            assertTrue(connected().isEmpty())
        }
    }

    // Downloads

    private fun download(id: Int) = peerMessage { downloadFile = fileDownloadRequest(id, "DCIM/$id.jpg") }
    private fun start(id: Int) = peerMessage { fileStart = fileStart(id, 3, 5) }
    private fun data(id: Int, part: Int) = peerMessage { fileData = fileData(id, byteArrayOf(part.toByte())) }

    /** A file in three parts, one each second. */
    private fun slowFile(request: FileDownloadRequest): Flow<PeerMessage> = flow {
        emit(start(request.id))
        for (part in 1..3) {
            delay(1_000)
            emit(data(request.id, part))
        }
        emit(fileEnded(request.id))
    }

    private fun answer(id: Int) = listOf(start(id), data(id, 1), data(id, 2), data(id, 3), fileEnded(id))

    @Test fun filesAreSentOneAfterTheOther() = test {
        val (channel, job) = connect()
        channel.says(download(1)) // Kept until the service runs.
        channel.says(download(2))
        runCurrent()
        assertEquals(1, channel.sent.value.size)
        val service = launch { sessions.sendFiles(::slowFile) }
        advanceTimeBy(6_001)
        assertEquals(answer(1) + answer(2), channel.sent.value.drop(1))
        service.cancel()
        runCurrent()
        assertEquals("the session goes on", setOf("mac-1"), connected())
        job.cancel()
    }

    /** Someone is waiting to see a photo, while a long film is on its way. */
    @Test fun anUrgentFileDoesNotWaitForTheOthers() = test {
        val (channel, job) = connect()
        val service = launch { sessions.sendFiles(::slowFile) }
        for (id in 1..2) channel.says(download(id))
        advanceTimeBy(1_500)
        channel.says(peerMessage { downloadFile = fileDownloadRequest(3, "DCIM/3.jpg", urgent = true) })
        advanceTimeBy(3_001)
        assertEquals(fileEnded(3), channel.sent.value.last { it.hasFileEnd() })
        advanceTimeBy(5_000)
        val files = channel.sent.value.drop(1).groupBy {
            when {
                it.hasFileStart() -> it.fileStart.id
                it.hasFileData() -> it.fileData.id
                else -> it.fileEnd.id
            }
        }
        assertEquals(mapOf(1 to answer(1), 2 to answer(2), 3 to answer(3)), files)
        service.cancel()
        job.cancel()
    }

    @Test fun theHeartbeatGoesOnDuringADownload() = test {
        val (channel, job) = connect()
        val service = launch { sessions.sendFiles(::slowFile) }
        channel.says(download(1))
        advanceTimeBy(1_500)
        channel.says(PING)
        runCurrent()
        assertEquals(listOf(start(1), data(1, 1), PONG), channel.sent.value.drop(1))
        service.cancel()
        job.cancel()
    }

    @Test fun aCancelledDownloadStopsWithoutEndingTheSession() = test {
        val (channel, job) = connect()
        val service = launch { sessions.sendFiles(::slowFile) }
        for (id in 1..3) channel.says(download(id))
        advanceTimeBy(1_500)
        channel.says(downloadCancelled(1)) // Being sent.
        channel.says(downloadCancelled(2)) // Waiting.
        channel.says(downloadCancelled(9)) // Unknown, or over already.
        advanceTimeBy(10_000)
        assertEquals(listOf(start(1), data(1, 1)) + answer(3), channel.sent.value.drop(1))
        assertEquals(setOf("mac-1"), connected())
        assertFalse(channel.closed)
        service.cancel()
        job.cancel()
    }

    @Test fun tooManyDownloadsOrTheSameTwiceEndTheSession() = test {
        for (ids in listOf(1..17, listOf(1, 1))) {
            val (channel, job) = connect()
            ids.forEach { channel.says(download(it)) }
            job.join()
            assertTrue(connected().isEmpty())
        }
        val (channel, job) = connect()
        for (id in 1..16) channel.says(download(id))
        channel.says(downloadCancelled(3))
        channel.says(download(17))
        runCurrent()
        assertEquals("a cancelled one makes room", setOf("mac-1"), connected())
        job.cancel()
    }

    @Test fun aMacThatLeavesEndsItsDownloads() = test {
        val service = launch { sessions.sendFiles(::slowFile) }
        val (channel, job) = connect()
        channel.says(download(1))
        advanceTimeBy(1_500)
        assertTrue(sessions.isSending.first { it })
        channel.hangsUp()
        job.join()
        sessions.isSending.first { !it }
        val sent = channel.sent.value.size
        advanceTimeBy(10_000)
        assertEquals(sent, channel.sent.value.size)

        val (again, againJob) = connect()
        again.says(download(1))
        advanceTimeBy(4_000)
        assertEquals("the service still works", answer(1), again.sent.value.drop(1))
        service.cancel()
        againJob.cancel()
    }

    /** It keeps the phone awake, so it must end, but not between two files. */
    @Test fun itTellsWhetherFilesAreBeingSent() = test {
        val changes = ArrayList<Pair<Long, Boolean>>()
        backgroundScope.launch { sessions.isSending.collect { changes += currentTime to it } }
        backgroundScope.launch { sessions.sendFiles(::slowFile) }
        val (channel, job) = connect()
        channel.says(download(1))
        advanceTimeBy(3_500) // Over since half a second.
        channel.says(download(2))
        advanceTimeBy(10_000)
        assertEquals(listOf(0L to false, 0L to true, 7_500L to false), changes)
        job.cancel()
    }

    // Strangers

    @Test fun fewStrangersAreHeardAtOnce() = test {
        val (_, session) = connect()
        handshakes = 0
        handshake = { awaitCancellation() }
        val waiting = List(4) { launch { sessions.answer(TCPConnection(Socket())) } }
        runCurrent()
        sessions.answer(TCPConnection(Socket())) // Returns at once.
        assertEquals(4, handshakes)

        waiting.first().cancel()
        runCurrent()
        val (channel, job) = visit()
        channel.says(peerMessage { hello = mac })
        runCurrent()
        assertEquals("their places are free again", peerMessage { hello = phone }, channel.sent.value.single())
        job.cancel()
        session.cancel()
        waiting.forEach { it.cancel() }
    }

    @Test fun aSilentStrangerIsDropped() = test {
        val (_, job) = visit()
        job.join()
        assertEquals(10_000, currentTime)
    }

    // Removing a Mac

    @Test fun removingAConnectedMacTellsItFirst() = test {
        val (channel, job) = connect()
        dao.beforeDelete = { assertEquals(NOT_LINKED, channel.sent.value.last()) }
        sessions.unlink("mac-1")
        job.join()
        assertTrue(channel.closed)
        assertTrue(dao.rows.value.isEmpty())
        assertTrue(connected().isEmpty())
    }

    @Test fun removingAMacThatIsNotConnected() = test {
        devices.trust(mac, key)
        sessions.unlink("mac-1")
        assertTrue(dao.rows.value.isEmpty())
    }

    @Test fun aMacThatIsGoneDoesNotDelayItsRemoval() = test {
        for (goes in listOf<(FakeMessageChannel) -> Unit>({ it.isStuck = true }, { it.failsToSend = NOT_LINKED })) {
            val (channel, job) = connect()
            goes(channel)
            val start = currentTime
            sessions.unlink("mac-1")
            assertTrue(currentTime - start <= 2_000)
            job.join()
            assertTrue(channel.closed)
            assertTrue(dao.rows.value.isEmpty())
        }
    }

    @Test fun aMacRemovedWhileItConnectsGetsNoSession() = test {
        devices.trust(mac, key)
        dao.beforeDescribe = { devices.revoke("mac-1") }
        val (channel, job) = visit()
        channel.says(peerMessage { hello = mac })
        job.join()
        assertEquals(listOf(NOT_LINKED), channel.sent.value)
        assertTrue(connected().isEmpty())
        assertTrue("it is not added again", dao.rows.value.isEmpty())
    }

    @Test fun aMacThatConnectsAgainDuringItsRemovalIsDismissedToo() = test {
        val (_, oldJob) = connect()
        lateinit var channel: FakeMessageChannel
        lateinit var job: Job
        dao.beforeDelete = {
            val visit = visit()
            channel = visit.first
            job = visit.second
            channel.says(peerMessage { hello = mac })
            runCurrent()
            assertEquals(peerMessage { hello = phone }, channel.sent.value.single())
        }
        sessions.unlink("mac-1")
        oldJob.join()
        job.join()
        assertEquals(NOT_LINKED, channel.sent.value.last())
        assertTrue(channel.closed)
        assertTrue(connected().isEmpty())
        assertTrue(dao.rows.value.isEmpty())
    }

    // The screen

    /** Answers with its number, then goes on until it is cancelled. */
    private inner class Mirror {
        val requests = mutableListOf<MirrorRequest>()
        val ended = mutableListOf<Int>()

        fun show(request: MirrorRequest): Flow<PeerMessage> = flow {
            requests += request
            try {
                emit(battery(request.id))
                awaitCancellation()
            } finally {
                ended += request.id
            }
        }
    }

    @Test fun aMacStartsAndStopsTheScreen() = test {
        val mirror = Mirror()
        backgroundScope.launch { sessions.answerMirroring(mirror::show) }
        val (channel, job) = connect()
        channel.says(mirrorStarted(1))
        runCurrent()
        assertEquals(battery(1), channel.sent.value.last())
        assertEquals("Studio", mirror.requests.single().mac)
        assertEquals(0, mirror.requests.single().received.value.number)

        channel.says(mirrorFrameReceived(1, 5))
        channel.says(mirrorFrameReceived(2, 9)) // Not this one.
        channel.says(mirrorStopped(2))
        runCurrent()
        assertEquals(5, mirror.requests.single().received.value.number)
        assertTrue(mirror.ended.isEmpty())

        channel.says(mirrorStopped(1))
        channel.says(mirrorStopped(1))
        channel.says(mirrorFrameReceived(1, 6)) // It was on its way.
        channel.says(PING)
        runCurrent()
        assertEquals(listOf(1), mirror.ended)
        assertEquals("the session goes on", PONG, channel.sent.value.last())
        job.cancel()
    }

    @Test fun askingAgainOrLeavingEndsTheScreen() = test {
        val mirror = Mirror()
        backgroundScope.launch { sessions.answerMirroring(mirror::show) }
        val (channel, job) = connect()
        channel.says(mirrorStarted(1))
        channel.says(PING)
        runCurrent()
        channel.says(mirrorStarted(2))
        runCurrent()
        assertEquals(listOf(1), mirror.ended)
        assertEquals(battery(2), channel.sent.value.last())
        channel.hangsUp()
        job.join()
        runCurrent()
        assertEquals(listOf(1, 2), mirror.ended)
    }

    @Test fun framesWaitForASlowNetwork() = test {
        var made = 0
        backgroundScope.launch {
            sessions.answerMirroring {
                flow {
                    while (true) emit(battery(++made))
                }
            }
        }
        val (channel, job) = connect()
        channel.isStuck = true
        channel.says(mirrorStarted(1))
        runCurrent()
        assertTrue("$made", made in 1..2)
        job.cancel()
    }

    // Control

    @Test fun whatAMacDoesWithTheScreenIsHandedOverInOrder() = test {
        val mirror = Mirror()
        val done = mutableListOf<Pair<MirrorRequest, PeerMessage>>()
        backgroundScope.launch { sessions.answerMirroring(mirror::show) }
        backgroundScope.launch { sessions.answerControl { request, input -> done += request to input } }
        val (channel, job) = connect()
        channel.says(keyPressed(1, PressKey.Key.KEY_HOME)) // It shows no screen yet.
        channel.says(mirrorStarted(1))
        val inputs = listOf(
            touch(1, TouchScreen.Phase.PHASE_DOWN, 0, 0, 5), touch(1, TouchScreen.Phase.PHASE_UP, 863, 1919, 9),
            keyPressed(1, PressKey.Key.KEY_VOLUME_UP), typed(1, "a\n\tb"),
        )
        inputs.forEach(channel::says)
        channel.says(typed(2, "x"))
        runCurrent()
        assertEquals(inputs, done.map { it.second })
        assertTrue(done.all { it.first === mirror.requests.single() })

        channel.says(mirrorStopped(1))
        channel.says(typed(1, "x"))
        channel.says(PING)
        runCurrent()
        assertEquals("the screen is over", inputs.size, done.size)
        assertEquals("the session goes on", PONG, channel.sent.value.last())
        job.cancel()
    }

    @Test fun inputsOutsideTheContractEndTheSession() = test {
        val down = TouchScreen.Phase.PHASE_DOWN
        val wrong = listOf(
            touch(1, TouchScreen.Phase.PHASE_UNSPECIFIED, 0, 0, 0), touch(1, down, -1, 0, 0), touch(1, down, 864, 0, 0), touch(1, down, 0, 1920, 0),
            touch(1, down, 0, 0, -1), touch(1, down, 0, 0, 0, width = 8), touch(1, down, 0, 0, 0, height = 9000),
            typed(1, ""), typed(1, "a".repeat(1_001)), typed(1, "\u0000"), typed(1, "\u001b[A"), typed(1, "\u0085"),
        )
        for (message in wrong) {
            val (channel, job) = connect()
            channel.says(mirrorStarted(1))
            channel.says(message)
            job.join()
            assertTrue("$message", connected().isEmpty())
        }
        val (channel, job) = connect()
        channel.says(mirrorStarted(1))
        channel.says(typed(1, "a".repeat(1_000)))
        channel.says(peerMessage { pressKey = pressKey { id = 1; keyValue = 99 } }) // From a newer Mac.
        channel.says(PING)
        runCurrent()
        assertEquals(PONG, channel.sent.value.last())
        job.cancel()
    }

    @Test fun aMacCantFillTheMemory() = test {
        val (channel, job) = connect()
        channel.says(mirrorStarted(1))
        repeat(1_025) { channel.says(typed(1, "a")) }
        job.join()
        assertTrue(connected().isEmpty())
    }
}
