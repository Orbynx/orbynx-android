package com.orbynx.orbynx_android.notifications

import com.google.protobuf.ByteString
import com.orbynx.orbynx_android.communication.NotificationLimits
import com.orbynx.orbynx_android.communication.PeerMessageTest
import com.orbynx.orbynx_android.communication.chatMessage
import com.orbynx.orbynx_android.communication.dismissNotifications
import com.orbynx.orbynx_android.communication.failureOrNull
import com.orbynx.orbynx_android.communication.notificationAction
import com.orbynx.orbynx_android.communication.notificationApp
import com.orbynx.orbynx_android.communication.notificationSync
import com.orbynx.orbynx_android.communication.notificationsRemoved
import com.orbynx.orbynx_android.communication.pressNotification
import com.orbynx.orbynx_android.communication.snoozeNotification
import com.orbynx.orbynx_android.shared.printable
import com.orbynx.protocol.NotificationResult.Failure
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PhoneNotification.Action
import com.orbynx.protocol.copy
import com.orbynx.protocol.peerMessage
import com.orbynx.protocol.phoneNotification
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The test plays the system and the Mac. Time is virtual. */
@OptIn(ExperimentalCoroutinesApi::class)
class PhoneNotificationsTest {
    private class Controls : NotificationControls {
        override var isPhoneLocked = false
        var takesPresses = true
        val calls = mutableListOf<String>()
        override fun clear(keys: List<String>) { calls += "clear ${keys.sorted()}" }
        override fun snooze(key: String, millis: Long) { calls += "snooze $key $millis" }
        override fun press(key: String, action: Int, text: String?) = takesPresses.also { calls += "press $key $action $text" }
    }

    private val controls = Controls()
    private var isAllowed = true
    private var requests = 0
    private val received = mutableListOf<PeerMessage>()

    private fun TestScope.notifications() = PhoneNotifications({ isAllowed }, { requests += 1 }) { currentTime }

    private fun id(key: String) = NotificationReader.hash(key.toByteArray(), NotificationLimits.ID_LENGTH)
    private fun revision(text: String) = NotificationReader.hash(text.toByteArray(), NotificationLimits.REVISION_LENGTH)

    private fun notification(
        key: String, text: String = "a", time: Long = 1, alerts: Boolean = true, group: String? = null, isSummary: Boolean = false,
        conversation: String = "Maya", clearable: Boolean = true,
    ) = ActiveNotification(
        key,
        phoneNotification {
            this.id = id(key)
            this.revision = revision(text)
            app = notificationApp("com.example", "Example")
            title = "Maya"
            this.text = text
            this.time = time
            this.alerts = alerts
            this.clearable = clearable
            actions += notificationAction(1, "Reply", Action.Kind.KIND_REPLY)
            actions += notificationAction(2, "Read", Action.Kind.KIND_BUTTON)
            actions += notificationAction(3, "Delete", Action.Kind.KIND_BUTTON)
        },
        mapOf("picture-$key" to byteArrayOf(1, 2)), conversation, setOf(3), group, isSummary,
    )

    private fun TestScope.mac(notifications: PhoneNotifications) = backgroundScope.launch { notifications.updates().collect { received += it } }

    private fun synced(vararg keys: String) = peerMessage { notificationSync = notificationSync(true, keys.map(::id)) }
    private fun posted(notification: ActiveNotification) = peerMessage { notificationPosted = notification.content }

    private fun taken(): List<PeerMessage> = received.toList().also { received.clear() }

    // The list

    @Test fun aMacGetsTheListAndThenOnlyWhatChanges() = runTest {
        val phone = notifications()
        mac(phone)
        advanceTimeBy(5_000)
        assertTrue("nothing until it is known", taken().isEmpty())

        val (old, new) = notification("a", time = 1) to notification("b", time = 2)
        phone.connected(controls, listOf(old, new))
        advanceTimeBy(1_000)
        assertEquals(listOf(synced("b", "a"), posted(new), posted(old)), taken())

        val changed = notification("a", "b", time = 3)
        phone.posted(changed)
        phone.removed("b")
        phone.removed("unknown")
        advanceTimeBy(1_000)
        assertEquals(listOf(notificationsRemoved(listOf(id("b"))), posted(changed)), taken())

        phone.posted(notification("a", "b", time = 3))
        advanceTimeBy(5_000)
        assertTrue("the same again", taken().isEmpty())
    }

