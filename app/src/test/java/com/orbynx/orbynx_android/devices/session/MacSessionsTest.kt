package com.orbynx.orbynx_android.devices.session

import com.orbynx.orbynx_android.communication.AlbumList
import com.orbynx.orbynx_android.communication.AlbumListRequest
import com.orbynx.orbynx_android.communication.BatteryStatus
import com.orbynx.orbynx_android.communication.DeviceDescription
import com.orbynx.orbynx_android.communication.FakeMessageChannel
import com.orbynx.orbynx_android.communication.FileData
import com.orbynx.orbynx_android.communication.FileDownloadRequest
import com.orbynx.orbynx_android.communication.FileList
import com.orbynx.orbynx_android.communication.FileListFailure
import com.orbynx.orbynx_android.communication.FileListRequest
import com.orbynx.orbynx_android.communication.FileStart
import com.orbynx.orbynx_android.communication.ImageRequest
import com.orbynx.orbynx_android.communication.MessageChannel
import com.orbynx.orbynx_android.communication.MarkReadRequest
import com.orbynx.orbynx_android.communication.NotificationCommand
import com.orbynx.orbynx_android.communication.NotificationImage
import com.orbynx.orbynx_android.communication.NotificationResult
import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.PageRequest
import com.orbynx.orbynx_android.communication.PeerMessage
import com.orbynx.orbynx_android.communication.PhotoList
import com.orbynx.orbynx_android.communication.PhotoListRequest
import com.orbynx.orbynx_android.communication.ScreenTime
import com.orbynx.orbynx_android.communication.SecureChannelError
import com.orbynx.orbynx_android.communication.SendTextRequest
import com.orbynx.orbynx_android.communication.SendTextResult
import com.orbynx.orbynx_android.communication.TextListRequest
import com.orbynx.orbynx_android.communication.Thumbnail
import com.orbynx.orbynx_android.communication.ThumbnailRequest
import com.orbynx.orbynx_android.communication.Topic
import com.orbynx.orbynx_android.devices.storage.DeviceStorageManager
import com.orbynx.orbynx_android.devices.storage.FakeTrustedMacDao
import com.orbynx.orbynx_android.shared.TCPConnection
import java.net.Socket
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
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
    private val mac = DeviceDescription("mac-1", "Studio", "Mac15,3", "macOS 27.2", "computer")
    private val phone = DeviceDescription("phone-1", "Pixel", "Google Pixel", "Android 17", "phone")
    private val key = ByteArray(32) { 7 }
    private val dao = FakeTrustedMacDao()
    private val devices = DeviceStorageManager(dao) { 5 }

    /** What the handshake with the next visitor gives. */
    private var handshake: suspend () -> MessageChannel = { error("no visitor expected") }
    private var handshakes = 0
    private val battery = MutableStateFlow<PeerMessage>(battery(50))
    private val screenTime = MutableStateFlow<PeerMessage>(PeerMessage.ScreenTimeReport(ScreenTime(false, emptyList())))
    private val publishers = mapOf(Topic.BATTERY to battery, Topic.SCREEN_TIME to screenTime)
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
        channel.says(PeerMessage.Hello(mac))
        runCurrent()
        assertEquals(listOf(PeerMessage.Hello(phone)), channel.sent.value)
        assertEquals(setOf("mac-1"), connected())
        return channel to job
    }

    // Opening

    @Test fun aLinkedMacGetsASession() = test {
        devices.trust(mac.copy(name = "Old name", os = "macOS 26.0"), key)
        val (channel, job) = visit()
        assertTrue("this phone says nothing first", channel.sent.value.isEmpty())
        assertTrue(connected().isEmpty())

        channel.says(PeerMessage.Hello(mac.copy(name = " New name ")))
        runCurrent()
        assertEquals(setOf("mac-1"), connected())
        val stored = dao.rows.value.single()
        assertEquals(listOf("New name", "Mac15,3", "macOS 27.2"), listOf(stored.name, stored.model, stored.operatingSystem))

        channel.says(PeerMessage.Ping)
        channel.says(PeerMessage.Ping)
        runCurrent()
        assertEquals(listOf(PeerMessage.Hello(phone), PeerMessage.Pong, PeerMessage.Pong), channel.sent.value)

        channel.hangsUp()
        job.join()
        assertTrue(connected().isEmpty())
        assertEquals("it stays linked", 1, dao.rows.value.size)
    }

    @Test fun aMacThatIsNotLinkedIsToldSoAfterItsHello() = test {
        devices.trust(mac, ByteArray(32) { 9 }) // The same id with another key.
        val (channel, job) = visit()
        assertTrue(channel.sent.value.isEmpty())
        channel.says(PeerMessage.Hello(mac.copy(name = "Imposter")))
        job.join()
        assertEquals(listOf(PeerMessage.NotLinked), channel.sent.value)
        assertTrue(connected().isEmpty())
        assertEquals("Studio", dao.rows.value.single().name)
    }

    @Test fun aLinkedKeyNeedsItsOwnIdAndAValidDescription() = test {
        devices.trust(mac, key)
        for (device in listOf(mac.copy(id = "mac-2"), mac.copy(kind = "phone"), mac.copy(name = " "), mac.copy(name = "a\u202Eb"))) {
            val (channel, job) = visit()
            channel.says(PeerMessage.Hello(device))
            job.join()
            assertTrue("$device", channel.sent.value.isEmpty())
            assertTrue(connected().isEmpty())
            assertEquals("Studio", dao.rows.value.single().name)
        }
    }

    @Test fun helloMustComeFirst() = test {
        devices.trust(mac, key)
        val others = listOf(
            PeerMessage.Ping, PeerMessage.NotLinked, PeerMessage.PairConfirm, PeerMessage.PairRequest(UUID.randomUUID(), mac),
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
        channel.says(PeerMessage.Hello(mac))
        job.join()
        assertTrue(connected().isEmpty())
        dao.beforeDescribe = {}
        val (second, secondJob) = visit()
        second.says(PeerMessage.Hello(mac))
        runCurrent()
        assertEquals(setOf("mac-1"), connected())
        secondJob.cancel()
    }

    // While it is open

    @Test fun otherMessagesEndTheSession() = test {
        for (message in listOf(PeerMessage.Hello(mac), PeerMessage.Pong, PeerMessage.PairAccept, files(1), start(1), data(1, 1), PeerMessage.End(1))) {
            val (channel, job) = connect()
            channel.says(message)
            job.join()
            assertEquals("$message", listOf(PeerMessage.Hello(phone)), channel.sent.value)
            assertTrue(connected().isEmpty())
        }
    }

    @Test fun silenceEndsTheSession() = test {
        val (channel, job) = connect()
        repeat(10) {
            advanceTimeBy(24_000)
            channel.says(PeerMessage.Ping)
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
        devices.trust(mac.copy(id = "mac-2"), otherKey)
        val (second, secondJob) = visit(FakeMessageChannel(otherKey))
        second.says(PeerMessage.Hello(mac.copy(id = "mac-2")))
        runCurrent()
        assertEquals(setOf("mac-1", "mac-2"), connected())
        firstJob.cancel()
        runCurrent()
        assertEquals(setOf("mac-2"), connected())
        secondJob.cancel()
    }

    // Subscriptions

    private fun battery(level: Int) = PeerMessage.Battery(BatteryStatus(level, BatteryStatus.State.DISCHARGING))

    @Test fun aMacGetsOnlyWhatItSubscribedTo() = test {
        val (channel, job) = connect()
        battery.value = battery(49)
        runCurrent()
        assertEquals("nothing before it asks", 1, channel.sent.value.size)

        channel.says(PeerMessage.Subscribe(listOf(Topic.BATTERY, "from-the-future")))
        runCurrent()
        battery.value = battery(48)
        runCurrent()
        assertEquals(listOf(battery(49), battery(48)), channel.sent.value.drop(1))

        channel.says(PeerMessage.Ping)
        runCurrent()
        assertEquals("the session goes on", PeerMessage.Pong, channel.sent.value.last())
        job.cancel()
        runCurrent()
        assertEquals("nobody listens any more", 0, battery.subscriptionCount.value)
    }

    @Test fun subscribingAgainReplacesAndRefreshes() = test {
        val (channel, job) = connect()
        val both = PeerMessage.Subscribe(listOf(Topic.BATTERY, Topic.SCREEN_TIME))
        repeat(2) {
            channel.says(both)
            runCurrent()
        }
        val current = listOf(battery.value, screenTime.value)
        assertEquals(current + current, channel.sent.value.drop(1))
        assertEquals(1, battery.subscriptionCount.value)

        channel.says(PeerMessage.Subscribe(emptyList()))
        runCurrent()
        battery.value = battery(12)
        runCurrent()
        assertEquals(5, channel.sent.value.size)
        job.cancel()
    }

    @Test fun aMacThatLeavesEndsItsSubscription() = test {
        for (leaves in listOf<(FakeMessageChannel) -> Unit>({ it.hangsUp() }, { it.says(PeerMessage.NotLinked) })) {
            val (channel, job) = connect()
            channel.says(PeerMessage.Subscribe(listOf(Topic.BATTERY)))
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
        channel.says(PeerMessage.Subscribe(listOf(Topic.BATTERY)))
        job.join()
        assertTrue(connected().isEmpty())
    }

    @Test fun theHeartbeatDoesNotNeedThePublisher() = runTest {
        val (channel, job) = connect()
        channel.says(PeerMessage.Subscribe(listOf(Topic.BATTERY)))
        channel.says(PeerMessage.Ping)
        runCurrent()
        assertEquals(listOf(PeerMessage.Hello(phone), PeerMessage.Pong), channel.sent.value)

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
        devices.trust(mac.copy(id = "mac-2"), otherKey)
        val (healthy, healthyJob) = visit(FakeMessageChannel(otherKey))
        healthy.says(PeerMessage.Hello(mac.copy(id = "mac-2")))
        broken.failsToSend = battery(49)
        for (channel in listOf(broken, healthy)) channel.says(PeerMessage.Subscribe(listOf(Topic.BATTERY)))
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

    private fun listFiles(id: Int) = PeerMessage.ListFiles(FileListRequest(id, "DCIM", PageRequest(100)))
    private fun files(id: Int) = PeerMessage.Files(FileList(id, Page(emptyList(), total = 0)))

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
        channel.says(PeerMessage.Ping)
        runCurrent()
        assertEquals(PeerMessage.Pong, channel.sent.value.last())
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

    // Photos

    private fun photos(id: Int) = PeerMessage.Photos(PhotoList(id, Page(emptyList(), total = 0)))
    private fun albums(id: Int) = PeerMessage.Albums(AlbumList(id, Page(emptyList(), total = 0)))
    private fun loadThumbnail(id: Int) = PeerMessage.LoadThumbnail(ThumbnailRequest(id, "$id"))
    private fun preview(id: Int) = PeerMessage.Preview(Thumbnail(id, byteArrayOf(1)))

    @Test fun aMacGetsThePhotosItAsksFor() = test {
        val (channel, job) = connect()
        channel.says(PeerMessage.ListAlbums(AlbumListRequest(2, PageRequest(100)))) // Kept until the service runs.
        channel.says(PeerMessage.ListPhotos(PhotoListRequest(1, PageRequest(100), "DCIM")))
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
        channel.says(PeerMessage.ListAlbums(AlbumListRequest(4, PageRequest(100))))
        for (id in 1..2) channel.says(loadThumbnail(id))
        channel.says(PeerMessage.ListPhotos(PhotoListRequest(3, PageRequest(100))))
        channel.says(PeerMessage.Ping)
        runCurrent()
        assertEquals(setOf(preview(2), photos(3), PeerMessage.Pong), channel.sent.value.drop(1).toSet())
        service.cancel()
        runCurrent()
        for (id in 4..18) channel.says(loadThumbnail(id))
        runCurrent()
        assertEquals("16 are open", setOf("mac-1"), connected())
        channel.says(loadThumbnail(19))
        job.join()
        assertTrue(connected().isEmpty())
    }

    // Texts

    private fun listTexts(id: Int) = PeerMessage.ListTexts(TextListRequest(id, "3", PageRequest(100)))
    private fun noTexts(id: Int) = PeerMessage.FilesFailed(FileListFailure(id, FileListFailure.Reason.UNREADABLE))
    private fun sendText(request: Int, to: String = "+15550100") = PeerMessage.SendText(SendTextRequest(request, to, "Hi"))
    private fun textSent(request: Int) = PeerMessage.TextResult(SendTextResult(request, "3"))

    @Test fun listsAndSendsTexts() = test {
        val (channel, job) = connect()
        channel.says(listTexts(1)) // Kept until the service runs, like the next one.
        channel.says(sendText(1))
        runCurrent()
        assertEquals(1, channel.sent.value.size)
        val service = launch { sessions.answerTexts({ noTexts((it as PeerMessage.ListTexts).request.id) }, {}, { SendTextResult(it.request, "3") }) }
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
        for (request in 1..SendTextRequest.MAX_OPEN) channel.says(sendText(request))
        channel.says(listTexts(9))
        channel.says(PeerMessage.Ping)
        runCurrent()
        assertEquals(setOf(noTexts(9), PeerMessage.Pong), channel.sent.value.drop(1).toSet())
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
        channel.says(PeerMessage.MarkRead(MarkReadRequest("3", "42")))
        channel.says(PeerMessage.MarkRead(MarkReadRequest("4", "43")))
        runCurrent()
        assertEquals(listOf(MarkReadRequest("3", "42"), MarkReadRequest("4", "43")), seen)
        assertEquals("it has no answer", 1, channel.sent.value.size)

        channel.says(PeerMessage.MarkRead(MarkReadRequest("3", "")))
        job.join()
        assertEquals("outside the contract", 2, seen.size)
        assertTrue(connected().isEmpty())
        service.cancel()
    }

    // Notifications

    private fun clear(request: Int) = PeerMessage.Command(NotificationCommand.Clear(request, listOf("a".repeat(32))))
    private fun done(request: Int) = PeerMessage.NotificationAnswer(NotificationResult(request))

    @Test fun commandsAndPicturesAreAnsweredInOrder() = test {
        val (channel, job) = connect()
        channel.says(clear(1)) // Kept until the service runs.
        channel.says(PeerMessage.LoadImage(ImageRequest("x")))
        runCurrent()
        assertEquals(1, channel.sent.value.size)
        val service = launch { sessions.answerNotifications({ NotificationResult(it.request) }, { NotificationImage(it) }) }
        repeat(40) {
            channel.says(clear(2 + it))
            runCurrent()
        }
        assertEquals(listOf(done(1), PeerMessage.Image(NotificationImage("x"))) + (2..41).map(::done), channel.sent.value.drop(1))
        assertEquals(setOf("mac-1"), connected())
        service.cancel()
        job.cancel()
    }

    @Test fun aSlowCommandDoesNotHoldUpTheHeartbeatAndTooManyEndTheSession() = test {
        val service = launch { sessions.answerNotifications({ awaitCancellation() }, { NotificationImage(it) }) }
        val (channel, job) = connect()
        for (request in 1..16) channel.says(clear(request))
        channel.says(PeerMessage.Ping)
        runCurrent()
        assertEquals(PeerMessage.Pong, channel.sent.value.last())
        channel.says(clear(17))
        job.join()
        assertTrue(connected().isEmpty())
        service.cancel()
    }

    @Test fun aCommandOutsideTheContractEndsTheSession() = test {
        for (command in listOf(NotificationCommand.Clear(1, emptyList()), NotificationCommand.Snooze(1, "a".repeat(32), 0))) {
            val (channel, job) = connect()
            channel.says(PeerMessage.Command(command))
            job.join()
            assertTrue(connected().isEmpty())
        }
    }

    // Downloads

    private fun download(id: Int) = PeerMessage.Download(FileDownloadRequest(id, "DCIM/$id.jpg"))
    private fun start(id: Int) = PeerMessage.Start(FileStart(id, 3, 5))
    private fun data(id: Int, part: Int) = PeerMessage.Data(FileData(id, byteArrayOf(part.toByte())))

    /** A file in three parts, one each second. */
    private fun slowFile(request: FileDownloadRequest): Flow<PeerMessage> = flow {
        emit(start(request.id))
        for (part in 1..3) {
            delay(1_000)
            emit(data(request.id, part))
        }
        emit(PeerMessage.End(request.id))
    }

    private fun answer(id: Int) = listOf(start(id), data(id, 1), data(id, 2), data(id, 3), PeerMessage.End(id))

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
        channel.says(PeerMessage.Download(FileDownloadRequest(3, "DCIM/3.jpg", urgent = true)))
        advanceTimeBy(3_001)
        assertEquals(PeerMessage.End(3), channel.sent.value.last { it is PeerMessage.End })
        advanceTimeBy(5_000)
        val files = channel.sent.value.drop(1).groupBy {
            when (it) {
                is PeerMessage.Start -> it.start.id
                is PeerMessage.Data -> it.data.id
                else -> (it as PeerMessage.End).id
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
        channel.says(PeerMessage.Ping)
        runCurrent()
        assertEquals(listOf(start(1), data(1, 1), PeerMessage.Pong), channel.sent.value.drop(1))
        service.cancel()
        job.cancel()
    }

    @Test fun aCancelledDownloadStopsWithoutEndingTheSession() = test {
        val (channel, job) = connect()
        val service = launch { sessions.sendFiles(::slowFile) }
        for (id in 1..3) channel.says(download(id))
        advanceTimeBy(1_500)
        channel.says(PeerMessage.CancelDownload(1)) // Being sent.
        channel.says(PeerMessage.CancelDownload(2)) // Waiting.
        channel.says(PeerMessage.CancelDownload(9)) // Unknown, or over already.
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
        channel.says(PeerMessage.CancelDownload(3))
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
        channel.says(PeerMessage.Hello(mac))
        runCurrent()
        assertEquals("their places are free again", PeerMessage.Hello(phone), channel.sent.value.single())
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
        dao.beforeDelete = { assertEquals(PeerMessage.NotLinked, channel.sent.value.last()) }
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
        for (goes in listOf<(FakeMessageChannel) -> Unit>({ it.isStuck = true }, { it.failsToSend = PeerMessage.NotLinked })) {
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
        channel.says(PeerMessage.Hello(mac))
        job.join()
        assertEquals(listOf(PeerMessage.NotLinked), channel.sent.value)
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
            channel.says(PeerMessage.Hello(mac))
            runCurrent()
            assertEquals(PeerMessage.Hello(phone), channel.sent.value.single())
        }
        sessions.unlink("mac-1")
        oldJob.join()
        job.join()
        assertEquals(PeerMessage.NotLinked, channel.sent.value.last())
        assertTrue(channel.closed)
        assertTrue(connected().isEmpty())
        assertTrue(dao.rows.value.isEmpty())
    }
}
