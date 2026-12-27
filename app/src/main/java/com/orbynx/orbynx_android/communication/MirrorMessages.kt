package com.orbynx.orbynx_android.communication

import com.google.protobuf.ByteString
import com.orbynx.protocol.MirrorEnded
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.mirrorEnded
import com.orbynx.protocol.mirrorFrame
import com.orbynx.protocol.peerMessage

object MirrorLimits {
    /** The most bytes of a frame in one message. Less than [MAX_CONTENT_BYTES], because the message has more fields. */
    const val MAX_PART_BYTES = 65_000

    /** The most bytes of a whole frame. The Mac ends the session for more. */
    const val MAX_FRAME_BYTES = 8_000_000

    /** The longer and shorter side of the video, in pixels. */
    val PIXELS = 16..8_192
    const val MAX_CUTOUTS = 4
}

/** The messages for one frame of the screen: more than one if it is large. */
fun mirrorFrameMessages(request: Int, frame: Int, isKey: Boolean, content: ByteArray): List<PeerMessage> =
    (content.indices step MirrorLimits.MAX_PART_BYTES).map { start ->
        val end = minOf(start + MirrorLimits.MAX_PART_BYTES, content.size)
        peerMessage {
            mirrorFrame = mirrorFrame {
                id = request
                number = frame
                key = isKey
                this.content = ByteString.copyFrom(content, start, end - start)
                more = end < content.size
            }
        }
    }

fun mirrorEndedMessage(request: Int, reason: MirrorEnded.Reason): PeerMessage = peerMessage {
    mirrorEnded = mirrorEnded {
        id = request
        this.reason = reason
    }
}
