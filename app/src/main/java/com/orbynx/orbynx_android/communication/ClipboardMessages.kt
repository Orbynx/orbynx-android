package com.orbynx.orbynx_android.communication

import com.orbynx.protocol.ClipboardText
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.clipboardState
import com.orbynx.protocol.clipboardText
import com.orbynx.protocol.peerMessage

object ClipboardLimits {
    /** Of a text, in UTF-8. The rest of the message fits in the frame too. */
    const val MAX_BYTES = 65_000
}

/** Whether this phone's user allows it. */
fun clipboardStateMessage(access: Boolean): PeerMessage = peerMessage { clipboardState = clipboardState { this.access = access } }

/**
 * A text that was copied. One that is too long is only mentioned. See [ClipboardText].
 *
 * @param text not blank.
 * @param seconds how long ago it was copied.
 */
fun clipboardTextMessage(id: Long, text: String, seconds: Long): PeerMessage = peerMessage {
    clipboardText = clipboardText {
        this.id = id
        this.seconds = seconds.coerceAtLeast(0)
        // One character has at least one byte, so a huge text isn't encoded only to measure it.
        if (text.length <= ClipboardLimits.MAX_BYTES && text.toByteArray().size <= ClipboardLimits.MAX_BYTES) this.text = text else tooLong = true
    }
}
