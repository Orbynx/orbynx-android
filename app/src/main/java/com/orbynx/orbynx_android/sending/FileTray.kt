package com.orbynx.orbynx_android.sending

import com.orbynx.orbynx_android.communication.fileOffer
import com.orbynx.orbynx_android.devices.session.MacFileError
import com.orbynx.orbynx_android.devices.session.OfferedFiles
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.files.mac.Pace
import com.orbynx.protocol.OfferEnded
import com.orbynx.protocol.OfferEnded.Reason
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Opens a file that another app shares. */
fun interface FileOpener {
    /**
     * Blocking, and slow if the file has to come from a cloud first.
     *
     * @return `null` if it can't be read.
     */
    fun open(address: String): TrayFile?
}

/** A linked Mac that could get the files. */
data class Receiver(val id: String, val name: String, val readiness: Readiness) {
    enum class Readiness {
        Ready,
        Offline,
        /** Its app doesn't know this yet. */
        Outdated,
    }

    val isReady: Boolean get() = readiness == Readiness.Ready
}

/** Files that are on their way to a Mac together. */
data class Sending(
    /** Also the id of the offer. */
    val id: Long,
    val macId: String,
    /** The name of the Mac. */
    val mac: String,
    /** The name of the first file. */
    val title: String,
    val count: Int,
    val size: Long,
    val sent: Long = 0,
    /** 0 until it is known. */
    val bytesPerSecond: Long = 0,
    val state: State = State.Waiting,
) {
    sealed interface State {
        /** For the Mac, or for the files before these. */
        data object Waiting : State
        data object Running : State
        /** @param skipped how many files couldn't be read. */
        data class Finished(val skipped: Int) : State
        data class Failed(val message: String) : State
    }

    val isOver: Boolean get() = state is State.Finished || state is State.Failed
    /** 0 to 1. */
    val progress: Float get() = if (state is State.Finished) 1f else if (size <= 0) 0f else (sent.toFloat() / size).coerceIn(0f, 1f)
}

/**
 * Where the user collects files for a Mac, and what is on its way. The panel at
 * the edge of the screen and the Share sheet show it, and it goes on without
 * them. Everything is kept in memory only, because the names are private.
 *
 * - The Mac collects the files, so after a lost connection it goes on where it was.
 * - One sending at a time for each Mac. Different Macs don't wait for each other.
 */
