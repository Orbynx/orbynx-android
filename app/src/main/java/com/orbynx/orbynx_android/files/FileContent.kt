package com.orbynx.orbynx_android.files

import com.google.protobuf.UnsafeByteOperations
import com.orbynx.orbynx_android.communication.FileLimits
import com.orbynx.orbynx_android.communication.downloadFailedMessage
import com.orbynx.protocol.FileDownloadFailure
import com.orbynx.protocol.FileDownloadRequest
import com.orbynx.protocol.FileStartKt
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.fileData
import com.orbynx.protocol.fileEnd
import com.orbynx.protocol.fileStart
import com.orbynx.protocol.peerMessage
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.attribute.FileTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/** A file that differs from this one was changed. */
data class FileVersion(val size: Long, val modified: FileTime)

/** An open file of this phone. Blocking. */
interface FileContent : Closeable {
    /** As the file is now. */
    @Throws(IOException::class, FileChanged::class)
    fun version(): FileVersion

    /** @return how many bytes it read, or less than 0 at the end of the file. */
    @Throws(IOException::class)
    fun read(bytes: ByteBuffer, position: Long): Int
}

/** The file is not the one it was when it was opened, or when the other device got the first part. */
class FileChanged : Exception()

/** The file can't be sent. */
class FileUnavailable(val reason: FileDownloadFailure.Reason) : Exception()

/**
 * The whole answer to a request for a file, read while it is collected. It
 * never fails: the last message is `fileEnd` or `downloadFailed`.
 *
 * @param send sends the content, with [sendContent].
 */
internal fun fileAnswer(request: Int, send: suspend FlowCollector<PeerMessage>.() -> Unit): Flow<PeerMessage> = flow {
    val failure = try {
        send()
        null
    } catch (e: FileUnavailable) {
        e.reason
    } catch (_: FileChanged) {
        FileDownloadFailure.Reason.REASON_CHANGED
    } catch (_: IOException) {
        FileDownloadFailure.Reason.REASON_UNREADABLE
    } catch (_: SecurityException) {
        FileDownloadFailure.Reason.REASON_UNREADABLE
    }
    emit(if (failure == null) peerMessage { fileEnd = fileEnd { id = request } } else downloadFailedMessage(request, failure))
    // Reads a little ahead, so that the network never waits for the disk.
}.buffer(READ_AHEAD).flowOn(Dispatchers.IO)

/** @param describe adds to the start of the file. */
internal suspend fun FlowCollector<PeerMessage>.sendContent(
    source: FileContent, request: FileDownloadRequest, describe: FileStartKt.Dsl.() -> Unit = {},
) {
    val version = source.version()
    if (request.offset !in 0..version.size) throw FileChanged()
    val start = fileStart {
        id = request.id
        size = version.size
        modified = maxOf(0, version.modified.toMillis() / 1000)
        describe()
    }
    emit(peerMessage { fileStart = start })
    var position = request.offset
    while (position < version.size) {
        val bytes = ByteBuffer.allocate(minOf(FileLimits.CHUNK_LENGTH.toLong(), version.size - position).toInt())
        while (bytes.hasRemaining()) {
            val count = source.read(bytes, position)
            if (count < 0) throw FileChanged()
            position += count
        }
        val part = fileData {
            id = request.id
            content = UnsafeByteOperations.unsafeWrap(bytes.array()) // Not copied: nothing writes to it any more.
        }
        emit(peerMessage { fileData = part })
    }
    // Otherwise the other device could have one half of the old file and one of the new.
    if (source.version() != version) throw FileChanged()
}

/** In chunks. */
private const val READ_AHEAD = 4
