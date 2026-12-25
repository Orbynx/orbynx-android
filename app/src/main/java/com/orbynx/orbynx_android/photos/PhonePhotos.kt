package com.orbynx.orbynx_android.photos

import com.google.protobuf.UnsafeByteOperations
import com.orbynx.orbynx_android.communication.MAX_CONTENT_BYTES
import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.albumsMessage
import com.orbynx.orbynx_android.communication.cursorOrNull
import com.orbynx.orbynx_android.communication.firstPage
import com.orbynx.orbynx_android.communication.isValid
import com.orbynx.orbynx_android.communication.listFailed
import com.orbynx.orbynx_android.communication.photosMessage
import com.orbynx.protocol.AlbumListRequest
import com.orbynx.protocol.FileListFailure.Reason
import com.orbynx.protocol.PageRequest
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.Photo
import com.orbynx.protocol.PhotoAlbum
import com.orbynx.protocol.PhotoListRequest
import com.orbynx.protocol.Thumbnail
import com.orbynx.protocol.ThumbnailRequest
import com.orbynx.protocol.photoAlbum
import com.orbynx.protocol.thumbnail

/** A photo, and what Macs are not told about it. */
data class StoredPhoto(val photo: Photo, val isFavorite: Boolean = false)

/**
 * This phone's albums and the photos in them, the newest first, one page at a
 * time. An album is a folder with photos, or a collection such as the favorites.
 * Their full content is a file like any other: `PhoneFiles` reads it.
 *
 * Paths and pictures are private: never log them.
 */
class PhonePhotos(
    /** Whether this phone's user allowed it. */
    private val isAllowed: () -> Boolean,
    /** Every photo, in any order. `null` if they can't be read. */
    private val all: () -> List<StoredPhoto>?,
    /** A JPEG for [Photo.id], or `null` if there is none. */
    private val makeThumbnail: (id: String) -> ByteArray?,
) {
    /** Blocking. Always has an answer: `photos` or `filesFailed`. */
    fun list(request: PhotoListRequest): PeerMessage = answer(request.id) { stored ->
        page(photos(stored, if (request.hasAlbum()) AlbumKey(request.album) else AlbumKey.RECENTS), request.page)
            ?.let { photosMessage(request.id, it) }
    }

    /** Blocking. Always has an answer: `albums` or `filesFailed`. */
    fun albums(request: AlbumListRequest): PeerMessage = answer(request.id) { stored ->
        val albums = albums(stored)
        val after = request.page.cursorOrNull?.let(::AlbumKey)
        val rest = if (after == null) albums else albums.filter { AlbumKey(it.id) > after }
        albumsMessage(request.id, firstPage(rest, request.page, albums.size, { it.id }) { it })
    }

    /** Blocking. Always has an answer, which can be empty. */
    fun thumbnail(request: ThumbnailRequest): Thumbnail {
        val picture = if (isAllowed()) makeThumbnail(request.photo) else null
        return thumbnail {
            id = request.id
            picture?.takeIf { it.size <= MAX_CONTENT_BYTES }?.let { jpeg = UnsafeByteOperations.unsafeWrap(it) }
        }
    }

    /** `null` from [make] means that it can't be read. */
    private fun answer(id: Int, make: (List<StoredPhoto>) -> PeerMessage?): PeerMessage {
        if (!isAllowed()) return listFailed(id, Reason.REASON_NO_ACCESS)
        // One strange photo must not end the session.
        return all()?.filter { it.photo.isValid }?.let(make) ?: listFailed(id, Reason.REASON_UNREADABLE)
    }

    private fun photos(stored: List<StoredPhoto>, album: AlbumKey): List<Photo> = when (album) {
        AlbumKey.RECENTS -> stored
        AlbumKey.FAVORITES -> stored.filter { it.isFavorite }
        else -> stored.filter { AlbumKey.of(it.photo.path) == album }
    }.map { it.photo }

    /** Recents and Favorites are always there. The others only if they have photos. */
    private fun albums(stored: List<StoredPhoto>): List<PhotoAlbum> {
        val folders = stored.groupBy({ AlbumKey.of(it.photo.path) }, { it.photo })
        val collections = listOf(AlbumKey.RECENTS, AlbumKey.FAVORITES).associateWith { photos(stored, it) }
        return (folders + collections).toSortedMap().map { (key, photos) ->
            photoAlbum {
                id = key.id
                name = key.name
                kind = key.kind
                count = photos.size
                photos.minByOrNull { it.position }?.let { cover = it }
            }
        }
    }

    private fun page(all: List<Photo>, request: PageRequest): Page<Photo>? {
        val after = request.cursorOrNull?.let { Position.parse(it) ?: return null }
        val photos = all.sortedBy { it.position }
        // By position, not by number: a new photo comes first and moves all others.
        val rest = if (after == null) photos else photos.filter { it.position > after }
        return firstPage(rest, request, photos.size, { it.position.toString() }) { it }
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
