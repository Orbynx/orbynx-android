package com.orbynx.orbynx_android.devices.session

import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What one Mac asked for and has not got yet, in the lines of all features. */
internal class SessionQueues(lines: List<RequestLine>) {
    private val queues = lines.map {
        when (it) {
            is AnswerLine -> AnswerQueue(it)
            is StreamLine -> StreamQueue(it)
        }
    }
    private val byType: Map<ContentCase, RequestQueue> =
        lines.zip(queues).flatMap { (line, queue) -> line.types.map { it to queue } }.toMap()

    /** Whether a feature takes such messages. */
    fun takes(type: ContentCase) = type in byType

    /** Never waits. Returns `false` if the Mac doesn't follow the contract. */
    fun add(message: PeerMessage): Boolean = byType[message.contentCase]?.add(message) ?: false

    /** Answers everything until cancelled. Each line waits only for itself. */
    suspend fun answer(send: suspend (PeerMessage) -> Unit): Unit = coroutineScope {
        for (queue in queues) launch { queue.answer(send) }
    }
}

private sealed interface RequestQueue {
    fun add(message: PeerMessage): Boolean
    suspend fun answer(send: suspend (PeerMessage) -> Unit)
}

private class AnswerQueue(private val line: AnswerLine) : RequestQueue {
    /** `null` if there may be any number, because the oldest disappear. */
    private val maxOpen = (line.whenFull as? WhenFull.EndSession)?.maxOpen

    private val requests: Channel<PeerMessage> = when (val full = line.whenFull) {
        is WhenFull.DropOldest -> Channel(full.capacity, BufferOverflow.DROP_OLDEST)
        is WhenFull.EndSession -> Channel(Channel.UNLIMITED)
    }

    /** Those without an answer yet. Only counted if there is a limit. */
    private val open = AtomicInteger()

    override fun add(message: PeerMessage): Boolean {
        if (!line.isValid(message)) return false
        if (maxOpen != null && open.incrementAndGet() > maxOpen) return false
        requests.trySend(message)
        return true
    }

    override suspend fun answer(send: suspend (PeerMessage) -> Unit): Unit = coroutineScope {
        repeat(line.workers) {
            launch {
                for (request in requests) {
                    val answer = line.answer(request)
                    // Before the answer, because the Mac may ask for the next one at once.
                    if (maxOpen != null) open.decrementAndGet()
                    if (answer != null) send(answer)
                }
            }
        }
    }
}

private class StreamQueue(private val line: StreamLine) : RequestQueue {
    /** In the Mac's order. The first is being answered, and the first urgent one. One that the Mac cancels disappears. */
    private val open = MutableStateFlow<List<PeerMessage>>(emptyList())

    override fun add(message: PeerMessage): Boolean {
        val id = line.id(message)
        if (message.contentCase == line.cancel) {
            open.update { all -> all.filter { line.id(it) != id } }
            return true
        }
        val now = open.value
        if (now.size >= line.maxOpen || now.any { line.id(it) == id }) return false
        open.update { it + message }
        return true
    }

    override suspend fun answer(send: suspend (PeerMessage) -> Unit): Unit = coroutineScope {
        for (isUrgent in listOf(true, false)) {
            launch {
                while (true) {
                    val request = open.mapNotNull { all -> all.find { line.isUrgent(it) == isUrgent } }.first()
                    // Stops between two messages, never during one: that would close the channel.
                    line.answer(request).takeWhile { request in open.value }.collect { send(it) }
                    open.update { it - request }
                }
            }
        }
    }
}
