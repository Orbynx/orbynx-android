package com.orbynx.orbynx_android.communication

import com.orbynx.protocol.FileEntry
import com.orbynx.protocol.FileListFailure
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.fileList
import com.orbynx.protocol.fileListFailure
import com.orbynx.protocol.peerMessage

object FileLimits {
    /** How many files a Mac may have open at once. The phone sends them one after the other. */
    const val MAX_OPEN = 16

    /** What this phone sends at once. A message has room for [MAX_CONTENT_BYTES], but whole disk blocks are read faster. */
    const val CHUNK_LENGTH = 61_440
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
