package com.orbynx.orbynx_android.files.mac

import com.google.protobuf.ByteString
import com.orbynx.orbynx_android.communication.fileEntry
import com.orbynx.orbynx_android.devices.session.FileReceiver
import com.orbynx.orbynx_android.devices.session.MacFileError
import com.orbynx.orbynx_android.files.mac.MacDownload.State
import com.orbynx.protocol.FileEntry
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MacDownloadsTest {
    private val storage = MemoryStorage()
    private val answering = MutableStateFlow(setOf("mac"))
    /** The offsets that were asked for, with the path. */
    private val asked = mutableListOf<Pair<String, Long>>()
    /** What the Mac does with a request. */
    private var mac: suspend (path: String, offset: Long, FileReceiver) -> Unit = { _, offset, receiver -> receiver.sends("abcdef", offset) }
    private var scope: TestScope? = null
    private val downloads = MacDownloads(
        { macId, path, offset, receiver ->
            assertEquals("mac", macId)
            asked += path to offset
            mac(path, offset, receiver)
        },
        answering, storage, { scope?.currentTime ?: 0 },
    )

    private fun FileReceiver.sends(text: String, offset: Long, modified: Long = 1) {
        start(text.length.toLong(), modified)
        for (character in text.drop(offset.toInt())) write(ByteString.copyFromUtf8("$character"))
    }

    private fun test(body: suspend TestScope.() -> Unit) = runTest {
        scope = this
        backgroundScope.launch { downloads.run() }
        body()
    }

    private fun file(name: String, size: Long = 6) = fileEntry(name, FileEntry.Kind.KIND_FILE, 1, size)
    private val states get() = downloads.all.value.map { it.state }

    @Test fun filesArriveOneAfterTheOther() = test {
        downloads.start("mac", "Work/a", listOf(file("1.txt"), fileEntry("folder", FileEntry.Kind.KIND_FOLDER, 1), file("2\u202E.txt")))
        runCurrent()
        assertEquals(listOf("Work/a/1.txt" to 0L, "Work/a/2\u202E.txt" to 0L), asked)
        assertEquals(listOf("1.txt" to "abcdef", "2\uFFFD.txt" to "abcdef"), storage.finished)
        assertEquals(listOf<State>(State.Finished("file:1.txt"), State.Finished("file:2\uFFFD.txt")), states)
        assertTrue(downloads.all.value.all { it.progress == 1f })
        downloads.removeFinished()
        runCurrent()
        assertEquals(2, storage.finished.size)
    }

    @Test fun waitsForItsMac() = test {
        answering.value = emptySet()
        downloads.start("mac", "", listOf(file("a")))
        runCurrent()
        assertEquals(listOf<State>(State.Waiting), states)
        answering.value = setOf("other", "mac")
        runCurrent()
        assertEquals(listOf("a" to 0L), asked)
    }

    @Test fun aLostConnectionGoesOnWhereItStopped() = test {
        mac = { _, _, receiver ->
            receiver.start(6, 1)
            receiver.write(ByteString.copyFromUtf8("abc"))
            answering.value = emptySet()
            throw MacFileError.Disconnected()
        }
        downloads.start("mac", "", listOf(file("a")))
        runCurrent()
        assertEquals(listOf<State>(State.Waiting), states)
        assertEquals(3, downloads.all.value[0].received)
        mac = { _, offset, receiver -> receiver.sends("abcdef", offset) }
        answering.value = setOf("mac")
        runCurrent()
        assertEquals(listOf("a" to 0L, "a" to 3L), asked)
        assertEquals(listOf("a" to "abcdef"), storage.finished)
    }

    @Test fun aSessionThatEndsEachTimeIsAFailure() = test {
        mac = { _, _, _ -> throw MacFileError.Disconnected() }
        downloads.start("mac", "", listOf(file("a")))
        runCurrent()
        assertEquals(2, asked.size)
        assertTrue(states.single() is State.Failed)
    }

    @Test fun pausingAndResuming() = test {
        mac = { _, _, receiver ->
            receiver.start(6, 1)
            receiver.write(ByteString.copyFromUtf8("ab"))
            try {
                awaitCancellation()
            } finally {
                // One that was on its way.
                receiver.write(ByteString.copyFromUtf8("cd"))
            }
        }
        downloads.start("mac", "", listOf(file("a"), file("b")))
        runCurrent()
        val (first, second) = downloads.all.value.map { it.id }
        downloads.pause(second)
        downloads.pause(first)
        runCurrent()
        assertEquals(listOf<State>(State.Paused, State.Paused), states)
        assertEquals(1, asked.size)
        mac = { _, offset, receiver -> receiver.sends("abcdef", offset) }
        downloads.resume(first)
        runCurrent()
        assertEquals("what was on its way is not lost, and never comes twice", "a" to 4L, asked.last())
        assertEquals(listOf("a" to "abcdef"), storage.finished)
        assertEquals(State.Paused, states[1])
    }

    @Test fun aFileThatChangedStartsOver() = test {
        mac = { _, _, receiver ->
            receiver.start(6, 1)
            receiver.write(ByteString.copyFromUtf8("abcd"))
            answering.value = emptySet()
            throw MacFileError.Disconnected()
        }
        downloads.start("mac", "", listOf(file("a")))
        runCurrent()
        mac = { _, offset, receiver -> receiver.sends("xy".padEnd(offset.toInt().coerceAtLeast(2), 'z'), offset, modified = 2) }
        answering.value = setOf("mac")
        runCurrent()
        assertEquals(listOf(0L, 4L, 0L), asked.map { it.second })
        assertEquals("nothing of the old one is left", listOf("a" to "xy"), storage.finished)
    }

    @Test fun removingDeletesWhatIsUnfinished() = test {
        mac = { _, _, receiver ->
            receiver.start(6, 1)
            receiver.write(ByteString.copyFromUtf8("ab"))
            awaitCancellation()
        }
        downloads.start("mac", "", listOf(file("a")))
        runCurrent()
        downloads.remove(downloads.all.value.single().id)
        runCurrent()
        assertTrue(storage.unfinished.isEmpty() && storage.finished.isEmpty() && states.isEmpty())
        downloads.start("mac", "", listOf(file("b")))
        runCurrent()
        assertEquals(State.Running, states.single())
        downloads.forget("mac")
        runCurrent()
        assertTrue(storage.unfinished.isEmpty())
    }

    @Test fun failuresCanBeTriedAgain() = test {
        storage.room = 5
        downloads.start("mac", "", listOf(file("a")))
        runCurrent()
        assertEquals(State.Failed(MacFileError.NoRoom().message!!), states.single())
        storage.room = Long.MAX_VALUE
        storage.fails = true
        downloads.resume(downloads.all.value.single().id)
        runCurrent()
        assertEquals("the next one", State.Failed(MacFileError.NotSaved().message!!), states.single())
        storage.fails = false
        downloads.resume(downloads.all.value.single().id)
        runCurrent()
        assertTrue(states.single() is State.Finished)
    }

    @Test fun anEndedServiceLeavesItWaiting() = runTest {
        mac = { _, _, _ -> awaitCancellation() }
        val job = launch { downloads.run() }
        downloads.start("mac", "", listOf(file("a")))
        runCurrent()
        assertEquals(State.Running, states.single())
        job.cancel()
        runCurrent()
        assertEquals(State.Waiting, states.single())
        assertEquals("only before the first one", 1, storage.cleanUps)
    }

    @Test fun namesAreSafeToSave() {
        val names = mapOf(
            "a.txt" to "a.txt", "a/b" to "a_b", "..\\x" to "_._x", ".hidden" to "_hidden", "..." to "_", " " to "File", "a:b?.pdf" to "a_b_.pdf",
            "a\nb" to "a_b", "Ü 👩‍💻.txt" to "Ü 👩‍💻.txt", "end. " to "end",
        )
        for ((name, saved) in names) assertEquals(saved, savedName(name))
        val long = savedName("ü👩".repeat(200) + ".jpeg")
        assertTrue(long.toByteArray().size <= 180 && long.endsWith(".jpeg"))
        assertFalse("no half characters", long.any { it == '?' })
    }

    private class MemoryStorage : DownloadStorage {
        val finished = mutableListOf<Pair<String, String>>()
        val unfinished = mutableListOf<String>()
        var room = Long.MAX_VALUE
        var fails = false
        var cleanUps = 0

        override fun hasRoom(bytes: Long) = bytes <= room

        override fun create(name: String): DownloadFile {
            unfinished += name
            return object : DownloadFile {
                val content = StringBuilder()

                override fun write(content: ByteString, position: Long) {
                    if (fails) throw IOException("full")
                    this.content.replace(position.toInt(), minOf(this.content.length, position.toInt() + content.size()), content.toStringUtf8())
                }

                override fun finish(size: Long): String {
                    unfinished -= name
                    finished += name to content.substring(0, size.toInt())
                    return "file:$name"
                }

                override fun discard() {
                    unfinished -= name
                }
            }
        }

        override fun discardLeftovers() {
            cleanUps += 1
        }
    }
}
