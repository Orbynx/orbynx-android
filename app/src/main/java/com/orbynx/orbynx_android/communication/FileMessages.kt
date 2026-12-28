package com.orbynx.orbynx_android.communication

import com.orbynx.protocol.FileEntry
import com.orbynx.protocol.FileList
import com.orbynx.protocol.FileListFailure
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.fileList
import com.orbynx.protocol.fileListFailure
import com.orbynx.protocol.peerMessage

object FileLimits {
    /** How many files a device may have open at once at the other. They are sent one after the other. */
    const val MAX_OPEN = 16

    /** What this phone sends at once. A message has room for [MAX_CONTENT_BYTES], but whole disk blocks are read faster. */
    const val CHUNK_LENGTH = 61_440

    /** The most content in one part of a file. */
    const val MAX_CONTENT_BYTES = 65_500

    /** A name has at most 255 bytes, and up to three times as many if it wasn't UTF-8. */
    const val MAX_NAME_BYTES = 765
    const val MAX_TYPE_LENGTH = 255
}

/** The answer to a request for a folder. */
fun filesMessage(request: Int, page: Page<FileEntry>): PeerMessage = peerMessage {
    files = fileList {
        id = request
        items += page.items
        page.next?.let { next = it }
        total = page.total
    }
}

/** The other answer to every request for a page of something. */
fun listFailed(request: Int, why: FileListFailure.Reason): PeerMessage = peerMessage {
    filesFailed = fileListFailure {
        id = request
        reason = why
    }
}

// What a Mac answers when this phone asks for its files. The Mac is trusted,
// but its messages are still input from the network.

val FileEntry.isFolder: Boolean get() = kind == FileEntry.Kind.KIND_FOLDER

val FileEntry.isValid: Boolean
    get() = name.toByteArray().size in 1..FileLimits.MAX_NAME_BYTES && name != "." && name != ".." && '/' !in name && '\u0000' !in name &&
        (kind == FileEntry.Kind.KIND_FOLDER || kind == FileEntry.Kind.KIND_FILE) &&
        modified >= 0 && size >= 0 && items >= 0 && type.length <= FileLimits.MAX_TYPE_LENGTH

/** The page in it, or `null` if it breaks the contract. */
fun FileList.pageOrNull(): Page<FileEntry>? {
    val next = if (hasNext()) next else null
    // An empty page with a next one could go on forever.
    val isPage = itemsCount <= MAX_PAGE_ITEMS && total >= itemsCount && (next == null || itemsCount > 0)
    return if (isPage && itemsList.all { it.isValid }) Page(itemsList, next, total) else null
}

/**
 * [name] without characters that would break the line, or show it in another
 * order: a program must not look like a picture. Show this, but send the name
 * itself back, which is a part of the path.
 */
fun displayName(name: String): String = buildString {
    name.codePoints().forEach { character ->
        val turnsText = character == 0x200E || character == 0x200F || character == 0x061C || character in 0x202A..0x202E || character in 0x2066..0x2069
        val isHidden = Character.getType(character) == Character.CONTROL.toInt() || character == 0x2028 || character == 0x2029
        appendCodePoint(if (turnsText || isHidden) 0xFFFD else character)
    }
}
