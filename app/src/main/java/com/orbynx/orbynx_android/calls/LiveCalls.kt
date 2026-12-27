package com.orbynx.orbynx_android.calls

import com.orbynx.protocol.CallAction
import com.orbynx.protocol.CallAudio
import com.orbynx.protocol.CallResult.Failure
import com.orbynx.protocol.PhoneCall
import java.util.UUID
import kotlinx.coroutines.flow.Flow

/** The calls that this phone has now. */
data class LiveCalls(
    /** The oldest first. */
    val calls: List<LiveCall> = emptyList(),
    /** `null` if Orbynx may not change it. */
    val audio: LiveAudio? = null,
)

data class LiveCall(
    val id: String,
    /** `null` if the caller hides it. */
    val number: String?,
    val state: PhoneCall.State,
    /** By the clock that counts since the start of the phone. `null` if it isn't known. */
    val answeredAt: Long?,
    /** What can be done with it now. */
    val actions: List<CallAction>,
    /** The network or the system says who it is. The contacts know better. */
    val name: String? = null,
)

data class LiveAudio(val isMuted: Boolean, val devices: List<CallDevice>, /** Its id. */ val device: String?)

/** Something with a microphone and a speaker. */
data class CallDevice(val id: String, val name: String, val kind: CallAudio.Kind)

/** How to see and handle calls. Android has two ways: [SystemCalls] and [PhoneCallService]. */
interface CallController {
    /** Starts with the current ones, and never fails. */
    val live: Flow<LiveCalls>

    // Each returns why it did not work.
    suspend fun control(call: String, action: CallAction): Failure?
    suspend fun mute(isMuted: Boolean): Failure?
    suspend fun use(device: String): Failure?
}

/**
 * Finds out which calls there are, from the little that Android tells every app:
 * whether the phone rings, is in use, or neither.
 */
internal class CallTracker(private val now: () -> Long, private val newId: () -> String = { UUID.randomUUID().toString() }) {
    private data class Entry(val id: String, val number: String?, val answeredAt: Long? = null)

    private var ongoing: Entry? = null
    private var ringing: Entry? = null

    /** A Mac answers a second call. Otherwise it looks the same as if the caller gave up. */
    private var isAnswering = false

    @Synchronized fun rings(number: String?) {
        val entry = ringing ?: Entry(newId(), null)
        ringing = entry.copy(number = number ?: entry.number)
    }

    /** Someone is in a call, or calls somebody. */
    @Synchronized fun isInUse(number: String?) {
        val (caller, current) = ringing to ongoing
        ongoing = when {
            caller != null && (current == null || isAnswering) -> caller.copy(number = caller.number ?: number, answeredAt = now())
            current != null -> if (caller == null) current.copy(number = current.number ?: number) else current
            // Android doesn't say when the other side answers.
            else -> Entry(newId(), number)
        }
        ringing = null
        isAnswering = false
    }

    @Synchronized fun isIdle() {
        ongoing = null
        ringing = null
        isAnswering = false
    }

    @Synchronized fun answering() {
        isAnswering = true
    }

    val calls: List<LiveCall>
        @Synchronized get() = listOfNotNull(
            ongoing?.let { LiveCall(it.id, it.number, PhoneCall.State.STATE_ACTIVE, it.answeredAt, listOf(CallAction.CALL_ACTION_END)) },
            ringing?.let {
                // Android can only end "the call", which would be the other one.
                val actions = listOf(CallAction.CALL_ACTION_ANSWER) + if (ongoing == null) listOf(CallAction.CALL_ACTION_DECLINE) else emptyList()
                LiveCall(it.id, it.number, PhoneCall.State.STATE_RINGING, null, actions)
            },
        )
}