    @Test fun aNotificationThatComesAndGoesAtOnceIsNotSent() = runTest {
        val phone = notifications()
        phone.connected(controls, emptyList())
        mac(phone)
        advanceTimeBy(1_000)
        taken()
        phone.posted(notification("a"))
        phone.removed("a")
        advanceTimeBy(1_000)
        assertTrue(taken().isEmpty())
    }

    @Test fun oneThatChangesAllTheTimeIsSentOncePerSecondAndDoesNotHoldUpOthers() = runTest {
        val phone = notifications()
        phone.connected(controls, emptyList())
        mac(phone)
        advanceTimeBy(1_000)
        taken()
        repeat(50) {
            phone.posted(notification("progress", "$it"))
            advanceTimeBy(100)
            if (it == 20) phone.posted(notification("other"))
            if (it == 24) assertEquals(1, received.count { sent -> sent.notificationPosted.id == id("other") })
        }
        advanceTimeBy(2_000)
        val progress = taken().map { it.notificationPosted }.filter { it.id == id("progress") }
        assertTrue("${progress.size}", progress.size in 5..7)
        assertEquals("the last one always arrives", "49", progress.last().text)
    }

    @Test fun atMostTwoHundredTheNewest() = runTest {
        val phone = notifications()
        phone.connected(controls, (1..250).map { notification("$it", time = it.toLong()) })
        mac(phone)
        advanceTimeBy(1_000)
        val ids = received.first().notificationSync.idsList
        assertEquals((250 downTo 51).map { id("$it") }, ids)
    }

    @Test fun aGroupSummaryIsHiddenOnlyWhileTheGroupHasOthers() = runTest {
        val phone = notifications()
        val summary = notification("summary", group = "g", isSummary = true)
        phone.connected(controls, listOf(summary, notification("a", group = "g")))
        mac(phone)
        advanceTimeBy(1_000)
        assertEquals(synced("a"), taken().first())
        phone.removed("a")
        advanceTimeBy(1_000)
        assertEquals(listOf(notificationsRemoved(listOf(id("a"))), posted(summary)), taken())
    }

    @Test fun aQuietUpdateDoesNotHideThatTheFirstAlerts() = runTest {
        val phone = notifications()
        phone.connected(controls, emptyList())
        mac(phone)
        phone.posted(notification("a", "1", alerts = true))
        phone.posted(notification("a", "2", alerts = false))
        advanceTimeBy(1_000)
        assertTrue(taken().last().notificationPosted.alerts)
        advanceTimeBy(5_000)
        phone.posted(notification("a", "3", alerts = false))
        advanceTimeBy(1_000)
        assertTrue(!taken().last().notificationPosted.alerts)
    }

    // The listener

    @Test fun withoutAccessTheListIsEmptyAndItIsNoticedWhenItChanges() = runTest {
        isAllowed = false
        val phone = notifications()
        mac(phone)
        backgroundScope.launch { phone.keepListening() }
        advanceTimeBy(1_000)
        assertEquals(listOf(peerMessage { notificationSync = notificationSync(false, emptyList()) }), taken())
        assertEquals(0, requests)
        assertEquals(Failure.FAILURE_NO_ACCESS, phone.perform(clear("a")).failureOrNull)

        isAllowed = true
        phone.connected(controls, listOf(notification("a")))
        advanceTimeBy(1_000)
        assertEquals(listOf(synced("a"), posted(notification("a"))), taken())

        isAllowed = false
        phone.disconnected(controls)
        advanceTimeBy(1_000)
        assertEquals(listOf(peerMessage { notificationSync = notificationSync(false, emptyList()) }), taken())
        assertFalse(phone.image("picture-a").hasPng())
    }

    @Test fun aListenerThatTheSystemDroppedIsAskedForAgainAndTheListStays() = runTest {
        val phone = notifications()
        phone.connected(controls, listOf(notification("a")))
        mac(phone)
        backgroundScope.launch { phone.keepListening() }
        advanceTimeBy(1_000)
        taken()
        phone.disconnected(controls)
        advanceTimeBy(25_000)
        assertEquals(3, requests)
        assertTrue(taken().isEmpty())
        assertEquals(Failure.FAILURE_NO_ACCESS, phone.perform(clear("a")).failureOrNull)
        phone.disconnected(Controls()) // An old one that ends late.
        phone.connected(controls, listOf(notification("b")))
        advanceTimeBy(30_000)
        assertEquals(3, requests)
        assertEquals(listOf(notificationsRemoved(listOf(id("a"))), posted(notification("b"))), taken())
    }

