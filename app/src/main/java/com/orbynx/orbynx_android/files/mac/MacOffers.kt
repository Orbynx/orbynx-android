package com.orbynx.orbynx_android.files.mac

import com.google.protobuf.ByteString
import com.orbynx.orbynx_android.communication.displayName
import com.orbynx.orbynx_android.communication.offerEnd
import com.orbynx.orbynx_android.devices.session.FileReceiver
import com.orbynx.orbynx_android.devices.session.MacFileError
import com.orbynx.orbynx_android.devices.session.MacOffer
import com.orbynx.protocol.FileStart
import com.orbynx.protocol.OfferEnded
import com.orbynx.protocol.OfferEnded.Reason
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Files that a Mac sends to this phone together. */
data class IncomingFiles(
    /** The Mac's id for them. */
    val id: Long,
    val macId: String,
    /** The name of the Mac. */
    val mac: String,
    /** Such as the name of the first file. Safe to show. */
    val title: String,
    val count: Int,
    val size: Long,
    val received: Long = 0,
    /** 0 until it is known. */
    val bytesPerSecond: Long = 0,
    /** How many files are here. */
    val saved: Int = 0,
    val state: State = State.Asking,
) {
    sealed interface State {
        /** This phone's user decides whether they want them. */
        data object Asking : State
        data object Running : State
        /** For the Mac to come back. */
        data object Waiting : State
        data class Failed(val message: String) : State

        /**
         * @param skipped how many files the Mac couldn't read.
         * @param address of the only file, as [DownloadFile.finish] gave it. `null` for several.
         */
        data class Finished(val skipped: Int, val address: String?) : State
    }

    val isOver: Boolean get() = state is State.Finished || state is State.Failed
    /** 0 to 1. */
    val progress: Float get() = if (size <= 0) 0f else (received.toFloat() / size).coerceIn(0f, 1f)
}

/**
 * Takes the files that linked Macs send, also while the app is closed. The Mac
 * offers them, and this phone loads one after the other. The list is kept in
 * memory only, because the names are private.
 *
 * - A linked Mac is trusted, so its files are taken without a question. If the
 *   phone's user wants to be asked, nothing is loaded before they said yes.
 * - After a lost connection, the Mac makes the same offer again. It then goes
 *   on where it stopped, without another question.
 * - Files that are complete stay, whatever happens to the others.
 */
