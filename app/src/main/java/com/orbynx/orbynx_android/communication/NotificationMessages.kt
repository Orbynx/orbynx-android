package com.orbynx.orbynx_android.communication

import com.orbynx.protocol.DismissNotifications
import com.orbynx.protocol.PressNotification
import com.orbynx.protocol.SnoozeNotification

/** The limits of notifications. Those for text are in code points. The Mac refuses anything larger. */
object NotificationLimits {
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

    /** One notification, encoded. It leaves room in one frame. */
    const val MAX_BYTES = 60_000

    /** Width and height of a picture, in pixels. */
    const val MAX_IMAGE_SIZE = 128
    const val MAX_IMAGE_BYTES = 40_000

    const val MAX_SNOOZE_MINUTES = 24 * 60

    /** How many commands and requests for pictures a Mac may have open at once. */
    const val MAX_OPEN = 16
}

// Whether a command follows the contract. The Mac is trusted, but its messages are still input from the network.

val DismissNotifications.isValid: Boolean
    get() = idsCount in 1..NotificationLimits.MAX_NOTIFICATIONS && idsList.all(::isNotificationId)

val PressNotification.isValid: Boolean
    get() = isNotificationId(id) &&
        (!hasText() || text.isNotBlank() && text.codePointCount(0, text.length) <= NotificationLimits.MAX_TEXT)

val SnoozeNotification.isValid: Boolean
    get() = isNotificationId(id) && minutes in 1..NotificationLimits.MAX_SNOOZE_MINUTES

private fun isNotificationId(id: String) =
    id.length == NotificationLimits.ID_LENGTH && id.all { it in '0'..'9' || it in 'a'..'f' }
