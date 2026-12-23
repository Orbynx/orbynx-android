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
data class FileList(val id: Int, val page: Page<FileEntry>) {
    companion object {
        /** All entries of a page together, encoded. It leaves room for the rest of the message in one frame. */
        const val MAX_ENTRY_BYTES = 56_000
    }
}

/** The other answer to a [FileListRequest]. */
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
