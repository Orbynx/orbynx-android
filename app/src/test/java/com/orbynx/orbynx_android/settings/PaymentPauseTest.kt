package com.orbynx.orbynx_android.settings

import com.orbynx.orbynx_android.settings.PaymentPause.State
import com.orbynx.orbynx_android.settings.SharedFeature.Clipboard
import com.orbynx.orbynx_android.settings.SharedFeature.Control
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class PaymentPauseTest {
    private class Saved(override var paused: Set<SharedFeature> = emptySet()) : PaymentPause.Saved

    private val saved = Saved()
    private val control = MutableStateFlow(false)
    private val clipboard = MutableStateFlow(false)
    private val pause = create()

    private fun create() = PaymentPause(saved, mapOf(Control to switch(control), Clipboard to switch(clipboard)))

    private fun switch(isOn: MutableStateFlow<Boolean>) = PaymentPause.Switch(isOn) { isOn.compareAndSet(expect = true, update = false) }

    /** As the system does it. */
    private fun turnOn(feature: SharedFeature) {
        (if (feature == Control) control else clipboard).value = true
        pause.turnedOn(feature)
    }

    private suspend fun state() = pause.state.first()

    @Test fun oneTapTurnsOffBoth() = runTest {
        turnOn(Control)
        turnOn(Clipboard)
        assertEquals(State.CanPause, state())
        pause.pause()
        assertEquals(listOf(false, false), listOf(control.value, clipboard.value))
        assertEquals(State.Paused, state())
        assertEquals(setOf(Control, Clipboard), pause.paused.value)
    }

    @Test fun onlyWhatWasOnIsMissedLater() = runTest {
        turnOn(Clipboard)
        pause.pause()
        assertEquals(setOf(Clipboard), pause.paused.value)
        turnOn(Clipboard)
        assertEquals(emptySet<SharedFeature>(), pause.paused.value)
        clipboard.value = false
        assertEquals("the user turned it off in the system settings", State.Off, state())
    }

    @Test fun withNothingOnThereIsNothingToPause() = runTest {
        assertEquals(State.Off, state())
        pause.pause()
        assertEquals(State.Off, state())
    }

    @Test fun whatIsStillOffIsRemembered() = runTest {
        turnOn(Control)
        turnOn(Clipboard)
        pause.pause()
        turnOn(Control)
        assertEquals("it can be paused again", State.CanPause, state())
        assertEquals(setOf(Clipboard), pause.paused.value)
        pause.pause()
        assertEquals(setOf(Control, Clipboard), pause.paused.value)
    }

    @Test fun itSurvivesARestart() = runTest {
        turnOn(Control)
        pause.pause()
        assertEquals(State.Paused, create().state.first())
    }

    @Test fun theUserCanLeaveThemOff() = runTest {
        turnOn(Control)
        pause.pause()
        pause.forget()
        assertEquals(State.Off, state())
        assertEquals(emptySet<SharedFeature>(), saved.paused)
    }
}
