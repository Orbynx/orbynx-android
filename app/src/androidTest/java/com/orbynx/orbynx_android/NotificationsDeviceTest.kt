package com.orbynx.orbynx_android

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.orbynx_android.communication.NotificationLimits
import com.orbynx.orbynx_android.communication.dismissNotifications
import com.orbynx.orbynx_android.communication.failureOrNull
import com.orbynx.orbynx_android.communication.notificationAction
import com.orbynx.orbynx_android.communication.pressNotification
import com.orbynx.orbynx_android.notifications.PhoneNotificationListener
import com.orbynx.protocol.NotificationResult
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PhoneNotification
import com.orbynx.protocol.PhoneNotification.Action
import com.orbynx.protocol.notificationSyncOrNull
import com.orbynx.protocol.peerMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Real notifications of another app, through the system's listener. */
@RunWith(AndroidJUnit4::class)
class NotificationsDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OrbynxApplication
    private val wasAllowed = PhoneNotificationListener.isAllowed(app)

    @Before fun prepare() {
        FakeChat.prepare()
        FakeChat.send(FakeChatApp.CANCEL)
    }

    @After fun restore() {
        FakeChat.send(FakeChatApp.CANCEL)
        FakeChat.allowListener(app, wasAllowed)
    }

    @Test fun readsAnswersAndClears() = runBlocking(Dispatchers.Default) {
        FakeChat.allowListener(app, false)
        val messages = Channel<PeerMessage>(Channel.UNLIMITED)
        suspend fun next(condition: (PhoneNotification) -> Boolean): PhoneNotification {
            for (message in messages) FakeChat.notificationIn(message)?.takeIf(condition)?.let { return it }
            error("closed")
        }
        val jobs = listOf(
            launch { app.notifications.keepListening() },
            launch { app.notifications.updates().collect { messages.send(it) } },
        )
        withTimeout(30_000) {
            while (true) if (messages.receive().notificationSyncOrNull?.access == false) break
            FakeChat.allowListener(app, true)
            while (true) if (messages.receive().notificationSyncOrNull?.access == true) break

            for (kind in listOf("ongoing", "local", "empty")) FakeChat.send(FakeChatApp.POST, "stays on the phone", kind)
            FakeChat.send(FakeChatApp.POST, "See you at 7? 👩‍💻")
            val chat = next { true }
            assertEquals("Maya", chat.title)
            assertEquals("See you at 7? 👩‍💻", chat.text)
            assertEquals(listOf("Maya" to false), chat.messagesList.map { it.sender to it.mine })
            assertTrue(chat.clearable && chat.alerts)
            // "Open" is missing, because it opens a screen.
            assertEquals(
                listOf(notificationAction(2, "Reply", Action.Kind.KIND_REPLY, listOf("Yes", "On my way")), notificationAction(1, "Mark as read", Action.Kind.KIND_BUTTON)),
                chat.actionsList,
            )
            val icon = app.notifications.image(chat.app.icon).png.toByteArray()
            val picture = BitmapFactory.decodeByteArray(icon, 0, icon.size)
            assertTrue(maxOf(picture.width, picture.height) <= NotificationLimits.MAX_IMAGE_SIZE)

            // The app adds the reply to its chat.
            assertNull(app.notifications.perform(peerMessage { pressNotification = pressNotification(1, chat.id, chat.revision, 2, "Yes, at the café") }).failureOrNull)
            val answered = next { it.messagesCount == 2 }
            assertEquals(chat.id, answered.id)
            assertEquals("Yes, at the café" to true, answered.messagesList.last().let { it.text to it.mine })

            assertEquals(
                NotificationResult.Failure.FAILURE_CHANGED,
                app.notifications.perform(peerMessage { pressNotification = pressNotification(2, chat.id, chat.revision, 1) }).failure,
            )
            assertNull(app.notifications.perform(peerMessage { dismissNotifications = dismissNotifications(3, listOf(chat.id)) }).failureOrNull)
            while (chat.id !in messages.receive().notificationsRemoved.idsList) { }

            // The user takes the access back.
            FakeChat.allowListener(app, false)
            while (true) if (messages.receive().notificationSyncOrNull?.access == false) break
        }
        jobs.forEach { it.cancel() }
    }
}
