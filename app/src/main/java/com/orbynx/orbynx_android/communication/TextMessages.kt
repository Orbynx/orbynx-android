package com.orbynx.orbynx_android.communication

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// "Text" is an SMS here, because "message" already means a [PeerMessage].

/**
 * This phone's texts changed, or the access to them did. A Mac lists again what
 * it shows. Shared contract with the Mac.
 */
@Serializable
data class TextsChange(
    /** Whether this phone's user lets Orbynx read them. */
    val access: Boolean,
)

/** A Mac asks for this phone's conversations, the newest first. Shared contract with the Mac. */
@Serializable
data class ConversationListRequest(
    /** Chosen by the Mac, from the same numbers as [FileListRequest.id]. The answer repeats it. */
    val id: Int,
    val page: PageRequest,
    /** Only those whose name, number or texts contain it. `null` for all. */
    val query: String? = null,
)

/** The answer to a [ConversationListRequest]. The other one is a [FileListFailure]. */
@Serializable
data class ConversationList(val id: Int, val page: Page<Conversation>)

/** The texts with one number, or with several. Private: never log it. */
@Serializable
data class Conversation(
    /** For [TextListRequest.conversation]. Only the phone knows what it means. */
    val id: String,
    /** At least one, and at most [MAX_RECIPIENTS]. */
    val recipients: List<Recipient>,
    /** The newest text. In a search, the newest that was found. */
    val text: Text,
    /** How many texts this phone's user has not read. */
    val unread: Int,
    /** Whether a text can be sent to it: one recipient, with a phone number. */
    val canReply: Boolean,
) {
    @Serializable
    data class Recipient(
        /** As stored. A name for senders such as banks. */
        val number: String,
        /** From the contacts, if it is there. */
        val name: String? = null,
    )

    companion object {
        const val MAX_RECIPIENTS = 20

        /** For names, numbers and types. In Unicode code points. */
        const val MAX_NAME = 100
        const val MAX_QUERY = 100
    }
}

/** A Mac asks for the texts of one conversation, the newest first. Shared contract with the Mac. */
@Serializable
data class TextListRequest(
    /** Chosen by the Mac, from the same numbers as [FileListRequest.id]. The answer repeats it. */
    val id: Int,
    /** [Conversation.id]. */
    val conversation: String,
    val page: PageRequest,
)

/** The answer to a [TextListRequest]. The other one is a [FileListFailure]. */
@Serializable
data class TextList(val id: Int, val page: Page<Text>)

/** One SMS. Private: never log it. */
@Serializable
data class Text(
    val id: String,
    /** At most [MAX_LENGTH] code points. */
    val text: String,
    /** Unix seconds. */
    val time: Long,
    /** Sent from this phone. */
    val mine: Boolean,
    /** Missing if it arrived or was sent. */
    val state: State? = null,
) {
    @Serializable
    enum class State {
        @SerialName("sending") SENDING,
        @SerialName("failed") FAILED,
    }

    companion object {
        const val MAX_LENGTH = 4_000
    }
}

/** A Mac asks for this phone's contacts with a phone number, by name. Shared contract with the Mac. */
@Serializable
data class ContactListRequest(
    /** Chosen by the Mac, from the same numbers as [FileListRequest.id]. The answer repeats it. */
    val id: Int,
    val page: PageRequest,
    /** Only those whose name or number contains it. `null` for all. */
    val query: String? = null,
)

/** The answer to a [ContactListRequest]. The other one is a [FileListFailure]. */
@Serializable
data class ContactList(val id: Int, val page: Page<Contact>)

/** One number of a contact. Someone with two numbers is there twice. Private: never log it. */
@Serializable
data class Contact(
    val name: String,
    val number: String,
    /** Such as "Mobile", in this phone's language. */
    val type: String? = null,
)

/** A Mac wants this phone to send a text. Shared contract with the Mac. */
@Serializable
data class SendTextRequest(
    /** Chosen by the Mac. The answer repeats it. */
    val request: Int,
    /** 3 to 20 digits, which can start with a plus. */
    val to: String,
    val text: String,
) {
    val isValid: Boolean
        get() = NUMBER.matches(to) && text.isNotBlank() && text.codePointCount(0, text.length) <= MAX_LENGTH

    companion object {
        /** In Unicode code points. */
        const val MAX_LENGTH = 1_600

        /** How many a Mac may have open at once. The phone sends them one after the other. */
        const val MAX_OPEN = 16
    }
}

private val NUMBER = Regex("\\+?[0-9]{3,20}")

/** The answer to a [SendTextRequest]. */
@Serializable
data class SendTextResult(
    val request: Int,
    /** The [Conversation.id] it is in, if it is known. */
    val conversation: String? = null,
    /** Missing if the mobile network took the text. That doesn't mean that it arrived. */
    val failure: Failure? = null,
) {
    @Serializable
    enum class Failure {
        /** This phone's user doesn't let Orbynx send texts. */
        @SerialName("noAccess") NO_ACCESS,

        /** No mobile network, such as in airplane mode. */
        @SerialName("noService") NO_SERVICE,

        /** Android or the mobile network refused it. */
        @SerialName("failed") FAILED,

        /** Nobody said whether it was sent. It may have been. */
        @SerialName("unconfirmed") UNCONFIRMED,
    }
}

/**
 * A Mac's user has seen a conversation: its texts up to [text] count as read.
 * It has no answer, but [TextsChange] follows if that changed something. Shared
 * contract with macOS.
 */
@Serializable
data class MarkReadRequest(
    /** [Conversation.id]. */
    val conversation: String,
    /** [Text.id] of the newest one that was seen. */
    val text: String,
) {
    val isValid get() = listOf(conversation, text).all { it.encodeToByteArray().size in 1..64 }
}
