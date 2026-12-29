package com.orbynx.orbynx_android.files.mac

import com.google.protobuf.ByteString
import com.orbynx.orbynx_android.communication.fileStart
import com.orbynx.orbynx_android.communication.offerEnd
import com.orbynx.orbynx_android.devices.session.FileReceiver
import com.orbynx.orbynx_android.devices.session.MacFileError
import com.orbynx.orbynx_android.devices.session.MacOffer
import com.orbynx.orbynx_android.files.mac.IncomingFiles.State
import com.orbynx.protocol.OfferEnded
import com.orbynx.protocol.OfferEnded.Reason
import com.orbynx.protocol.copy
import com.orbynx.protocol.fileOffer
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The test plays the Mac. Time is virtual. */
@OptIn(ExperimentalCoroutinesApi::class)
class MacOffersTest {
    private class Choice(override var asksFirst: Boolean = false) : MacOffers.Saved

    private val storage = MemoryStorage()
    private val choice = Choice()
    private val connected = MutableStateFlow(setOf("mac"))
    /** The files that were asked for, with the offset. */
    private val asked = mutableListOf<Pair<Int, Long>>()
    /** What the Mac does with a request. */
    private var mac: suspend (number: Int, offset: Long, FileReceiver) -> Unit = { number, offset, receiver -> receiver.sends("$number.txt", "abcdef", offset) }
    private var scope: TestScope? = null
    private val offers = MacOffers(storage, choice) { scope?.currentTime ?: 0 }

    private fun FileReceiver.begin(path: String, size: Int, modified: Long = 1) =
        start(fileStart(1, size.toLong(), modified).copy { this.path = path })

    private fun FileReceiver.write(text: String) = write(ByteString.copyFromUtf8(text))

    private fun FileReceiver.sends(path: String, text: String, offset: Long, modified: Long = 1) {
        begin(path, text.length, modified)
        write(text.drop(offset.toInt()))
    }

    private fun test(asksFirst: Boolean = false, body: suspend TestScope.() -> Unit) = runTest {
        scope = this
        offers.askFirst(asksFirst)
        backgroundScope.launch { offers.run(connected) }
        body()
    }

    private fun offer(id: Long = 1, files: Int = 2, size: Long = 12, macId: String = "mac") = MacOffer(
        macId, "Studio", fileOffer { this.id = id; this.files = files; this.size = size; title = "1.txt" },
    ) { number, offset, receiver ->
        asked += number to offset
        mac(number, offset, receiver)
    }

    private fun TestScope.receive(offer: MacOffer = offer()): Deferred<OfferEnded> =
        async { offers.receive(offer) }.also { runCurrent() }

    private fun complete(id: Long = 1, skipped: Int = 0) = offerEnd(id, Reason.REASON_COMPLETE, skipped)
    private val only get() = offers.all.value.single()

    @Test fun aLinkedMacNeedsNoAnswer() = test {
        val states = mutableListOf<State>()
        val runs = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { offers.all.collect { all -> all.forEach { states += it.state } } }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { offers.isRunning.collect { runs += it } }
        assertEquals(complete(), receive().await())
        assertEquals("never a question", listOf(State.Waiting, State.Running, State.Finished(0, null)), states.distinct())
        assertEquals("the phone stays awake only meanwhile", listOf(false, true, false), runs)
    }

    @Test fun nothingIsLoadedBeforeTheUserSaidYes() = test(asksFirst = true) {
        val end = receive()
        assertEquals(State.Asking, only.state)
        advanceTimeBy(600_000)
        assertTrue("it waits as long as it takes", asked.isEmpty() && end.isActive && storage.unfinished.isEmpty())
        offers.accept(1)
        runCurrent()
        assertEquals(complete(), end.await())
        assertEquals(listOf(1 to 0L, 2 to 0L), asked)
        assertEquals(listOf("1.txt" to "abcdef", "2.txt" to "abcdef"), storage.finished)
        assertEquals(State.Finished(0, null), only.state)
        assertEquals(2 to 12L, only.saved to only.received)
    }

    @Test fun decliningLoadsNothing() = test(asksFirst = true) {
        val end = receive()
        offers.remove(1)
        runCurrent()
        assertEquals(offerEnd(1, Reason.REASON_DECLINED), end.await())
        assertTrue(asked.isEmpty() && offers.all.value.isEmpty())
        assertEquals("the answer got lost", offerEnd(1, Reason.REASON_DECLINED), receive().await())
        assertTrue("nobody is asked twice", offers.all.value.isEmpty())
    }

