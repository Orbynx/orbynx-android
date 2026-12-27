package com.orbynx.orbynx_android.control

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StayUnlockedTest {
    private class Saved(override var isOn: Boolean = false) : StayUnlocked.Saved

    private val saved = Saved()
    private val isPluggedIn = MutableStateFlow(true)
    private val isUnlocked = MutableStateFlow(true)
    private val stayUnlocked = StayUnlocked(saved, isPluggedIn, isUnlocked)
    private val states = mutableListOf<Boolean>()

    private fun TestScope.start() {
        backgroundScope.launch { stayUnlocked.isActive.collect { states += it } }
        runCurrent()
    }

    @Test fun itIsOffUntilTheUserTurnsItOn() = runTest {
        start()
        assertEquals(listOf(false), states)
        stayUnlocked.turn(true)
        runCurrent()
        assertTrue(states.last() && saved.isOn)
        stayUnlocked.turn(false)
        runCurrent()
        assertFalse(states.last() || saved.isOn)
        assertTrue("it is kept", StayUnlocked(Saved(isOn = true), isPluggedIn, isUnlocked).isOn.value)
    }

    @Test fun aPhoneThatIsUnpluggedLocksAgain() = runTest {
        stayUnlocked.turn(true)
        start()
        isPluggedIn.value = false
        testScheduler.advanceTimeBy(StayUnlocked.UNPLUGGED_MILLIS - 1)
        assertTrue(states.last())
        testScheduler.advanceTimeBy(2)
        assertFalse(states.last())
        isPluggedIn.value = true
        runCurrent()
        assertTrue(states.last())
    }

    @Test fun aChargerThatIsGoneForAMomentChangesNothing() = runTest {
        stayUnlocked.turn(true)
        start()
        isPluggedIn.value = false
        testScheduler.advanceTimeBy(1_000)
        isPluggedIn.value = true
        testScheduler.advanceTimeBy(10_000)
        assertEquals(listOf(true), states)
    }

    /** Otherwise the lock screen would stay on. */
    @Test fun itLetsGoOfALockedPhone() = runTest {
        stayUnlocked.turn(true)
        start()
        isUnlocked.value = false
        runCurrent()
        assertFalse(states.last())
        isUnlocked.value = true
        runCurrent()
        assertTrue(states.last())
    }

    @Test fun theScreenGetsDarkUntilSomeoneTouchesIt() = runTest {
        val touches = MutableSharedFlow<Unit>()
        val dark = mutableListOf<Boolean>()
        backgroundScope.launch { StayUnlocked.isDark(touches).collect { dark += it } }
        testScheduler.advanceTimeBy(20_000)
        touches.emit(Unit)
        testScheduler.advanceTimeBy(29_000)
        assertEquals("the time starts again", listOf(false), dark)
        testScheduler.advanceTimeBy(2_000)
        assertEquals(listOf(false, true), dark)
        touches.emit(Unit)
        runCurrent()
        assertEquals(listOf(false, true, false), dark)
    }
}
