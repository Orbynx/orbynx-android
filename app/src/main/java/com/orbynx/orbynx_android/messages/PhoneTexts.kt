package com.orbynx.orbynx_android.messages

import com.orbynx.orbynx_android.communication.MAX_PAGE_ITEMS
import com.orbynx.orbynx_android.communication.PhotoLimits
import com.orbynx.orbynx_android.communication.TextLimits
import com.orbynx.orbynx_android.communication.contactsMessage
import com.orbynx.orbynx_android.communication.conversationsMessage
import com.orbynx.orbynx_android.communication.cursorOrNull
import com.orbynx.orbynx_android.communication.firstPage
import com.orbynx.orbynx_android.communication.listFailed
import com.orbynx.orbynx_android.communication.textsMessage
import com.orbynx.orbynx_android.shared.printable
import com.orbynx.protocol.ContactListRequest
import com.orbynx.protocol.Conversation
import com.orbynx.protocol.ConversationKt
import com.orbynx.protocol.ConversationListRequest
import com.orbynx.protocol.FileListFailure.Reason
import com.orbynx.protocol.MarkReadRequest
import com.orbynx.protocol.PageRequest
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import com.orbynx.protocol.PhoneContact
import com.orbynx.protocol.SendTextRequest
import com.orbynx.protocol.SendTextResult
import com.orbynx.protocol.TextListRequest
import com.orbynx.protocol.TextMessage
import com.orbynx.protocol.TextsChange
import com.orbynx.protocol.conversation
import com.orbynx.protocol.phoneContact
import com.orbynx.protocol.sendTextResult
import com.orbynx.protocol.textMessage
import com.orbynx.protocol.textsChange
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transform

/** What is known about a stored text without its content, which would be slow to read for all of them. */
data class StoredText(
    val id: Long,
    /** The conversation it is in. */
    val thread: Long,
    /** The other side, as the system stored it. */
    val number: String,
    /** Unix milliseconds. */
    val time: Long,
    val mine: Boolean,
    /** Unspecified if it arrived or was sent. */
    val state: TextMessage.State = TextMessage.State.STATE_UNSPECIFIED,
    val isUnread: Boolean = false,
)

/** The texts and contacts that the system keeps. Everything is blocking, and `null` means that it can't be read. */
interface TextStore {
    /** Whether this phone's user lets Orbynx read and send texts. */
    fun isAllowed(): Boolean

    /** In any order, without drafts. All of them, or those of one conversation. */
    fun texts(thread: Long? = null): List<StoredText>?

    /** The content of texts, by id. */
    fun contents(ids: List<Long>): Map<Long, String>?

    /** The ids of the texts whose content has [query] in it. */
    fun search(query: String): Set<Long>?

    /** Every number of every contact. */
    fun contacts(): List<PhoneContact>?

    /** The conversation with a number. */
    fun thread(number: String): Long?

    /** Whenever something may have changed. It never fails. */
    fun changes(): Flow<Unit>
}

/**
 * Up to where Macs have seen each conversation. The system lets only the app
 * for texts mark them as read, so Orbynx remembers it by itself, also after a
 * restart. It holds no names, numbers or texts.
 */
interface ReadMarks {
    operator fun get(thread: Long): String?
    operator fun set(thread: Long, position: String)
}

/**
 * This phone's SMS: lists and searches the conversations, and sends new ones.
 * Pictures and group chats (MMS) and RCS chats are not part of it.
 *
 * Names, numbers and texts are private: never log them.
 */
