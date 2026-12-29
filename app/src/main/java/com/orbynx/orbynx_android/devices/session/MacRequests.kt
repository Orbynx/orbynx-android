package com.orbynx.orbynx_android.devices.session

import com.google.protobuf.ByteString
import com.orbynx.orbynx_android.communication.FileLimits
import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.isValidOffered
import com.orbynx.orbynx_android.communication.pageOrNull
import com.orbynx.protocol.FileDownloadFailure
import com.orbynx.protocol.FileDownloadRequest
import com.orbynx.protocol.FileEntry
import com.orbynx.protocol.FileListFailure
import com.orbynx.protocol.FileStart
import com.orbynx.protocol.PageRequest
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import com.orbynx.protocol.cancelDownload
import com.orbynx.protocol.fileDownloadRequest
import com.orbynx.protocol.fileListRequest
import com.orbynx.protocol.offeredFile
import com.orbynx.protocol.peerMessage
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/** Why a folder or file of a Mac is not here. The message can be shown to the user. */
sealed class MacFileError(message: String) : Exception(message) {
    class Offline : MacFileError("Your Mac isn't connected.")
    class Disconnected : MacFileError("The connection to your Mac was lost.")
    class TimedOut : MacFileError("Your Mac didn't answer. Try again.")
    class NoAccess : MacFileError("Your Mac shares no folders. Choose some in its Orbynx settings.")
    class NotFound : MacFileError("It's no longer there, or no longer shared.")
    class Unreadable : MacFileError("Your Mac couldn't read it.")
    class Changed : MacFileError("The file changed on your Mac meanwhile. Try again.")
    class NoRoom : MacFileError("There isn't enough room on this phone.")
    class NotSaved : MacFileError("It couldn't be saved on this phone.")
}

/** Takes the content of one file. Called by one thread at a time, and it may block. */
interface FileReceiver {
    /** The file as it is on the Mac now. The content from the offset on follows. */
    @Throws(IOException::class, MacFileError::class)
    fun start(file: FileStart)

    @Throws(IOException::class)
    fun write(content: ByteString)
}

/**
 * What this phone asks one Mac for in one session: the folders and files that
 * it shares, and the files that it offers. It checks that each file gets exactly the bytes that were
 * announced.
 */
internal class MacRequests {
    private class Download(val offset: Long, val isOffered: Boolean, val receiver: FileReceiver) {
        val end = CompletableDeferred<Unit>()
        /** `null` until the Mac told the size. */
        @Volatile var size: Long? = null
        /** Grows with each part. */
        @Volatile var position = offset
        @Volatile var parts = 0
    }

    private val _isAllowed = MutableStateFlow(false)
    /** The Mac said something about itself, so it knows these requests. */
    val isAllowed: StateFlow<Boolean> = _isAllowed.asStateFlow()

    /**
     * Whoever asks never sends by themselves: cancelling them could cut a
     * message in two, which ends the session.
     */
    val outgoing = Channel<PeerMessage>(Channel.UNLIMITED)

    /** Folders and files count together. */
    private val lastId = AtomicInteger()
    private val folders = ConcurrentHashMap<Int, CompletableDeferred<Page<FileEntry>>>()
    private val downloads = ConcurrentHashMap<Int, Download>()

    fun allow() {
        _isAllowed.value = true
    }

    /** The session is over. */
    fun end() {
        _isAllowed.value = false
        outgoing.close()
        folders.values.forEach { it.completeExceptionally(MacFileError.Disconnected()) }
        downloads.values.forEach { it.end.completeExceptionally(MacFileError.Disconnected()) }
    }

    suspend fun list(path: String, page: PageRequest): Page<FileEntry> {
        checkAllowed()
        val id = lastId.incrementAndGet()
        val answer = CompletableDeferred<Page<FileEntry>>()
        folders[id] = answer
        try {
            ask(peerMessage {
                listFiles = fileListRequest {
                    this.id = id
                    this.path = path
                    this.page = page
                }
            })
            return withTimeoutOrNull(ANSWER_MILLIS) { answer.await() } ?: throw MacFileError.TimedOut()
        } finally {
            folders.remove(id)
        }
    }

    suspend fun download(path: String, offset: Long, receiver: FileReceiver) {
        checkAllowed()
        load(Download(offset, isOffered = false, receiver)) { id ->
            fileDownloadRequest {
                this.id = id
                this.path = path
                this.offset = offset
            }
        }
    }

    /** Loads one file of an offer. A Mac that made one knows this request. */
    suspend fun collect(offer: Long, number: Int, offset: Long, receiver: FileReceiver) =
        load(Download(offset, isOffered = true, receiver)) { id ->
            fileDownloadRequest {
                this.id = id
                this.offset = offset
                offered = offeredFile {
                    this.offer = offer
                    this.number = number
                }
            }
        }

