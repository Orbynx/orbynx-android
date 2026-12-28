package com.orbynx.orbynx_android.files.mac

import com.google.protobuf.ByteString
import com.orbynx.orbynx_android.communication.displayName
import com.orbynx.orbynx_android.devices.session.FileReceiver
import com.orbynx.orbynx_android.devices.session.MacFileError
import com.orbynx.protocol.FileEntry
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One file on its way from a Mac to this phone. */
data class MacDownload(
    val id: Long,
    val macId: String,
    /** On the Mac. */
    val path: String,
    /** Safe to show. */
    val name: String,
    val type: String?,
    val size: Long,
    val received: Long = 0,
    /** 0 until it is known. */
    val bytesPerSecond: Long = 0,
    val state: State = State.Waiting,
) {
    sealed interface State {
        /** For its turn, or for the Mac to come back. */
        data object Waiting : State
        data object Running : State
        data object Paused : State
        data class Failed(val message: String) : State
        /** @param address where it is saved, as [DownloadFile.finish] gave it. */
        data class Finished(val address: String) : State
    }

    val isOver: Boolean get() = state is State.Finished || state is State.Failed
    /** 0 to 1. */
    val progress: Float get() = if (size <= 0) 0f else (received.toFloat() / size).coerceIn(0f, 1f)
}

/** Where downloads are saved. All functions block. */
interface DownloadStorage {
    /** Whether this many bytes still fit. */
    fun hasRoom(bytes: Long): Boolean

    /** An unfinished file that no other app sees. A name that is taken gets a number. */
    @Throws(IOException::class)
    fun create(name: String): DownloadFile

    /** Deletes what was unfinished when the app ended. */
    fun discardLeftovers()
}

/** One unfinished file. */
interface DownloadFile {
    @Throws(IOException::class)
    fun write(content: ByteString, position: Long)

    /** It has [size] bytes, and now other apps see it. Returns its address. */
    @Throws(IOException::class)
    fun finish(size: Long): String
    fun discard()
}

/**
 * Downloads files from the linked Macs, one after the other, also while the app
 * is closed. The list is kept in memory only, because the names are private.
 *
 * - A lost connection doesn't end a download: it goes on when the Mac is back.
 * - It goes on where it stopped only if the file is still the same on the Mac.
 */
