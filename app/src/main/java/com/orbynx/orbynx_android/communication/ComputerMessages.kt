package com.orbynx.orbynx_android.communication

import com.orbynx.protocol.ComputerState
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.peerMessage
import com.orbynx.protocol.watchComputer

/** The limits of what a Mac says about itself. */
object ComputerLimits {
    /** Of the names of the processor and the product, in characters. */
    const val MAX_TEXT_LENGTH = 100
}

/** Asks a Mac for its state. [isLive] while someone looks at it here: then it also sends what changes all the time. */
fun watchComputerMessage(isLive: Boolean): PeerMessage = peerMessage { watchComputer = watchComputer { live = isLive } }

/** The Mac is trusted, but its messages are still input from the network. */
val ComputerState.isValid: Boolean
    get() = (!hasBattery() || battery.level in 0..100) &&
        storageSize >= 0 && storageFree in 0..storageSize &&
        memorySize >= 0 && memoryUsed in 0..memorySize &&
        processorLoad in 0..100 && uptime >= 0 &&
        listOf(processor, product).all { text ->
            text.codePointCount(0, text.length) <= ComputerLimits.MAX_TEXT_LENGTH && text.none { it.isISOControl() }
        }
