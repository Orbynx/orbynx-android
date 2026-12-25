package com.orbynx.orbynx_android.communication

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.text.BreakIterator
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What a device says about itself. Untrusted until [isValid]. */
@Serializable
data class DeviceDescription(
    val id: String,
    val name: String,
    val model: String,
    val os: String,
    /** `phone` or `tablet` from Android, `computer` from a Mac. */
    val kind: String,
) {
    /** Whether every field follows the rules that both apps check. */
    fun isValid(expectedKind: String): Boolean =
        DEVICE_ID.matches(id) && kind == expectedKind && listOf(name, model, os).all(::isValidText)

    companion object {
        /** Longest accepted name, model or operating system, in characters as a person counts them. */
        const val MAX_TEXT_LENGTH = 100

        /** Control characters and invisible formatting, which could hide or reorder text on screen. */
        fun isControl(codePoint: Int): Boolean =
            Character.getType(codePoint).toByte().let { it == Character.CONTROL || it == Character.FORMAT }

        private fun isValidText(text: String): Boolean {
            val trimmed = text.trim()
            return trimmed.isNotEmpty() && trimmed.codePoints().noneMatch(::isControl) && characterCount(trimmed) <= MAX_TEXT_LENGTH
        }

        /** An emoji counts as one, as it does on the Mac. */
        private fun characterCount(text: String): Int {
            val characters = BreakIterator.getCharacterInstance().apply { setText(text) }
            return generateSequence { characters.next().takeIf { it != BreakIterator.DONE } }.count()
        }
    }
}

// Outside the companion, which the generated serializer also uses.
private val DEVICE_ID = Regex("[A-Za-z0-9._-]{1,128}")

enum class RejectReason {
    /** A user said no, or left the pairing screen. */
    DECLINED,

    /** The session ran out. The Mac's clock decides. */
    EXPIRED,

    /** Anything else, such as a changed identity. */
    REFUSED,
}

/**
 * A message inside a [SecureChannel]: type (1 byte) || JSON body, empty for
 * many types. Only [Data] and [Preview] have bytes instead. Shared contract with the Mac.
 *
 * The `Pair` messages link two devices. The others belong to a session with a
 * linked device. Each is refused in the other place.
 */
sealed interface PeerMessage {
    /** Phone to Mac. */
    data class PairRequest(val sessionId: UUID, val device: DeviceDescription) : PeerMessage

    /** Mac to phone. */
    data class PairDetails(val device: DeviceDescription) : PeerMessage

    /** Phone to Mac: the codes match. */
    data object PairConfirm : PeerMessage

    /** Mac to phone: both users approved. */
    data object PairAccept : PeerMessage

    /** Phone to Mac: this phone saved the Mac. */
    data object PairStored : PeerMessage

    /** Either way. */
    data class PairReject(val reason: RejectReason) : PeerMessage

    /** Either way: the first message of a session. The sender trusts the other device. */
    data class Hello(val device: DeviceDescription) : PeerMessage

    /** Mac to phone, to check that the phone is still there. */
    data object Ping : PeerMessage

    /** Phone to Mac: the answer to [Ping]. */
    data object Pong : PeerMessage

    /** Either way: the sender does not trust the other device, or no longer does. */
    data object NotLinked : PeerMessage

    /**
     * Mac to phone: send the current value of each [Topic] now, and again
     * whenever it changes. It replaces the last subscription. Unknown topics
     * are ignored.
     */
    data class Subscribe(val topics: List<String>) : PeerMessage

    /** Phone to Mac, if it subscribed to [Topic.BATTERY]. */
    data class Battery(val status: BatteryStatus) : PeerMessage

    /** Phone to Mac, if it subscribed to [Topic.SCREEN_TIME]. */
    data class ScreenTimeReport(val screenTime: ScreenTime) : PeerMessage

    /** Mac to phone: one page of a folder. The phone answers each with [Files] or [FilesFailed]. */
    data class ListFiles(val request: FileListRequest) : PeerMessage

    /** Phone to Mac. */
    data class Files(val list: FileList) : PeerMessage

    /** Phone to Mac. */
    data class FilesFailed(val failure: FileListFailure) : PeerMessage

    /**
     * Mac to phone: send a file. The phone answers with [Start], [Data] until
     * the file is complete, and [End], or at any point with [DownloadFailed].
     */
    data class Download(val request: FileDownloadRequest) : PeerMessage

    /** Phone to Mac. */
    data class Start(val start: FileStart) : PeerMessage