class PhoneTexts(
    private val store: TextStore,
    private val marks: ReadMarks,
    /** Sends one text, and returns why it failed. */
    private val send: suspend (number: String, text: String) -> SendTextResult.Failure?,
) {
    private val access = MutableStateFlow(false)

    /** A Mac's user has read something. */
    private val marked = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The system doesn't tell when the user allows it. Call it when that may have happened. */
    fun checkAccess(): Boolean = store.isAllowed().also { access.value = it }

    /** Now, and after every change, but not more often than a Mac can follow. Never fails. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun changes(): Flow<TextsChange> = flow {
        checkAccess()
        emitAll(
            access.flatMapLatest { isAllowed ->
                if (!isAllowed) return@flatMapLatest flowOf(textsChange { this.access = false })
                merge(store.changes(), marked).onStart { emit(Unit) }.conflate().transform {
                    emit(textsChange { this.access = true })
                    delay(PAUSE_MILLIS)
                }
            },
        )
    }

    /** Blocking. Always has an answer to a request for a list of conversations, texts or contacts. */
    fun answer(request: PeerMessage): PeerMessage = when (request.contentCase) {
        ContentCase.LIST_CONVERSATIONS -> conversations(request.listConversations)
        ContentCase.LIST_TEXTS -> texts(request.listTexts)
        ContentCase.LIST_CONTACTS -> contacts(request.listContacts)
        else -> error("Not a request for a list")
    }

    /** Blocking. Always has an answer: `conversations` or `filesFailed`. */
    fun conversations(request: ConversationListRequest): PeerMessage = answer(request.id) {
        val query = cleanedQuery(request.query)
        val names = ContactNames(store.contacts().orEmpty()) // Without the contacts, there are only numbers.
        val found = if (query == null) null else store.search(query) ?: return@answer null
        val all = (store.texts() ?: return@answer null).groupBy { it.thread }.values.mapNotNull { texts ->
            val recipients = recipients(texts, names)
            val shown = when {
                found == null -> texts
                else -> texts.filter { it.id in found }.ifEmpty { texts.takeIf { recipients.any { it.matches(query.orEmpty()) } } }
            }
            shown?.maxByOrNull { it.position }?.let { Thread(it, recipients, unread(texts)) }
        }.sortedByDescending { it.position }
        val rest = all.after(request.page) { it.position } ?: return@answer null
        val contents = store.contents(rest.take(request.page).map { it.text.id }) ?: return@answer null
        val page = firstPage(rest, request.page, all.size, { it.position.toString() }) {
            conversation {
                id = it.text.thread.toString()
                recipients += it.recipients
                text = it.text.withContent(contents)
                unread = it.unread
                canReply = it.recipients.size == 1 && PhoneNumbers.canBeSentTo(it.recipients.single().number)
            }
        }
        conversationsMessage(request.id, page)
    }

    /** Blocking. Always has an answer: `texts` or `filesFailed`. A conversation that is gone is empty. */
    fun texts(request: TextListRequest): PeerMessage = answer(request.id) {
        val thread = request.conversation.toLongOrNull()
        val all = if (thread == null) emptyList() else store.texts(thread)?.sortedByDescending { it.position } ?: return@answer null
        val rest = all.after(request.page) { it.position } ?: return@answer null
        val contents = store.contents(rest.take(request.page).map { it.id }) ?: return@answer null
        val page = firstPage(rest, request.page, all.size, { it.position.toString() }) { it.withContent(contents) }
        textsMessage(request.id, page)
    }

    /** Blocking. Always has an answer: `contacts` or `filesFailed`. */
    fun contacts(request: ContactListRequest): PeerMessage {
        val query = cleanedQuery(request.query)
        val stored = store.contacts() ?: return listFailed(request.id, Reason.REASON_NO_ACCESS)
        val all = stored.mapNotNull(::cleaned)
            .filter { query == null || it.name.contains(query, ignoreCase = true) || PhoneNumbers.matches(it.number, query) }
            // Chat apps add every contact a second time.
            .distinctBy { it.name to PhoneNumbers.key(it.number) }
            .sortedWith(BY_NAME)
        val rest = request.page.cursorOrNull?.let { cursor ->
            val last = contact(cursor.substringBefore('\n'), cursor.substringAfter('\n'))
            all.filter { BY_NAME.compare(it, last) > 0 }
        } ?: all
        val page = firstPage(rest, request.page, all.size, { "${it.name}\n${it.number}" }) { it }
        return contactsMessage(request.id, page)
    }

    /** Blocking. A mark never goes back, and one for a text that is gone changes nothing. */
    fun markRead(request: MarkReadRequest) {
        val thread = request.conversation.toLongOrNull() ?: return
        val seen = store.texts(thread)?.find { it.id.toString() == request.text }?.position ?: return
        synchronized(marks) { // Several Macs may do this at once.
            val last = marks[thread]?.let(Position::parse)
            if (last != null && seen <= last) return
            marks[thread] = seen.toString()
        }
        marked.tryEmit(Unit)
    }

    /** How many texts of one conversation neither this phone's app for texts nor a Mac has shown. */
    private fun unread(texts: List<StoredText>): Int {
        val seen = marks[texts.first().thread]?.let(Position::parse)
        return texts.count { it.isUnread && (seen == null || it.position > seen) }
    }

    /** Sends a valid request. It always has an answer, after the mobile network has said something. */
    suspend fun send(request: SendTextRequest): SendTextResult {
        val why = if (store.isAllowed()) send(request.to, request.text) else SendTextResult.Failure.FAILURE_NO_ACCESS
        val thread = if (why == null) store.thread(request.to) else null
        return sendTextResult {
            this.request = request.request
            thread?.let { conversation = it.toString() }
            why?.let { failure = it }
        }
    }

    /** `null` from [make] means that it can't be read. */
    private inline fun answer(id: Int, make: () -> PeerMessage?): PeerMessage {
        if (!store.isAllowed()) return listFailed(id, Reason.REASON_NO_ACCESS)
        return make() ?: listFailed(id, Reason.REASON_UNREADABLE)
    }

    private class Thread(
        /** The one to show. */
        val text: StoredText,
        val recipients: List<Conversation.Recipient>,
        val unread: Int,
    ) {
        val position = Position(text.time, text.thread)
    }

    /** One text to several numbers is stored once for each of them. */
    private fun recipients(texts: List<StoredText>, names: ContactNames): List<Conversation.Recipient> =
        texts.sortedByDescending { it.position }.distinctBy { PhoneNumbers.key(it.number) }.take(TextLimits.MAX_RECIPIENTS).map {
            ConversationKt.recipient {
                number = printable(it.number, TextLimits.MAX_NAME).ifEmpty { "Unknown" }
                printable(names.name(it.number), TextLimits.MAX_NAME).ifEmpty { null }?.let { known -> name = known }
            }
        }

    private fun Conversation.Recipient.matches(query: String) =
        name.contains(query, ignoreCase = true) || PhoneNumbers.matches(number, query)

    private fun StoredText.withContent(contents: Map<Long, String>): TextMessage {
        val stored = this
        return textMessage {
            id = stored.id.toString()
            text = printable(contents[stored.id], TextLimits.MAX_LENGTH)
            time = (stored.time / 1_000).coerceIn(0, PhotoLimits.MAX_TIME)
            mine = stored.mine
            state = stored.state
        }
    }

    /** `null` if no text can be sent to it. */
    private fun cleaned(contact: PhoneContact): PhoneContact? {
        // No line breaks, because the cursor has one.
        val name = printable(contact.name, TextLimits.MAX_NAME).replace('\n', ' ')
        val number = printable(contact.number, TextLimits.MAX_NAME).replace('\n', ' ')
        if (name.isEmpty() || !PhoneNumbers.canBeSentTo(number)) return null
        return contact(name, number, printable(contact.type, TextLimits.MAX_NAME))
    }

    private fun contact(name: String, number: String, type: String = ""): PhoneContact = phoneContact {
        this.name = name
        this.number = number
        if (type.isNotEmpty()) this.type = type
    }

    /** `null` if there is none. */
    private fun cleanedQuery(query: String) = printable(query, TextLimits.MAX_QUERY).ifEmpty { null }

    private fun <T> List<T>.take(request: PageRequest) = take(request.limit.coerceIn(1, MAX_PAGE_ITEMS))

    /** What comes after the page before. `null` for a cursor that this phone never sent. */
    private fun <T> List<T>.after(request: PageRequest, position: (T) -> Position): List<T>? {
        val last = Position.parse(request.cursorOrNull ?: return this) ?: return null
        // By position, not by number: a new text comes first and moves all others.
        return filter { position(it) < last }
    }

    /** Where something belongs in time. Written as text, it is the cursor of a page. */
    private data class Position(val time: Long, val id: Long) : Comparable<Position> {
        override fun compareTo(other: Position) = compareValuesBy(this, other, { it.time }, { it.id })
        override fun toString() = "$time:$id"

        companion object {
            fun parse(text: String): Position? {
                val time = text.substringBefore(':', "").toLongOrNull() ?: return null
                return Position(time, text.substringAfter(':').toLongOrNull() ?: return null)
            }
        }
    }

    private val StoredText.position get() = Position(time, id)

    private companion object {
        /** Sending one text changes the list several times in a row. */
        const val PAUSE_MILLIS = 500L

        val BY_NAME = compareBy(String.CASE_INSENSITIVE_ORDER, PhoneContact::getName).thenBy { it.name }.thenBy { it.number }
    }
}
