package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.devices.session.MacSessions
import com.orbynx.orbynx_android.notifications.PhoneNotifications
import com.orbynx.protocol.Subscribe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sends this phone's notifications to the connected Macs that subscribed to
 * them, and does what their users want with them: clear, reply and more.
 */
class NotificationService(
    private val sessions: MacSessions,
    private val notifications: PhoneNotifications,
) : BackgroundService {
    override suspend fun run(): Unit = coroutineScope {
        launch { notifications.keepListening() }
        launch { sessions.publish(mapOf(Subscribe.Topic.TOPIC_NOTIFICATIONS to notifications.updates().flowOn(Dispatchers.Default))) }
        sessions.answerNotifications(
            perform = { withContext(Dispatchers.Default) { notifications.perform(it) } },
            image = { withContext(Dispatchers.Default) { notifications.image(it) } },
        )
    }
}
