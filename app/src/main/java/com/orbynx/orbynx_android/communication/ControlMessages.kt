package com.orbynx.orbynx_android.communication

import com.orbynx.protocol.ControlState
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.TouchScreen
import com.orbynx.protocol.TypeText
import com.orbynx.protocol.controlState
import com.orbynx.protocol.peerMessage

object ControlLimits {
    /** Of the text in one message, in UTF-16 units. */
    const val MAX_TEXT = 1_000

    /** How much of what a Mac's user does may wait here. The phone carries it out much faster than anyone can do it. */
    const val MAX_WAITING = 1_024
}

val TouchScreen.isValid: Boolean
    get() = phase in PHASES && width in MirrorLimits.PIXELS && height in MirrorLimits.PIXELS && x in 0..<width && y in 0..<height && time >= 0

private val PHASES = setOf(TouchScreen.Phase.PHASE_DOWN, TouchScreen.Phase.PHASE_MOVE, TouchScreen.Phase.PHASE_UP)

val TypeText.isValid: Boolean
    get() = text.length in 1..ControlLimits.MAX_TEXT && text.none { it.isISOControl() && it != '\n' && it != '\t' }

/** Whether this phone's user allows it. See [ControlState]. */
fun controlStateMessage(access: Boolean): PeerMessage = peerMessage { controlState = controlState { this.access = access } }