    /** Phone to Mac. */
    data class Data(val data: FileData) : PeerMessage

    /** Phone to Mac: every byte was sent. */
    data class End(val id: Int) : PeerMessage

    /** Phone to Mac. */
    data class DownloadFailed(val failure: FileDownloadFailure) : PeerMessage

    /** Mac to phone: stop sending a file. Without an answer. Ignored if it is over already. */
    data class CancelDownload(val id: Int) : PeerMessage

    /** Phone to Mac, if it subscribed to [Topic.NOTIFICATIONS]. The first message of that topic. */
    data class NotificationsSynced(val sync: NotificationSync) : PeerMessage

    /** Phone to Mac: a notification is new, or has changed. */
    data class NotificationPosted(val notification: PhoneNotification) : PeerMessage

    /** Phone to Mac. */
    data class NotificationsRemoved(val ids: List<String>) : PeerMessage

    /** Mac to phone. The phone answers each with a [NotificationAnswer]. */
    data class Command(val command: NotificationCommand) : PeerMessage

    /** Phone to Mac. */
    data class NotificationAnswer(val result: NotificationResult) : PeerMessage

    /** Mac to phone. The phone answers each with an [Image]. */
    data class LoadImage(val request: ImageRequest) : PeerMessage

    /** Phone to Mac. */
    data class Image(val image: NotificationImage) : PeerMessage

    /** Mac to phone: one page of an album, or of all photos. The phone answers each with [Photos] or [FilesFailed]. */
    data class ListPhotos(val request: PhotoListRequest) : PeerMessage

    /** Phone to Mac. */
    data class Photos(val list: PhotoList) : PeerMessage

    /** Mac to phone. The phone answers each with a [Preview], in any order. */
    data class LoadThumbnail(val request: ThumbnailRequest) : PeerMessage

    /** Phone to Mac. */
    data class Preview(val thumbnail: Thumbnail) : PeerMessage

    /** Mac to phone: one page of the albums. The phone answers each with [Albums] or [FilesFailed]. */
    data class ListAlbums(val request: AlbumListRequest) : PeerMessage

    /** Phone to Mac. */
    data class Albums(val list: AlbumList) : PeerMessage

    /** Mac to phone: one page of the conversations. The phone answers each with [Conversations] or [FilesFailed]. */
    data class ListConversations(val request: ConversationListRequest) : PeerMessage

    /** Phone to Mac. */
    data class Conversations(val list: ConversationList) : PeerMessage

    /** Mac to phone: one page of a conversation. The phone answers each with [Texts] or [FilesFailed]. */
    data class ListTexts(val request: TextListRequest) : PeerMessage

    /** Phone to Mac. */
    data class Texts(val list: TextList) : PeerMessage

    /** Mac to phone: one page of the contacts. The phone answers each with [Contacts] or [FilesFailed]. */
    data class ListContacts(val request: ContactListRequest) : PeerMessage

    /** Phone to Mac. */
    data class Contacts(val list: ContactList) : PeerMessage

    /** Mac to phone. The phone answers each with a [TextResult]. */
    data class SendText(val request: SendTextRequest) : PeerMessage

    /** Phone to Mac. */
    data class TextResult(val result: SendTextResult) : PeerMessage

    /** Phone to Mac, if it subscribed to [Topic.TEXTS]. */
    data class TextsChanged(val change: TextsChange) : PeerMessage

    /** Mac to phone, without an answer. */
    data class MarkRead(val request: MarkReadRequest) : PeerMessage

