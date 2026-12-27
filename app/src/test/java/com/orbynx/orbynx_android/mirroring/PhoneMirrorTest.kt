package com.orbynx.orbynx_android.mirroring

import com.orbynx.orbynx_android.communication.MirrorLimits
import com.orbynx.orbynx_android.communication.mirrorEndedMessage
import com.orbynx.orbynx_android.communication.mirrorFrameReceived
import com.orbynx.orbynx_android.communication.mirrorVideo
import com.orbynx.orbynx_android.devices.session.MirrorRequest
import com.orbynx.protocol.MirrorEnded.Reason
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The test plays the Mac and the screen. */
@OptIn(ExperimentalCoroutinesApi::class)
class PhoneMirrorTest {
    private class FakeScreen : ScreenSource {
        val format = ScreenVideo.Format(PixelSize(864, 1920), byteArrayOf(1), 80, listOf(PixelRect(400, 24, 464, 88)))
        /** The next frames. `null` turns the phone. */
        val frames = Channel<ByteArray?>(Channel.UNLIMITED)
        var starts = 0
        var isClosed = false
        var isStopped = false

        override fun video(isCurrent: () -> Boolean): Flow<ScreenVideo> = flow {
            starts += 1
            emit(format)
            var isKey = true
            while (isCurrent()) {
                if (isStopped) throw ScreenUnavailable(Reason.REASON_STOPPED)
                val next = frames.tryReceive()
                // Nothing moves on the screen.
                if (next.isFailure) {
                    delay(50)
                    continue
                }
                emit(ScreenVideo.Frame(next.getOrNull() ?: return@flow, isKey))
                isKey = false
            }
        }

        override fun stop() {
            isStopped = true
        }

        override fun close() {
            isClosed = true
        }
    }

    private val screen = FakeScreen()
    private var ask: suspend (String) -> ScreenSource = { screen }
    private val mirror = PhoneMirror { ask(it) }
    private val request = MirrorRequest(6, "Studio")
    private val sent = mutableListOf<PeerMessage>()

    private fun TestScope.show(request: MirrorRequest = this@PhoneMirrorTest.request, into: MutableList<PeerMessage> = sent) =
        backgroundScope.launch { mirror.show(request).collect { into += it } }

    private fun receive(frame: Int, needsKey: Boolean = false) = request.received(mirrorFrameReceived(6, frame, needsKey).mirrorFrameReceived)
    private fun frames() = sent.filter { it.contentCase == ContentCase.MIRROR_FRAME }.map { it.mirrorFrame }

    @Test fun theFormatComesBeforeTheFrames() = runTest {
        val answer = CompletableDeferred<ScreenSource>()
        ask = { mac ->
            assertEquals("Studio", mac)
            answer.await()
        }
        show()
        runCurrent()
        assertTrue("nothing before the user allowed it", sent.isEmpty())
        assertNull(mirror.watcher.value)
        assertNull("nothing to control yet", mirror.shown.value)

        answer.complete(screen)
        screen.frames.trySend(ByteArray(MirrorLimits.MAX_PART_BYTES + 1))
        screen.frames.trySend(ByteArray(3))
        runCurrent()
        testScheduler.advanceTimeBy(100)
        assertEquals(mirrorVideo(6, 864, 1920, byteArrayOf(1), 80, listOf(400, 24, 64, 64)), sent.first())
        assertEquals(listOf(1 to true, 1 to true, 2 to false), frames().map { it.number to it.key })
        assertEquals(listOf(true, false, false), frames().map { it.more })
        assertEquals("Studio", mirror.watcher.value)
        assertTrue(mirror.shown.value?.request === request && mirror.shown.value?.size == PixelSize(864, 1920))
    }

    @Test fun onlyAFewFramesAreOnTheirWay() = runTest {
        repeat(20) { screen.frames.trySend(ByteArray(1)) }
        show()
        testScheduler.advanceTimeBy(1_000)
        assertEquals(PhoneMirror.MAX_ON_THE_WAY, frames().size)
        receive(3)
        testScheduler.advanceTimeBy(1_000)
        assertEquals(PhoneMirror.MAX_ON_THE_WAY + 3, frames().size)
    }

