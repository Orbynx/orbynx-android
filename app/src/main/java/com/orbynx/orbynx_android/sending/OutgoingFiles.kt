package com.orbynx.orbynx_android.sending

import com.orbynx.orbynx_android.communication.downloadFailedMessage
import com.orbynx.orbynx_android.files.FileContent
import com.orbynx.orbynx_android.files.fileAnswer
import com.orbynx.orbynx_android.files.mac.savedName
import com.orbynx.orbynx_android.files.sendContent
import com.orbynx.protocol.FileDownloadFailure
import com.orbynx.protocol.FileDownloadRequest
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import java.io.Closeable
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.transform

/**
 * A file that the user wants to send. It is open from the start: another app
 * lets Orbynx read it only for a moment, but an open file stays readable.
 */
class TrayFile(
    /** Where it came from, so that none is there twice. */
    val address: String,
    val name: String,
    val size: Long,
    /** The MIME type, if it is known. */
    val type: String?,
    val content: FileContent,
) : Closeable {
    override fun close() = try {
        content.close()
    } catch (_: IOException) {
        // Nothing was written, so nothing is lost.
    }
}

/** The files of one sending, in the order of their numbers, and how much has left this phone. */
internal class OutgoingFiles(val files: List<TrayFile>, /** Often. */ private val onMoved: () -> Unit) {
    private val names = uniqueNames(files.map { it.name })
    /** Of the files that the Mac asked for, by number. */
    private val positions = HashMap<Int, Long>()
    private val sizes = files.mapTo(ArrayList()) { it.size }

    val sent: Long @Synchronized get() = positions.values.sum()
    /** A file can change until the Mac asks for it. */
    val total: Long @Synchronized get() = sizes.sum()

    /** The whole answer to a request for one of them. Never fails. */
    fun read(request: FileDownloadRequest): Flow<PeerMessage> {
        val number = request.offered.number
        val file = files.getOrNull(number - 1)
            ?: return flowOf(downloadFailedMessage(request.id, FileDownloadFailure.Reason.REASON_NOT_FOUND))
        return fileAnswer(request.id) {
            sendContent(file.content, request) {
                path = names[number - 1]
                file.type?.let { type = it }
            }
        }.transform {
            emit(it)
            // Now it has left.
            count(number, request.offset, it)
            onMoved()
        }
    }

    @Synchronized private fun count(number: Int, offset: Long, message: PeerMessage) {
        when (message.contentCase) {
            ContentCase.FILE_START -> {
                positions[number] = offset
                sizes[number - 1] = message.fileStart.size
            }
            ContentCase.FILE_DATA -> positions.merge(number, message.fileData.content.size().toLong(), Long::plus)
            // The Mac leaves it out, or asks again if it changed.
            ContentCase.DOWNLOAD_FAILED -> positions.remove(number)
            else -> {}
        }
    }

    fun close() = files.forEach { it.close() }
}

/** Safe names, without two that are the same. Files from different folders can have the same one. */
internal fun uniqueNames(names: List<String>): List<String> {
    val taken = HashSet<String>()
    return names.map { given ->
        val name = savedName(given)
        val ending = name.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length < name.length - 1 }?.let { ".$it" }.orEmpty()
        generateSequence(1) { it + 1 }
            .map { if (it == 1) name else "${name.removeSuffix(ending)} ($it)$ending" }
            // A Mac takes "a" and "A" for the same name.
            .first { taken.add(it.lowercase()) }
    }
}
