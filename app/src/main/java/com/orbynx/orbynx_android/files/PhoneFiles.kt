package com.orbynx.orbynx_android.files

import com.orbynx.orbynx_android.communication.FileData
import com.orbynx.orbynx_android.communication.FileDownloadFailure
import com.orbynx.orbynx_android.communication.FileDownloadRequest
import com.orbynx.orbynx_android.communication.FileEntry
import com.orbynx.orbynx_android.communication.FileList
import com.orbynx.orbynx_android.communication.FileListFailure
import com.orbynx.orbynx_android.communication.FileListFailure.Reason
import com.orbynx.orbynx_android.communication.FileListRequest
import com.orbynx.orbynx_android.communication.FileStart
import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.PageRequest
import com.orbynx.orbynx_android.communication.PeerMessage
import com.orbynx.orbynx_android.communication.encodedSize
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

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
    /** Blocking. Always has an answer: [PeerMessage.Files] or [PeerMessage.FilesFailed]. */
    fun list(request: FileListRequest): PeerMessage = try {
        if (!isAllowed()) throw Failure(Reason.NO_ACCESS)
        PeerMessage.Files(FileList(request.id, page(locate(request.path), request.page)))
    } catch (e: Failure) {
        PeerMessage.FilesFailed(FileListFailure(request.id, e.reason))
    } catch (_: IOException) {
        PeerMessage.FilesFailed(FileListFailure(request.id, Reason.UNREADABLE))
    } catch (_: SecurityException) {
        PeerMessage.FilesFailed(FileListFailure(request.id, Reason.UNREADABLE))
    }

    /**
     * The whole answer to a [FileDownloadRequest], read while it is collected.
     * It never fails: the last message is [PeerMessage.End] or
     * [PeerMessage.DownloadFailed].
     */
    fun read(request: FileDownloadRequest): Flow<PeerMessage> = flow {
        try {
            if (!isAllowed()) throw Failure(Reason.NO_ACCESS)
            sendContent(request)
            emit(PeerMessage.End(request.id))
        } catch (e: Failure) {
            emit(PeerMessage.DownloadFailed(FileDownloadFailure(request.id, downloadReason(e.reason))))
        } catch (_: Changed) {
            emit(PeerMessage.DownloadFailed(FileDownloadFailure(request.id, FileDownloadFailure.Reason.CHANGED)))
        } catch (_: IOException) {
            emit(PeerMessage.DownloadFailed(FileDownloadFailure(request.id, FileDownloadFailure.Reason.UNREADABLE)))
        } catch (_: SecurityException) {
            emit(PeerMessage.DownloadFailed(FileDownloadFailure(request.id, FileDownloadFailure.Reason.UNREADABLE)))
        }
        // Reads a little ahead, so that the network never waits for the disk.
    }.buffer(READ_AHEAD).flowOn(Dispatchers.IO)

    private suspend fun FlowCollector<PeerMessage>.sendContent(request: FileDownloadRequest) {
        val file = locate(request.path)
        if (!file.isFile) throw Failure(Reason.NOT_FOUND)
        FileChannel.open(file.toPath(), StandardOpenOption.READ).use { content ->
            val version = Version(file)
            if (request.offset !in 0..version.size) throw Changed()
            emit(PeerMessage.Start(FileStart(request.id, version.size, maxOf(0, version.modified.toMillis() / 1000))))
            var position = request.offset
            while (position < version.size) {
                val bytes = ByteBuffer.allocate(minOf(FileData.CHUNK_LENGTH.toLong(), version.size - position).toInt())
                while (bytes.hasRemaining()) {
                    val count = content.read(bytes, position)
                    if (count < 0) throw Changed()
                    position += count
                }
                emit(PeerMessage.Data(FileData(request.id, bytes.array())))
            }
            // Otherwise the Mac could have one half of the old file and one of the new.
            if (!file.isFile || Version(file) != version) throw Changed()
        }
    }

    private data class Version(val size: Long, val modified: FileTime) {
        constructor(file: File) : this(Files.readAttributes(file.toPath(), BasicFileAttributes::class.java))
        constructor(attributes: BasicFileAttributes) : this(attributes.size(), attributes.lastModifiedTime())
    }

    private class Failure(val reason: Reason) : Exception()

    /** The file is not the one it was when it was opened, or when the Mac got the first part. */
    private class Changed : Exception()

    private fun downloadReason(reason: Reason) = when (reason) {
        Reason.NO_ACCESS -> FileDownloadFailure.Reason.NO_ACCESS
        Reason.NOT_FOUND -> FileDownloadFailure.Reason.NOT_FOUND
        Reason.UNREADABLE -> FileDownloadFailure.Reason.UNREADABLE
    }

    /** The path comes from the network. It must never reach the app's own files, such as the identity key. */
    private fun locate(path: String): File {
        if (path.isEmpty()) return root
        val parts = path.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." || '\u0000' in it }) throw Failure(Reason.NOT_FOUND)
        val file = File(root, path)
        // Follows links, which could lead out.
        if (!file.canonicalFile.startsWith(root.canonicalFile)) throw Failure(Reason.NOT_FOUND)
        return file
    }

    private fun page(folder: File, request: PageRequest): Page<FileEntry> {
        val after = request.cursor?.let { Position.parse(it) ?: throw Failure(Reason.UNREADABLE) }
        val names = visibleNames(folder) ?: throw Failure(if (folder.isDirectory) Reason.UNREADABLE else Reason.NOT_FOUND)
        val children = names.mapNotNull { child(folder, it) }.sortedBy { it.position }
        // By position, not by number: files can come and go between two pages.
        val rest = if (after == null) children else children.filter { it.position > after }

        val entries = ArrayList<FileEntry>()
        var bytes = 0
        for (child in rest.take(request.limit.coerceIn(1, PageRequest.MAX_LIMIT))) {
            val entry = entry(child)
            bytes += entry.encodedSize() + 1 // The comma.
            if (entries.isNotEmpty() && bytes > FileList.MAX_ENTRY_BYTES) break
            entries += entry
        }
        val next = if (entries.size < rest.size) rest[entries.size - 1].position.toString() else null
        return Page(entries, next, total = children.size)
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

    private fun entry(child: Child): FileEntry {
        val modified = maxOf(0, child.attributes.lastModifiedTime().toMillis() / 1000)
        val name = child.position.name
        return if (child.position.isFile) {
            val type = name.substringAfterLast('.', "").lowercase().ifEmpty { null }?.let(mimeType)
            FileEntry(name, FileEntry.Kind.FILE, modified, size = maxOf(0, child.attributes.size()), type = type)
        } else {
            FileEntry(name, FileEntry.Kind.FOLDER, modified, items = visibleNames(child.file)?.size)
        }
    }

    private fun visibleNames(folder: File): List<String>? = folder.list()?.filter { !it.startsWith('.') }

    private companion object {
        /** In chunks. */
        const val READ_AHEAD = 4
    }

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
