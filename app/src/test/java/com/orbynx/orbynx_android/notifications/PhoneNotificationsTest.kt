package com.orbynx.orbynx_android.notifications

import com.orbynx.orbynx_android.communication.NotificationCommand
import com.orbynx.orbynx_android.communication.NotificationResult.Failure
import com.orbynx.orbynx_android.communication.NotificationSync
import com.orbynx.orbynx_android.communication.PeerMessage
import com.orbynx.orbynx_android.communication.PhoneNotification
import com.orbynx.orbynx_android.communication.PhoneNotification.Action
import com.orbynx.orbynx_android.shared.printable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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

    private fun id(key: String) = NotificationReader.hash(key.toByteArray(), PhoneNotification.ID_LENGTH)
    private fun revision(text: String) = NotificationReader.hash(text.toByteArray(), PhoneNotification.REVISION_LENGTH)

    private fun notification(
        key: String, text: String = "a", time: Long = 1, alerts: Boolean = true, group: String? = null, isSummary: Boolean = false,
        conversation: String = "Maya", clearable: Boolean = true,
    ) = ActiveNotification(
        key,
        PhoneNotification(
            id(key), revision(text), PhoneNotification.App("com.example", "Example"), "Maya", text, null, emptyList(), time, alerts, clearable,
            listOf(Action(1, "Reply", Action.Kind.REPLY), Action(2, "Read", Action.Kind.BUTTON), Action(3, "Delete", Action.Kind.BUTTON)),
        ),
        mapOf("picture-$key" to byteArrayOf(1, 2)), conversation, setOf(3), group, isSummary,
    )

    private fun TestScope.mac(notifications: PhoneNotifications) = backgroundScope.launch { notifications.updates().collect { received += it } }

    private fun synced(vararg keys: String) = PeerMessage.NotificationsSynced(NotificationSync(true, keys.map(::id)))
    private fun posted(notification: ActiveNotification) = PeerMessage.NotificationPosted(notification.content)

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
        assertEquals(listOf(PeerMessage.NotificationsRemoved(listOf(id("b"))), posted(changed)), taken())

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
            if (it == 24) assertEquals(1, received.count { sent -> (sent as PeerMessage.NotificationPosted).notification.id == id("other") })
        }
        advanceTimeBy(2_000)
        val progress = taken().filterIsInstance<PeerMessage.NotificationPosted>().filter { it.notification.id == id("progress") }
        assertTrue("${progress.size}", progress.size in 5..7)
        assertEquals("the last one always arrives", "49", progress.last().notification.text)
    }

    @Test fun atMostTwoHundredTheNewest() = runTest {
        val phone = notifications()
        phone.connected(controls, (1..250).map { notification("$it", time = it.toLong()) })
        mac(phone)
        advanceTimeBy(1_000)
        val ids = (received.first() as PeerMessage.NotificationsSynced).sync.ids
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
        assertEquals(listOf(PeerMessage.NotificationsRemoved(listOf(id("a"))), posted(summary)), taken())
    }

    @Test fun aQuietUpdateDoesNotHideThatTheFirstAlerts() = runTest {
        val phone = notifications()
        phone.connected(controls, emptyList())
        mac(phone)
        phone.posted(notification("a", "1", alerts = true))
        phone.posted(notification("a", "2", alerts = false))
        advanceTimeBy(1_000)
        assertTrue((taken().last() as PeerMessage.NotificationPosted).notification.alerts)
        advanceTimeBy(5_000)
        phone.posted(notification("a", "3", alerts = false))
        advanceTimeBy(1_000)
        assertTrue(!(taken().last() as PeerMessage.NotificationPosted).notification.alerts)
    }

    // The listener

    @Test fun withoutAccessTheListIsEmptyAndItIsNoticedWhenItChanges() = runTest {
        isAllowed = false
        val phone = notifications()
        mac(phone)
        backgroundScope.launch { phone.keepListening() }
        advanceTimeBy(1_000)
        assertEquals(listOf(PeerMessage.NotificationsSynced(NotificationSync(false, emptyList()))), taken())
        assertEquals(0, requests)
        assertEquals(Failure.NO_ACCESS, phone.perform(clear("a")).failure)

        isAllowed = true
        phone.connected(controls, listOf(notification("a")))
        advanceTimeBy(1_000)
        assertEquals(listOf(synced("a"), posted(notification("a"))), taken())

        isAllowed = false
        phone.disconnected(controls)
        advanceTimeBy(1_000)
        assertEquals(listOf(PeerMessage.NotificationsSynced(NotificationSync(false, emptyList()))), taken())
        assertNull(phone.image("picture-a").png)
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
        assertEquals(Failure.NO_ACCESS, phone.perform(clear("a")).failure)
        phone.disconnected(Controls()) // An old one that ends late.
        phone.connected(controls, listOf(notification("b")))
        advanceTimeBy(30_000)
        assertEquals(3, requests)
        assertEquals(listOf(PeerMessage.NotificationsRemoved(listOf(id("a"))), posted(notification("b"))), taken())
    }

    // Commands

    private fun clear(vararg keys: String) = NotificationCommand.Clear(1, keys.map(::id))
    private fun press(action: Int, text: String? = null, seen: String = "a") = NotificationCommand.Press(1, id("a"), revision(seen), action, text)

    @Test fun clearsExactlyWhatTheUserSaw() = runTest {
        val phone = notifications()
        phone.connected(controls, listOf(notification("a"), notification("b"), notification("c"), notification("fixed", clearable = false)))
        assertNull(phone.perform(clear("a", "c", "gone")).failure)
        assertEquals(Failure.GONE, phone.perform(clear("gone")).failure)
        assertEquals(Failure.FAILED, phone.perform(clear("fixed")).failure)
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
        assertNull(phone.perform(press(2)).failure)
        assertEquals("no such button", Failure.CHANGED, phone.perform(press(9)).failure)
        assertEquals("a button takes no text", Failure.FAILED, phone.perform(press(2, "hi")).failure)
        assertEquals("a reply needs one", Failure.FAILED, phone.perform(press(1)).failure)
        phone.posted(notification("a", "b"))
        assertEquals(Failure.CHANGED, phone.perform(press(2)).failure)
        controls.takesPresses = false
        assertEquals(Failure.FAILED, phone.perform(press(2, seen = "b")).failure)
        phone.removed("a")
        assertEquals(Failure.GONE, phone.perform(press(2)).failure)
        assertEquals(listOf("press a 2 null", "press a 2 null"), controls.calls)
    }

    @Test fun aReplyGoesThroughWhileTheChatIsTheSame() = runTest {
        val phone = notifications()
        phone.connected(controls, listOf(notification("a")))
        phone.posted(notification("a", "b"))
        phone.posted(notification("a", "c"))
        assertNull(phone.perform(press(1, "hi")).failure)
        assertEquals("never seen", Failure.CHANGED, phone.perform(press(1, "hi", seen = "x")).failure)
        phone.posted(notification("a", "d", conversation = "Boss"))
        assertEquals(Failure.CHANGED, phone.perform(press(1, "hi")).failure)
        assertEquals(listOf("press a 1 hi"), controls.calls)
    }

    @Test fun whatNeedsAnUnlockedPhoneIsRefusedWhileItIsLocked() = runTest {
        val phone = notifications()
        phone.connected(controls, listOf(notification("a")))
        controls.isPhoneLocked = true
        assertEquals(Failure.LOCKED, phone.perform(press(3)).failure)
        assertNull(phone.perform(press(1, "hi")).failure)
        controls.isPhoneLocked = false
        assertNull(phone.perform(press(3)).failure)
    }

    @Test fun snoozesAndHandsOutPictures() = runTest {
        val phone = notifications()
        phone.connected(controls, listOf(notification("a")))
        assertNull(phone.perform(NotificationCommand.Snooze(1, id("a"), 15)).failure)
        assertEquals(Failure.GONE, phone.perform(NotificationCommand.Snooze(1, id("b"), 15)).failure)
        assertEquals(listOf("snooze a 900000"), controls.calls)
        assertEquals("AQI=", phone.image("picture-a").png)
        assertNull(phone.image("other").png)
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
        val escaped = "\\".repeat(PhoneNotification.MAX_TEXT)
        val emoji = "😀".repeat(PhoneNotification.MAX_MESSAGE)
        val chat = List(PhoneNotification.MAX_MESSAGES) { PhoneNotification.Message("Maya", "😀$it$emoji".take(2_000), 1, false) }
        val largest = notification("a").content.copy(title = "\\".repeat(200), text = "😀".repeat(4_000), messages = chat)
        for (content in listOf(largest, largest.copy(text = escaped))) {
            val size = PeerMessage.NotificationPosted(content.fitting()).encode().size
            assertTrue("$size", size <= PhoneNotification.MAX_BYTES)
        }
        assertEquals("the newest stay", chat.last(), largest.fitting().messages.last())
    }

    @Test fun theRevisionFollowsTheContentOnly() {
        val content = notification("a").content
        assertEquals(content.contentHash(), content.copy(revision = "x", alerts = false).contentHash())
        assertTrue(content.contentHash() != content.copy(text = "other").contentHash())
        assertEquals(PhoneNotification.REVISION_LENGTH, content.contentHash().length)
    }
}
