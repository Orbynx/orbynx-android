package com.orbynx.orbynx_android.files

import com.google.protobuf.UnsafeByteOperations
import com.orbynx.orbynx_android.communication.FileLimits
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
import com.orbynx.protocol.fileData
import com.orbynx.protocol.fileDownloadFailure
import com.orbynx.protocol.fileEnd
import com.orbynx.protocol.fileEntry
import com.orbynx.protocol.fileStart
import com.orbynx.protocol.peerMessage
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
    fun read(request: FileDownloadRequest): Flow<PeerMessage> = flow {
        try {
            if (!isAllowed()) throw Failure(Reason.REASON_NO_ACCESS)
            sendContent(request)
            emit(peerMessage { fileEnd = fileEnd { id = request.id } })
        } catch (e: Failure) {
            emit(downloadFailed(request.id, downloadReason(e.reason)))
        } catch (_: Changed) {
            emit(downloadFailed(request.id, FileDownloadFailure.Reason.REASON_CHANGED))
        } catch (_: IOException) {
            emit(downloadFailed(request.id, FileDownloadFailure.Reason.REASON_UNREADABLE))
        } catch (_: SecurityException) {
            emit(downloadFailed(request.id, FileDownloadFailure.Reason.REASON_UNREADABLE))
        }
        // Reads a little ahead, so that the network never waits for the disk.
    }.buffer(READ_AHEAD).flowOn(Dispatchers.IO)

    private suspend fun FlowCollector<PeerMessage>.sendContent(request: FileDownloadRequest) {
        val file = locate(request.path)
        if (!file.isFile) throw Failure(Reason.REASON_NOT_FOUND)
        FileChannel.open(file.toPath(), StandardOpenOption.READ).use { source ->
            val version = Version(file)
            if (request.offset !in 0..version.size) throw Changed()
            val start = fileStart {
                id = request.id
                size = version.size
                modified = maxOf(0, version.modified.toMillis() / 1000)
            }
            emit(peerMessage { fileStart = start })
            var position = request.offset
            while (position < version.size) {
                val bytes = ByteBuffer.allocate(minOf(FileLimits.CHUNK_LENGTH.toLong(), version.size - position).toInt())
                while (bytes.hasRemaining()) {
                    val count = source.read(bytes, position)
                    if (count < 0) throw Changed()
                    position += count
                }
                val part = fileData {
                    id = request.id
                    content = UnsafeByteOperations.unsafeWrap(bytes.array()) // Not copied: nothing writes to it any more.
                }
                emit(peerMessage { fileData = part })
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
        Reason.REASON_NO_ACCESS -> FileDownloadFailure.Reason.REASON_NO_ACCESS
        Reason.REASON_NOT_FOUND -> FileDownloadFailure.Reason.REASON_NOT_FOUND
        else -> FileDownloadFailure.Reason.REASON_UNREADABLE
    }

    private fun downloadFailed(request: Int, why: FileDownloadFailure.Reason): PeerMessage = peerMessage {
        downloadFailed = fileDownloadFailure {
            id = request
            reason = why
        }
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
