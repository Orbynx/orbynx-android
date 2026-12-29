package com.orbynx.orbynx_android.files

import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.cursorOrNull
import com.orbynx.orbynx_android.communication.filesMessage
import com.orbynx.orbynx_android.communication.firstPage
import com.orbynx.orbynx_android.communication.listFailed
import com.orbynx.protocol.FileDownloadFailure
import com.orbynx.protocol.FileDownloadRequest
import com.orbynx.protocol.FileEntry
import com.orbynx.protocol.FileListFailure.Reason
import com.orbynx.protocol.FileListRequest
import com.orbynx.protocol.PageRequest
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.fileEntry
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.flow.Flow

/**
 * Lists the folders of this phone's shared storage, one page at a time, and
 * reads its files.
 *
 * It only reads, never leaves [root], and leaves out hidden files (names that
 * start with a dot), as file managers do. File names are private: never log them.
 */
class PhoneFiles(
    /** The top of the shared storage. */
    private val root: File,
    /** Whether this phone's user allowed it. */
    val isAllowed: () -> Boolean,
    /** The MIME type for a lowercase file name extension. */
    private val mimeType: (String) -> String?,
) {
    /** Blocking. Always has an answer: `files` or `filesFailed`. */
    fun list(request: FileListRequest): PeerMessage = try {
        if (!isAllowed()) throw Failure(Reason.REASON_NO_ACCESS)
        filesMessage(request.id, page(locate(request.path), request.page))
    } catch (e: Failure) {
        listFailed(request.id, e.reason)
    } catch (_: IOException) {
        listFailed(request.id, Reason.REASON_UNREADABLE)
    } catch (_: SecurityException) {
        listFailed(request.id, Reason.REASON_UNREADABLE)
    }

    /**
     * The whole answer to a [FileDownloadRequest], read while it is collected.
     * It never fails: the last message is `fileEnd` or `downloadFailed`.
     */
    fun read(request: FileDownloadRequest): Flow<PeerMessage> = fileAnswer(request.id) {
        val file = try {
            if (!isAllowed()) throw Failure(Reason.REASON_NO_ACCESS)
            locate(request.path)
        } catch (e: Failure) {
            throw FileUnavailable(downloadReason(e.reason))
        }
        if (!file.isFile) throw FileUnavailable(FileDownloadFailure.Reason.REASON_NOT_FOUND)
        Content(file).use { sendContent(it, request) }
    }

    /** The version is that of the path: a file that was replaced has changed too. */
    private class Content(private val file: File) : FileContent {
        private val channel = FileChannel.open(file.toPath(), StandardOpenOption.READ)

        override fun version(): FileVersion {
            if (!file.isFile) throw FileChanged()
            return Files.readAttributes(file.toPath(), BasicFileAttributes::class.java).let { FileVersion(it.size(), it.lastModifiedTime()) }
        }

        override fun read(bytes: ByteBuffer, position: Long) = channel.read(bytes, position)
        override fun close() = channel.close()
    }

    private class Failure(val reason: Reason) : Exception()

    private fun downloadReason(reason: Reason) = when (reason) {
        Reason.REASON_NO_ACCESS -> FileDownloadFailure.Reason.REASON_NO_ACCESS
        Reason.REASON_NOT_FOUND -> FileDownloadFailure.Reason.REASON_NOT_FOUND
        else -> FileDownloadFailure.Reason.REASON_UNREADABLE
    }

    /** The path comes from the network. It must never reach the app's own files, such as the identity key. */
    private fun locate(path: String): File {
        if (path.isEmpty()) return root
        val parts = path.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." || '\u0000' in it }) throw Failure(Reason.REASON_NOT_FOUND)
        val file = File(root, path)
        // Follows links, which could lead out.
        if (!file.canonicalFile.startsWith(root.canonicalFile)) throw Failure(Reason.REASON_NOT_FOUND)
        return file
    }

    private fun page(folder: File, request: PageRequest): Page<FileEntry> {
        val after = request.cursorOrNull?.let { Position.parse(it) ?: throw Failure(Reason.REASON_UNREADABLE) }
        val names = visibleNames(folder) ?: throw Failure(if (folder.isDirectory) Reason.REASON_UNREADABLE else Reason.REASON_NOT_FOUND)
        val children = names.mapNotNull { child(folder, it) }.sortedBy { it.position }
        // By position, not by number: files can come and go between two pages.
        val rest = if (after == null) children else children.filter { it.position > after }
        return firstPage(rest, request, children.size, { it.position.toString() }, ::entry)
    }

    private class Child(val file: File, val attributes: BasicFileAttributes) {
        val position = Position(isFile = !attributes.isDirectory, name = file.name)
    }

    /** `null` if it is gone already, or is something else than a file or folder. */
    private fun child(folder: File, name: String): Child? = try {
        val file = File(folder, name)
        Child(file, Files.readAttributes(file.toPath(), BasicFileAttributes::class.java))
            .takeIf { it.attributes.isDirectory || it.attributes.isRegularFile }
    } catch (_: IOException) {
        null
    } catch (_: InvalidPathException) {
        null // A name that is not valid text.
    }

    private fun entry(child: Child): FileEntry = fileEntry {
        name = child.position.name
        modified = maxOf(0, child.attributes.lastModifiedTime().toMillis() / 1000)
        if (child.position.isFile) {
            kind = FileEntry.Kind.KIND_FILE
            size = maxOf(0, child.attributes.size())
            name.substringAfterLast('.', "").lowercase().ifEmpty { null }?.let(mimeType)?.let { type = it }
        } else {
            kind = FileEntry.Kind.KIND_FOLDER
            visibleNames(child.file)?.let { items = it.size }
        }
    }

    private fun visibleNames(folder: File): List<String>? = folder.list()?.filter { !it.startsWith('.') }

    /** Where an entry belongs in its folder. Written as text, it is the cursor of a page. */
    private class Position(val isFile: Boolean, val name: String) : Comparable<Position> {
        private val lowercase = name.lowercase()

        // The exact name last, because "a" and "A" can both exist.
        override fun compareTo(other: Position) = compareValuesBy(this, other, { it.isFile }, { it.lowercase }, { it.name })

        override fun toString() = (if (isFile) "f" else "d") + name

        companion object {
            fun parse(text: String): Position? = when (text.firstOrNull()) {
                'd' -> Position(isFile = false, text.drop(1))
                'f' -> Position(isFile = true, text.drop(1))
                else -> null
            }
        }
    }
}
