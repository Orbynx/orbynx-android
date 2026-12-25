package com.orbynx.orbynx_android.communication

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A Mac asks for the content of one folder. Shared contract with the Mac. */
@Serializable
data class FileListRequest(
    /** Chosen by the Mac. The answer repeats it. */
    val id: Int,
    /** From the top of the shared storage, such as `DCIM/Camera`. Empty for the top itself. */
    val path: String,
    val page: PageRequest,
)

/** The answer to a [FileListRequest]: folders first, then files, both by name. */
@Serializable
data class FileList(val id: Int, val page: Page<FileEntry>)

/** The other answer to a [FileListRequest], to a [PhotoListRequest] and to an [AlbumListRequest]. */
@Serializable
data class FileListFailure(val id: Int, val reason: Reason) {
    @Serializable
    enum class Reason {
        /** This phone's user has not allowed Orbynx to read the files. */
        @SerialName("noAccess") NO_ACCESS,

        /** There is no such folder, or no longer. */
        @SerialName("notFound") NOT_FOUND,

        /** Android doesn't let Orbynx read this folder, or the storage failed. */
        @SerialName("unreadable") UNREADABLE,
    }
}

/** What is known about one file or folder, without its content. */
@Serializable
data class FileEntry(
    /** Exactly as stored: it is a part of the path to a folder. */
    val name: String,
    val kind: Kind,
    /** Unix seconds. */
    val modified: Long,
    /** In bytes. Only for files. */
    val size: Long? = null,
    /** The MIME type, if Android knows the file name extension. Only for files. */
    val type: String? = null,
    /** How many files and folders are directly in it. Only for folders that can be read. */
    val items: Int? = null,
) {
    @Serializable
    enum class Kind {
        @SerialName("folder") FOLDER,
        @SerialName("file") FILE,
    }
}

/** A Mac asks for the content of one file. Shared contract with the Mac. */
@Serializable
data class FileDownloadRequest(
    /** Chosen by the Mac. Every part of the answer repeats it. */
    val id: Int,
    /** From the top of the shared storage, such as `DCIM/Camera/IMG_1.jpg`. */
    val path: String,
    /** How many bytes the Mac has already, from an earlier attempt. */
    val offset: Long = 0,
    /** Someone is waiting to see it, so it is sent next to the other files instead of after them. */
    val urgent: Boolean = false,
) {
    companion object {
        /** How many a Mac may have open at once. The phone sends them one after the other. */
        const val MAX_OPEN = 16
    }
}

/** The first part of a file. The bytes from the request's offset to [size] follow. */
@Serializable
data class FileStart(
    val id: Int,
    /** Of the whole file, in bytes. */
    val size: Long,
    /** Unix seconds. With [size], it tells the Mac whether an earlier part still fits. */
    val modified: Long,
)

/** The next bytes of a file. Not JSON: id (4 bytes, big-endian) || bytes. */
class FileData(val id: Int, val bytes: ByteArray) {
    override fun equals(other: Any?) = other is FileData && id == other.id && bytes.contentEquals(other.bytes)
    override fun hashCode() = 31 * id + bytes.contentHashCode()
    override fun toString() = "FileData(id=$id, ${bytes.size} bytes)"

    companion object {
        const val ID_LENGTH = 4

        /** What this phone sends at once. A frame has room for 65,514, but whole disk blocks are read faster. */
        const val CHUNK_LENGTH = 61_440
    }
}

/** Instead of the rest of a file, or of all of it. */
@Serializable
data class FileDownloadFailure(val id: Int, val reason: Reason) {
    @Serializable
    enum class Reason {
        /** This phone's user has not allowed Orbynx to read the files. */
        @SerialName("noAccess") NO_ACCESS,

        /** There is no such file, or no longer. */
        @SerialName("notFound") NOT_FOUND,

        /** Android doesn't let Orbynx read this file, or the storage failed. */
        @SerialName("unreadable") UNREADABLE,

        /** It changed while it was sent, or is shorter than what the Mac has already. */
        @SerialName("changed") CHANGED,
    }
}