    // Commands

    private fun clear(vararg keys: String) = peerMessage { dismissNotifications = dismissNotifications(1, keys.map(::id)) }
    private fun press(action: Int, text: String? = null, seen: String = "a") =
        peerMessage { pressNotification = pressNotification(1, id("a"), revision(seen), action, text) }
    private fun snooze(key: String) = peerMessage { snoozeNotification = snoozeNotification(1, id(key), 15) }

    @Test fun clearsExactlyWhatTheUserSaw() = runTest {
        val phone = notifications()
        phone.connected(controls, listOf(notification("a"), notification("b"), notification("c"), notification("fixed", clearable = false)))
        assertNull(phone.perform(clear("a", "c", "gone")).failureOrNull)
        assertEquals(Failure.FAILURE_GONE, phone.perform(clear("gone")).failureOrNull)
        assertEquals(Failure.FAILURE_FAILED, phone.perform(clear("fixed")).failureOrNull)
        assertEquals(listOf("clear [a, c]"), controls.calls)
    }

    @Test fun theSummaryGoesWithTheLastOfItsGroup() = runTest {
        val phone = notifications()
        phone.connected(controls, listOf(notification("summary", group = "g", isSummary = true), notification("a", group = "g"), notification("b", group = "g"), notification("c")))
        phone.perform(clear("a", "c"))
        phone.removed("a")
        phone.perform(clear("b"))
        assertEquals(listOf("clear [a, c]", "clear [b, summary]"), controls.calls)
    }

    @Test fun pressesOnlyTheButtonThatTheUserSaw() = runTest {
        val phone = notifications()
        phone.connected(controls, listOf(notification("a")))
        assertNull(phone.perform(press(2)).failureOrNull)
        assertEquals("no such button", Failure.FAILURE_CHANGED, phone.perform(press(9)).failureOrNull)
        assertEquals("a button takes no text", Failure.FAILURE_FAILED, phone.perform(press(2, "hi")).failureOrNull)
        assertEquals("a reply needs one", Failure.FAILURE_FAILED, phone.perform(press(1)).failureOrNull)
        phone.posted(notification("a", "b"))
        assertEquals(Failure.FAILURE_CHANGED, phone.perform(press(2)).failureOrNull)
        controls.takesPresses = false
        assertEquals(Failure.FAILURE_FAILED, phone.perform(press(2, seen = "b")).failureOrNull)
        phone.removed("a")
        assertEquals(Failure.FAILURE_GONE, phone.perform(press(2)).failureOrNull)
        assertEquals(listOf("press a 2 null", "press a 2 null"), controls.calls)
    }

    @Test fun aReplyGoesThroughWhileTheChatIsTheSame() = runTest {
        val phone = notifications()
        phone.connected(controls, listOf(notification("a")))
        phone.posted(notification("a", "b"))
        phone.posted(notification("a", "c"))
        assertNull(phone.perform(press(1, "hi")).failureOrNull)
        assertEquals("never seen", Failure.FAILURE_CHANGED, phone.perform(press(1, "hi", seen = "x")).failureOrNull)
        phone.posted(notification("a", "d", conversation = "Boss"))
        assertEquals(Failure.FAILURE_CHANGED, phone.perform(press(1, "hi")).failureOrNull)
        assertEquals(listOf("press a 1 hi"), controls.calls)
    }

    @Test fun whatNeedsAnUnlockedPhoneIsRefusedWhileItIsLocked() = runTest {
        val phone = notifications()
        phone.connected(controls, listOf(notification("a")))
        controls.isPhoneLocked = true
        assertEquals(Failure.FAILURE_LOCKED, phone.perform(press(3)).failureOrNull)
        assertNull(phone.perform(press(1, "hi")).failureOrNull)
        controls.isPhoneLocked = false
        assertNull(phone.perform(press(3)).failureOrNull)
    }