class MacDownloads(
    /** Loads a file from an offset on, and returns once the receiver has all of it. */
    private val fetch: suspend (macId: String, path: String, offset: Long, FileReceiver) -> Unit,
    /** The ids of the Macs that can be asked now. */
    private val answering: Flow<Set<String>>,
    private val storage: DownloadStorage,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** What is here already, for the next attempt. */
    private class Part(val file: DownloadFile) {
        var received = 0L
        /** Size and time of change. */
        var version: Pair<Long, Long>? = null
        /** How many sessions in a row ended without a byte: an app that can't do it ends each. */
        var emptySessions = 0
    }

    private val _all = MutableStateFlow<List<MacDownload>>(emptyList())
    /** In the order they were asked for. */
    val all: StateFlow<List<MacDownload>> = _all.asStateFlow()

    /** Whether something is being loaded now. */
    val isRunning: Flow<Boolean> = all.map { all -> all.any { it.state == MacDownload.State.Running } }.distinctUntilChanged()

    private val lastId = AtomicLong()
    private val parts = ConcurrentHashMap<Long, Part>()

    /** @param folder the path of the folder with these [files]. */
    fun start(macId: String, folder: String, files: List<FileEntry>) {
        val new = files.filter { it.kind == FileEntry.Kind.KIND_FILE }.map {
            MacDownload(
                lastId.incrementAndGet(), macId, if (folder.isEmpty()) it.name else "$folder/${it.name}", displayName(it.name),
                it.type.ifEmpty { null }, it.size,
            )
        }
        _all.update { it + new }
    }

    fun pause(id: Long) = change(id) { if (it.isOver) it else it.copy(state = MacDownload.State.Paused, bytesPerSecond = 0) }

    /** Goes on with one that was paused, or tries again. */
    fun resume(id: Long) = change(id) {
        if (it.state == MacDownload.State.Paused || it.state is MacDownload.State.Failed) it.copy(state = MacDownload.State.Waiting) else it
    }

    /** Takes it off the list. An unfinished file is deleted, a finished one stays. */
    fun remove(id: Long) = removeAll { it.id == id }

    fun removeFinished() = removeAll { it.state is MacDownload.State.Finished }

    /** The Mac is no longer linked. */
    fun forget(macId: String) = removeAll { it.macId == macId }

    private fun removeAll(isGone: (MacDownload) -> Boolean) = _all.update { all -> all.filterNot(isGone) }

    private fun change(id: Long, change: (MacDownload) -> MacDownload) =
        _all.update { all -> all.map { if (it.id == id) change(it) else it } }

    /** Only while it runs: the user may have paused or removed it. */
    private fun changeRunning(id: Long, change: (MacDownload) -> MacDownload) =
        change(id) { if (it.state == MacDownload.State.Running) change(it) else it }

    /** Loads what is asked for, until cancelled. Call it off the main thread. Only one at a time. */
    suspend fun run(): Unit = coroutineScope {
        // Those of another run in this process are still needed.
        if (parts.isEmpty()) storage.discardLeftovers()
        launch { discardRemoved() }
        while (true) {
            val next = combine(all, answering) { all, macs -> all.firstOrNull { it.state == MacDownload.State.Waiting && it.macId in macs } }
                .filterNotNull().first()
            change(next.id) { if (it.state == MacDownload.State.Waiting) it.copy(state = MacDownload.State.Running) else it }
            try {
                coroutineScope {
                    val loading = launch { load(next) }
                    val watching = launch {
                        all.first { all -> all.none { it.id == next.id && it.state == MacDownload.State.Running } }
                        loading.cancel()
                    }
                    loading.join()
                    watching.cancel()
                }
            } finally {
                // Only if this itself was cancelled.
                changeRunning(next.id) { it.copy(state = MacDownload.State.Waiting, bytesPerSecond = 0) }
                // It may have been removed while its file was being created.
                discardUnused(all.value)
            }
        }
    }

    /** Unfinished files whose download is gone. */
    private suspend fun discardRemoved() = all.distinctUntilChanged { old, new -> old.size == new.size }.collect(::discardUnused)

    private fun discardUnused(all: List<MacDownload>) {
        for (id in parts.keys - all.mapTo(HashSet()) { it.id }) parts.remove(id)?.file?.discard()
    }

    private suspend fun load(download: MacDownload) {
        val id = download.id
        try {
            val part = parts[id] ?: Part(storage.create(download.name)).also { parts[id] = it }
            try {
                attempt(download, part)
            } catch (_: MacFileError.Changed) {
                // From the start, once.
                part.received = 0
                part.version = null
                attempt(download, part)
            }
            val address = part.file.finish(part.received)
            parts.remove(id)
            changeRunning(id) { it.copy(state = MacDownload.State.Finished(address), received = it.size, bytesPerSecond = 0) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: MacFileError) {
            val part = parts[id]
            val isLost = e is MacFileError.Disconnected || e is MacFileError.Offline
            val state = if (isLost && (part?.emptySessions ?: 0) < MAX_EMPTY_SESSIONS) MacDownload.State.Waiting else MacDownload.State.Failed(e.message.orEmpty())
            changeRunning(id) { it.copy(state = state, bytesPerSecond = 0) }
        } catch (_: IOException) {
            changeRunning(id) { it.copy(state = MacDownload.State.Failed(MacFileError.NotSaved().message.orEmpty()), bytesPerSecond = 0) }
        }
    }

    private suspend fun attempt(download: MacDownload, part: Part) {
        val before = part.received
        val receiver = Receiver(download.id, part)
        try {
            fetch(download.macId, download.path, before, receiver)
        } catch (e: MacFileError.Disconnected) {
            part.emptySessions = if (part.received > before) 0 else part.emptySessions + 1
            throw e
        } finally {
            // A late part must not get into the next attempt.
            receiver.close()
        }
    }

    /** For one attempt. */
    private inner class Receiver(private val id: Long, private val part: Part) : FileReceiver {
        private var isClosed = false
        private var shownAt = 0L
        private var shownBytes = 0L
        private var speed = 0.0

        @Synchronized fun close() {
            isClosed = true
            show(isLast = true)
        }

        @Synchronized override fun start(size: Long, modified: Long) {
            if (isClosed) return
            val version = size to modified
            if (part.received > 0 && part.version != version) throw MacFileError.Changed()
            part.version = version
            if (!storage.hasRoom(size - part.received)) throw MacFileError.NoRoom()
            shownAt = nowMillis()
            shownBytes = part.received
            changeRunning(id) { it.copy(size = size, received = part.received) }
        }

        @Synchronized override fun write(content: ByteString) {
            if (isClosed) return
            part.file.write(content, part.received)
            part.received += content.size()
            show(isLast = false)
        }

        /** A few times a second is enough for the eyes. */
        private fun show(isLast: Boolean) {
            val passed = nowMillis() - shownAt
            if (!isLast && passed < SHOW_MILLIS) return
            if (!isLast) {
                val latest = (part.received - shownBytes) * 1000.0 / passed
                speed = if (speed == 0.0) latest else speed * 0.7 + latest * 0.3
                shownAt += passed
                shownBytes = part.received
            }
            change(id) { if (it.isOver) it else it.copy(received = part.received, bytesPerSecond = if (it.state == MacDownload.State.Running) speed.toLong() else 0) }
        }
    }

    private companion object {
        const val SHOW_MILLIS = 250L
        const val MAX_EMPTY_SESSIONS = 2
    }
}
