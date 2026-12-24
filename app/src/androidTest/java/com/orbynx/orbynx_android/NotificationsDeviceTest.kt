package com.orbynx.orbynx_android

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.orbynx_android.communication.NotificationCommand
import com.orbynx.orbynx_android.communication.NotificationImage
import com.orbynx.orbynx_android.communication.NotificationResult
import com.orbynx.orbynx_android.communication.PeerMessage
import com.orbynx.orbynx_android.communication.PhoneNotification
import com.orbynx.orbynx_android.communication.PhoneNotification.Action
import com.orbynx.orbynx_android.notifications.PhoneNotificationListener
import java.util.Base64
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
            while (true) if ((messages.receive() as? PeerMessage.NotificationsSynced)?.sync?.access == false) break
            FakeChat.allowListener(app, true)
            while (true) if ((messages.receive() as? PeerMessage.NotificationsSynced)?.sync?.access == true) break

            for (kind in listOf("ongoing", "local", "empty")) FakeChat.send(FakeChatApp.POST, "stays on the phone", kind)
            FakeChat.send(FakeChatApp.POST, "See you at 7? 👩‍💻")
            val chat = next { true }
            assertEquals("Maya", chat.title)
            assertEquals("See you at 7? 👩‍💻", chat.text)
            assertEquals(listOf("Maya" to false), chat.messages.map { it.sender to it.mine })
            assertTrue(chat.clearable && chat.alerts)
            // "Open" is missing, because it opens a screen.
            assertEquals(
                listOf(Action(2, "Reply", Action.Kind.REPLY, listOf("Yes", "On my way")), Action(1, "Mark as read", Action.Kind.BUTTON)),
                chat.actions,
            )
            val icon = Base64.getDecoder().decode(app.notifications.image(chat.app.icon!!).png)
            val picture = BitmapFactory.decodeByteArray(icon, 0, icon.size)
            assertTrue(maxOf(picture.width, picture.height) <= NotificationImage.MAX_SIZE)

            // The app adds the reply to its chat.
            assertNull(app.notifications.perform(NotificationCommand.Press(1, chat.id, chat.revision, 2, "Yes, at the café")).failure)
            val answered = next { it.messages.size == 2 }
            assertEquals(chat.id, answered.id)
            assertEquals("Yes, at the café" to true, answered.messages.last().let { it.text to it.mine })

            assertEquals(
                NotificationResult.Failure.CHANGED,
                app.notifications.perform(NotificationCommand.Press(2, chat.id, chat.revision, 1)).failure,
            )
            assertNull(app.notifications.perform(NotificationCommand.Clear(3, listOf(chat.id))).failure)
            while (true) if (chat.id in ((messages.receive() as? PeerMessage.NotificationsRemoved)?.ids ?: continue)) break

            // The user takes the access back.
            FakeChat.allowListener(app, false)
            while (true) if ((messages.receive() as? PeerMessage.NotificationsSynced)?.sync?.access == false) break
        }
        jobs.forEach { it.cancel() }
    }
}
