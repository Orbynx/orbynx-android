package com.orbynx.orbynx_android.communication

import com.orbynx.protocol.FileDownloadFailure
import com.orbynx.protocol.FileOffer
import com.orbynx.protocol.FileStart
import com.orbynx.protocol.OfferEnded
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.empty
import com.orbynx.protocol.fileDownloadFailure
import com.orbynx.protocol.fileOffer
import com.orbynx.protocol.offerEnded
import com.orbynx.protocol.peerMessage
import com.orbynx.protocol.withdrawOffer

/** The limits of files that one device offers to the other. */
object OfferLimits {
    const val MAX_FILES = 100_000
    const val MAX_TITLE_BYTES = 255
    const val MAX_PATH_BYTES = 4_096
}

/** Tells a Mac that this version can take files. An older one would end the session when it is offered some. */
fun offerReadyMessage(): PeerMessage = peerMessage { offerReady = empty { } }

fun offerEnd(offer: Long, why: OfferEnded.Reason, skipped: Int = 0): OfferEnded = offerEnded {
    id = offer
    reason = why
    this.skipped = skipped
}

/**
 * Offers files of this phone to a Mac.
 *
 * @param name cut if it is too long.
 */
fun fileOffer(id: Long, count: Int, bytes: Long, name: String): FileOffer = fileOffer {
    this.id = id
    files = count
    size = bytes
    title = shortened(name, OfferLimits.MAX_TITLE_BYTES)
}

fun withdrawOfferMessage(offer: Long): PeerMessage = peerMessage { withdrawOffer = withdrawOffer { id = offer } }

/** The answer to a request for a file that can't be sent. */
fun downloadFailedMessage(request: Int, why: FileDownloadFailure.Reason): PeerMessage = peerMessage {
    downloadFailed = fileDownloadFailure {
        id = request
        reason = why
    }
}

/** The beginning of [text] that has at most [maxBytes] bytes, without half a character. */
fun shortened(text: String, maxBytes: Int): String {
    if (text.toByteArray().size <= maxBytes) return text
    val short = StringBuilder()
    var bytes = 0
    for (character in text.codePoints().toArray()) {
        val next = String(Character.toChars(character))
        bytes += next.toByteArray().size
        if (bytes > maxBytes) break
        short.append(next)
    }
    return short.toString()
}

/** The Mac is trusted, but its messages are still input from the network. */
val FileOffer.isValid: Boolean
    get() = id > 0 && files in 1..OfferLimits.MAX_FILES && size >= 0 && title.toByteArray().size in 1..OfferLimits.MAX_TITLE_BYTES

/** What only the start of an offered file has. Each part of the path still needs a safe name. */
val FileStart.isValidOffered: Boolean
    get() = path.toByteArray().size in 1..OfferLimits.MAX_PATH_BYTES && type.length <= FileLimits.MAX_TYPE_LENGTH
