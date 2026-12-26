package com.orbynx.orbynx_android.devices.session

import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import com.orbynx.protocol.Subscribe
import kotlinx.coroutines.flow.Flow

/**
 * What connected Macs can use on this phone, such as its files. A feature only
 * says what it offers: [MacSessions] checks, queues and answers what Macs ask.
 */
interface MacFeature {
    /** What Macs can subscribe to. Each flow starts with the current value and never fails, because that would end the session. */
    val publishers: Map<Subscribe.Topic, Flow<PeerMessage>> get() = emptyMap()

    /** What Macs can ask for. */
    val lines: List<RequestLine> get() = emptyList()
}

/** Requests that wait for each other, but for nothing else. Every session has its own. */
sealed interface RequestLine {
    val types: Set<ContentCase>
}

/** One answer for each request. */
class AnswerLine(
    override val types: Set<ContentCase>,
    val whenFull: WhenFull,
    /** How many are answered at a time. */
    val workers: Int = 1,
    /** Whether a request follows the contract. If not, the session ends. */
    val isValid: (PeerMessage) -> Boolean = { true },
    /** Never fails. `null` if this request has no answer. */
    val answer: suspend (PeerMessage) -> PeerMessage?,
) : RequestLine

/** An answer of many messages, which the Mac can cancel. One after the other, and the urgent ones apart from the others. */
class StreamLine(
    val request: ContentCase,
    /** Ends the request with the same [id], without an answer. */
    val cancel: ContentCase,
    /** One more ends the session, and so does an [id] that is open already. */
    val maxOpen: Int,
    /** Of a [request] or a [cancel]. */
    val id: (PeerMessage) -> Int,
    val isUrgent: (PeerMessage) -> Boolean,
    /** The whole answer. Never fails. */
    val answer: (PeerMessage) -> Flow<PeerMessage>,
) : RequestLine {
    override val types = setOf(request, cancel)
}

/** What happens to more requests than a line has room for. */
sealed interface WhenFull {
    /** The newest matter most: the Mac's user has moved on from the others. */
    data class DropOldest(val capacity: Int = 8) : WhenFull

    /** None may get lost. A Mac that has more than [maxOpen] without an answer doesn't follow the contract. */
    data class EndSession(val maxOpen: Int) : WhenFull
}