    private suspend fun load(download: Download, request: (id: Int) -> FileDownloadRequest) {
        val id = lastId.incrementAndGet()
        downloads[id] = download
        try {
            ask(peerMessage { downloadFile = request(id) })
            while (true) {
                val parts = download.parts
                if (withTimeoutOrNull(STALL_MILLIS) { download.end.await() } != null) return
                if (download.parts == parts) throw MacFileError.TimedOut()
            }
        } finally {
            // Still open: the user stopped it, it failed here, or the Mac is too slow.
            if (downloads.remove(id) != null) outgoing.trySend(peerMessage { cancelDownload = cancelDownload { this.id = id } })
        }
    }

    /** Before anything else: not even a cancel may reach a Mac that doesn't know it. */
    private fun checkAllowed() {
        if (!_isAllowed.value) throw MacFileError.Offline()
    }

    private fun ask(message: PeerMessage) {
        if (outgoing.trySend(message).isFailure) throw MacFileError.Disconnected()
    }

    /**
     * Takes an answer of the Mac. One that nobody waits for any more is
     * ignored. It can block, while a part of a file is written.
     *
     * @return `false` if it breaks the contract. The session must end then.
     */
    fun handle(message: PeerMessage): Boolean {
        when (message.contentCase) {
            ContentCase.FILES -> {
                val answer = folders[message.files.id] ?: return wasAsked(message.files.id)
                answer.complete(message.files.pageOrNull() ?: return false)
            }
            ContentCase.FILES_FAILED -> {
                val answer = folders[message.filesFailed.id] ?: return wasAsked(message.filesFailed.id)
                answer.completeExceptionally(message.filesFailed.reason.error)
            }
            ContentCase.FILE_START -> {
                val file = message.fileStart
                val download = downloads[file.id] ?: return wasAsked(file.id)
                if (download.size != null || file.size < download.offset || file.modified < 0) return false
                if (download.isOffered && !file.isValidOffered) return false
                download.size = file.size
                write(download) { start(file) }
            }
            ContentCase.FILE_DATA -> {
                val (id, content) = message.fileData.let { it.id to it.content }
                val download = downloads[id] ?: return wasAsked(id)
                val size = download.size ?: return false
                if (content.size() !in 1..FileLimits.MAX_CONTENT_BYTES || download.position + content.size() > size) return false
                download.position += content.size()
                write(download) { write(content) }
            }
            ContentCase.FILE_END -> {
                val download = downloads[message.fileEnd.id] ?: return wasAsked(message.fileEnd.id)
                if (download.size != download.position) return false
                downloads.remove(message.fileEnd.id)
                download.end.complete(Unit)
            }
            ContentCase.DOWNLOAD_FAILED -> {
                val id = message.downloadFailed.id
                val download = downloads.remove(id) ?: return wasAsked(id)
                download.end.completeExceptionally(message.downloadFailed.reason.error)
            }
            else -> return false
        }
        return true
    }

    private fun wasAsked(id: Int) = id in 1..lastId.get()

    /** A storage that fails ends only this download, and the Mac is told to stop. */
    private fun write(download: Download, block: FileReceiver.() -> Unit) {
        // What was on its way when it failed.
        if (download.end.isCompleted) return
        try {
            download.receiver.block()
            download.parts += 1
        } catch (e: MacFileError) {
            download.end.completeExceptionally(e)
        } catch (_: IOException) {
            download.end.completeExceptionally(MacFileError.NotSaved())
        }
    }

    private val FileListFailure.Reason.error: MacFileError
        get() = when (this) {
            FileListFailure.Reason.REASON_NO_ACCESS -> MacFileError.NoAccess()
            FileListFailure.Reason.REASON_NOT_FOUND -> MacFileError.NotFound()
            else -> MacFileError.Unreadable()
        }

    private val FileDownloadFailure.Reason.error: MacFileError
        get() = when (this) {
            FileDownloadFailure.Reason.REASON_NO_ACCESS -> MacFileError.NoAccess()
            FileDownloadFailure.Reason.REASON_NOT_FOUND -> MacFileError.NotFound()
            FileDownloadFailure.Reason.REASON_CHANGED -> MacFileError.Changed()
            else -> MacFileError.Unreadable()
        }

    private companion object {
        const val ANSWER_MILLIS = 15_000L
        /** A connected Mac that sends nothing for so long has a problem with the file. */
        const val STALL_MILLIS = 30_000L
    }
}