    @Test fun snoozesAndHandsOutPictures() = runTest {
        val phone = notifications()
        phone.connected(controls, listOf(notification("a")))
        assertNull(phone.perform(snooze("a")).failureOrNull)
        assertEquals(Failure.FAILURE_GONE, phone.perform(snooze("b")).failureOrNull)
        assertEquals(listOf("snooze a 900000"), controls.calls)
        assertEquals(ByteString.copyFrom(byteArrayOf(1, 2)), phone.image("picture-a").png)
        assertFalse(phone.image("other").hasPng())
    }

    // Text

    @Test fun textKeepsEmojiAndLinesButNothingThatMisleads() {
        assertEquals("👩‍💻 hi\nthere", printable(" 👩‍💻\u0000 hi\u2028the\u202Ere\u200F ", 100))
        assertEquals("", printable(null, 10))
        assertEquals("null", printable("null", 10))
        assertEquals("😀😀", printable("😀😀😀", 2))
        assertEquals("half a character", "a", printable("a\uD83D", 10))
        assertEquals("مرحبا", printable("مرحبا", 10))
    }

    @Test fun theLargestNotificationIsShortenedUntilItFits() {
        fun emoji(count: Int) = "😀".repeat(count)
        val chat = List(NotificationLimits.MAX_MESSAGES) { chatMessage(emoji(NotificationLimits.MAX_NAME), "$it" + emoji(NotificationLimits.MAX_MESSAGE - 1), 1, false) }
        val choices = List(NotificationLimits.MAX_CHOICES) { emoji(NotificationLimits.MAX_NAME) }
        val largest = notification("a").content.copy {
            title = emoji(NotificationLimits.MAX_TITLE)
            text = emoji(NotificationLimits.MAX_TEXT)
            messages += chat
            actions.clear()
            actions += List(NotificationLimits.MAX_ACTIONS) { notificationAction(it, emoji(NotificationLimits.MAX_NAME), Action.Kind.KIND_REPLY, choices) }
        }
        assertTrue("otherwise this tests nothing", largest.serializedSize > NotificationLimits.MAX_BYTES)
        val size = peerMessage { notificationPosted = largest.fitting() }.serializedSize
        assertTrue("$size", size <= 65_535 - 16)
        assertEquals("the newest stay", chat.last(), largest.fitting().messagesList.last())
    }

    @Test fun theRevisionFollowsTheContentOnly() {
        val content = notification("a").content
        assertEquals(content.contentHash(), content.copy { revision = "x"; alerts = false }.contentHash())
        assertEquals("calculated without this app", "433b9a11831874b3", PeerMessageTest.CHAT.contentHash())
        val others = listOf(
            content.copy { id = "x" }, content.copy { app = notificationApp("x", "Example") }, content.copy { app = notificationApp("com.example", "x") },
            content.copy { app = notificationApp("com.example", "Example", "x") }, content.copy { title = "x" }, content.copy { text = "x" },
            content.copy { avatar = "x" }, content.copy { avatar = "" }, content.copy { time = 9 }, content.copy { clearable = false },
            content.copy { messages += chatMessage(null, "x", 1, false) }, content.copy { messages += chatMessage("", "x", 1, false) },
            content.copy { messages += chatMessage(null, "y", 1, false) }, content.copy { messages += chatMessage(null, "x", 2, false) },
            content.copy { messages += chatMessage(null, "x", 1, true) }, content.copy { actions.clear() },
            content.copy { actions[0] = notificationAction(9, "Reply", Action.Kind.KIND_REPLY) },
            content.copy { actions[0] = notificationAction(1, "x", Action.Kind.KIND_REPLY) },
            content.copy { actions[0] = notificationAction(1, "Reply", Action.Kind.KIND_BUTTON) },
            content.copy { actions[0] = notificationAction(1, "Reply", Action.Kind.KIND_REPLY, listOf("ab")) },
            content.copy { actions[0] = notificationAction(1, "Reply", Action.Kind.KIND_REPLY, listOf("a", "b")) },
            // The same letters, but in another field.
            content.copy { title = "Mayaa"; text = "" }, content.copy { title = "May"; text = "aa" },
        )
        assertEquals("each is different", others.size + 1, (others + content).map { it.contentHash() }.toSet().size)
        assertEquals(NotificationLimits.REVISION_LENGTH, content.contentHash().length)
    }
}
