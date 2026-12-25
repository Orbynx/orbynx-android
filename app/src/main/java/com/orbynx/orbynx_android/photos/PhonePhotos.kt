package com.orbynx.orbynx_android.photos

import com.orbynx.orbynx_android.communication.FileListFailure
import com.orbynx.orbynx_android.communication.FileListFailure.Reason
import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.PageRequest
import com.orbynx.orbynx_android.communication.PeerMessage
import com.orbynx.orbynx_android.communication.Photo
import com.orbynx.orbynx_android.communication.PhotoList
import com.orbynx.orbynx_android.communication.PhotoListRequest
import com.orbynx.orbynx_android.communication.Thumbnail
import com.orbynx.orbynx_android.communication.ThumbnailRequest
import com.orbynx.orbynx_android.communication.encodedSize
import com.orbynx.orbynx_android.communication.firstPage

/**
 * This phone's photos from all folders, the newest first, one page at a time.
 * Their full content is a file like any other: `PhoneFiles` reads it.
 *
 * Paths and pictures are private: never log them.
 */
class PhonePhotos(
    /** Whether this phone's user allowed it. */
    private val isAllowed: () -> Boolean,
    /** Every photo, in any order. `null` if they can't be read. */
    private val all: () -> List<Photo>?,
    /** A JPEG for [Photo.id], or `null` if there is none. */
    private val makeThumbnail: (id: String) -> ByteArray?,
) {
    /** Blocking. Always has an answer: [PeerMessage.Photos] or [PeerMessage.FilesFailed]. */
    fun list(request: PhotoListRequest): PeerMessage {
        if (!isAllowed()) return failed(request, Reason.NO_ACCESS)
        val page = page(request.page) ?: return failed(request, Reason.UNREADABLE)
        return PeerMessage.Photos(PhotoList(request.id, page))
    }

    /** Blocking. Always has an answer, which can be empty. */
    fun thumbnail(request: ThumbnailRequest): Thumbnail {
        val jpeg = if (isAllowed()) makeThumbnail(request.photo) else null
        return Thumbnail(request.id, jpeg?.takeIf { it.size <= Thumbnail.MAX_BYTES } ?: ByteArray(0))
    }

    private fun failed(request: PhotoListRequest, reason: Reason) = PeerMessage.FilesFailed(FileListFailure(request.id, reason))

    private fun page(request: PageRequest): Page<Photo>? {
        val after = request.cursor?.let { Position.parse(it) ?: return null }
        // One strange photo must not end the session.
        val photos = all()?.filter { it.isValid }?.sortedBy { it.position } ?: return null
        // By position, not by number: a new photo comes first and moves all others.
        val rest = if (after == null) photos else photos.filter { it.position > after }
        return firstPage(rest, request, photos.size, Photo::encodedSize, { it.position.toString() }) { it }
    }

    /** Where a photo belongs. Written as text, it is the cursor of a page. */
    private class Position(val taken: Long, val id: String) : Comparable<Position> {
        // Newest first. The id last, because a burst has many photos in one second.
        override fun compareTo(other: Position) = compareValuesBy(other, this, { it.taken }, { it.id.length }, { it.id })

        override fun toString() = "$taken:$id"

        companion object {
            fun parse(text: String): Position? {
                val taken = text.substringBefore(':', "").toLongOrNull() ?: return null
                return Position(taken, text.substringAfter(':'))
            }
        }
    }

    private val Photo.position get() = Position(taken, id)
}
