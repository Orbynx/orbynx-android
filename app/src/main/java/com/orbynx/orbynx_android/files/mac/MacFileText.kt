package com.orbynx.orbynx_android.files.mac

import androidx.annotation.DrawableRes
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.communication.isFolder
import com.orbynx.orbynx_android.devices.fileSize
import com.orbynx.orbynx_android.devices.session.MacFileError
import com.orbynx.protocol.FileEntry

// The words and icons for the files of a Mac.

/** By the end of the name, and otherwise by the type that the Mac gave. */
@DrawableRes
fun fileIcon(name: String, type: String?): Int = when (name.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "svg", "tif", "tiff", "dng", "raw", "avif" -> R.drawable.ic_image
    "mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v", "mpg", "mpeg" -> R.drawable.ic_video
    "mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "amr", "wma", "mid", "midi" -> R.drawable.ic_music
    "pdf", "doc", "docx", "odt", "rtf", "pages", "epub", "mobi", "xls", "xlsx", "ods", "csv", "tsv", "numbers", "ppt", "pptx", "odp", "key",
    "txt", "md", "log" -> R.drawable.ic_document
    "html", "htm", "css", "js", "ts", "json", "xml", "yml", "yaml", "kt", "java", "swift", "py", "c", "cpp", "h", "sh", "sql" -> R.drawable.ic_code
    "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "jar", "dmg", "pkg", "apk" -> R.drawable.ic_archive
    else -> when (type?.substringBefore('/')) {
        "image" -> R.drawable.ic_image
        "video" -> R.drawable.ic_video
        "audio" -> R.drawable.ic_music
        "text" -> R.drawable.ic_document
        else -> R.drawable.ic_file
    }
}

@get:DrawableRes
val FileEntry.icon: Int get() = if (isFolder) R.drawable.ic_folder else fileIcon(name, type.ifEmpty { null })

fun items(count: Int): String = if (count == 1) "1 item" else "$count items"
fun files(count: Int): String = if (count == 1) "1 file" else "$count files"

/** @param modified when it was changed, in words. `null` if nobody knows. */
fun FileEntry.detail(modified: String?): String =
    listOfNotNull(if (isFolder) items(items).takeIf { hasItems() } else fileSize(size), modified).joinToString(" · ")

/** What a row in the list of downloads says. */
val MacDownload.words: String
    get() = when (val state = state) {
        MacDownload.State.Waiting -> if (received > 0) "Waiting · ${fileSize(received)} of ${fileSize(size)}" else "Waiting"
        MacDownload.State.Paused -> "Paused · ${fileSize(received)} of ${fileSize(size)}"
        MacDownload.State.Running -> "${fileSize(received)} of ${fileSize(size)}" + if (bytesPerSecond > 0) " · ${fileSize(bytesPerSecond)}/s" else ""
        is MacDownload.State.Finished -> fileSize(size)
        is MacDownload.State.Failed -> state.message
    }

/** What all of them are doing. `null` without any. */
fun summary(downloads: List<MacDownload>): String? {
    val open = downloads.count { !it.isOver }
    val failed = downloads.count { it.state is MacDownload.State.Failed }
    return when {
        downloads.isEmpty() -> null
        open > 0 && downloads.none { it.state == MacDownload.State.Running } && downloads.any { it.state == MacDownload.State.Paused } -> "$open paused"
        open > 0 -> "$open on ${if (open == 1) "its" else "their"} way"
        failed > 0 -> "$failed failed"
        else -> "${files(downloads.size)} here"
    }
}

/** Why a folder isn't shown. */
val MacFileError.title: String
    get() = when (this) {
        is MacFileError.Offline -> "Not connected"
        is MacFileError.Disconnected, is MacFileError.TimedOut -> "Connection lost"
        is MacFileError.NoAccess -> "Nothing is shared"
        is MacFileError.NotFound -> "This folder is gone"
        else -> "This folder can't be opened"
    }
