package com.orbynx.orbynx_android.communication

import com.orbynx.protocol.Conversation
import com.orbynx.protocol.MarkReadRequest
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PhoneContact
import com.orbynx.protocol.SendTextRequest
import com.orbynx.protocol.TextMessage
import com.orbynx.protocol.contactList
import com.orbynx.protocol.conversationList
import com.orbynx.protocol.peerMessage
import com.orbynx.protocol.textList

// "Text" is an SMS here, because "message" already means a [PeerMessage].

/** The limits of texts, in Unicode code points. */
object TextLimits {
    const val MAX_RECIPIENTS = 20

    /** For names, numbers and types. */
    const val MAX_NAME = 100
    const val MAX_QUERY = 100

    /** Of a text on this phone. */
    const val MAX_LENGTH = 4_000

    /** Of a text that a Mac sends. */
    const val MAX_OUTGOING_LENGTH = 1_600

    /** How many texts to send a Mac may have open at once. The phone sends them one after the other. */
    const val MAX_OPEN = 16
}

private val NUMBER = Regex("\\+?[0-9]{3,20}")

/** Whether a Mac may ask to write to it or to call it. Codes such as `*100#` are not numbers. */
internal fun isPhoneNumber(text: String) = NUMBER.matches(text)

val SendTextRequest.isValid: Boolean
    get() = isPhoneNumber(to) && text.isNotBlank() && text.codePointCount(0, text.length) <= TextLimits.MAX_OUTGOING_LENGTH

val MarkReadRequest.isValid: Boolean
    get() = listOf(conversation, text).all { it.encodeToByteArray().size in 1..64 }

/** The answer to a request for conversations. */
fun conversationsMessage(request: Int, page: Page<Conversation>): PeerMessage = peerMessage {
    conversations = conversationList {
        id = request
        items += page.items
        page.next?.let { next = it }
        total = page.total
    }
}

/** The answer to a request for the texts of a conversation. */
fun textsMessage(request: Int, page: Page<TextMessage>): PeerMessage = peerMessage {
    texts = textList {
        id = request
        items += page.items
        page.next?.let { next = it }
        total = page.total
    }
}

/** The answer to a request for contacts. */
fun contactsMessage(request: Int, page: Page<PhoneContact>): PeerMessage = peerMessage {
    contacts = contactList {
        id = request
        items += page.items
        page.next?.let { next = it }
        total = page.total
    }
}
