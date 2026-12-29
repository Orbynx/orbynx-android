package com.orbynx.orbynx_android.devices.session

import com.google.protobuf.ByteString
import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.downloadCancelled
import com.orbynx.orbynx_android.communication.fileData
import com.orbynx.orbynx_android.communication.fileDownloadFailure
import com.orbynx.orbynx_android.communication.fileDownloadRequest
import com.orbynx.orbynx_android.communication.fileEnded
import com.orbynx.orbynx_android.communication.fileEntry
import com.orbynx.orbynx_android.communication.fileList
import com.orbynx.orbynx_android.communication.fileListFailure
import com.orbynx.orbynx_android.communication.fileListRequest
import com.orbynx.orbynx_android.communication.fileStart
import com.orbynx.orbynx_android.communication.pageRequest
import com.orbynx.protocol.FileDownloadFailure
import com.orbynx.protocol.FileEntry
import com.orbynx.protocol.FileListFailure
import com.orbynx.protocol.FileStart
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.copy
import com.orbynx.protocol.offeredFile
import com.orbynx.protocol.peerMessage
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The test plays the Mac. Time is virtual. */
@OptIn(ExperimentalCoroutinesApi::class)
class MacRequestsTest {
    private val requests = MacRequests().apply { allow() }
    private val page = pageRequest(100)

    private class Receiver(val failsAt: Int = -1, val failure: Exception = IOException("full")) : FileReceiver {
        val content = StringBuilder()
        var started: Pair<Long, Long>? = null

        override fun start(file: FileStart) {
            if (failsAt == 0) throw failure
            started = file.size to file.modified
        }

        override fun write(content: ByteString) {
            this.content.append(content.toStringUtf8())
            if (this.content.length == failsAt) throw failure
        }
    }

    private fun start(id: Int, size: Long, modified: Long = 5) = peerMessage { fileStart = fileStart(id, size, modified) }
    private fun data(id: Int, text: String) = peerMessage { fileData = fileData(id, text.toByteArray()) }
    private fun failed(id: Int, reason: FileDownloadFailure.Reason) = peerMessage { downloadFailed = fileDownloadFailure(id, reason) }
    private fun asked(): PeerMessage? = requests.outgoing.tryReceive().getOrNull()

    private suspend fun <T> outcome(block: suspend () -> T): Any? = try {
        block()
    } catch (e: MacFileError) {
        e::class
    }

    private fun TestScope.download(receiver: Receiver, offset: Long = 0) =
        async { outcome { requests.download("Work/a", offset, receiver) } }.also { runCurrent() }

    @Test fun anOfferedFileNeedsNoSharedFolders() = runTest {
        val requests = MacRequests() // This Mac never said how it is.
        val receiver = Receiver()
        val file = async { outcome { requests.collect(9, 2, 1, receiver) } }
        runCurrent()
        val asked = peerMessage { downloadFile = fileDownloadRequest(1, "", 1).copy { offered = offeredFile { offer = 9; number = 2 } } }
        assertEquals(asked, requests.outgoing.tryReceive().getOrNull())
        assertTrue(requests.handle(peerMessage { fileStart = fileStart(1, 3, 5).copy { path = "Trip/a.jpg" } }))
        assertTrue(requests.handle(data(1, "bc")))
        assertTrue(requests.handle(fileEnded(1)))
        assertEquals(Unit, file.await())
        assertEquals("bc", receiver.content.toString())
    }

    @Test fun anOfferedFileMustHaveAPath() = runTest {
        for ((path, isValid) in listOf("" to false, "a" to true, "ü".repeat(2_048) to true, "ü".repeat(2_048) + "a" to false)) {
            val requests = MacRequests()
            val file = async { outcome { requests.collect(9, 1, 0, Receiver()) } }
            runCurrent()
            assertEquals(isValid, requests.handle(peerMessage { fileStart = fileStart(1, 3, 5).copy { this.path = path } }))
            file.cancel()
        }
    }

    @Test fun aFolderIsAnswered() = runTest {
        val entries = Page(listOf(fileEntry("a", FileEntry.Kind.KIND_FILE, 1, 2)), null, 1)
        val answer = async { requests.list("Work", page) }
        runCurrent()
        assertEquals(peerMessage { listFiles = fileListRequest(1, "Work", page) }, asked())
        assertTrue(requests.handle(peerMessage { files = fileList(1, entries) }))
        assertEquals(entries, answer.await())
        assertTrue("a second answer is ignored", requests.handle(peerMessage { files = fileList(1, entries) }))
        assertFalse("nobody asked for it", requests.handle(peerMessage { files = fileList(2, entries) }))
    }