    @Test fun theChoiceIsKept() = test(asksFirst = true) {
        assertTrue(choice.asksFirst && offers.asksFirst.value)
        offers.askFirst(false)
        assertFalse(choice.asksFirst || offers.asksFirst.value)
        assertEquals(complete(), receive().await())
    }

    @Test fun theOnlyFileCanBeOpened() = test {
        assertEquals(complete(), receive(offer(files = 1, size = 6)).await())
        assertEquals(State.Finished(0, "file:1.txt"), only.state)
        offers.removeFinished()
        assertTrue(offers.all.value.isEmpty())
    }

    @Test fun foldersStayTogether() = test {
        mac = { number, offset, receiver -> receiver.sends(if (number == 1) "Trip/Day 1/a" else "/Trip//b\u202E", "x", offset) }
        receive().await()
        assertEquals(listOf("Trip/Day 1/a", "Trip/b\uFFFD"), storage.finished.map { it.first })
    }

    @Test fun itGoesOnAfterALostConnection() = test(asksFirst = true) {
        mac = { number, offset, receiver ->
            if (number == 1) receiver.sends("1.txt", "abcdef", offset)
            else {
                receiver.begin("2.txt", 6)
                receiver.write("abcd")
                throw MacFileError.Disconnected()
            }
        }
        val lost = receive()
        offers.accept(1)
        runCurrent()
        assertTrue("the session ends it", lost.isActive)
        lost.cancel()
        connected.value = emptySet()
        runCurrent()
        assertEquals(State.Waiting, only.state)
        advanceTimeBy(3_600_000)
        assertEquals("a Mac that is away may come back", State.Waiting, only.state)

        mac = { number, offset, receiver -> receiver.sends("$number.txt", "abcdef", offset) }
        connected.value = setOf("mac")
        assertEquals("without another question", complete(), receive().await())
        assertEquals(listOf(1 to 0L, 2 to 0L, 2 to 4L), asked)
        assertEquals(listOf("1.txt" to "abcdef", "2.txt" to "abcdef"), storage.finished)
    }

    @Test fun anEndIsRepeatedIfItGotLost() = test {
        assertEquals(complete(), receive().await())
        assertEquals(complete(), receive().await())
        assertEquals("nothing is loaded twice", 2, asked.size)
        assertEquals(1, offers.all.value.size)
        assertEquals(complete(2), receive(offer(id = 2)).await())
        assertEquals(4, asked.size)
    }

    @Test fun aNewSessionWaitsForTheOldOne() = test {
        val old = receive(offer().also { mac = { _, _, _ -> awaitCancellation() } })
        val new = receive()
        assertEquals("one at a time", 1, asked.size)
        mac = { number, offset, receiver -> receiver.sends("$number.txt", "abcdef", offset) }
        old.cancel()
        assertEquals(complete(), new.await())
        assertEquals(2, storage.finished.size)
    }

    @Test fun stoppingKeepsWhatIsComplete() = test {
        mac = { number, offset, receiver ->
            if (number == 1) receiver.sends("1.txt", "abcdef", offset)
            else {
                receiver.begin("2.txt", 6)
                receiver.write("ab")
                awaitCancellation()
            }
        }
        val end = receive()
        assertEquals(State.Running, only.state)
        assertEquals(listOf("2.txt"), storage.unfinished)
        offers.remove(1)
        assertEquals(offerEnd(1, Reason.REASON_STOPPED), end.await())
        assertTrue(storage.unfinished.isEmpty() && offers.all.value.isEmpty())
        assertEquals(listOf("1.txt" to "abcdef"), storage.finished)
    }

    @Test fun aMacCanTakeItBack() = test(asksFirst = true) {
        val asking = offer()
        val question = receive(asking)
        asking.isWithdrawn = true
        question.cancel()
        runCurrent()
        assertTrue("nobody has to know", offers.all.value.isEmpty())

        offers.askFirst(false)
        mac = { _, _, receiver ->
            receiver.begin("1.txt", 6)
            awaitCancellation()
        }
        val running = offer(id = 2)
        val loading = receive(running)
        running.isWithdrawn = true
        loading.cancel()
        runCurrent()
        assertEquals(State.Failed("Stopped on your Mac."), only.state)
        assertTrue(storage.unfinished.isEmpty())
    }

