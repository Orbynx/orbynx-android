package com.orbynx.orbynx_android.files

import com.orbynx.orbynx_android.communication.FileEntry
import com.orbynx.orbynx_android.communication.FileList
import com.orbynx.orbynx_android.communication.FileListFailure
import com.orbynx.orbynx_android.communication.FileListFailure.Reason
import com.orbynx.orbynx_android.communication.FileListRequest
import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.PageRequest
import com.orbynx.orbynx_android.communication.PeerMessage
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhoneFilesTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var root: File
    private lateinit var files: PhoneFiles
    private var isAllowed = true

    @Before fun setUp() {
        root = temporary.newFolder("storage")
        files = PhoneFiles(root, { isAllowed }) { if (it == "jpg") "image/jpeg" else null }
    }

    private fun list(path: String = "", limit: Int = 100, cursor: String? = null) =
        files.list(FileListRequest(7, path, PageRequest(limit, cursor)))

    private fun page(path: String = "", limit: Int = 100, cursor: String? = null): Page<FileEntry> =
        (list(path, limit, cursor) as PeerMessage.Files).list.also { assertEquals(7, it.id) }.page

    private fun assertFails(reason: Reason, path: String, cursor: String? = null) =
        assertEquals(path, PeerMessage.FilesFailed(FileListFailure(7, reason)), list(path, cursor = cursor))

    private fun allPages(limit: Int): List<Page<FileEntry>> =
        generateSequence(page(limit = limit)) { last -> last.next?.let { page(limit = limit, cursor = it) } }.toList()

    @Test fun foldersComeFirstThenFilesByName() {
        for (name in listOf("b.txt", "A.txt", "a.txt", "10")) File(root, name).writeText("x")
        for (name in listOf("zoo", "Camera")) File(root, name).mkdir()
        // The disk of a Mac may not tell "A.txt" from "a.txt".
        val expected = listOf("Camera", "zoo", "10", "A.txt", "a.txt", "b.txt").filter { it in root.list()!! }
        assertEquals(expected, page().items.map { it.name })
        assertNull(page().next)
    }

    @Test fun tellsWhatIsKnown() {
        File(root, "IMG.1.JPG").apply { writeText("12345"); setLastModified(1_798_000_000_999) }
        File(root, "notes").apply { writeText(""); setLastModified(1_798_000_000_000) }
        File(root, "Trips/Rome").mkdirs()
        File(root, "Trips/.nomedia").writeText("")
        File(root, "Trips").setLastModified(1_798_000_001_000)
        assertEquals(
            listOf(
                FileEntry("Trips", FileEntry.Kind.FOLDER, 1_798_000_001, items = 1),
                FileEntry("IMG.1.JPG", FileEntry.Kind.FILE, 1_798_000_000, 5, "image/jpeg"),
                FileEntry("notes", FileEntry.Kind.FILE, 1_798_000_000, 0),
            ),
            page().items,
        )
        assertEquals(listOf("Rome"), page("Trips").items.map { it.name })
        assertEquals(Page<FileEntry>(emptyList(), total = 0), page("Trips/Rome"))
    }

    @Test fun hiddenFilesAreLeftOutAndNotCounted() {
        File(root, ".thumbnails").mkdir()
        File(root, ".secret").writeText("x")
        assertEquals(Page<FileEntry>(emptyList(), total = 0), page())
    }

    @Test fun thePagesHaveEverythingOnce() {
        repeat(5) { File(root, "folder $it").mkdir() }
        repeat(18) { File(root, "file $it").writeText("x") }
        val everything = page().items
        assertEquals(23, everything.size)
        for (limit in listOf(1, 5, 7, 22, 23, 24)) {
            val pages = allPages(limit)
            assertEquals(everything, pages.flatMap { it.items })
            assertTrue(pages.all { it.total == 23 && it.items.size <= limit })
            assertEquals((23 + limit - 1) / limit, pages.size)
        }
    }

    /** Counting from the start would skip or repeat files here. */
    @Test fun changesBetweenTwoPagesDoNotMoveTheOthers() {
        for (name in listOf("b", "c", "d", "e")) File(root, name).writeText("x")
        val first = page(limit = 2)
        assertEquals(listOf("b", "c"), first.items.map { it.name })
        File(root, "a").writeText("x")
        File(root, "c").delete() // The page ended here.
        assertEquals(listOf("d", "e"), page(limit = 2, cursor = first.next).items.map { it.name })
    }

    @Test fun theLimitIsKeptInBounds() {
        repeat(PageRequest.MAX_LIMIT + 1) { File(root, "$it").writeText("") }
        assertEquals(PageRequest.MAX_LIMIT, page(limit = Int.MAX_VALUE).items.size)
        for (limit in listOf(0, -5)) assertEquals(1, page(limit = limit).items.size)
    }

    /** The worst names: every byte takes six in JSON. With Noise's 16 bytes, each page must fit in one frame. */
    @Test fun everyPageFitsInAFrame() {
        repeat(PageRequest.MAX_LIMIT) { File(root, "\u0001".repeat(250) + it).writeText("") }
        val pages = allPages(PageRequest.MAX_LIMIT)
        assertTrue(pages.size > 1)
        assertEquals(PageRequest.MAX_LIMIT, pages.flatMap { it.items }.toSet().size)
        for (page in pages) {
            val size = PeerMessage.Files(FileList(Int.MAX_VALUE, page)).encode().size
            assertTrue("$size", size <= 65_535 - 16)
        }
    }

    @Test fun withoutAccessNothingIsRead() {
        isAllowed = false
        assertFails(Reason.NO_ACCESS, "")
        assertFails(Reason.NO_ACCESS, "missing")
    }

    @Test fun missingFoldersAndFilesAreNotFound() {
        File(root, "file").writeText("x")
        for (path in listOf("missing", "missing/folder", "file", "file/x")) assertFails(Reason.NOT_FOUND, path)
    }

    /** The app's private files, such as the identity key, are outside of the shared storage. */
    @Test fun nothingOutsideTheStorageCanBeListed() {
        val outside = temporary.newFolder("storage-2")
        File(outside, "secret").writeText("x")
        File(root, "in").mkdir()
        val paths = listOf(
            "..", "../storage-2", "in/../../storage-2", ".", "in/.", "./in", "/", "/in", "in/", "in//x",
            outside.path, "in\u0000", "\u0000",
        )
        for (path in paths) assertFails(Reason.NOT_FOUND, path)

        Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())
        assertFails(Reason.NOT_FOUND, "link")
    }

    @Test fun aFolderThatCannotBeReadIsNotEmpty() {
        val locked = File(root, "locked").apply { mkdir() }
        assumeTrue(locked.setReadable(false))
        try {
            assumeTrue("not root", locked.list() == null)
            assertFails(Reason.UNREADABLE, "locked")
            assertNull(page().items.single().items)
        } finally {
            locked.setReadable(true)
        }
    }

    @Test fun aCursorThatThisPhoneNeverSentIsRefused() {
        for (cursor in listOf("", "x", "5")) assertFails(Reason.UNREADABLE, "", cursor)
    }
}