class FileTray(
    private val opener: FileOpener,
    macs: Flow<List<TrustedMac>>,
    /** The ids of the Macs with an open session. */
    connected: Flow<Set<String>>,
    /** The ids of the Macs that can take files now. */
    private val takingFiles: Flow<Set<String>>,
    /** Returns how it ended. Throws a [MacFileError] if the connection ended before that. */
    private val offer: suspend (macId: String, OfferedFiles) -> OfferEnded,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val _files = MutableStateFlow<List<TrayFile>>(emptyList())
    /** What the user collected, in the order it came. */
    val files: StateFlow<List<TrayFile>> = _files.asStateFlow()

    private val _opening = MutableStateFlow(0)
    /** How many files are still being opened. */
    val opening: StateFlow<Int> = _opening.asStateFlow()

    private val _leftOut = MutableStateFlow(0)
    /** How many of the last files couldn't be added. */
    val leftOut: StateFlow<Int> = _leftOut.asStateFlow()

    private val _sendings = MutableStateFlow<List<Sending>>(emptyList())
    /** The oldest first. Those that are over stay until the user has seen them. */
    val sendings: StateFlow<List<Sending>> = _sendings.asStateFlow()

    /** The linked Macs. */
    val receivers: Flow<List<Receiver>> = combine(macs, connected, takingFiles) { macs, connected, taking ->
        macs.map {
            val readiness = when (it.id) {
                in taking -> Receiver.Readiness.Ready
                in connected -> Receiver.Readiness.Outdated
                else -> Receiver.Readiness.Offline
            }
            Receiver(it.id, it.name, readiness)
        }
    }.distinctUntilChanged()

    private val picked = MutableStateFlow<String?>(null)
    /** Who gets the files: what the user picked, otherwise the first that is ready. */
    val receiver: Flow<Receiver?> = combine(receivers, picked) { all, picked ->
        all.find { it.id == picked } ?: all.find { it.isReady } ?: all.firstOrNull()
    }.distinctUntilChanged()

    /** Of the sendings that aren't finished. */
    private val outgoing = ConcurrentHashMap<Long, OutgoingFiles>()

    // Files

    /** Adds files, but none twice. Blocking: call it off the main thread, while Orbynx may still open them. */
    suspend fun add(addresses: List<String>) {
        val new = addresses.distinct()
        _leftOut.value = 0
        _opening.update { it + new.size }
        var waiting = new.size
        try {
            for (address in new) {
                currentCoroutineContext().ensureActive()
                if (files.value.none { it.address == address }) put(if (files.value.size < MAX_FILES) opener.open(address) else null)
                _opening.update { it - 1 }
                waiting -= 1
            }
        } finally {
            _opening.update { it - waiting }
        }
    }

    private fun put(file: TrayFile?) {
        if (file == null) return _leftOut.update { it + 1 }
        val before = _files.getAndUpdate { all -> if (all.any { it.address == file.address }) all else all + file }
        // Added twice at the same moment.
        if (before.any { it.address == file.address }) file.close()
    }

    fun remove(file: TrayFile) {
        if (file in _files.getAndUpdate { it - file }) file.close()
    }

    fun clear() {
        _leftOut.value = 0
        _files.getAndUpdate { emptyList() }.forEach { it.close() }
    }

    fun pick(macId: String) {
        picked.value = macId
    }

    // Sending

    /** Sends everything in the tray, which is empty then for the next files. */
    fun send(to: Receiver) {
        val files = _files.getAndUpdate { emptyList() }
        _leftOut.value = 0
        if (files.isNotEmpty()) start(files, to.id, to.name)
    }

    /** Sends the same files again, as a new offer. */
    fun retry(id: Long) {
        val old = sendings.value.find { it.id == id && it.state is Sending.State.Failed } ?: return
        val files = outgoing.remove(id)?.files ?: return
        _sendings.update { all -> all.filterNot { it.id == id } }
        start(files, old.macId, old.mac)
    }

    private fun start(files: List<TrayFile>, macId: String, mac: String) {
        val id = Random.nextLong(1, Long.MAX_VALUE)
        val pace = Pace(nowMillis)
        lateinit var own: OutgoingFiles
        own = OutgoingFiles(files) {
            if (pace.moved(own.sent)) change(id) { it.copy(sent = own.sent, size = own.total, bytesPerSecond = pace.bytesPerSecond) }
        }
        outgoing[id] = own
        _sendings.update { it + Sending(id, macId, mac, uniqueNames(listOf(files[0].name)).single(), files.size, own.total) }
    }

    /** Stops it if it isn't over, and takes it off the list. The Mac keeps the files that are complete. */
    fun dismiss(id: Long) {
        // First: this cancels the offer.
        _sendings.update { all -> all.filterNot { it.id == id } }
        outgoing.remove(id)?.close()
    }

    /** The user has seen what became of them. */
    fun removeFinished() = _sendings.update { all -> all.filterNot { it.state is Sending.State.Finished } }

    /** The Mac is no longer linked. */
    fun forget(macId: String) = sendings.value.filter { it.macId == macId }.forEach { dismiss(it.id) }

    private fun change(id: Long, change: (Sending) -> Sending) =
        _sendings.update { all -> all.map { if (it.id == id && !it.isOver) change(it) else it } }

    /** Sends what the user picked, until cancelled. Then it goes on with the next run. */
    suspend fun run(): Unit = coroutineScope {
        val jobs = HashMap<Long, Job>()
        sendings
            // The first of each Mac.
            .map { all -> all.filterNot { it.isOver }.distinctBy { it.macId }.map { it.id to it.macId } }
            .distinctUntilChanged()
            .collect { turns ->
                (jobs.keys - turns.mapTo(HashSet()) { it.first }).forEach { jobs.remove(it)?.cancel() }
                for ((id, macId) in turns) jobs.getOrPut(id) { launch { transfer(id, macId) } }
            }
    }

    private suspend fun transfer(id: Long, macId: String) {
        val files = outgoing[id] ?: return
        val sending = sendings.value.find { it.id == id } ?: return
        val offered = OfferedFiles(fileOffer(id, sending.count, files.total, sending.title), files::read)
        var idleSessions = 0
        try {
            while (true) {
                takingFiles.first { macId in it }
                val before = files.sent
                change(id) { it.copy(state = Sending.State.Running) }
                val state = try {
                    stateAfter(offer(macId, offered), sending)
                } catch (_: MacFileError) {
                    // The connection ended. A Mac that ends it each time would never stop otherwise.
                    idleSessions = if (files.sent > before) 0 else idleSessions + 1
                    if (idleSessions < MAX_IDLE_SESSIONS) null else Sending.State.Failed("The connection to ${sending.mac} was lost.")
                }
                change(id) { it.copy(sent = files.sent, size = files.total, bytesPerSecond = 0, state = state ?: Sending.State.Waiting) }
                if (state != null) {
                    // Only a failed one can be sent again.
                    if (state is Sending.State.Finished) outgoing.remove(id)?.close()
                    return
                }
                // The session that ended can still be listed.
                delay(RETRY_MILLIS)
            }
        } finally {
            // The service ends. The next one goes on.
            change(id) { if (it.state == Sending.State.Running) it.copy(state = Sending.State.Waiting, bytesPerSecond = 0) else it }
        }
    }

    private fun stateAfter(end: OfferEnded, sending: Sending): Sending.State = when (end.reason) {
        Reason.REASON_COMPLETE ->
            // The Mac can say any number.
            if (end.skipped >= sending.count) Sending.State.Failed(if (sending.count == 1) "The file couldn't be read." else "The files couldn't be read.")
            else Sending.State.Finished(end.skipped)
        Reason.REASON_DECLINED -> Sending.State.Failed("Declined on ${sending.mac}.")
        Reason.REASON_STOPPED -> Sending.State.Failed("Stopped on ${sending.mac}.")
        Reason.REASON_NO_SPACE -> Sending.State.Failed("${sending.mac} has no space left.")
        else -> Sending.State.Failed("${sending.mac} couldn't save it.")
    }

    companion object {
        /** Each one is open, and a process can't have any number of them. */
        const val MAX_FILES = 1_000
        private const val MAX_IDLE_SESSIONS = 3
        private const val RETRY_MILLIS = 500L
    }
}