    @Test fun whatNobodySendsAnyMoreGoesAway() = test(asksFirst = true) {
        receive().cancel()
        runCurrent()
        advanceTimeBy(29_000)
        assertEquals(State.Asking, only.state)
        advanceTimeBy(2_000)
        assertTrue("a question without a Mac", offers.all.value.isEmpty())

        offers.askFirst(false)
        mac = { _, _, _ -> awaitCancellation() }
        receive(offer(id = 2)).cancel()
        runCurrent()
        advanceTimeBy(31_000)
        assertTrue("the Mac is here, but forgot it", only.state is State.Failed)
    }

    @Test fun anotherOfferReplacesTheLastOne() = test {
        mac = { _, _, receiver ->
            receiver.begin("1.txt", 6)
            awaitCancellation()
        }
        receive().cancel()
        runCurrent()
        val other = receive(offer(id = 5, macId = "other"))
        receive(offer(id = 2)).cancel()
        runCurrent()
        assertTrue(offers.all.value.first { it.id == 1L }.state is State.Failed)
        assertEquals("another Mac has its own", State.Running, offers.all.value.first { it.id == 5L }.state)
        other.cancel()
    }

    @Test fun filesThatTheMacCannotReadAreLeftOut() = test {
        mac = { number, offset, receiver ->
            when (number) {
                1 -> throw MacFileError.Unreadable()
                2 -> throw MacFileError.NotFound()
                else -> receiver.sends("$number.txt", "abcdef", offset)
            }
        }
        assertEquals(complete(skipped = 2), receive(offer(files = 3)).await())
        assertEquals(State.Finished(2, null) to 1, only.state to only.saved)
        mac = { _, _, _ -> throw MacFileError.NoAccess() }
        assertEquals(complete(2, skipped = 2), receive(offer(id = 2)).await())
        assertTrue("nothing arrived", offers.all.value.last().state is State.Failed)
    }

    @Test fun aFileThatChangedStartsOver() = test {
        mac = { _, offset, receiver ->
            if (asked.size == 1) {
                receiver.begin("1.txt", 6)
                receiver.write("abcd")
                throw MacFileError.Changed()
            }
            receiver.sends("1.txt", "xyz", offset, modified = 2)
        }
        assertEquals(complete(), receive(offer(files = 1)).await())
        assertEquals(listOf(1 to 0L, 1 to 0L), asked)
        assertEquals("nothing of the old one", listOf("1.txt" to "xyz"), storage.finished)
        assertTrue(storage.unfinished.isEmpty())

        mac = { _, _, _ -> throw MacFileError.Changed() }
        assertEquals("one that never stops changing", complete(2, skipped = 1), receive(offer(id = 2, files = 1)).await())
    }

    @Test fun aFullPhoneSaysSo() = test {
        storage.room = 11
        assertEquals(offerEnd(1, Reason.REASON_NO_SPACE), receive().await())
        assertTrue("known before", asked.isEmpty() && only.state is State.Failed)
        // It became larger after it was offered.
        assertEquals(offerEnd(2, Reason.REASON_NO_SPACE), receive(offer(id = 2, size = 1).also {
            mac = { _, _, receiver -> receiver.begin("1.txt", 50) }
        }).await())
        storage.room = Long.MAX_VALUE
        mac = { _, _, receiver ->
            receiver.begin("1.txt", 6)
            throw MacFileError.NotSaved()
        }
        assertEquals(offerEnd(3, Reason.REASON_FAILED), receive(offer(id = 3)).await())
        assertTrue(storage.unfinished.isEmpty())
    }

    @Test fun aRemovedMacIsForgotten() = test {
        mac = { _, _, receiver ->
            receiver.begin("1.txt", 6)
            awaitCancellation()
        }
        receive().cancel()
        runCurrent()
        offers.forget("mac")
        runCurrent()
        assertTrue(offers.all.value.isEmpty() && storage.unfinished.isEmpty())
    }

    @Test fun progressIsShownAFewTimesASecond() = test {
        mac = { _, _, receiver ->
            receiver.begin("1.txt", 6)
            receiver.write("a")
            assertEquals("too early", 0L, only.received)
            advanceTimeBy(500)
            receiver.write("bc")
            assertEquals(3L to 6L, only.received to only.bytesPerSecond)
            assertEquals(0.5f, only.progress)
            receiver.write("def")
        }
        assertEquals(complete(), receive(offer(files = 1, size = 6)).await())
        assertEquals(6L to 0L, only.received to only.bytesPerSecond)
    }
}
