package com.orbynx.orbynx_android.communication

import com.google.protobuf.InvalidProtocolBufferException
import com.orbynx.protocol.PeerMessage

// The messages are generated from `orbynx-shared/proto`, the shared contract with the Mac. The files
// here only add limits and checks: a decoded message has the right types, and nothing else is certain.
//
// The generated `toString` contains everything in a message. Never log one.

/**
 * The most bytes of a file or a small picture in one message. A frame has room
 * for 65,519 bytes, and the rest of the message needs a few of them.
 */
const val MAX_CONTENT_BYTES = 65_500

/** Throws [SecureChannelError.UnexpectedMessage] for a malformed message, or one that this version doesn't know. */
fun decodePeerMessage(data: ByteArray): PeerMessage {
    val message = try {
        PeerMessage.parseFrom(data)
    } catch (e: InvalidProtocolBufferException) {
        throw SecureChannelError.UnexpectedMessage(e)
    }
    if (message.contentCase == PeerMessage.ContentCase.CONTENT_NOT_SET) throw SecureChannelError.UnexpectedMessage()
    return message
}
