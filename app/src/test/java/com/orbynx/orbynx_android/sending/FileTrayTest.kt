package com.orbynx.orbynx_android.sending

import com.orbynx.orbynx_android.communication.fileDownloadRequest
import com.orbynx.orbynx_android.communication.offerEnd
import com.orbynx.orbynx_android.devices.session.MacFileError
import com.orbynx.orbynx_android.devices.session.OfferedFiles
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.files.FileContent
import com.orbynx.orbynx_android.files.FileVersion
import com.orbynx.orbynx_android.sending.Sending.State
import com.orbynx.protocol.OfferEnded
import com.orbynx.protocol.OfferEnded.Reason
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.copy
import com.orbynx.protocol.offeredFile
import java.nio.ByteBuffer
import java.nio.file.attribute.FileTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The test plays the other apps and the Macs. Time is virtual. */
@OptIn(ExperimentalCoroutinesApi::class)
class FileTrayTest {
    private class Memory(var text: String) : FileContent {
        var isClosed = false
        override fun version() = FileVersion(text.length.toLong(), FileTime.fromMillis(5_000))
        override fun read(bytes: ByteBuffer, position: Long): Int {
            val rest = text.toByteArray().drop(position.toInt()).take(bytes.remaining())
            bytes.put(rest.toByteArray())
            return if (rest.isEmpty()) -1 else rest.size
        }
        override fun close() { isClosed = true }
    }

    private val contents = mutableMapOf<String, Memory>()
    private val macs = MutableStateFlow(listOf(mac("a", "Studio"), mac("b", "Air")))
    private val connected = MutableStateFlow(setOf("a", "b"))
    private val taking = MutableStateFlow(setOf("a", "b"))
    private val offers = mutableListOf<Pair<String, OfferedFiles>>()
    /** What a Mac does with an offer. */
    private var answer: suspend (OfferedFiles) -> OfferEnded = { files ->
        for (number in 1..files.offer.files) files.load(number)
        offerEnd(files.offer.id, Reason.REASON_COMPLETE)
    }
    private val opener = FileOpener { address ->
        if (address.startsWith("bad")) null
        else TrayFile(address, address.substringAfterLast('/'), 6, "text/plain", contents.getOrPut(address) { Memory("abcdef") })
    }
    private val tray = FileTray(opener, macs, connected, taking, { mac, files ->
        offers += mac to files
        answer(files)
    }) { 0 }

    private fun mac(id: String, name: String) = TrustedMac(id, name, "Mac15,3", "macOS 27.2", ByteArray(32), "ab", 1)

    private suspend fun OfferedFiles.load(number: Int, offset: Long = 0): List<PeerMessage> =
        read(fileDownloadRequest(1, "", offset).copy { offered = offeredFile { offer = this@load.offer.id; this.number = number } }).toList()

    private fun test(body: suspend TestScope.() -> Unit) = runTest {
        backgroundScope.launch { tray.run() }
        body()
    }

    /** The files are read on another thread, so virtual time alone is not enough. */
    private suspend fun over(count: Int = 1) = tray.sendings.first { all -> all.count { it.isOver } == count }

    // Collecting

    @Test fun collectsFilesOnce() = test {
        tray.add(listOf("x/1.txt", "x/1.txt", "bad", "y/2.txt"))
        tray.add(listOf("y/2.txt"))
        assertEquals(listOf("1.txt", "2.txt"), tray.files.value.map { it.name })
        assertEquals(0, tray.opening.value)
        tray.add(listOf("bad"))
        assertEquals(1, tray.leftOut.value)
    }

    @Test fun whatIsRemovedIsClosed() = test {
        tray.add(listOf("1", "2", "3"))
        tray.remove(tray.files.value[0])
        assertEquals(listOf(true, false, false), contents.values.map { it.isClosed })
        tray.clear()
        assertTrue(contents.values.all { it.isClosed } && tray.files.value.isEmpty())
    }

    @Test fun picksTheFirstMacThatIsReady() = test {
        taking.value = setOf("b")
        assertEquals("b", tray.receiver.first()?.id)
        assertEquals(listOf(Receiver.Readiness.Outdated, Receiver.Readiness.Ready), tray.receivers.first().map { it.readiness })
        tray.pick("a")
        assertEquals("a", tray.receiver.first()?.id)
        connected.value = emptySet()
        taking.value = emptySet()
        assertEquals(Receiver.Readiness.Offline, tray.receiver.first()?.readiness)
        macs.value = emptyList()
        assertEquals(null, tray.receiver.first())
    }

    // Sending

    private suspend fun send(vararg names: String, to: String = "a") {
        tray.add(names.toList())
        tray.send(tray.receivers.first().first { it.id == to })
    }

    @Test fun sendsEverythingInTheTray() = test {
        val answers = mutableListOf<PeerMessage>()
        answer = { files ->
            for (number in 1..3) answers += files.load(number)
            offerEnd(files.offer.id, Reason.REASON_COMPLETE, 1)
        }
        send("x/a.txt", "y/A.txt", "z/..")
        assertTrue(tray.files.value.isEmpty())
        val sending = over().single()
        assertEquals(State.Finished(1), sending.state)
        assertEquals(18L to 18L, sending.sent to sending.size)
        val offer = offers.single().second.offer
        assertEquals(listOf(3, 18L, "a.txt"), listOf(offer.files, offer.size, offer.title))
        assertTrue(offer.id > 0)
        val starts = answers.filter { it.hasFileStart() }.map { it.fileStart }
        assertEquals("a Mac takes both for the same name", listOf("a.txt", "A (2).txt"), starts.take(2).map { it.path })
        assertFalse(starts[2].path in listOf("..", ".", ""))
        assertEquals("text/plain", starts[0].type)
        assertTrue(contents.values.all { it.isClosed })
        tray.removeFinished()
        assertTrue(tray.sendings.value.isEmpty())
    }

