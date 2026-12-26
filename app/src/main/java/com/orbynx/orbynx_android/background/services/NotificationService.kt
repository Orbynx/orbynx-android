package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.communication.NotificationLimits
import com.orbynx.orbynx_android.communication.isValid
import com.orbynx.orbynx_android.devices.session.AnswerLine
import com.orbynx.orbynx_android.devices.session.MacFeature
import com.orbynx.orbynx_android.devices.session.WhenFull
import com.orbynx.orbynx_android.notifications.PhoneNotifications
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import com.orbynx.protocol.Subscribe
import com.orbynx.protocol.peerMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * Sends this phone's notifications to the connected Macs that subscribed to
 * them, and does what their users want with them: clear, reply and more.
 */
class NotificationService(private val notifications: PhoneNotifications) : MacFeature, BackgroundService {
    override val publishers = mapOf(
        Subscribe.Topic.TOPIC_NOTIFICATIONS to notifications.updates().flowOn(Dispatchers.Default),
    )

    override val lines = listOf(
        // One line, because the Mac's order matters.
        AnswerLine(
            setOf(
                ContentCase.DISMISS_NOTIFICATIONS, ContentCase.PRESS_NOTIFICATION, ContentCase.SNOOZE_NOTIFICATION,
                ContentCase.LOAD_IMAGE,
            ),
            WhenFull.EndSession(NotificationLimits.MAX_OPEN),
            isValid = ::isValid,
        ) { withContext(Dispatchers.Default) { answer(it) } },
    )

    /** Keeps the system's listener bound. */
    override suspend fun run() = notifications.keepListening()

    private fun isValid(request: PeerMessage) = when (request.contentCase) {
        ContentCase.DISMISS_NOTIFICATIONS -> request.dismissNotifications.isValid
        ContentCase.PRESS_NOTIFICATION -> request.pressNotification.isValid
        ContentCase.SNOOZE_NOTIFICATION -> request.snoozeNotification.isValid
        else -> true // A picture that doesn't exist has an answer too.
    }

    private fun answer(request: PeerMessage): PeerMessage {
        if (request.hasLoadImage()) {
            val picture = notifications.image(request.loadImage.id)
            return peerMessage { image = picture }
        }
        val result = notifications.perform(request)
        return peerMessage { notificationResult = result }
    }
}
