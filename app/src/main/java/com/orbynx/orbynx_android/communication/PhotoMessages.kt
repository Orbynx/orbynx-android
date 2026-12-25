package com.orbynx.orbynx_android.communication

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A Mac asks for this phone's albums. Shared contract with the Mac. */
@Serializable
data class AlbumListRequest(
    /** Chosen by the Mac, from the same numbers as [FileListRequest.id]. The answer repeats it. */
    val id: Int,
    val page: PageRequest,
)

/** The answer to an [AlbumListRequest], in the order to show them. The other one is a [FileListFailure]. */
@Serializable
data class AlbumList(val id: Int, val page: Page<PhotoAlbum>)

/** Some of this phone's photos. One photo can be in several. Private: never log it. */
@Serializable
data class PhotoAlbum(
    /** For [PhotoListRequest.album]. Only the phone knows what it means. */
    val id: String,
    val name: String,
    val kind: Kind,
    /** How many photos it has. */
    val count: Int,
    /** The newest photo. Missing if it has none. */
    val cover: Photo? = null,
) {
    @Serializable
    enum class Kind {
        /** All photos. */
        @SerialName("recents") RECENTS,
        @SerialName("camera") CAMERA,
        @SerialName("favorites") FAVORITES,
        @SerialName("screenshots") SCREENSHOTS,

        /** Any other folder with photos. */
        @SerialName("folder") FOLDER,
    }
}

/**
 * A Mac asks for the photos of one album, the newest first. Shared contract
 * with the Mac.
 */
@Serializable
data class PhotoListRequest(
    /** Chosen by the Mac, from the same numbers as [FileListRequest.id]. The answer repeats it. */
    val id: Int,
    val page: PageRequest,
    /** [PhotoAlbum.id]. `null` for all photos. */
    val album: String? = null,
)

/** The answer to a [PhotoListRequest]. The other one is a [FileListFailure]. */
@Serializable
data class PhotoList(val id: Int, val page: Page<Photo>)

/** What is known about one photo, without its content. Private: never log it. */
@Serializable
data class Photo(
    /** For its thumbnail. Only the phone knows what it means. */
    val id: String,
    /** From the top of the shared storage, such as `DCIM/Camera/IMG_1.jpg`. A Mac downloads it like any file. */
    val path: String,
    /** Unix seconds. When it was saved, if the camera left no time in it. */
    val taken: Long,
    /** In bytes. */
    val size: Long,
    /** The MIME type, if it is known. */
    val type: String? = null,
    /** In pixels, as it is shown. Missing if it isn't known, like [height]. */
    val width: Int? = null,
    val height: Int? = null,
) {
    /** The Mac ends the session if one is not. */
    val isValid: Boolean
        get() = id.encodeToByteArray().size in 1..MAX_ID_BYTES &&
            path.encodeToByteArray().size <= MAX_PATH_BYTES &&
            path.split('/').all { it.isNotEmpty() && it != "." && it != ".." && it.encodeToByteArray().size <= MAX_NAME_BYTES } &&
            taken in 0..MAX_TIME && size >= 0 && (type?.encodeToByteArray()?.size ?: 0) <= MAX_TYPE_BYTES &&
            (width ?: 1) in 1..MAX_PIXELS && (height ?: 1) in 1..MAX_PIXELS

    companion object {
        const val MAX_ID_BYTES = 64
        const val MAX_PATH_BYTES = 4_096
        const val MAX_NAME_BYTES = 765
        const val MAX_TYPE_BYTES = 255
        const val MAX_PIXELS = 100_000

        /** The end of the year 9999. */
        const val MAX_TIME = 253_402_300_799
    }
}

/** A Mac asks for a small picture of a photo. Shared contract with the Mac. */
@Serializable
data class ThumbnailRequest(
    /** Chosen by the Mac. The answer repeats it. */
    val id: Int,
    /** [Photo.id]. */
    val photo: String,
) {
    companion object {
        /** How many a Mac may have open at once. */
        const val MAX_OPEN = 16
    }
}

/** The answer to a [ThumbnailRequest]. Not JSON: id (4 bytes, big-endian) || JPEG. */
class Thumbnail(
    val id: Int,
    /** Empty if there is none, such as for a photo that is gone. */
    val jpeg: ByteArray,
) {
    override fun equals(other: Any?) = other is Thumbnail && id == other.id && jpeg.contentEquals(other.jpeg)
    override fun hashCode() = 31 * id + jpeg.contentHashCode()
    override fun toString() = "Thumbnail(id=$id, ${jpeg.size} bytes)"

    companion object {
        /** What fits in one frame. */
        const val MAX_BYTES = 65_514

        /** The longer side, in pixels. */
        const val SIZE = 480
    }
}
