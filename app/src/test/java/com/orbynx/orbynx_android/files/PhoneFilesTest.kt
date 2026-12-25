package com.orbynx.orbynx_android.files

import com.orbynx.orbynx_android.communication.FileLimits
import com.orbynx.orbynx_android.communication.MAX_PAGE_ITEMS
import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.fileDownloadFailure
import com.orbynx.orbynx_android.communication.fileDownloadRequest
import com.orbynx.orbynx_android.communication.fileEnded
import com.orbynx.orbynx_android.communication.fileEntry
import com.orbynx.orbynx_android.communication.fileList
import com.orbynx.orbynx_android.communication.fileListFailure
import com.orbynx.orbynx_android.communication.fileListRequest
import com.orbynx.orbynx_android.communication.fileStart
import com.orbynx.orbynx_android.communication.page
import com.orbynx.orbynx_android.communication.pageRequest
import com.orbynx.protocol.FileDownloadFailure
import com.orbynx.protocol.FileEntry
import com.orbynx.protocol.FileListFailure.Reason
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.peerMessage
import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        files = PhoneFiles(root, { isAllowed }) { TYPES[it] }
    }

    private fun list(path: String = "", limit: Int = 100, cursor: String? = null) =
        files.list(fileListRequest(7, path, pageRequest(limit, cursor)))

    private fun page(path: String = "", limit: Int = 100, cursor: String? = null): Page<FileEntry> =
        list(path, limit, cursor).files.also { assertEquals(7, it.id) }.page

    private fun assertFails(reason: Reason, path: String, cursor: String? = null) =
        assertEquals(path, peerMessage { filesFailed = fileListFailure(7, reason) }, list(path, cursor = cursor))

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
                fileEntry("Trips", FileEntry.Kind.KIND_FOLDER, 1_798_000_001, items = 1),
                fileEntry("IMG.1.JPG", FileEntry.Kind.KIND_FILE, 1_798_000_000, 5, "image/jpeg"),
                fileEntry("notes", FileEntry.Kind.KIND_FILE, 1_798_000_000, 0),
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
        repeat(MAX_PAGE_ITEMS + 1) { File(root, "$it").writeText("") }
        assertEquals(MAX_PAGE_ITEMS, page(limit = Int.MAX_VALUE).items.size)
        for (limit in listOf(0, -5)) assertEquals(1, page(limit = limit).items.size)
    }

    /** The longest names, with a long type. With Noise's 16 bytes, each page must fit in one frame. */
    @Test fun everyPageFitsInAFrame() {
        repeat(MAX_PAGE_ITEMS) { File(root, "é".repeat(123) + "$it.docx").writeText("") }
        val pages = allPages(MAX_PAGE_ITEMS)
        assertTrue(pages.size > 1)
        assertEquals(MAX_PAGE_ITEMS, pages.flatMap { it.items }.toSet().size)
        for (page in pages) {
            val size = peerMessage { files = fileList(Int.MAX_VALUE, page) }.serializedSize
            assertTrue("$size", size <= 65_535 - 16)
        }
    }

    @Test fun withoutAccessNothingIsRead() {
        isAllowed = false
        assertFails(Reason.REASON_NO_ACCESS, "")
        assertFails(Reason.REASON_NO_ACCESS, "missing")
    }

    @Test fun missingFoldersAndFilesAreNotFound() {
        File(root, "file").writeText("x")
        for (path in listOf("missing", "missing/folder", "file", "file/x")) assertFails(Reason.REASON_NOT_FOUND, path)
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
        for (path in paths) assertFails(Reason.REASON_NOT_FOUND, path)

        Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())
        assertFails(Reason.REASON_NOT_FOUND, "link")
    }

    @Test fun aFolderThatCannotBeReadIsNotEmpty() {
        val locked = File(root, "locked").apply { mkdir() }
        assumeTrue(locked.setReadable(false))
        try {
            assumeTrue("not root", locked.list() == null)
            assertFails(Reason.REASON_UNREADABLE, "locked")
            assertFalse(page().items.single().hasItems())
        } finally {
            locked.setReadable(true)
        }
    }

    @Test fun aCursorThatThisPhoneNeverSentIsRefused() {
        for (cursor in listOf("", "x", "5")) assertFails(Reason.REASON_UNREADABLE, "", cursor)
    }

    // Reading a file

    private fun read(path: String, offset: Long = 0) = runBlocking { files.read(fileDownloadRequest(9, path, offset)).toList() }

    private fun failure(reason: FileDownloadFailure.Reason) = peerMessage { downloadFailed = fileDownloadFailure(9, reason) }

    private fun content(answer: List<PeerMessage>) =
        answer.filter { it.hasFileData() }.fold(byteArrayOf()) { all, part -> all + part.fileData.content.toByteArray() }

    /** Sizes around the length of a chunk, which is not a power of two. */
    @Test fun aFileArrivesWhole() {
        for (size in listOf(0, 1, FileLimits.CHUNK_LENGTH - 1, FileLimits.CHUNK_LENGTH, FileLimits.CHUNK_LENGTH + 1, 500_000)) {
            val bytes = Random(size).nextBytes(size)
            File(root, "a b.bin").apply { writeBytes(bytes); setLastModified(1_798_000_000_999) }
            val answer = read("a b.bin")
            assertEquals(peerMessage { fileStart = fileStart(9, size.toLong(), 1_798_000_000) }, answer.first())
            assertEquals(fileEnded(9), answer.last())
            assertEquals((size + FileLimits.CHUNK_LENGTH - 1) / FileLimits.CHUNK_LENGTH, answer.size - 2)
            assertTrue("$size", bytes.contentEquals(content(answer)))
        }
    }

    @Test fun theRestOfAFileFollowsAnEarlierPart() {
        val bytes = Random(1).nextBytes(200_000)
        File(root, "in").mkdir()
        File(root, "in/file").writeBytes(bytes)
        for (offset in listOf(1, 61_440, 199_999, 200_000)) {
            val answer = read("in/file", offset.toLong())
            assertEquals("the size is that of the whole file", 200_000, answer.first().fileStart.size)
            assertTrue("$offset", bytes.copyOfRange(offset, bytes.size).contentEquals(content(answer)))
        }
        for (offset in listOf(200_001L, -1, Long.MAX_VALUE, Long.MIN_VALUE)) {
            assertEquals(listOf(failure(FileDownloadFailure.Reason.REASON_CHANGED)), read("in/file", offset))
        }
    }

    @Test fun nothingOutsideTheStorageCanBeRead() {
        val outside = temporary.newFolder("storage-2")
        File(outside, "secret").writeText("x")
        File(root, "in").mkdir()
        Files.createSymbolicLink(File(root, "link").toPath(), File(outside, "secret").toPath())
        Files.createSymbolicLink(File(root, "folder").toPath(), outside.toPath())
        val paths = listOf(
            "../storage-2/secret", "in/../../storage-2/secret", File(outside, "secret").path, "link", "folder/secret",
            "missing", "in", "", "in/", "in\u0000",
        )
        for (path in paths) assertEquals(path, listOf(failure(FileDownloadFailure.Reason.REASON_NOT_FOUND)), read(path))
    }

    @Test fun withoutAccessNoFileIsRead() {
        File(root, "file").writeText("x")
        isAllowed = false
        assertEquals(listOf(failure(FileDownloadFailure.Reason.REASON_NO_ACCESS)), read("file"))
    }

    /** A Mac must never keep a file that is half old and half new. */
    @Test fun aFileThatChangesOnTheWayFails() {
        val changes = listOf<(File) -> Unit>(
            { it.appendText("more") }, { it.writeText("short") }, { it.delete() }, { it.setLastModified(1_000_000) },
        )
        for (change in changes) {
            val file = File(root, "file").apply { writeBytes(ByteArray(3_000_000)) }
            var isFirst = true
            val answer = runBlocking {
                files.read(fileDownloadRequest(9, "file")).onEach {
                    if (isFirst) change(file)
                    isFirst = false
                }.toList()
            }
            assertEquals(failure(FileDownloadFailure.Reason.REASON_CHANGED), answer.last())
            assertTrue(fileEnded(9) !in answer)
        }
    }

    @Test fun aFileThatCannotBeReadSaysSo() {
        val file = File(root, "locked").apply { writeText("x") }
        assumeTrue(file.setReadable(false) && !file.canRead())
        assertEquals(listOf(failure(FileDownloadFailure.Reason.REASON_UNREADABLE)), read("locked"))
    }

    private companion object {
        val TYPES = mapOf("jpg" to "image/jpeg", "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
    }
}
