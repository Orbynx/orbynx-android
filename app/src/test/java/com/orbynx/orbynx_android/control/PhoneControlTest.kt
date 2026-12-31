package com.orbynx.orbynx_android.control

import com.orbynx.orbynx_android.communication.keyPressed
import com.orbynx.orbynx_android.communication.touch
import com.orbynx.orbynx_android.communication.typed
import com.orbynx.orbynx_android.mirroring.PixelSize
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PressKey.Key
import com.orbynx.protocol.TouchScreen.Phase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The test plays the Mac and the phone's system. */
@OptIn(ExperimentalCoroutinesApi::class)
class PhoneControlTest {
    /** Writes down what it is told, with places in pixels of a video that is half as large as the screen. */
    private class FakeTarget : ControlTarget {
        override var screenSize = PixelSize(1728, 3840)
        val log = mutableListOf<String>()
        val millis = mutableListOf<Long>()
        /** The phone's user touches the screen. */
        var isInterrupted = false

        override suspend fun stroke(points: List<ScreenPoint>, millis: Long, begins: Boolean, continues: Boolean): Boolean {
            this.millis += millis
            val path = points.joinToString(" ") { "${it.x / 2},${it.y / 2}" }
            log += (if (begins) "down " else "") + path + (if (continues) "" else " up")
            delay(millis + 10)
            return !isInterrupted
        }

        override fun turnOff() {
            log += "turned off"
        }

        override suspend fun press(key: Key) {
            log += key.name
        }

        override suspend fun type(text: String) {
            log += "\"$text\""
        }

        var staysUnlocked = false
        override suspend fun keepUnlocked() {
            staysUnlocked = true
            try {
                awaitCancellation()
            } finally {
                staysUnlocked = false
            }
        }
    }

    private val target = FakeTarget()
    private val control = PhoneControl()
    private val video = PixelSize(864, 1920)

    private fun TestScope.start() {
        control.connected(target)
        backgroundScope.launch { control.run() }
    }

    private suspend fun TestScope.does(vararg inputs: PeerMessage) {
        for (input in inputs) control.handle(input, video)
        testScheduler.advanceTimeBy(1_000)
    }

    @Test fun itCanBeTurnedOffOnlyWhileItIsAllowed() {
        assertFalse(control.turnOff())
        control.connected(target)
        assertTrue(control.turnOff())
        assertEquals(listOf("turned off"), target.log)
    }

    @Test fun itStaysUnlockedOnlyWhileTheControlIsAllowed() = runTest {
        val job = backgroundScope.launch { control.keepUnlocked() }
        runCurrent()
        assertFalse(target.staysUnlocked)
        control.connected(target)
        runCurrent()
        assertTrue(target.staysUnlocked)
        control.disconnected(target)
        runCurrent()
        assertFalse(target.staysUnlocked)
        control.connected(target)
        runCurrent()
        job.cancelAndJoin()
        assertFalse(target.staysUnlocked)
    }

    private fun down(x: Int, y: Int, time: Long = 0) = touch(6, Phase.PHASE_DOWN, x, y, time)
    private fun move(x: Int, y: Int, time: Long = 0) = touch(6, Phase.PHASE_MOVE, x, y, time)
    private fun up(x: Int, y: Int, time: Long = 0) = touch(6, Phase.PHASE_UP, x, y, time)

    @Test fun aTapGoesDownAtOnceAndUpWhenTheUserLetsGo() = runTest {
        start()
        does(down(100, 200))
        assertEquals("a long press stays down", listOf("down 100,200"), target.log)
        does(up(100, 200, 900))
        assertEquals(listOf("down 100,200", "100,200 100,200 up"), target.log)
    }

