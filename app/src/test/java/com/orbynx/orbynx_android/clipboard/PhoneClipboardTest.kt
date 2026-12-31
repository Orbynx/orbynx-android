package com.orbynx.orbynx_android.clipboard

import com.orbynx.orbynx_android.communication.ClipboardLimits
import com.orbynx.orbynx_android.communication.clipboardStateMessage
import com.orbynx.orbynx_android.communication.clipboardTextMessage
import com.orbynx.protocol.PeerMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneClipboardTest {
    private class Reader(var clip: Clip?) : ClipboardReader {
        var reads = 0
        var isTurnedOff = false
        override fun turnOff() {
            isTurnedOff = true
        }
        override suspend fun read(): Clip? {
            reads += 1
            return clip
        }
    }

    private val reader = Reader(Clip(1_000, "one"))
    private val isUnlocked = MutableStateFlow(true)
    private val clipboard = PhoneClipboard(isUnlocked, now = { 10_000 })
    private val sent = mutableListOf<PeerMessage>()
    private val texts get() = sent.filter { it.hasClipboardText() }.map { it.clipboardText.text }

    private fun TestScope.start() {
        backgroundScope.launch { clipboard.run() }
        runCurrent()
    }

    private fun TestScope.subscribe(): Job = backgroundScope.launch { clipboard.updates().collect { sent += it } }.also { runCurrent() }

    private fun TestScope.copy(time: Long, text: String?) {
        reader.clip = Clip(time, text)
        clipboard.look()
        advanceTimeBy(2_000)
    }

    @Test fun aMacGetsTheLastTextAndEachNewOne() = runTest {
        clipboard.connected(reader)
        start()
        subscribe()
        assertEquals(setOf(clipboardStateMessage(true), clipboardTextMessage(1_000, "one", 9)), sent.toSet())
        copy(9_500, "two\nlines 👩‍💻\nhttps://example.com")
        assertEquals(clipboardTextMessage(9_500, "two\nlines 👩‍💻\nhttps://example.com", 0), sent.last())
        copy(9_600, "one")
        copy(9_700, "one")
        assertEquals("the same text again is a new copy", listOf("one", "two\nlines 👩‍💻\nhttps://example.com", "one", "one"), texts)
    }

    @Test fun itCanBeTurnedOffOnlyWhileItIsAllowed() {
        assertEquals(false, clipboard.turnOff())
        clipboard.connected(reader)
        assertEquals(true, clipboard.turnOff() && reader.isTurnedOff)
    }

    @Test fun nothingNewIsNotSentAgain() = runTest {
        clipboard.connected(reader)
        start()
        subscribe()
        clipboard.look()
        advanceTimeBy(5_000)
        assertEquals(listOf("one"), texts)
        assertEquals("it looks a second time, and then gives up", 3, reader.reads)
    }

    /** Dialogs close all the time, and each look takes the focus from an app. */
    @Test fun aWeakSignIsLookedAtOnce() = runTest {
        clipboard.connected(reader)
        start()
        subscribe()
        clipboard.look(isLikely = false)
        advanceTimeBy(5_000)
        assertEquals(2, reader.reads)
        reader.clip = Clip(9_000, "https://example.com")
        clipboard.look(isLikely = false)
        advanceTimeBy(5_000)
        assertEquals(listOf("one", "https://example.com"), texts)
    }

    @Test fun someAppsCopyAMomentLater() = runTest {
        clipboard.connected(reader)
        start()
        subscribe()
        clipboard.look()
        advanceTimeBy(500)
        reader.clip = Clip(9_000, "late")
        advanceTimeBy(1_000)
        assertEquals(listOf("one", "late"), texts)
    }

    @Test fun whatIsNotTextIsLeftOut() = runTest {
        clipboard.connected(reader)
        start()
        subscribe()
        copy(2_000, null)
        copy(3_000, "")
        copy(4_000, " \n\t")
        assertEquals(listOf("one"), texts)
        reader.clip = null
        clipboard.look()
        advanceTimeBy(2_000)
        copy(5_000, "two")
        assertEquals(listOf("one", "two"), texts)
    }

    @Test fun aTextThatIsTooLongIsOnlyMentioned() = runTest {
        reader.clip = Clip(1_000, "ä".repeat(ClipboardLimits.MAX_BYTES / 2))
        clipboard.connected(reader)
        start()
        subscribe()
        assertEquals(ClipboardLimits.MAX_BYTES / 2, texts.single().length)
        copy(2_000, "ä".repeat(ClipboardLimits.MAX_BYTES / 2) + "a")
        assertTrue(sent.last().clipboardText.run { tooLong && text.isEmpty() && id == 2_000L })
    }

    @Test fun nothingIsReadWithoutAMac() = runTest {
        clipboard.connected(reader)
        start()
        copy(2_000, "alone")
        assertEquals(0, reader.reads)
        val mac = subscribe()
        assertEquals("what was copied before the Mac came", listOf("alone"), texts)
        mac.cancel()
        runCurrent()
        val reads = reader.reads
        copy(3_000, "away")
        assertEquals(reads, reader.reads)
        sent.clear()
        subscribe()
        assertEquals("not the older one", listOf("away"), texts)
    }

    @Test fun nothingIsReadWithoutPermission() = runTest {
        start()
        subscribe()
        assertEquals(listOf(clipboardStateMessage(false)), sent)
        clipboard.connected(reader)
        runCurrent()
        assertEquals(listOf("one"), texts)
        clipboard.disconnected(Reader(null))
        runCurrent()
        assertTrue("another one replaced it", clipboard.isAllowedNow)
        clipboard.disconnected(reader)
        copy(2_000, "two")
        assertEquals(clipboardStateMessage(false), sent.last())
        assertEquals(listOf("one"), texts)
    }

    @Test fun aLockedPhoneIsReadOnceItIsUnlocked() = runTest {
        isUnlocked.value = false
        clipboard.connected(reader)
        start()
        subscribe()
        assertEquals(0, reader.reads)
        isUnlocked.value = true
        runCurrent()
        assertEquals(listOf("one"), texts)
    }

    @Test fun twoMacsNeedOnlyOneLook() = runTest {
        clipboard.connected(reader)
        start()
        subscribe()
        subscribe()
        assertEquals(1, reader.reads)
        assertEquals(listOf("one", "one"), texts)
    }
}
