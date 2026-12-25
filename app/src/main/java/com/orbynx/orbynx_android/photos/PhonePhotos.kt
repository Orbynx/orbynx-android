package com.orbynx.orbynx_android.photos

import com.orbynx.orbynx_android.communication.AlbumList
import com.orbynx.orbynx_android.communication.AlbumListRequest
import com.orbynx.orbynx_android.communication.FileListFailure
import com.orbynx.orbynx_android.communication.FileListFailure.Reason
import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.PageRequest
import com.orbynx.orbynx_android.communication.PeerMessage
import com.orbynx.orbynx_android.communication.Photo
import com.orbynx.orbynx_android.communication.PhotoAlbum
import com.orbynx.orbynx_android.communication.PhotoList
import com.orbynx.orbynx_android.communication.PhotoListRequest
import com.orbynx.orbynx_android.communication.Thumbnail
import com.orbynx.orbynx_android.communication.ThumbnailRequest
import com.orbynx.orbynx_android.communication.encodedSize
import com.orbynx.orbynx_android.communication.firstPage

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
    /** Blocking. Always has an answer: [PeerMessage.Photos] or [PeerMessage.FilesFailed]. */
    fun list(request: PhotoListRequest): PeerMessage = answer(request.id) { stored ->
        page(photos(stored, request.album?.let(::AlbumKey) ?: AlbumKey.RECENTS), request.page)
            ?.let { PeerMessage.Photos(PhotoList(request.id, it)) }
    }

    /** Blocking. Always has an answer: [PeerMessage.Albums] or [PeerMessage.FilesFailed]. */
    fun albums(request: AlbumListRequest): PeerMessage = answer(request.id) { stored ->
        val albums = albums(stored)
        val after = request.page.cursor?.let(::AlbumKey)
        val rest = if (after == null) albums else albums.filter { AlbumKey(it.id) > after }
        PeerMessage.Albums(AlbumList(request.id, firstPage(rest, request.page, albums.size, PhotoAlbum::encodedSize, { it.id }) { it }))
    }

    /** Blocking. Always has an answer, which can be empty. */
    fun thumbnail(request: ThumbnailRequest): Thumbnail {
        val jpeg = if (isAllowed()) makeThumbnail(request.photo) else null
        return Thumbnail(request.id, jpeg?.takeIf { it.size <= Thumbnail.MAX_BYTES } ?: ByteArray(0))
    }

    /** `null` from [make] means that it can't be read. */
    private fun answer(id: Int, make: (List<StoredPhoto>) -> PeerMessage?): PeerMessage {
        if (!isAllowed()) return PeerMessage.FilesFailed(FileListFailure(id, Reason.NO_ACCESS))
        // One strange photo must not end the session.
        return all()?.filter { it.photo.isValid }?.let(make) ?: PeerMessage.FilesFailed(FileListFailure(id, Reason.UNREADABLE))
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
            PhotoAlbum(key.id, key.name, key.kind, photos.size, photos.minByOrNull { it.position })
        }
    }

    private fun page(all: List<Photo>, request: PageRequest): Page<Photo>? {
        val after = request.cursor?.let { Position.parse(it) ?: return null }
        val photos = all.sortedBy { it.position }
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