    fun encode(): ByteArray = when (this) {
        is PairRequest -> bytes(0x01, json.encodeToString(PairRequestBody(sessionId.toString(), device)))
        is PairDetails -> bytes(0x02, json.encodeToString(device))
        PairConfirm -> bytes(0x03)
        PairAccept -> bytes(0x04)
        PairStored -> bytes(0x05)
        is PairReject -> bytes(0x06, json.encodeToString(PairRejectBody(reason.name.lowercase())))
        is Hello -> bytes(0x10, json.encodeToString(device))
        Ping -> bytes(0x11)
        Pong -> bytes(0x12)
        NotLinked -> bytes(0x13)
        is Subscribe -> bytes(0x14, json.encodeToString(SubscribeBody(topics)))
        is Battery -> bytes(0x15, json.encodeToString(status))
        is ScreenTimeReport -> bytes(0x16, json.encodeToString(screenTime))
        is ListFiles -> bytes(0x17, json.encodeToString(request))
        is Files -> bytes(0x18, json.encodeToString(list))
        is FilesFailed -> bytes(0x19, json.encodeToString(failure))
        is Download -> bytes(0x1A, json.encodeToString(request))
        is Start -> bytes(0x1B, json.encodeToString(start))
        is Data -> bytes(0x1C, data.id, data.bytes)
        is End -> bytes(0x1D, json.encodeToString(FileIdBody(id)))
        is DownloadFailed -> bytes(0x1E, json.encodeToString(failure))
        is CancelDownload -> bytes(0x1F, json.encodeToString(FileIdBody(id)))
        is NotificationsSynced -> bytes(0x20, json.encodeToString(sync))
        is NotificationPosted -> bytes(0x21, json.encodeToString(notification))
        is NotificationsRemoved -> bytes(0x22, json.encodeToString(NotificationIdsBody(ids)))
        is Command -> when (command) {
            is NotificationCommand.Clear -> bytes(0x23, json.encodeToString(command))
            is NotificationCommand.Press -> bytes(0x24, json.encodeToString(command))
            is NotificationCommand.Snooze -> bytes(0x25, json.encodeToString(command))
        }
        is NotificationAnswer -> bytes(0x26, json.encodeToString(result))
        is LoadImage -> bytes(0x27, json.encodeToString(request))
        is Image -> bytes(0x28, json.encodeToString(image))
        is ListPhotos -> bytes(0x29, json.encodeToString(request))
        is Photos -> bytes(0x2A, json.encodeToString(list))
        is LoadThumbnail -> bytes(0x2B, json.encodeToString(request))
        is Preview -> bytes(0x2C, thumbnail.id, thumbnail.jpeg)
        is ListAlbums -> bytes(0x2D, json.encodeToString(request))
        is Albums -> bytes(0x2E, json.encodeToString(list))
        is ListConversations -> bytes(0x2F, json.encodeToString(request))
        is Conversations -> bytes(0x30, json.encodeToString(list))
        is ListTexts -> bytes(0x31, json.encodeToString(request))
        is Texts -> bytes(0x32, json.encodeToString(list))
        is ListContacts -> bytes(0x33, json.encodeToString(request))
        is Contacts -> bytes(0x34, json.encodeToString(list))
        is SendText -> bytes(0x35, json.encodeToString(request))
        is TextResult -> bytes(0x36, json.encodeToString(result))
        is TextsChanged -> bytes(0x37, json.encodeToString(change))
        is MarkRead -> bytes(0x38, json.encodeToString(request))
    }