    @Test fun aFolderCanFail() = runTest {
        for ((reason, error) in mapOf(
            FileListFailure.Reason.REASON_NO_ACCESS to MacFileError.NoAccess::class, FileListFailure.Reason.REASON_NOT_FOUND to MacFileError.NotFound::class,
            FileListFailure.Reason.REASON_UNREADABLE to MacFileError.Unreadable::class,
        )) {
            val answer = async { outcome { requests.list("", page) } }
            runCurrent()
            val id = asked()!!.listFiles.id
            assertTrue(requests.handle(peerMessage { filesFailed = fileListFailure(id, reason) }))
            assertEquals(error, answer.await())
        }
        val slow = async { outcome { requests.list("", page) } }
        advanceTimeBy(15_001)
        assertEquals(MacFileError.TimedOut::class, slow.await())
        val invalid = async { outcome { requests.list("", page) } }
        runCurrent()
        assertFalse(requests.handle(peerMessage { files = fileList(5, Page(emptyList(), "x", 1)) }))
        requests.end()
        assertEquals(MacFileError.Disconnected::class, invalid.await())
        assertEquals(MacFileError.Offline::class, outcome { requests.list("", page) })
    }

    @Test fun anOlderMacIsNeverAsked() = runTest {
        val requests = MacRequests()
        assertEquals(MacFileError.Offline::class, outcome { requests.list("", page) })
        assertEquals(MacFileError.Offline::class, outcome { requests.download("a", 0, Receiver()) })
        assertNull(requests.outgoing.tryReceive().getOrNull())
    }

    @Test fun aFileArrivesFromTheOffsetOn() = runTest {
        val receiver = Receiver()
        val download = download(receiver, offset = 2)
        assertEquals(peerMessage { downloadFile = fileDownloadRequest(1, "Work/a", 2) }, asked())
        for (message in listOf(start(1, 6), data(1, "cd"), data(1, "ef"), fileEnded(1))) assertTrue(requests.handle(message))
        assertEquals(Unit, download.await())
        assertEquals("cdef", receiver.content.toString())
        assertEquals(6L to 5L, receiver.started)
        assertNull("nothing to cancel", asked())
    }

    @Test fun aFileOutsideTheContractIsRefused() = runTest {
        val end = fileEnded(1)
        for (messages in listOf(
            listOf(data(1, "a")), listOf(end), listOf(start(1, 2), start(1, 2)), listOf(start(1, 1)), listOf(start(1, 4, -1)),
            listOf(start(1, 3), data(1, "")), listOf(start(1, 3), data(1, "ab")), listOf(start(1, 4), data(1, "a"), end),
            listOf(data(2, "a")),
        )) {
            val requests = MacRequests().apply { allow() }
            val job = async { outcome { requests.download("a", 2, Receiver()) } }
            runCurrent()
            for (message in messages.dropLast(1)) assertTrue("$messages", requests.handle(message))
            assertFalse("$messages", requests.handle(messages.last()))
            requests.end()
            assertEquals(MacFileError.Disconnected::class, job.await())
        }
    }

    @Test fun aFileCanFailOnTheMac() = runTest {
        val download = download(Receiver())
        assertTrue(requests.handle(start(1, 3)))
        assertTrue(requests.handle(failed(1, FileDownloadFailure.Reason.REASON_CHANGED)))
        assertEquals(MacFileError.Changed::class, download.await())
        asked()
        assertNull("the Mac knows already", asked())
    }

    @Test fun aStorageThatFailsStopsOnlyThisFile() = runTest {
        for ((receiver, error) in listOf(
            Receiver(failsAt = 0) to MacFileError.NotSaved::class, Receiver(failsAt = 2) to MacFileError.NotSaved::class,
            Receiver(failsAt = 0, MacFileError.NoRoom()) to MacFileError.NoRoom::class,
        )) {
            val download = download(receiver)
            val id = asked()!!.downloadFile.id
            for (message in listOf(start(id, 6), data(id, "ab"), data(id, "cd"))) assertTrue(requests.handle(message))
            assertEquals(error, download.await())
            assertEquals(downloadCancelled(id), asked())
            assertTrue("what was on its way", requests.handle(data(id, "ef")))
            assertTrue("nothing after the failure", receiver.content.length <= 2)
        }
    }

    @Test fun stoppingItTellsTheMac() = runTest {
        val receiver = Receiver()
        val download = download(receiver)
        asked()
        requests.handle(start(1, 6))
        download.cancel()
        runCurrent()
        assertEquals(downloadCancelled(1), asked())
        assertTrue(requests.handle(data(1, "too late")))
        assertEquals("", receiver.content.toString())
    }

    @Test fun aSlowFileGoesOnAndASilentOneFails() = runTest {
        val download = download(Receiver())
        asked()
        requests.handle(start(1, 6))
        repeat(3) {
            advanceTimeBy(25_000)
            requests.handle(data(1, "a"))
        }
        assertTrue(download.isActive)
        advanceTimeBy(61_000)
        assertEquals(MacFileError.TimedOut::class, download.await())
        assertEquals(downloadCancelled(1), asked())
    }
}
