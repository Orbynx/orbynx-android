package com.orbynx.orbynx_android.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowTrailTest {
    private val trail = WindowTrail()

    private fun open(vararg windows: String, app: String = "chat") = windows.map { trail.isBack(app, it) }

    /** "Copy link" in a dialog, twice, as WhatsApp does it. */
    @Test fun aClosedDialogIsNoticedEachTime() =
        assertEquals(listOf(false, false, true, false, true), open("Conversation", "Dialog", "Conversation", "Dialog", "Conversation"))

    @Test fun aDialogOverAnotherClosesOneByOneOrBothAtOnce() {
        assertEquals(listOf(false, false, false, true, true), open("Page", "Menu", "Dialog", "Menu", "Page"))
        assertEquals(listOf(false, false, true), open("Menu", "Dialog", "Page"))
    }

    /** Reading the clipboard takes the focus, and the app gets it back. That must not start another look. */
    @Test fun theSameWindowAgainIsNotAClosedOne() =
        assertEquals(listOf(false, false, true, false, false), open("Page", "Dialog", "Page", "Page", "Page"))

    @Test fun anotherAppStartsOver() {
        open("Page", "Dialog")
        assertFalse(trail.isBack("launcher", "Page"))
        assertFalse(trail.isBack("chat", "Page"))
    }

    @Test fun onlyTheLastWindowsAreKept() {
        for (number in 1..1_000) assertFalse(trail.isBack("chat", "Page$number"))
        assertFalse("long forgotten", trail.isBack("chat", "Page1"))
        assertTrue(trail.isBack("chat", "Page1000"))
    }
}