    companion object {
        /** Throws [SecureChannelError.UnexpectedMessage] for an unknown type or a malformed body. */
        fun decode(data: ByteArray): PeerMessage = try {
            when (data.firstOrNull()?.toInt()) {
                0x01 -> {
                    val request = json.decodeFromString<PairRequestBody>(body(data))
                    // Lowercase and full length only, as in the QR code.
                    val id = UUID.fromString(request.sid)
                    if (id.toString() != request.sid) throw SecureChannelError.UnexpectedMessage()
                    PairRequest(id, request.device)
                }
                0x02 -> PairDetails(json.decodeFromString(body(data)))
                0x03 -> PairConfirm
                0x04 -> PairAccept
                0x05 -> PairStored
                0x06 -> {
                    val reason = json.decodeFromString<PairRejectBody>(body(data)).reason
                    PairReject(RejectReason.entries.find { it.name.lowercase() == reason } ?: RejectReason.REFUSED)
                }
                0x10 -> Hello(json.decodeFromString(body(data)))
                0x11 -> Ping
                0x12 -> Pong
                0x13 -> NotLinked
                0x14 -> Subscribe(json.decodeFromString<SubscribeBody>(body(data)).topics)
                0x15 -> Battery(json.decodeFromString(body(data)))
                0x16 -> ScreenTimeReport(json.decodeFromString(body(data)))
                0x17 -> ListFiles(json.decodeFromString(body(data)))
                0x18 -> Files(json.decodeFromString(body(data)))
                0x19 -> FilesFailed(json.decodeFromString(body(data)))
                0x1A -> Download(json.decodeFromString(body(data)))
                0x1B -> Start(json.decodeFromString(body(data)))
                0x1C -> {
                    val start = 1 + FileData.ID_LENGTH
                    if (data.size <= start) throw SecureChannelError.UnexpectedMessage()
                    Data(FileData(ByteBuffer.wrap(data).getInt(1), data.copyOfRange(start, data.size)))
                }
                0x1D -> End(json.decodeFromString<FileIdBody>(body(data)).id)
                0x1E -> DownloadFailed(json.decodeFromString(body(data)))
                0x1F -> CancelDownload(json.decodeFromString<FileIdBody>(body(data)).id)
                0x20 -> NotificationsSynced(json.decodeFromString(body(data)))
                0x21 -> NotificationPosted(json.decodeFromString(body(data)))
                0x22 -> NotificationsRemoved(json.decodeFromString<NotificationIdsBody>(body(data)).ids)
                0x23 -> Command(json.decodeFromString<NotificationCommand.Clear>(body(data)))
                0x24 -> Command(json.decodeFromString<NotificationCommand.Press>(body(data)))
                0x25 -> Command(json.decodeFromString<NotificationCommand.Snooze>(body(data)))
                0x26 -> NotificationAnswer(json.decodeFromString(body(data)))
                0x27 -> LoadImage(json.decodeFromString(body(data)))
                0x28 -> Image(json.decodeFromString(body(data)))
                0x29 -> ListPhotos(json.decodeFromString(body(data)))
                0x2A -> Photos(json.decodeFromString(body(data)))
                0x2B -> LoadThumbnail(json.decodeFromString(body(data)))
                0x2C -> {
                    val start = 1 + FileData.ID_LENGTH
                    if (data.size < start) throw SecureChannelError.UnexpectedMessage()
                    Preview(Thumbnail(ByteBuffer.wrap(data).getInt(1), data.copyOfRange(start, data.size)))
                }
                0x2D -> ListAlbums(json.decodeFromString(body(data)))
                0x2E -> Albums(json.decodeFromString(body(data)))
                0x2F -> ListConversations(json.decodeFromString(body(data)))
                0x30 -> Conversations(json.decodeFromString(body(data)))
                0x31 -> ListTexts(json.decodeFromString(body(data)))
                0x32 -> Texts(json.decodeFromString(body(data)))
                0x33 -> ListContacts(json.decodeFromString(body(data)))
                0x34 -> Contacts(json.decodeFromString(body(data)))
                0x35 -> SendText(json.decodeFromString(body(data)))
                0x36 -> TextResult(json.decodeFromString(body(data)))
                0x37 -> TextsChanged(json.decodeFromString(body(data)))
                0x38 -> MarkRead(json.decodeFromString(body(data)))
                else -> throw SecureChannelError.UnexpectedMessage()
            }
        } catch (e: IllegalArgumentException) { // Bad JSON or UUID.
            throw SecureChannelError.UnexpectedMessage(e)
        } catch (e: CharacterCodingException) {
            throw SecureChannelError.UnexpectedMessage(e)
        }
    }
}

@Serializable
private data class PairRequestBody(val sid: String, val device: DeviceDescription)

@Serializable
private data class PairRejectBody(val reason: String)

@Serializable
private data class SubscribeBody(val topics: List<String>)

@Serializable
private data class FileIdBody(val id: Int)

@Serializable
private data class NotificationIdsBody(val ids: List<String>)

/** New fields can be added without breaking older versions. */
private val json = Json { ignoreUnknownKeys = true }

/** How many bytes it takes in a [FileList]. */
fun FileEntry.encodedSize(): Int = json.encodeToString(this).encodeToByteArray().size

/** How many bytes it takes in a [PhotoList]. */
fun Photo.encodedSize(): Int = json.encodeToString(this).encodeToByteArray().size

/** How many bytes it takes in an [AlbumList]. */
fun PhotoAlbum.encodedSize(): Int = json.encodeToString(this).encodeToByteArray().size

/** How many bytes it takes in a [ConversationList]. */
fun Conversation.encodedSize(): Int = json.encodeToString(this).encodeToByteArray().size

/** How many bytes it takes in a [TextList]. */
fun Text.encodedSize(): Int = json.encodeToString(this).encodeToByteArray().size

/** How many bytes it takes in a [ContactList]. */
fun Contact.encodedSize(): Int = json.encodeToString(this).encodeToByteArray().size

private fun bytes(type: Byte, body: String = "") = byteArrayOf(type) + body.toByteArray()

private fun bytes(type: Byte, id: Int, content: ByteArray) =
    ByteBuffer.allocate(1 + FileData.ID_LENGTH + content.size).put(type).putInt(id).put(content).array()

private fun body(data: ByteArray) = data.decodeToString(startIndex = 1, throwOnInvalidSequence = true)
