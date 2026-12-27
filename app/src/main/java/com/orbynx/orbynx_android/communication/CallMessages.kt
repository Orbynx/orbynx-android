package com.orbynx.orbynx_android.communication

import com.orbynx.protocol.CallRecord
import com.orbynx.protocol.CallResult
import com.orbynx.protocol.CallState
import com.orbynx.protocol.ChangeCallAudio
import com.orbynx.protocol.ControlCall
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PlaceCall
import com.orbynx.protocol.callList
import com.orbynx.protocol.callResult
import com.orbynx.protocol.peerMessage

object CallLimits {
    /** For names and numbers, in Unicode code points. */
    const val MAX_NAME = 100
    const val MAX_QUERY = 100

    /** At once. */
    const val MAX_CALLS = 8
    const val MAX_DEVICES = 16

    /** How many commands for calls a Mac may have open at once. */
    const val MAX_OPEN = 16
}

val PlaceCall.isValid: Boolean get() = isPhoneNumber(to)

/** An action that this version doesn't know is valid, but fails. */
val ControlCall.isValid: Boolean get() = call.isId

val ChangeCallAudio.isValid: Boolean get() = (hasMuted() || hasDevice()) && (!hasDevice() || device.isId)

private val String.isId get() = encodeToByteArray().size in 1..64

/** The answer to a request for the history. */
fun callsMessage(request: Int, page: Page<CallRecord>): PeerMessage = peerMessage {
    calls = callList {
        id = request
        items += page.items
        page.next?.let { next = it }
        total = page.total
    }
}

/** @param why `null` if it worked. */
fun callResult(request: Int, why: CallResult.Failure?): CallResult = callResult {
    this.request = request
    why?.let { failure = it }
}

fun callStateMessage(state: CallState): PeerMessage = peerMessage { callState = state }
