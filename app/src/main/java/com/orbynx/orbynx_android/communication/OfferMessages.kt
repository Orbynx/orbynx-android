package com.orbynx.orbynx_android.communication

import com.orbynx.protocol.FileOffer
import com.orbynx.protocol.FileStart
import com.orbynx.protocol.OfferEnded
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.empty
import com.orbynx.protocol.offerEnded
import com.orbynx.protocol.peerMessage

/** The limits of files that a Mac offers to this phone. */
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

/** The Mac is trusted, but its messages are still input from the network. */
val FileOffer.isValid: Boolean
    get() = id > 0 && files in 1..OfferLimits.MAX_FILES && size >= 0 && title.toByteArray().size in 1..OfferLimits.MAX_TITLE_BYTES

/** What only the start of an offered file has. Each part of the path still needs a safe name. */
val FileStart.isValidOffered: Boolean
    get() = path.toByteArray().size in 1..OfferLimits.MAX_PATH_BYTES && type.length <= FileLimits.MAX_TYPE_LENGTH