    @Test fun goesOnWithTheSameOfferAfterALostConnection() = test {
        var attempts = 0
        answer = { files ->
            attempts += 1
            files.load(attempts)
            if (attempts < 5) throw MacFileError.Disconnected()
            offerEnd(files.offer.id, Reason.REASON_COMPLETE)
        }
        send("1", "2", "3", "4", "5")
        assertEquals("something arrived each time", State.Finished(0), over().single().state)
        assertEquals(5, offers.size)
        assertEquals(1, offers.map { it.second.offer.id }.distinct().size)
    }

    @Test fun waitsForAMacThatIsAway() = test {
        taking.value = emptySet()
        send("1")
        advanceTimeBy(600_000)
        assertTrue(offers.isEmpty() && tray.sendings.value.single().state == State.Waiting)
        taking.value = setOf("a")
        assertEquals(State.Finished(0), over().single().state)
    }

    @Test fun aMacThatAlwaysEndsTheConnectionIsGivenUp() = test {
        answer = { throw MacFileError.Disconnected() }
        send("1")
        assertTrue(over().single().state is State.Failed)
        assertEquals(3, offers.size)
        assertFalse("it can be sent again", contents.getValue("1").isClosed)
        answer = { offerEnd(it.offer.id, Reason.REASON_COMPLETE) }
        tray.retry(tray.sendings.value.single().id)
        assertEquals(State.Finished(0), tray.sendings.first { it.singleOrNull()?.state is State.Finished }.single().state)
        assertTrue("as a new offer", offers.last().second.offer.id != offers.first().second.offer.id)
        assertTrue(contents.getValue("1").isClosed)
    }

    @Test fun saysWhyTheMacDoesNotHaveThem() = test {
        for (reason in listOf(Reason.REASON_DECLINED, Reason.REASON_STOPPED, Reason.REASON_NO_SPACE, Reason.REASON_FAILED, Reason.REASON_UNSPECIFIED)) {
            answer = { offerEnd(it.offer.id, reason) }
            send("1")
            assertTrue((over().single().state as State.Failed).message.contains("Studio"))
            tray.dismiss(tray.sendings.value.single().id)
        }
        answer = { offerEnd(it.offer.id, Reason.REASON_COMPLETE, 1) }
        send("1")
        assertTrue("nothing arrived", over().single().state is State.Failed)
    }

    @Test fun oneAtATimeForEachMac() = test {
        val open = mutableListOf<String>()
        answer = { files ->
            open += files.offer.title
            try { awaitCancellation() } finally { open -= files.offer.title }
        }
        send("1")
        send("2")
        send("3", to = "b")
        runCurrent()
        assertEquals(listOf("1", "3"), open)
        val first = tray.sendings.value.first()
        tray.dismiss(first.id)
        runCurrent()
        assertEquals(listOf("3", "2"), open)
        assertTrue(contents.getValue("1").isClosed)
        tray.forget("a")
        runCurrent()
        assertEquals(listOf("3"), open)
        assertEquals(1, tray.sendings.value.size)
    }

    @Test fun goesOnWhenTheServiceStartsAgain() = runTest {
        answer = { awaitCancellation() }
        val service = launch { tray.run() }
        send("1")
        runCurrent()
        assertEquals(State.Running, tray.sendings.value.single().state)
        service.cancel()
        runCurrent()
        assertEquals(State.Waiting, tray.sendings.value.single().state)
        answer = { offerEnd(it.offer.id, Reason.REASON_COMPLETE) }
        backgroundScope.launch { tray.run() }
        assertEquals(State.Finished(0), over().single().state)
    }

    // Words and the panel

    @Test fun namesAreDifferentAndSafe() {
        assertEquals(listOf("a.jpg", "a (2).jpg", "A (3).JPG", "b", "b (2)"), uniqueNames(listOf("a.jpg", "a.jpg", "A.JPG", "b", "b")))
        assertFalse(uniqueNames(listOf("x/../y")).single().contains('/'))
    }

    @Test fun theHandleStaysOnTheScreen() {
        assertEquals(PanelPlace(false, 0.5f), PanelPlace.at(10f, 500f, 400, 1000))
        assertEquals(PanelPlace(true, 0.92f), PanelPlace.at(300f, 5000f, 400, 1000))
        assertEquals(0, PanelPlace(height = 0.08f).top(300, 1000))
        assertEquals(700, PanelPlace(height = 0.92f).top(300, 1000))
        assertEquals("larger than the screen", 0, PanelPlace().top(2000, 1000))
    }

    @Test fun onlyFilesOpenThePanel() {
        assertTrue(mayHaveFiles(listOf("image/jpeg")) && mayHaveFiles(listOf("text/plain", "application/pdf")))
        for (types in listOf(emptyList(), listOf("text/plain"), listOf("text/html", "text/plain"), listOf("application/vnd.android.activity")))
            assertFalse(mayHaveFiles(types))
    }
}