    @Test fun aDragFollowsAndNeverFallsBehind() = runTest {
        start()
        control.handle(down(10, 10), video)
        // More than one arrives while the finger moves.
        repeat(20) {
            control.handle(move(10 + it, 20, 8L * it), video)
            testScheduler.advanceTimeBy(8)
        }
        testScheduler.advanceTimeBy(100)
        assertTrue("${target.log}", target.log.last().endsWith("29,20"))
        assertTrue("several at once", target.log.size < 18)
        assertTrue(target.millis.all { it in 1..24 })
        does(up(40, 30, 170))
        assertEquals("29,20 40,30 up", target.log.last())
        // Every movement starts where the last one ended.
        target.log.zipWithNext { a, b -> assertEquals(a.removePrefix("down ").split(" ").last(), b.split(" ").first()) }
    }

    @Test fun theSpeedIsBetweenOneAndTwentyFourMilliseconds() {
        assertEquals(listOf(1L, 1L, 8L, 24L, 24L), listOf(-5L, 0L, 16L, 48L, 60_000L).map(PhoneControl::moveMillis))
    }

    @Test fun everythingHappensInItsOrder() = runTest {
        start()
        does(down(1, 1), up(1, 1), typed(6, "Hi"), keyPressed(6, Key.KEY_ENTER), down(2, 2), keyPressed(6, Key.KEY_VOLUME_UP), up(2, 2))
        assertEquals(listOf("down 1,1", "1,1 1,1 up", "\"Hi\"", "KEY_ENTER", "down 2,2", "KEY_VOLUME_UP", "2,2 2,2 up"), target.log)
    }

    @Test fun theFingerNeverStaysDown() = runTest {
        start()
        does(down(1, 1))
        control.release()
        does(move(5, 5), up(5, 5))
        assertEquals("nobody sees the screen any more", listOf("down 1,1", "1,1 up"), target.log)

        target.log.clear()
        does(down(1, 1), down(2, 2), up(2, 2))
        assertEquals("its end got lost", listOf("down 1,1", "1,1 up", "down 2,2", "2,2 2,2 up"), target.log)
        control.release()
        testScheduler.advanceTimeBy(100)
        assertEquals("it is up already", 4, target.log.size)
    }

    @Test fun turningThePhoneLiftsTheFinger() = runTest {
        start()
        does(down(1, 1))
        // The Mac's user still sees the upright screen.
        control.handle(move(5, 5), PixelSize(1920, 864))
        does(up(6, 6))
        assertEquals(listOf("down 1,1", "1,1 up"), target.log)
        target.log.clear()
        target.screenSize = PixelSize(3840, 1728)
        does(down(1, 1), up(1, 1))
        assertTrue("the video has not turned yet", target.log.isEmpty())
        control.handle(touch(6, Phase.PHASE_DOWN, 1919, 863, 0, 1920, 864), PixelSize(1920, 864))
        runCurrent()
        assertEquals(listOf("down 1919,863"), target.log)
    }

    @Test fun thePhonesUserComesFirst() = runTest {
        start()
        does(down(1, 1))
        target.isInterrupted = true
        does(move(2, 2))
        does(move(3, 3), up(4, 4))
        assertEquals("the rest of this finger is ignored", listOf("down 1,1", "1,1 2,2"), target.log)
        target.isInterrupted = false
        does(down(5, 5), up(5, 5))
        assertEquals(4, target.log.size)
    }

    @Test fun nothingHappensUntilTheUserAllowsIt() = runTest {
        backgroundScope.launch { control.run() }
        assertFalse(control.isAllowed.first() || control.isAllowedNow)
        does(down(1, 1), up(1, 1), typed(6, "Hi"), keyPressed(6, Key.KEY_BACK))
        control.connected(target)
        assertTrue(control.isAllowed.first() && control.isAllowedNow)
        testScheduler.advanceTimeBy(100)
        assertTrue("and it isn't done later", target.log.isEmpty())
        control.disconnected(FakeTarget())
        assertTrue("another one", control.isAllowedNow)
        control.disconnected(target)
        assertFalse(control.isAllowedNow)
    }
}
