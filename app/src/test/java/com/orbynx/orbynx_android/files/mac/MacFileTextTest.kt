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
