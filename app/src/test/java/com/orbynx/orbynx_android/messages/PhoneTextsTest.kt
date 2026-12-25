package com.orbynx.orbynx_android.messages

import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.TextLimits
import com.orbynx.orbynx_android.communication.contactListRequest
import com.orbynx.orbynx_android.communication.conversationListRequest
import com.orbynx.orbynx_android.communication.fileListFailure
import com.orbynx.orbynx_android.communication.markReadRequest
import com.orbynx.orbynx_android.communication.page
import com.orbynx.orbynx_android.communication.pageRequest
import com.orbynx.orbynx_android.communication.phoneContact
import com.orbynx.orbynx_android.communication.recipient
import com.orbynx.orbynx_android.communication.sendTextRequest
import com.orbynx.orbynx_android.communication.sendTextResult
import com.orbynx.orbynx_android.communication.textListRequest
import com.orbynx.orbynx_android.communication.textMessage
import com.orbynx.protocol.Conversation
import com.orbynx.protocol.FileListFailure.Reason
import com.orbynx.protocol.PhoneContact
import com.orbynx.protocol.SendTextResult
import com.orbynx.protocol.TextMessage
import com.orbynx.protocol.TextsChange
import com.orbynx.protocol.peerMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneTextsTest {
    /** The texts of a made-up phone. */
    private class FakeStore : TextStore {
        var allowed = true
        var broken = false
        val texts = ArrayList<StoredText>()
        val contents = HashMap<Long, String>()
        var contacts: List<PhoneContact>? = emptyList()
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 100)

        /** The ids whose content was read. */
        val read = ArrayList<Long>()

        override fun isAllowed() = allowed
        override fun texts(thread: Long?) = texts.filter { thread == null || it.thread == thread }.takeIf { !broken }
        override fun contents(ids: List<Long>) = contents.filterKeys { it in ids }.also { read += ids }.takeIf { !broken }
        override fun search(query: String) = contents.filterValues { it.contains(query, ignoreCase = true) }.keys.takeIf { !broken }
        override fun contacts() = contacts
        override fun thread(number: String) = texts.firstOrNull { it.number == number }?.thread
        override fun changes() = changes

        fun add(
            id: Long, thread: Long, number: String, text: String = "Text $id", time: Long = id, mine: Boolean = false, isUnread: Boolean = false,
            state: TextMessage.State = TextMessage.State.STATE_UNSPECIFIED,
        ) {
            texts += StoredText(id, thread, number, time * 1_000, mine, state, isUnread)
            contents[id] = text
        }
    }

    /** Survives a restart of the app, like the preferences. */
    private class FakeMarks : ReadMarks {
        val saved = HashMap<Long, String>()
        override fun get(thread: Long) = saved[thread]
        override fun set(thread: Long, position: String) = saved.set(thread, position)
    }

    private val store = FakeStore()
    private val marks = FakeMarks()
    private val sent = ArrayList<Pair<String, String>>()
    private var failure: SendTextResult.Failure? = null
    private val texts = PhoneTexts(store, marks) { number, text ->
        sent += number to text
        failure
    }

    private fun conversations(query: String? = null, limit: Int = 100, cursor: String? = null): Page<Conversation> =
        texts.conversations(conversationListRequest(7, pageRequest(limit, cursor), query)).conversations.also { assertEquals(7, it.id) }.page

    private fun texts(conversation: String, limit: Int = 100, cursor: String? = null): Page<TextMessage> =
        texts.texts(textListRequest(8, conversation, pageRequest(limit, cursor))).texts.also { assertEquals(8, it.id) }.page

    private fun contacts(query: String? = null, limit: Int = 100, cursor: String? = null): Page<PhoneContact> =
        texts.contacts(contactListRequest(9, pageRequest(limit, cursor), query)).contacts.also { assertEquals(9, it.id) }.page

    private fun <T> allPages(first: Page<T>, next: (String) -> Page<T>) = generateSequence(first) { it.next?.let(next) }.toList()

    private fun fillInbox() {
        store.contacts = listOf(phoneContact("Maya Chen", "098765 43210"))
        store.add(1, thread = 1, "+919876543210", "Dinner at seven?")
        store.add(2, thread = 2, "AD-MYBANK", "Your code is 1234", isUnread = true)
        store.add(3, thread = 1, "9876543210", "Yes!", mine = true)
        store.add(4, thread = 3, "+15550100", "Dinner is ready", isUnread = true)
        store.add(5, thread = 3, "+15550100", "Hello?", isUnread = true)
    }

    // Conversations

    @Test fun theNewestConversationComesFirst() {
        fillInbox()
        val page = conversations()
        assertEquals(listOf("3", "1", "2"), page.items.map { it.id })
        assertEquals(listOf("Hello?", "Yes!", "Your code is 1234"), page.items.map { it.text.text })
        assertEquals(listOf(2, 0, 1), page.items.map { it.unread })
        assertEquals(listOf(true, true, false), page.items.map { it.canReply })
        assertEquals("one number, written in two ways", listOf(recipient("9876543210", "Maya Chen")), page.items[1].recipientsList)
        assertEquals(recipient("AD-MYBANK"), page.items[2].recipientsList.single())
        assertEquals(3, page.total)
        assertNull(page.next)
        assertEquals("only the content that is shown is read", listOf(5L, 3L, 2L), store.read)
    }

    @Test fun withoutTheContactsThereAreOnlyNumbers() {
        fillInbox()
        store.contacts = null
        assertTrue(conversations().items.all { !it.recipientsList.single().hasName() })
    }

    @Test fun aTextToSeveralIsOneConversationWithoutAReply() {
        for (id in 1L..25) store.add(id, thread = 1, number = "${5550100 + id}", mine = true)
        val conversation = conversations().items.single()
        assertEquals(TextLimits.MAX_RECIPIENTS, conversation.recipientsCount)
        assertEquals(false, conversation.canReply)
    }

    @Test fun searchesNamesNumbersAndTexts() {
        fillInbox()
        assertEquals(listOf("3" to "Dinner is ready", "1" to "Dinner at seven?"), conversations("dinner").items.map { it.id to it.text.text })
        assertEquals("the name shows the newest text", listOf("1" to "Yes!"), conversations(" maya ").items.map { it.id to it.text.text })
        assertEquals(listOf("1"), conversations("98765 432").items.map { it.id })
        assertEquals(listOf("2"), conversations("mybank").items.map { it.id })
        assertEquals("unread ones count as before", 2, conversations("dinner").items.first().unread)
        assertTrue(conversations("nothing").items.isEmpty())
        assertEquals("an empty search is none", 3, conversations(" ").items.size)
    }

    @Test fun thePagesOfTheConversationsHaveEverythingOnce() {
        for (id in 1L..25) store.add(id, thread = id, number = "${5550100 + id}", time = id / 4)
        val pages = allPages(conversations(limit = 10)) { conversations(limit = 10, cursor = it) }
        assertEquals(listOf(10, 10, 5), pages.map { it.items.size })
        assertEquals((25 downTo 1).map { "$it" }, pages.flatMap { it.items }.map { it.id })
    }

    // Texts

    @Test fun listsTheTextsOfOneConversation() {
        fillInbox()
        store.add(6, thread = 1, "9876543210", "Late", mine = true, state = TextMessage.State.STATE_FAILED)
        assertEquals(
            listOf(textMessage("6", "Late", 6, true, TextMessage.State.STATE_FAILED), textMessage("3", "Yes!", 3, true), textMessage("1", "Dinner at seven?", 1, false)),
            texts("1").items,
        )
        for (gone in listOf("99", "", "x")) assertEquals(Page(emptyList<TextMessage>(), total = 0), texts(gone))
    }

    @Test fun aNewTextMovesNoOthersToAnotherPage() {
        for (id in 1L..6) store.add(id, 1, "5550100")
        val first = texts("1", limit = 3)
        assertEquals(listOf("6", "5", "4"), first.items.map { it.id })
        store.add(7, 1, "5550100")
        store.texts.removeAll { it.id == 4L }
        assertEquals(listOf("3", "2", "1"), texts("1", 3, first.next).items.map { it.id })
    }

    /** Anyone can write to this phone, and the Mac would end the session for a text outside the contract. */
    @Test fun strangeTextsAreMadeValidAndFitInOneFrame() {
        for (id in 1L..200) store.add(id, 1, "\n", "\u202E" + "é".repeat(5_000), time = if (id == 200L) Long.MAX_VALUE / 1_000 else -id)
        val answer = texts.texts(textListRequest(1, "1", pageRequest(200)))
        assertTrue(answer.serializedSize <= 65_000)
        val page = answer.texts.page
        assertTrue(page.next != null && page.items.size > 1)
        assertTrue(page.items.all { it.text == "é".repeat(TextLimits.MAX_LENGTH) && it.time in 0..253_402_300_799 })
        val conversation = conversations().items.single()
        assertEquals("Unknown" to false, conversation.recipientsList.single().number to conversation.canReply)
    }

    @Test fun saysWhyThereIsNothing() {
        fillInbox()
        for (cursor in listOf("x", "1", "a:b")) {
            assertEquals(failed(8, Reason.REASON_UNREADABLE), texts.texts(textListRequest(8, "1", pageRequest(100, cursor))))
        }
        store.broken = true
        assertEquals(failed(7, Reason.REASON_UNREADABLE), texts.conversations(conversationListRequest(7, pageRequest(100))))
        assertEquals(failed(7, Reason.REASON_UNREADABLE), texts.conversations(conversationListRequest(7, pageRequest(100), "a")))
        assertEquals(failed(8, Reason.REASON_UNREADABLE), texts.answer(peerMessage { listTexts = textListRequest(8, "1", pageRequest(100)) }))
        store.allowed = false
        assertEquals(failed(7, Reason.REASON_NO_ACCESS), texts.answer(peerMessage { listConversations = conversationListRequest(7, pageRequest(100)) }))
        store.contacts = null
        assertEquals(failed(9, Reason.REASON_NO_ACCESS), texts.answer(peerMessage { listContacts = contactListRequest(9, pageRequest(100)) }))
    }

    private fun failed(id: Int, reason: Reason) = peerMessage { filesFailed = fileListFailure(id, reason) }

    // Contacts

    @Test fun listsContactsByNameWithoutDoubles() {
        store.contacts = listOf(
            phoneContact("maya", "+91 98765 43210", "Mobile"), phoneContact("Ana", "5550101", "Home"), phoneContact("maya", "9876543210", "WhatsApp"),
            phoneContact("maya", "5550102"), phoneContact("", "5550103"), phoneContact("Code", "*123#"), phoneContact("Zoë\nB", "5550104"),
        )
        assertEquals(
            listOf(phoneContact("Ana", "5550101", "Home"), phoneContact("maya", "+91 98765 43210", "Mobile"), phoneContact("maya", "5550102"), phoneContact("Zoë B", "5550104")),
            contacts().items,
        )
        assertEquals(listOf("Ana"), contacts("AN").items.map { it.name })
        assertEquals(listOf("maya"), contacts("98765").items.map { it.name })
    }

    @Test fun thePagesOfTheContactsHaveEverythingOnce() {
        store.contacts = (1..25).map { phoneContact(if (it % 2 == 0) "Ana" else "ana", "${5550100 + it}") }
        val pages = allPages(contacts(limit = 10)) { contacts(limit = 10, cursor = it) }
        assertEquals(listOf(10, 10, 5), pages.map { it.items.size })
        assertEquals(25, pages.flatMap { it.items }.toSet().size)
    }

    // Sending

    @Test fun sendsAText() = runTest {
        fillInbox()
        assertEquals(sendTextResult(1, conversation = "3"), texts.send(sendTextRequest(1, "+15550100", "Hi")))
        assertEquals(sendTextResult(2), texts.send(sendTextRequest(2, "+15550199", "New")))
        failure = SendTextResult.Failure.FAILURE_NO_SERVICE
        assertEquals(sendTextResult(3, failure = failure), texts.send(sendTextRequest(3, "+15550100", "Hi")))
        assertEquals(listOf("+15550100" to "Hi", "+15550199" to "New", "+15550100" to "Hi"), sent)

        store.allowed = false
        assertEquals(sendTextResult(4, failure = SendTextResult.Failure.FAILURE_NO_ACCESS), texts.send(sendTextRequest(4, "+15550100", "Hi")))
        assertEquals("never without access", 3, sent.size)
    }

    // Read on a Mac

    private fun unread(texts: PhoneTexts = this.texts) =
        texts.conversations(conversationListRequest(1, pageRequest(100))).conversations.page.items.associate { it.id to it.unread }

    @Test fun whatAMacHasShownIsReadAlsoAfterARestart() {
        fillInbox()
        assertEquals(mapOf("3" to 2, "1" to 0, "2" to 1), unread())
        texts.markRead(markReadRequest("3", "5"))
        assertEquals(mapOf("3" to 0, "1" to 0, "2" to 1), unread())
        assertEquals("the app was restarted", 0, unread(PhoneTexts(store, marks) { _, _ -> null })["3"])

        store.add(6, thread = 3, "+15550100", "Are you there?", isUnread = true)
        assertEquals("only the new one", 1, unread()["3"])
    }

    /** One that arrived meanwhile was not on the Mac's screen yet. */
    @Test fun onlyTextsUpToTheSeenOneAreRead() {
        fillInbox()
        texts.markRead(markReadRequest("3", "4"))
        assertEquals(1, unread()["3"])
        texts.markRead(markReadRequest("3", "5"))
        texts.markRead(markReadRequest("3", "4")) // Another Mac is behind.
        assertEquals("it never goes back", 0, unread()["3"])
    }

    @Test fun aMarkForATextThatIsNotThereChangesNothing() {
        fillInbox()
        for ((conversation, text) in listOf("3" to "2", "3" to "99", "9" to "5", "a" to "5", "3" to "a")) {
            texts.markRead(markReadRequest(conversation, text))
        }
        store.broken = true
        texts.markRead(markReadRequest("3", "5"))
        store.broken = false
        assertTrue(marks.saved.isEmpty())
        assertEquals(2, unread()["3"])
    }

    @Test fun everyMacIsToldThatSomethingWasReadButOnlyOnce() = runTest {
        fillInbox()
        val told = ArrayList<TextsChange>()
        backgroundScope.launch { texts.changes().collect(told::add) }
        advanceTimeBy(1_000)
        assertEquals(1, told.size)
        texts.markRead(markReadRequest("3", "5"))
        advanceTimeBy(1_000)
        assertEquals(2, told.size)
        // Otherwise a Mac that marks after each change would do it forever.
        texts.markRead(markReadRequest("3", "5"))
        advanceTimeBy(1_000)
        assertEquals(2, told.size)
    }

    // Changes

    @Test fun tellsMacsAboutChangesButNotTooOften() = runTest {
        val told = ArrayList<Pair<Long, Boolean>>()
        backgroundScope.launch { texts.changes().collect { told += currentTime to it.access } }
        runCurrent()
        assertEquals(listOf(0L to true), told)
        repeat(20) { store.changes.tryEmit(Unit) }
        advanceTimeBy(5_000)
        assertEquals("all of them at once", listOf(0L to true, 500L to true), told)
        store.changes.tryEmit(Unit)
        runCurrent()
        assertEquals(5_000L to true, told.last())
    }

    @Test fun tellsMacsWhenTheUserAllowsIt() = runTest {
        store.allowed = false
        val told = ArrayList<Boolean>()
        backgroundScope.launch { texts.changes().collect { told += it.access } }
        runCurrent()
        texts.checkAccess()
        advanceTimeBy(1_000)
        assertEquals(listOf(false), told)
        store.allowed = true
        assertTrue(texts.checkAccess())
        advanceTimeBy(1_000)
        assertEquals(listOf(false, true), told)
    }
}
