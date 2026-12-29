package com.orbynx.orbynx_android.files.mac

import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.communication.fileEntry
import com.orbynx.orbynx_android.files.mac.MacDownload.State
import com.orbynx.protocol.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MacFileTextTest {
    private fun download(state: State, received: Long = 0, speed: Long = 0) = MacDownload(1, "mac", "a", "a", null, 10_000_000, received, speed, state)

    @Test fun entries() {
        assertEquals("1 item · Yesterday", fileEntry("a", FileEntry.Kind.KIND_FOLDER, 1, items = 1).detail("Yesterday"))
        assertEquals("nobody could count them", "", fileEntry("a", FileEntry.Kind.KIND_FOLDER, 1).detail(null))
        assertEquals("0 items", fileEntry("a", FileEntry.Kind.KIND_FOLDER, 1, items = 0).detail(null))
        assertEquals("900 B", fileEntry("a", FileEntry.Kind.KIND_FILE, 1, 900).detail(null))
        assertEquals(R.drawable.ic_image, fileIcon("A.JPG", null))
        assertEquals(R.drawable.ic_video, fileIcon("a", "video/mp4"))
        assertEquals(R.drawable.ic_file, fileIcon("a.unknown", null))
    }

    @Test fun whatADownloadIsDoing() {
        assertEquals("Waiting", download(State.Waiting).words)
        assertEquals("Waiting · 5 MB of 10 MB", download(State.Waiting, 5_000_000).words)
        assertEquals("5 MB of 10 MB · 2 MB/s", download(State.Running, 5_000_000, 2_000_000).words)
        assertEquals("Paused · 5 MB of 10 MB", download(State.Paused, 5_000_000).words)
        assertEquals("10 MB", download(State.Finished("x")).words)
        assertEquals("why", download(State.Failed("why")).words)
    }

    @Test fun whatAMacSends() {
        val files = IncomingFiles(1, "mac", "Studio", "a.jpg", 3, 10_000_000)
        assertEquals("Studio wants to send 3 files" to "a.jpg and more · 10 MB", files.headline to files.detail)
        assertEquals("Studio wants to send 1 file" to "a.jpg · 10 MB", files.copy(count = 1).run { headline to detail })
        val running = files.copy(state = IncomingFiles.State.Running, received = 5_000_000, bytesPerSecond = 2_000_000)
        assertEquals("Receiving a.jpg and more" to "5 MB of 10 MB · 2 MB/s · 3 files from Studio", running.headline to running.detail)
        assertEquals("Receiving a.jpg" to "5 MB of 10 MB · 2 MB/s · From Studio", running.copy(count = 1).run { headline to detail })
        assertEquals("Waiting for your Mac · 5 MB of 10 MB", running.copy(state = IncomingFiles.State.Waiting).detail)
        val done = files.copy(state = IncomingFiles.State.Finished(1, null), saved = 2)
        assertEquals("2 files from Studio" to "In Download/Orbynx. Your Mac couldn't read 1 file.", done.headline to done.detail)
        val all = files.copy(state = IncomingFiles.State.Finished(0, null), saved = 3)
        assertEquals("Received a.jpg and more" to "3 files from Studio · 10 MB · In Download/Orbynx", all.headline to all.detail)
        assertEquals("Received a.jpg" to "From Studio · 10 MB · In Download/Orbynx", all.copy(count = 1, saved = 1).run { headline to detail })
        val failed = done.copy(state = IncomingFiles.State.Failed("Why."))
        assertEquals("Files from Studio didn't arrive" to "Why. 2 files arrived before that.", failed.headline to failed.detail)
        assertEquals("a.jpg didn't arrive" to "Why.", failed.copy(count = 1, saved = 0).run { headline to detail })

        assertNull(summary(emptyList(), emptyList()))
        assertEquals("Your Mac sends files", summary(emptyList(), listOf(running, files)))
        assertEquals("Receiving files", summary(emptyList(), listOf(done, running)))
        assertEquals("2 files here", summary(emptyList(), listOf(done)))
        assertEquals("1 paused", summary(listOf(download(State.Paused)), listOf(done)))
    }

    @Test fun whatAllOfThemAreDoing() {
        val finished = download(State.Finished("x"))
        assertNull(summary(emptyList()))
        assertEquals("1 file here", summary(listOf(finished)))
        assertEquals("1 on its way", summary(listOf(finished, download(State.Running))))
        assertEquals("2 on their way", summary(listOf(download(State.Waiting), download(State.Running))))
        assertEquals("1 paused", summary(listOf(finished, download(State.Paused))))
        assertEquals("1 failed", summary(listOf(finished, download(State.Failed("")))))
    }
}