class MacOffers(
    private val storage: DownloadStorage,
    private val saved: Saved,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** Where the choice is kept. */
    interface Saved {
        var asksFirst: Boolean
    }

    /** How far one offer is, for the next attempt. */
    private class Work {
        /** One attempt at a time: an old session can end after a new one began. */
        val lock = Mutex()
        @Volatile var isAccepted = false
        /** The number of the file that comes next. */
        var next = 1
        var skipped = 0
        /** Of the files that are here. */
        var bytes = 0L
        /** Of the last file that is here. */
        var address: String? = null
        /** The unfinished file. */
        @Volatile var part: Part? = null
        val received: Long get() = bytes + (part?.received ?: 0)
    }

    private class Part(val file: DownloadFile, val version: Pair<Long, Long>) {
        @Volatile var received = 0L
    }

    private val _all = MutableStateFlow<List<IncomingFiles>>(emptyList())
    /** In the order they came. */
    val all: StateFlow<List<IncomingFiles>> = _all.asStateFlow()

    /** Whether something is being loaded now. */
    val isRunning: Flow<Boolean> = all.map { all -> all.any { it.state == IncomingFiles.State.Running } }.distinctUntilChanged()

    private val _asksFirst = MutableStateFlow(saved.asksFirst)
    /** The choice of the phone's user. */
    val asksFirst: StateFlow<Boolean> = _asksFirst.asStateFlow()

    private val works = ConcurrentHashMap<Long, Work>()
    /** How the last offer of each Mac ended, in case the answer got lost. */
    private val ends = ConcurrentHashMap<String, OfferEnded>()
    /** Those whose Mac is here and waits for the answer. */
    private val live = MutableStateFlow<Set<Long>>(emptySet())

    fun askFirst(on: Boolean) {
        saved.asksFirst = on
        _asksFirst.value = on
    }

    fun accept(id: Long) {
        if (all.value.none { it.id == id && it.state == IncomingFiles.State.Asking }) return
        works[id]?.isAccepted = true
        change(id) { if (it.state == IncomingFiles.State.Asking) it.copy(state = IncomingFiles.State.Waiting) else it }
    }

    /** Declines or stops it if it isn't over, and takes it off the list. Files that are complete stay. */
    fun remove(id: Long) {
        val files = all.value.find { it.id == id } ?: return
        if (!files.isOver) {
            val isAccepted = works[id]?.isAccepted == true
            ends[files.macId] = offerEnd(id, if (isAccepted) Reason.REASON_STOPPED else Reason.REASON_DECLINED)
        }
        _all.update { all -> all.filterNot { it.id == id } }
    }

    fun removeFinished() = _all.update { all -> all.filterNot { it.state is IncomingFiles.State.Finished } }

    /** The Mac is no longer linked. */
    fun forget(macId: String) {
        ends.remove(macId)
        _all.update { all -> all.filterNot { it.macId == macId } }
    }

    private fun change(id: Long, change: (IncomingFiles) -> IncomingFiles) =
        _all.update { all -> all.map { if (it.id == id && !it.isOver) change(it) else it } }

    /**
     * Forgets what no Mac will send any more, until cancelled. Call it off the
     * main thread.
     *
     * @param connected the ids of the Macs with an open session.
     */
    suspend fun run(connected: Flow<Set<String>>): Unit = coroutineScope {
        launch { all.map { all -> all.mapTo(HashSet()) { it.id } }.distinctUntilChanged().collect { discardUnused() } }
        // A Mac that still has them offers them again as soon as it is back. One whose app was closed doesn't.
        combine(all, live, connected) { all, live, macs ->
            all.filter { !it.isOver && it.id !in live && (it.state == IncomingFiles.State.Asking || it.macId in macs) }.mapTo(HashSet()) { it.id }
        }.distinctUntilChanged().collectLatest { lost ->
            if (lost.isEmpty()) return@collectLatest
            delay(PATIENCE_MILLIS)
            lost.forEach(::withdrawn)
        }
    }

    /**
     * Loads the files, after asking the user if they want that. Call it off the main thread. If it is
     * cancelled, it goes on when the same offer comes again.
     *
     * @return what to tell the Mac.
     */
    suspend fun receive(offer: MacOffer): OfferEnded {
        val id = offer.offer.id
        endOf(offer)?.let { return it }
        // A Mac has one offer at a time.
        all.value.filter { it.macId == offer.macId && it.id != id && !it.isOver }.forEach { withdrawn(it.id) }
        val work = begin(offer)
        return work.lock.withLock {
            // It can have ended in the session before, while this one waited.
            endOf(offer)?.let { return@withLock it }
            live.update { it + id }
            try {
                val collected = collectUnlessRemoved(offer, work)
                // What the user decided meanwhile counts more.
                val end = endOf(offer) ?: collected.also { ends[offer.macId] = it }
                change(id) { it.copy(state = end.state(work, it.count), received = if (end.reason == Reason.REASON_COMPLETE) it.size else it.received, bytesPerSecond = 0) }
                end
            } finally {
                live.update { it - id }
                if (offer.isWithdrawn) withdrawn(id)
                // The connection was lost.
                change(id) { if (it.state == IncomingFiles.State.Running) it.copy(state = IncomingFiles.State.Waiting, bytesPerSecond = 0) else it }
                discardUnused()
                // One that began while the others were discarded.
                if (works[id] !== work) discardPart(work)
            }
        }
    }

    /** How this phone answered it already. */
    private fun endOf(offer: MacOffer): OfferEnded? = ends[offer.macId]?.takeIf { it.id == offer.offer.id }

    /** Finds what is here of this offer already, or puts it on the list. */
    private fun begin(offer: MacOffer): Work = synchronized(works) {
        val id = offer.offer.id
        // This phone gave up on it, so it starts over. One with an answer stays as it is.
        if (endOf(offer) == null) _all.update { all -> all.filterNot { it.id == id && it.isOver } }
        if (all.value.none { it.id == id }) works.remove(id)?.part?.file?.discard()
        val work = works.getOrPut(id) { Work() }
        if (all.value.none { it.id == id }) {
            work.isAccepted = !asksFirst.value
            val state = if (work.isAccepted) IncomingFiles.State.Waiting else IncomingFiles.State.Asking
            _all.update { it + IncomingFiles(id, offer.macId, offer.mac, displayName(offer.offer.title), offer.offer.files, offer.offer.size, state = state) }
        }
        work
    }

    private fun OfferEnded.state(work: Work, count: Int): IncomingFiles.State = when (reason) {
        Reason.REASON_COMPLETE ->
            if (skipped == count) IncomingFiles.State.Failed(MacFileError.Unreadable().message.orEmpty())
            else IncomingFiles.State.Finished(skipped, work.address.takeIf { count == 1 })
        Reason.REASON_NO_SPACE -> IncomingFiles.State.Failed(MacFileError.NoRoom().message.orEmpty())
        else -> IncomingFiles.State.Failed(MacFileError.NotSaved().message.orEmpty())
    }

    /** The Mac's user took it back, or closed Orbynx there. Nobody has to know about a question without an answer. */
    private fun withdrawn(id: Long) {
        if (works[id]?.isAccepted == true) change(id) { it.copy(state = IncomingFiles.State.Failed("Stopped on your Mac."), bytesPerSecond = 0) }
        else _all.update { all -> all.filterNot { it.id == id && !it.isOver } }
    }

    /** Unfinished files of an offer that is over or gone. */
    private fun discardUnused() = synchronized(works) {
        val open = all.value.filter { !it.isOver }.mapTo(HashSet()) { it.id }
        for ((id, work) in works) if (id !in open && works.remove(id, work)) work.part?.file?.discard()
    }

    private suspend fun collectUnlessRemoved(offer: MacOffer, work: Work): OfferEnded = coroutineScope {
        val id = offer.offer.id
        val collecting = async { collect(offer, work) }
        val removing = async {
            all.first { all -> all.none { it.id == id } }
            endOf(offer) ?: offerEnd(id, Reason.REASON_STOPPED)
        }
        select {
            // First: what the user wants counts more.
            removing.onAwait { it }
            collecting.onAwait { it }
        }.also { coroutineContext.cancelChildren() }
    }

    private suspend fun collect(offer: MacOffer, work: Work): OfferEnded {
        val id = offer.offer.id
        // One that was declined is off the list, and [collectUnlessRemoved] ends this.
        all.first { all -> all.any { it.id == id && it.state != IncomingFiles.State.Asking } }
        if (!storage.hasRoom(offer.offer.size - work.received)) return offerEnd(id, Reason.REASON_NO_SPACE)
        change(id) { it.copy(state = IncomingFiles.State.Running) }
        val pace = Pace(nowMillis).apply { start(work.received) }
        while (work.next <= offer.offer.files) {
            try {
                val part = load(offer, work, pace)
                work.address = part.file.finish(part.received)
                work.bytes += part.received
                work.part = null
                work.next += 1
                change(id) { it.copy(saved = it.saved + 1) }
            } catch (e: MacFileError) {
                when (e) {
                    // The next session goes on here.
                    is MacFileError.Offline, is MacFileError.Disconnected -> awaitCancellation()
                    is MacFileError.NoRoom -> return offerEnd(id, Reason.REASON_NO_SPACE)
                    is MacFileError.NotSaved -> return offerEnd(id, Reason.REASON_FAILED)
                    // The Mac can't read this one. The others can still come.
                    else -> {
                        discardPart(work)
                        work.skipped += 1
                        work.next += 1
                    }
                }
            } catch (_: IOException) {
                return offerEnd(id, Reason.REASON_FAILED)
            }
        }
        return offerEnd(id, Reason.REASON_COMPLETE, work.skipped)
    }

    private suspend fun load(offer: MacOffer, work: Work, pace: Pace): Part {
        for (attempt in 1..MAX_ATTEMPTS) {
            val receiver = Receiver(offer.offer.id, work, pace)
            try {
                offer.load(work.next, work.part?.received ?: 0, receiver)
                return checkNotNull(work.part)
            } catch (e: MacFileError.Changed) {
                // From the start.
                receiver.close()
                discardPart(work)
                if (attempt == MAX_ATTEMPTS) throw e
            } finally {
                // A late part must not get into the next attempt.
                receiver.close()
            }
        }
        throw MacFileError.Changed()
    }

    private fun discardPart(work: Work) {
        work.part?.file?.discard()
        work.part = null
    }

    /** For one attempt at one file. */
    private inner class Receiver(private val id: Long, private val work: Work, private val pace: Pace) : FileReceiver {
        private var isClosed = false

        @Synchronized fun close() {
            isClosed = true
        }

        @Synchronized override fun start(file: FileStart) {
            if (isClosed) return
            val version = file.size to file.modified
            val part = work.part
            if (part != null && part.version != version) throw MacFileError.Changed()
            if (!storage.hasRoom(file.size - (part?.received ?: 0))) throw MacFileError.NoRoom()
            if (part == null) {
                val names = file.path.split('/').filter { it.isNotEmpty() }.map(::displayName)
                work.part = Part(storage.create(names.lastOrNull().orEmpty(), names.dropLast(1)), version)
            }
        }

        @Synchronized override fun write(content: ByteString) {
            val part = work.part
            if (isClosed || part == null) return
            part.file.write(content, part.received)
            part.received += content.size()
            if (pace.moved(work.received)) change(id) { it.copy(received = work.received, bytesPerSecond = pace.bytesPerSecond) }
        }
    }

    private companion object {
        /** For a file that changes while it is sent. */
        const val MAX_ATTEMPTS = 2
        /** How long a Mac has to offer the files again. */
        const val PATIENCE_MILLIS = 30_000L
    }
}
