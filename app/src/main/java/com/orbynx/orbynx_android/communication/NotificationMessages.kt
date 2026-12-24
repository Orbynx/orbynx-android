package com.orbynx.orbynx_android.communication

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Which notifications exist on this phone now. It replaces the Mac's list: what
 * is not in [ids] is gone. A [PhoneNotification] follows for each id. Shared
 * contract with the Mac.
 */
@Serializable
data class NotificationSync(
    /** Whether the user lets Orbynx read them. Without, [ids] is empty. */
    val access: Boolean,
    /** Newest first. */
    val ids: List<String>,
)

/**
 * One notification of any app on this phone. Private to its user: never log or
 * store it. Its text comes from other apps, and from anyone who can write to
 * this phone.
 */
@Serializable
data class PhoneNotification(
    /** Stays the same when the app changes the notification. */
    val id: String,
    /** A hash of everything else, except [alerts]. */
    val revision: String,
    val app: App,
    val title: String,
    val text: String,
    /** The id of a picture, such as the one of the sender. */
    val avatar: String? = null,
    /** The last messages of a chat, oldest first. Empty for all others. */
    val messages: List<Message>,
    /** Unix seconds. */
    val time: Long,
    /** Whether this phone would draw attention to it. */
    val alerts: Boolean,
    /** Whether the user may clear it. */
    val clearable: Boolean,
    val actions: List<Action>,
) {
    @Serializable
    data class App(
        /** The package name. */
        val id: String,
        val name: String,
        /** The id of its icon. */
        val icon: String? = null,
    )

    @Serializable
    data class Message(
        /** `null` if the app doesn't say. */
        val sender: String? = null,
        val text: String,
        /** Unix seconds. */
        val time: Long,
        /** Written by this phone's user. */
        val mine: Boolean,
    )

    @Serializable
    data class Action(
        /** Its position in the notification. */
        val id: Int,
        val title: String,
        val kind: Kind,
        /** Answers that the app suggests. Only for [Kind.REPLY]. */
        val choices: List<String>? = null,
    ) {
        @Serializable
        enum class Kind {
            @SerialName("reply") REPLY,
            @SerialName("button") BUTTON,
        }
    }

    /** In characters (code points). The Mac refuses anything larger. */
    companion object {
        const val ID_LENGTH = 32
        const val REVISION_LENGTH = 16
        const val MAX_NOTIFICATIONS = 200
        const val MAX_NAME = 100
        const val MAX_TITLE = 200
        const val MAX_TEXT = 4_000
        const val MAX_MESSAGES = 10
        const val MAX_MESSAGE = 1_000
        const val MAX_ACTIONS = 5
        const val MAX_CHOICES = 5

        /** The whole message, encoded. It leaves room in one frame. */
        const val MAX_BYTES = 60_000
    }
}

/** What a Mac asks this phone to do with its notifications. The phone answers each with a [NotificationResult]. */
sealed interface NotificationCommand {
    /** Chosen by the Mac. The answer repeats it. */
    val request: Int

    /** Whether it follows the contract. The Mac is trusted, but its messages are still input from the network. */
    val isValid: Boolean

    /** Clears exactly the ones that the Mac's user saw. */
    @Serializable
    data class Clear(override val request: Int, val ids: List<String>) : NotificationCommand {
        override val isValid get() = ids.size in 1..PhoneNotification.MAX_NOTIFICATIONS && ids.all(::isNotificationId)
    }

    /** Presses a button, or replies if there is a [text]. */
    @Serializable
    data class Press(
        override val request: Int,
        val id: String,
        /** The one that the Mac's user saw. */
        val revision: String,
        val action: Int,
        val text: String? = null,
    ) : NotificationCommand {
        override val isValid
            get() = isNotificationId(id) &&
                (text == null || text.isNotBlank() && text.codePointCount(0, text.length) <= PhoneNotification.MAX_TEXT)
    }

    /** Android brings it back by itself. */
    @Serializable
    data class Snooze(override val request: Int, val id: String, val minutes: Int) : NotificationCommand {
        override val isValid get() = isNotificationId(id) && minutes in 1..MAX_MINUTES
    }

    companion object {
        const val MAX_MINUTES = 24 * 60

        /** How many a Mac may have open at once, together with its requests for pictures. */
        const val MAX_OPEN = 16
    }
}

private fun isNotificationId(id: String) =
    id.length == PhoneNotification.ID_LENGTH && id.all { it in '0'..'9' || it in 'a'..'f' }

/** The answer to a [NotificationCommand]. */
@Serializable
data class NotificationResult(
    val request: Int,
    /** `null` if this phone did it. For a reply, that means that the app has it, not that it was delivered. */
    val failure: Failure? = null,
) {
    @Serializable
    enum class Failure {
        /** The user doesn't let Orbynx read notifications, or not any more. */
        @SerialName("noAccess") NO_ACCESS,

        /** There is no such notification any more. */
        @SerialName("gone") GONE,

        /** The notification is not the one that the Mac's user saw. */
        @SerialName("changed") CHANGED,

        /** The app wants this phone to be unlocked first. */
        @SerialName("locked") LOCKED,

        /** The app didn't take it. */
        @SerialName("failed") FAILED,
    }
}

/** A Mac asks for a picture. The answer is a [NotificationImage]. */
@Serializable
data class ImageRequest(val id: String)

/** An app's icon, or the picture of a sender. */
@Serializable
data class NotificationImage(
    /** A hash of the picture, so a Mac needs each only once. */
    val id: String,
    /** Base64. `null` if this phone doesn't have it any more. */
    val png: String? = null,
) {
    companion object {
        /** Width and height, in pixels. */
        const val MAX_SIZE = 128

        /** Before Base64. */
        const val MAX_BYTES = 40_000
    }
}
