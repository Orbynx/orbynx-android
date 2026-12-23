package com.orbynx.orbynx_android.files

import com.orbynx.orbynx_android.communication.FileEntry
import com.orbynx.orbynx_android.communication.FileList
import com.orbynx.orbynx_android.communication.FileListFailure
import com.orbynx.orbynx_android.communication.FileListFailure.Reason
import com.orbynx.orbynx_android.communication.FileListRequest
import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.PageRequest
import com.orbynx.orbynx_android.communication.PeerMessage
import com.orbynx.orbynx_android.communication.encodedSize
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.attribute.BasicFileAttributes

/**
 * Lists the folders of this phone's shared storage, one page at a time.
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
        PeerMessage.Files(FileList(request.id, page(folder(request.path), request.page)))
    } catch (e: Failure) {
        PeerMessage.FilesFailed(FileListFailure(request.id, e.reason))
    } catch (_: IOException) {
        PeerMessage.FilesFailed(FileListFailure(request.id, Reason.UNREADABLE))
    } catch (_: SecurityException) {
        PeerMessage.FilesFailed(FileListFailure(request.id, Reason.UNREADABLE))
    }

    private class Failure(val reason: Reason) : Exception()

    /** The path comes from the network. It must never reach the app's own files, such as the identity key. */
    private fun folder(path: String): File {
        if (path.isEmpty()) return root
        val parts = path.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." || '\u0000' in it }) throw Failure(Reason.NOT_FOUND)
        val folder = File(root, path)
        // Follows links, which could lead out.
        if (!folder.canonicalFile.startsWith(root.canonicalFile)) throw Failure(Reason.NOT_FOUND)
        return folder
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
