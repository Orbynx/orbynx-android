package com.orbynx.orbynx_android.communication

import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.Photo
import com.orbynx.protocol.PhotoAlbum
import com.orbynx.protocol.albumList
import com.orbynx.protocol.peerMessage
import com.orbynx.protocol.photoList

object PhotoLimits {
    const val MAX_ID_BYTES = 64
    const val MAX_PATH_BYTES = 4_096
    const val MAX_NAME_BYTES = 765
    const val MAX_TYPE_BYTES = 255
    const val MAX_PIXELS = 100_000

    /** The end of the year 9999, in Unix seconds. */
    const val MAX_TIME = 253_402_300_799

    /** How many thumbnails a Mac may have open at once. */
    const val MAX_OPEN_THUMBNAILS = 16

    /** The longer side of a thumbnail, in pixels. */
    const val THUMBNAIL_SIZE = 480
}

/** The Mac ends the session if a photo is not. */
val Photo.isValid: Boolean
    get() = id.encodeToByteArray().size in 1..PhotoLimits.MAX_ID_BYTES &&
        path.encodeToByteArray().size <= PhotoLimits.MAX_PATH_BYTES &&
        path.split('/').all { it.isNotEmpty() && it != "." && it != ".." && it.encodeToByteArray().size <= PhotoLimits.MAX_NAME_BYTES } &&
        taken in 0..PhotoLimits.MAX_TIME && size >= 0 && type.encodeToByteArray().size <= PhotoLimits.MAX_TYPE_BYTES &&
        (!hasWidth() || width in 1..PhotoLimits.MAX_PIXELS) && (!hasHeight() || height in 1..PhotoLimits.MAX_PIXELS)

/** The answer to a request for photos. */
fun photosMessage(request: Int, page: Page<Photo>): PeerMessage = peerMessage {
    photos = photoList {
        id = request
        items += page.items
        page.next?.let { next = it }
        total = page.total
    }
}

/** The answer to a request for albums. */
fun albumsMessage(request: Int, page: Page<PhotoAlbum>): PeerMessage = peerMessage {
    albums = albumList {
        id = request
        items += page.items
        page.next?.let { next = it }
        total = page.total
    }
}
