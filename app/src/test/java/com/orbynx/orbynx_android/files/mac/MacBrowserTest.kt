package com.orbynx.orbynx_android.files.mac

import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.cursorOrNull
import com.orbynx.orbynx_android.communication.fileEntry
import com.orbynx.orbynx_android.devices.session.MacFileError
import com.orbynx.protocol.FileEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MacBrowserTest {
    private val asked = mutableListOf<Pair<String, String?>>()
    private var answer: suspend (path: String, cursor: String?) -> Page<FileEntry> = { _, _ -> Page(emptyList(), null, 0) }
    private fun TestScope.browser() = MacBrowser(backgroundScope) { path, page ->
        asked += path to page.cursorOrNull
        answer(path, page.cursorOrNull)
    }

    private fun file(name: String) = fileEntry(name, FileEntry.Kind.KIND_FILE, 1, 2)
    private fun folder(name: String) = fileEntry(name, FileEntry.Kind.KIND_FOLDER, 1)

    @Test fun goingBackShowsTheFolderAtOnce() = runTest {
        val browser = browser()
        answer = { path, _ -> Page(listOf(folder("$path+"), file("f")), null, 2) }
        browser.appear()
        browser.appear()
        runCurrent()
        val top = browser.folder.value
        browser.open(top.entries[0])
        runCurrent()
        browser.open(browser.folder.value.entries[0])
        runCurrent()
        assertEquals(listOf("+", "++"), browser.folder.value.path)
        assertEquals(listOf<Pair<String, String?>>("" to null, "+" to null, "+/++" to null), asked)
        browser.goTo(0)
        assertEquals("at once", top.entries, browser.folder.value.entries)
        runCurrent()
        assertEquals(top, browser.folder.value)
        assertEquals("and the Mac is asked again", 4, asked.size)
        assertFalse(browser.goUp())
    }

    @Test fun comingBackLoadsAsMuchAsBefore() = runTest {
        val browser = browser()
        answer = { _, cursor -> if (cursor == null) Page(listOf(file("a"), file("b")), "fb", 5) else Page(listOf(file("c"), file("d")), "fd", 5) }
        browser.appear()
        runCurrent()
        browser.loadMore()
        runCurrent()
        val before = browser.folder.value
        browser.appear()
        runCurrent()
        assertEquals(before, browser.folder.value)
        assertEquals(listOf(null, "fb", null, "fb"), asked.map { it.second })
    }

    @Test fun onlyTheUsersOwnReloadShowsAsOne() = runTest {
        val browser = browser()
        browser.appear()
        runCurrent()
        browser.appear()
        assertFalse(browser.folder.value.isRefreshing)
        runCurrent()
        browser.reload()
        assertTrue(browser.folder.value.isRefreshing)
        runCurrent()
        assertFalse(browser.folder.value.isRefreshing)
    }

    @Test fun whatAMacNoLongerSharesIsForgotten() = runTest {
        for (error in listOf(MacFileError.NoAccess(), MacFileError.NotFound())) {
            val browser = browser()
            answer = { _, _ -> Page(listOf(file("a")), null, 1) }
            browser.appear()
            runCurrent()
            browser.toggle(file("a"))
            answer = { _, _ -> throw error }
            browser.appear()
            runCurrent()
            assertEquals(MacFolder(error = error), browser.folder.value)
        }
    }

    @Test fun pagesAreAppended() = runTest {
        val browser = browser()
        answer = { _, cursor -> if (cursor == null) Page(listOf(file("a"), file("b")), "fb", 3) else Page(listOf(file("b"), file("c")), null, 3) }
        browser.appear()
        runCurrent()
        browser.loadMore()
        browser.loadMore()
        runCurrent()
        browser.loadMore()
        runCurrent()
        assertEquals(listOf(null, "fb"), asked.map { it.second })
        assertEquals("each once", listOf("a", "b", "c"), browser.folder.value.entries.map { it.name })
    }

    @Test fun aFailureKeepsWhatIsThereAndCanBeRepeated() = runTest {
        val browser = browser()
        answer = { _, _ -> Page(listOf(file("a")), "fa", 2) }
        browser.appear()
        runCurrent()
        answer = { _, _ -> throw MacFileError.Disconnected() }
        browser.loadMore()
        runCurrent()
        assertTrue(browser.folder.value.error is MacFileError.Disconnected)
        assertEquals(1, browser.folder.value.entries.size)
        browser.loadMore()
        runCurrent()
        assertEquals("not again by itself", 2, asked.size)
        answer = { _, _ -> Page(listOf(file("b")), null, 1) }
        browser.appear()
        runCurrent()
        assertEquals(listOf("b"), browser.folder.value.entries.map { it.name })
    }

    @Test fun aFolderThatWasLeftDoesNotShowUpLater() = runTest {
        val browser = browser()
        answer = { _, _ -> Page(listOf(folder("slow")), null, 1) }
        browser.appear()
        runCurrent()
        val late = CompletableDeferred<Page<FileEntry>>()
        answer = { path, _ -> if (path == "slow") late.await() else Page(listOf(folder("slow")), null, 1) }
        browser.open(folder("slow"))
        runCurrent()
        assertTrue(browser.goUp())
        late.complete(Page(listOf(file("x")), null, 1))
        runCurrent()
        assertEquals(listOf("slow"), browser.folder.value.entries.map { it.name })
        assertFalse(browser.folder.value.isLoading)
    }

    @Test fun onlyFilesAreSelected() = runTest {
        val browser = browser()
        answer = { _, _ -> Page(listOf(folder("d"), file("a"), file("b")), null, 3) }
        browser.appear()
        runCurrent()
        browser.toggle(folder("d"))
        browser.toggle(file("a"))
        assertEquals(listOf("a"), browser.folder.value.selected.map { it.name })
        browser.selectAll()
        browser.toggle(file("a"))
        assertEquals(setOf("b"), browser.folder.value.selection)
        answer = { _, _ -> Page(listOf(file("a")), null, 1) }
        browser.reload()
        runCurrent()
        assertTrue("it is gone", browser.folder.value.selection.isEmpty())
    }
}