    @Test fun turningThePhoneStartsTheVideoOver() = runTest {
        screen.frames.trySend(ByteArray(1))
        screen.frames.trySend(null)
        screen.frames.trySend(ByteArray(1))
        show()
        testScheduler.advanceTimeBy(1_000)
        assertEquals(
            listOf(ContentCase.MIRROR_VIDEO, ContentCase.MIRROR_FRAME, ContentCase.MIRROR_VIDEO, ContentCase.MIRROR_FRAME),
            sent.map { it.contentCase },
        )
        assertEquals("the numbers go on", listOf(1 to true, 2 to true), frames().map { it.number to it.key })
        assertFalse(screen.isClosed)
    }

    /** Also while nothing moves on the screen, or the Mac would show nothing for a long time. */
    @Test fun aMacThatCantShowAFrameGetsANewStartOnce() = runTest {
        repeat(3) { screen.frames.trySend(ByteArray(1)) }
        show()
        testScheduler.advanceTimeBy(1_000)
        receive(2, needsKey = true)
        testScheduler.advanceTimeBy(1_000)
        receive(3, needsKey = true) // From before the new start.
        testScheduler.advanceTimeBy(1_000)
        assertEquals(2, screen.starts)
        screen.frames.trySend(ByteArray(1))
        testScheduler.advanceTimeBy(1_000)
        assertEquals(4 to true, frames().last().run { number to key })
        receive(4)
        testScheduler.advanceTimeBy(1_000)
        assertEquals(2, screen.starts)
    }

    @Test fun thePhonesUserCanEndIt() = runTest {
        show()
        testScheduler.advanceTimeBy(100)
        mirror.stop()
        testScheduler.advanceTimeBy(100)
        assertEquals(mirrorEndedMessage(6, Reason.REASON_STOPPED), sent.last())
        assertTrue(screen.isClosed)
        assertNull(mirror.watcher.value)
        assertNull(mirror.shown.value)
    }

    /** The real recording runs next to the sending. It must not take the session with it. */
    @Test fun itCanEndWhileAFrameWaitsForTheNetwork() = runTest {
        ask = {
            object : ScreenSource by screen {
                override fun video(isCurrent: () -> Boolean) = channelFlow {
                    send(screen.format)
                    send(ScreenVideo.Frame(ByteArray(1), isKey = true))
                    delay(10)
                    throw ScreenUnavailable(Reason.REASON_STOPPED)
                }
            }
        }
        val job = backgroundScope.launch {
            mirror.show(request).collect {
                delay(100)
                sent += it
            }
        }
        testScheduler.advanceTimeBy(1_000)
        assertEquals(mirrorEndedMessage(6, Reason.REASON_STOPPED), sent.last())
        assertTrue(screen.isClosed)
        assertTrue("it never fails", job.isCompleted && !job.isCancelled)
    }

    @Test fun aNoIsPassedOn() = runTest {
        for (reason in listOf(Reason.REASON_DECLINED, Reason.REASON_NO_ANSWER, Reason.REASON_CANNOT_ASK, Reason.REASON_FAILED)) {
            ask = { throw ScreenUnavailable(reason) }
            assertEquals(listOf(mirrorEndedMessage(6, reason)), mirror.show(request).toList())
        }
    }

    @Test fun oneMacAtATime() = runTest {
        ask = { awaitCancellation() }
        val first = show()
        runCurrent()
        val other = MirrorRequest(1, "Air")
        assertEquals("also while the user is asked", listOf(mirrorEndedMessage(1, Reason.REASON_BUSY)), mirror.show(other).toList())

        first.cancel()
        runCurrent()
        ask = { screen }
        val second = mutableListOf<PeerMessage>()
        val job = show(other, second)
        testScheduler.advanceTimeBy(100)
        assertEquals("Air", mirror.watcher.value)
        job.cancel()
        runCurrent()
        assertTrue("a cancelled Mac ends the recording", screen.isClosed)
        assertNull(mirror.watcher.value)
    }
}
