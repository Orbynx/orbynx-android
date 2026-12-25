package com.orbynx.orbynx_android.communication

import com.orbynx.orbynx_android.communication.BatteryStatus.Source
import com.orbynx.orbynx_android.communication.BatteryStatus.State
import com.orbynx.orbynx_android.communication.FileListFailure.Reason
import java.util.UUID
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same vectors and malformed cases as the Mac's `PeerMessageTests`. */
class PeerMessageTest {
    private fun bytes(type: Int, body: String) = byteArrayOf(type.toByte()) + body.toByteArray()

    private fun assertRefused(data: ByteArray) {
        assertThrows(data.toHexString(), SecureChannelError.UnexpectedMessage::class.java) { PeerMessage.decode(data) }
    }

    @Test fun matchesTheContract() {
        for ((message, type, body) in VECTORS) {
            assertEquals(message, PeerMessage.decode(bytes(type, body)))

            val encoded = message.encode()
            assertEquals(type.toByte(), encoded[0])
            // JSON objects have no key order, so compare the parsed bodies.
            val sent = encoded.decodeToString(startIndex = 1)
            if (body.isEmpty()) assertEquals("", sent)
            else assertEquals(Json.parseToJsonElement(body), Json.parseToJsonElement(sent))
        }
    }

    @Test fun ignoresUnknownFields() {
        assertEquals(PeerMessage.PairReject(RejectReason.EXPIRED), PeerMessage.decode(bytes(6, """{"reason":"expired","later":{"a":[1]}}""")))
    }

    @Test fun readsAnUnknownReasonAsRefused() {
        for (reason in listOf("new-reason", "DECLINED", "")) {
            assertEquals(PeerMessage.PairReject(RejectReason.REFUSED), PeerMessage.decode(bytes(6, """{"reason":"$reason"}""")))
        }
    }

    @Test fun keepsTextThatNeedsEscaping() {
        val device = PHONE.copy(name = "Ana’s \"phone\" \\ 📱\n")
        assertEquals(PeerMessage.PairDetails(device), PeerMessage.decode(PeerMessage.PairDetails(device).encode()))
    }

    /** The largest week the phone can send still fits in one frame, with Noise's 16 bytes. */
    @Test fun aFullWeekOfScreenTimeFitsInAFrame() {
        val app = ScreenTime.App("p".repeat(223), "\uD83D\uDCF1".repeat(ScreenTime.MAX_NAME_LENGTH), 86_400)
        val day = ScreenTime.Day("2026-12-23", 86_400, List(24) { 3_600 }, List(ScreenTime.MAX_APPS) { app })
        val message = PeerMessage.ScreenTimeReport(ScreenTime(true, List(ScreenTime.DAYS) { day }))
        assertTrue(message.encode().size <= 65_535 - 16)
    }

    @Test fun theBytesOfAFileMatchTheContract() {
        val message = PeerMessage.Data(FileData(0x01020305, "hello".toByteArray()))
        val golden = "1c0102030568656c6c6f"
        assertEquals(golden, message.encode().toHexString())
        assertEquals(message, PeerMessage.decode(golden.hexToByteArray()))
        val largest = PeerMessage.Data(FileData(Int.MAX_VALUE, ByteArray(FileData.CHUNK_LENGTH) { it.toByte() }))
        assertEquals(largest, PeerMessage.decode(largest.encode()))
        assertTrue(largest.encode().size <= 65_535 - 16)
    }

    @Test fun theBytesOfAThumbnailMatchTheContract() {
        val message = PeerMessage.Preview(Thumbnail(0x01020305, "hello".toByteArray()))
        val golden = "2c0102030568656c6c6f"
        assertEquals(golden, message.encode().toHexString())
        assertEquals(message, PeerMessage.decode(golden.hexToByteArray()))
        assertEquals("no thumbnail", PeerMessage.Preview(Thumbnail(1, ByteArray(0))), PeerMessage.decode("2c00000001".hexToByteArray()))
        assertTrue(PeerMessage.Preview(Thumbnail(1, ByteArray(Thumbnail.MAX_BYTES))).encode().size <= 65_535 - 16)
    }

    /** The largest list and the largest picture still fit in one frame. */
    @Test fun theLargestNotificationMessagesFitInAFrame() {
        val ids = List(PhoneNotification.MAX_NOTIFICATIONS) { "a".repeat(PhoneNotification.ID_LENGTH) }
        val png = java.util.Base64.getEncoder().encodeToString(ByteArray(NotificationImage.MAX_BYTES))
        for (message in listOf(PeerMessage.NotificationsSynced(NotificationSync(true, ids)), PeerMessage.Image(NotificationImage(ids[0], png)))) {
            assertTrue(message.encode().size <= 65_535 - 16)
        }
    }

    @Test fun commandsOutsideTheContractAreInvalid() {
        assertTrue(NotificationCommand.Clear(1, List(200) { CHAT_ID }).isValid)
        assertTrue(NotificationCommand.Press(1, CHAT_ID, "", 0, "😀".repeat(4_000)).isValid)
        assertTrue(NotificationCommand.Snooze(1, CHAT_ID, 1_440).isValid)
        for (command in listOf(
            NotificationCommand.Clear(1, emptyList()), NotificationCommand.Clear(1, List(201) { CHAT_ID }),
            NotificationCommand.Clear(1, listOf(CHAT_ID.uppercase())), NotificationCommand.Clear(1, listOf("a")),
            NotificationCommand.Press(1, "", "", 0), NotificationCommand.Press(1, CHAT_ID, "", 0, " \n"),
            NotificationCommand.Press(1, CHAT_ID, "", 0, "a".repeat(4_001)),
            NotificationCommand.Snooze(1, CHAT_ID, 0), NotificationCommand.Snooze(1, CHAT_ID, 1_441),
        )) {
            assertFalse("$command", command.isValid)
        }
    }

    @Test fun refusesMalformedMessages() {
        val malformed = listOf(
            0x00 to "", 0x07 to "{}", 0x0F to "", 0x39 to "", 0xFF to "", // unknown types
            0x01 to "", 0x01 to "{}", 0x01 to "not json",
            0x01 to """{"sid":"not-a-uuid","device":$PHONE_JSON}""",
            0x01 to """{"sid":"6F1E2D3C-4B5A-4978-8A6B-5C4D3E2F1A0B","device":$PHONE_JSON}""", // uppercase
            0x01 to """{"sid":"1-1-1-1-1","device":$PHONE_JSON}""", // `UUID.fromString` accepts it
            0x02 to """{"id":"phone-1"}""",
            0x02 to """{"id":1,"name":"a","model":"b","os":"c","kind":"phone"}""",
            0x02 to """{"id":null,"name":"a","model":"b","os":"c","kind":"phone"}""",
            0x02 to "$PHONE_JSON{}",
            0x06 to "", 0x06 to "{}",
            0x10 to "", 0x10 to """{"id":"phone-1"}""",
            0x14 to "", 0x14 to "{}", 0x14 to """{"topics":"battery"}""",
            0x15 to "", 0x15 to """{"level":82}""", 0x15 to """{"level":"full","state":"full"}""",
            0x16 to "", 0x16 to """{"access":true}""", 0x16 to """{"access":true,"days":[{"date":"2026-12-23"}]}""",
            0x17 to "", 0x17 to """{"id":1,"path":""}""", 0x17 to """{"id":1,"path":"","page":{"cursor":"a"}}""",
            0x17 to """{"id":"1","path":null,"page":{"limit":1}}""",
            0x18 to "", 0x18 to """{"id":1}""", 0x18 to """{"id":1,"page":{"items":[]}}""",
            0x18 to """{"id":1,"page":{"items":[{"name":"a","kind":"link","modified":1}],"total":1}}""",
            0x19 to "", 0x19 to """{"id":1}""",
            0x1A to "", 0x1A to """{"id":1}""", 0x1A to """{"id":1,"path":"a","offset":"x"}""",
            0x1B to "", 0x1B to """{"id":1,"size":5}""",
            0x1C to "", 0x1C to "\u0000\u0000\u0000", 0x1C to "\u0000\u0000\u0000\u0001", // no bytes
            0x1D to "", 0x1D to "{}",
            0x1E to "", 0x1E to """{"id":1}""",
            0x1F to "", 0x1F to """{"id":null}""",
            0x20 to "",
            0x20 to """{"access":true}""",
            0x21 to "",
            0x21 to """{"id":"a"}""",
            0x21 to """{"id":"ffeeddccbbaa99887766554433221100","revision":"fedcba9876543210","app":{"id":"com.example.mail","name":"Mail"},"text":"","messages":[],"time":1798100001,"alerts":false,"clearable":false,"actions":[]}""",
            0x21 to """{"id":"ffeeddccbbaa99887766554433221100","revision":"fedcba9876543210","app":{"id":"com.example.mail","name":null},"title":"Invoice","text":"","messages":[],"time":1798100001,"alerts":false,"clearable":false,"actions":[]}""",
            0x22 to "",
            0x22 to """{}""",
            0x23 to "",
            0x23 to """{"request":1}""",
            0x24 to "",
            0x24 to """{"request":1,"id":"a","revision":"b"}""",
            0x25 to "",
            0x25 to """{"request":1,"id":"a","minutes":"x"}""",
            0x26 to "",
            0x26 to """{}""",
            0x27 to "",
            0x27 to """{}""",
            0x28 to "",
            0x28 to """{}""",
            0x29 to "",
            0x29 to """{"id":1}""",
            0x2A to "",
            0x2A to """{"id":1,"page":{"items":[{"id":"1","path":"a.jpg"}],"total":1}}""",
            0x2B to "",
            0x2B to """{"id":1}""",
            0x2C to "", 0x2C to "\u0000\u0000\u0001", // no whole id
            0x2D to """{"id":1}""", 0x2E to """{"id":1,"page":{"items":[{"id":"a","name":"a","count":1}],"total":1}}""", // an album without its kind
            0x2F to """{"id":1}""", 0x30 to """{"id":1,"page":{"items":[{"id":"1","recipients":[],"unread":0,"canReply":true}],"total":1}}""",
            0x31 to """{"id":1,"page":{"limit":1}}""", 0x32 to """{"id":1,"page":{"items":[{"id":"1","text":"a","time":1}],"total":1}}""",
            0x33 to "", 0x34 to """{"id":1,"page":{"items":[{"name":"a"}],"total":1}}""",
            0x35 to """{"request":1,"text":"a"}""", 0x36 to "{}", 0x37 to "{}", 0x38 to """{"conversation":"3"}""",
        )
        for ((type, body) in malformed) assertRefused(bytes(type, body))
        assertRefused(byteArrayOf())
        // Not UTF-8.
        assertRefused(bytes(6, """{"reason":"""") + 0xC3.toByte() + """"}""".toByteArray())
    }

    companion object {
        private val PHONE = DeviceDescription("phone-1", "Pixel 9", "Google Pixel 9", "Android 17", "phone")
        private const val PHONE_JSON =
            """{"id":"phone-1","name":"Pixel 9","model":"Google Pixel 9","os":"Android 17","kind":"phone"}"""
        private const val SESSION_ID = "6f1e2d3c-4b5a-4978-8a6b-5c4d3e2f1a0b"

        private val DAY = ScreenTime.Day(
            "2026-12-23", 5400, List(24) { if (it == 9) 3600 else if (it == 10) 1800 else 0 },
            listOf(ScreenTime.App("com.example.reader", "Reader", 4000), ScreenTime.App("com.example.maps", "Maps", 1400)),
        )
        private const val DAY_JSON =
            """{"date":"2026-12-23","seconds":5400,"hours":[0,0,0,0,0,0,0,0,0,3600,1800,0,0,0,0,0,0,0,0,0,0,0,0,0],"apps":[{"id":"com.example.reader","name":"Reader","seconds":4000},{"id":"com.example.maps","name":"Maps","seconds":1400}]}"""

        private val FOLDER = FileEntry("Trips", FileEntry.Kind.FOLDER, 1_798_000_000, items = 12)
        private val PHOTO = FileEntry("IMG_2.jpg", FileEntry.Kind.FILE, 1_798_000_001, 5_000_000_000, "image/jpeg")

        private const val CHAT_ID = "00112233445566778899aabbccddeeff"
        private const val MAIL_ID = "ffeeddccbbaa99887766554433221100"
        private val CHAT = PhoneNotification(
            CHAT_ID, "0123456789abcdef", PhoneNotification.App("com.example.chat", "Chat", "1".repeat(32)), "Maya", "See you at 7?", "2".repeat(32),
            listOf(
                PhoneNotification.Message("Maya", "See you at 7? 👩‍💻", 1_798_100_000, mine = false),
                PhoneNotification.Message(null, "Yes", 1_798_100_060, mine = true),
            ),
            1_798_100_060, alerts = true, clearable = true,
            listOf(
                PhoneNotification.Action(0, "Reply", PhoneNotification.Action.Kind.REPLY, listOf("Yes", "On my way")),
                PhoneNotification.Action(2, "Mark as read", PhoneNotification.Action.Kind.BUTTON),
            ),
        )
        private const val CHAT_JSON =
            """{"id":"00112233445566778899aabbccddeeff","revision":"0123456789abcdef","app":{"id":"com.example.chat","name":"Chat","icon":"11111111111111111111111111111111"},"title":"Maya","text":"See you at 7?","avatar":"22222222222222222222222222222222","messages":[{"sender":"Maya","text":"See you at 7? 👩‍💻","time":1798100000,"mine":false},{"text":"Yes","time":1798100060,"mine":true}],"time":1798100060,"alerts":true,"clearable":true,"actions":[{"id":0,"title":"Reply","kind":"reply","choices":["Yes","On my way"]},{"id":2,"title":"Mark as read","kind":"button"}]}"""
        private val MAIL = PhoneNotification(
            MAIL_ID, "fedcba9876543210", PhoneNotification.App("com.example.mail", "Mail"), "Invoice", "", null, emptyList(),
            1_798_100_001, alerts = false, clearable = false, emptyList(),
        )
        private const val MAIL_JSON =
            """{"id":"ffeeddccbbaa99887766554433221100","revision":"fedcba9876543210","app":{"id":"com.example.mail","name":"Mail"},"title":"Invoice","text":"","messages":[],"time":1798100001,"alerts":false,"clearable":false,"actions":[]}"""

        /** Every message, with its type byte and JSON body. */
        private val VECTORS = listOf(
            Triple(PeerMessage.PairRequest(UUID.fromString(SESSION_ID), PHONE), 0x01, """{"sid":"$SESSION_ID","device":$PHONE_JSON}"""),
            Triple(PeerMessage.PairDetails(PHONE), 0x02, PHONE_JSON),
            Triple(PeerMessage.PairConfirm, 0x03, ""),
            Triple(PeerMessage.PairAccept, 0x04, ""),
            Triple(PeerMessage.PairStored, 0x05, ""),
            Triple(PeerMessage.PairReject(RejectReason.DECLINED), 0x06, """{"reason":"declined"}"""),
            Triple(PeerMessage.PairReject(RejectReason.EXPIRED), 0x06, """{"reason":"expired"}"""),
            Triple(PeerMessage.PairReject(RejectReason.REFUSED), 0x06, """{"reason":"refused"}"""),
            Triple(PeerMessage.Hello(PHONE), 0x10, PHONE_JSON),
            Triple(PeerMessage.Ping, 0x11, ""),
            Triple(PeerMessage.Pong, 0x12, ""),
            Triple(PeerMessage.NotLinked, 0x13, ""),
            Triple(PeerMessage.Subscribe(listOf("battery", "screenTime")), 0x14, """{"topics":["battery","screenTime"]}"""),
            Triple(PeerMessage.Battery(BatteryStatus(82, State.CHARGING, Source.USB)), 0x15, """{"level":82,"state":"charging","source":"usb"}"""),
            Triple(PeerMessage.Battery(BatteryStatus(80, State.NOT_CHARGING, Source.WIRELESS)), 0x15, """{"level":80,"state":"notCharging","source":"wireless"}"""),
            Triple(PeerMessage.Battery(BatteryStatus(7, State.DISCHARGING)), 0x15, """{"level":7,"state":"discharging"}"""),
            Triple(PeerMessage.ScreenTimeReport(ScreenTime(access = false, days = emptyList())), 0x16, """{"access":false,"days":[]}"""),
            Triple(PeerMessage.ScreenTimeReport(ScreenTime(access = true, days = listOf(DAY))), 0x16, """{"access":true,"days":[$DAY_JSON]}"""),
            Triple(PeerMessage.ListFiles(FileListRequest(1, "", PageRequest(100))), 0x17, """{"id":1,"path":"","page":{"limit":100}}"""),
            Triple(
                PeerMessage.ListFiles(FileListRequest(2, "DCIM/Camera", PageRequest(100, "fIMG_1.jpg"))), 0x17,
                """{"id":2,"path":"DCIM/Camera","page":{"limit":100,"cursor":"fIMG_1.jpg"}}""",
            ),
            Triple(
                PeerMessage.Files(FileList(2, Page(listOf(FOLDER, PHOTO), "fIMG_2.jpg", 240))), 0x18,
                """{"id":2,"page":{"items":[{"name":"Trips","kind":"folder","modified":1798000000,"items":12},{"name":"IMG_2.jpg","kind":"file","modified":1798000001,"size":5000000000,"type":"image/jpeg"}],"next":"fIMG_2.jpg","total":240}}""",
            ),
            Triple(PeerMessage.Files(FileList(3, Page(emptyList(), total = 0))), 0x18, """{"id":3,"page":{"items":[],"total":0}}"""),
            Triple(PeerMessage.FilesFailed(FileListFailure(4, Reason.NO_ACCESS)), 0x19, """{"id":4,"reason":"noAccess"}"""),
            Triple(PeerMessage.FilesFailed(FileListFailure(5, Reason.NOT_FOUND)), 0x19, """{"id":5,"reason":"notFound"}"""),
            Triple(PeerMessage.FilesFailed(FileListFailure(6, Reason.UNREADABLE)), 0x19, """{"id":6,"reason":"unreadable"}"""),
            Triple(
                PeerMessage.Download(FileDownloadRequest(7, "DCIM/IMG_2.jpg", 4_000_000_000)), 0x1A,
                """{"id":7,"path":"DCIM/IMG_2.jpg","offset":4000000000}""",
            ),
            Triple(PeerMessage.Start(FileStart(7, 5_000_000_000, 1_798_000_001)), 0x1B, """{"id":7,"size":5000000000,"modified":1798000001}"""),
            Triple(PeerMessage.End(7), 0x1D, """{"id":7}"""),
            Triple(PeerMessage.DownloadFailed(FileDownloadFailure(8, FileDownloadFailure.Reason.NO_ACCESS)), 0x1E, """{"id":8,"reason":"noAccess"}"""),
            Triple(PeerMessage.DownloadFailed(FileDownloadFailure(8, FileDownloadFailure.Reason.NOT_FOUND)), 0x1E, """{"id":8,"reason":"notFound"}"""),
            Triple(PeerMessage.DownloadFailed(FileDownloadFailure(8, FileDownloadFailure.Reason.UNREADABLE)), 0x1E, """{"id":8,"reason":"unreadable"}"""),
            Triple(PeerMessage.DownloadFailed(FileDownloadFailure(8, FileDownloadFailure.Reason.CHANGED)), 0x1E, """{"id":8,"reason":"changed"}"""),
            Triple(PeerMessage.CancelDownload(7), 0x1F, """{"id":7}"""),
            Triple(PeerMessage.NotificationsSynced(NotificationSync(true, listOf(CHAT_ID, MAIL_ID))), 0x20, """{"access":true,"ids":["$CHAT_ID","$MAIL_ID"]}"""),
            Triple(PeerMessage.NotificationsSynced(NotificationSync(false, emptyList())), 0x20, """{"access":false,"ids":[]}"""),
            Triple(PeerMessage.NotificationPosted(CHAT), 0x21, CHAT_JSON),
            Triple(PeerMessage.NotificationPosted(MAIL), 0x21, MAIL_JSON),
            Triple(PeerMessage.NotificationsRemoved(listOf(CHAT_ID)), 0x22, """{"ids":["$CHAT_ID"]}"""),
            Triple(PeerMessage.Command(NotificationCommand.Clear(1, listOf(CHAT_ID))), 0x23, """{"request":1,"ids":["$CHAT_ID"]}"""),
            Triple(
                PeerMessage.Command(NotificationCommand.Press(2, CHAT_ID, "0123456789abcdef", 0, "On my way")), 0x24,
                """{"request":2,"id":"$CHAT_ID","revision":"0123456789abcdef","action":0,"text":"On my way"}""",
            ),
            Triple(
                PeerMessage.Command(NotificationCommand.Press(3, CHAT_ID, "0123456789abcdef", 2)), 0x24,
                """{"request":3,"id":"$CHAT_ID","revision":"0123456789abcdef","action":2}""",
            ),
            Triple(PeerMessage.Command(NotificationCommand.Snooze(4, CHAT_ID, 60)), 0x25, """{"request":4,"id":"$CHAT_ID","minutes":60}"""),
            Triple(PeerMessage.NotificationAnswer(NotificationResult(1)), 0x26, """{"request":1}"""),
            Triple(PeerMessage.NotificationAnswer(NotificationResult(1, NotificationResult.Failure.NO_ACCESS)), 0x26, """{"request":1,"failure":"noAccess"}"""),
            Triple(PeerMessage.NotificationAnswer(NotificationResult(1, NotificationResult.Failure.GONE)), 0x26, """{"request":1,"failure":"gone"}"""),
            Triple(PeerMessage.NotificationAnswer(NotificationResult(1, NotificationResult.Failure.CHANGED)), 0x26, """{"request":1,"failure":"changed"}"""),
            Triple(PeerMessage.NotificationAnswer(NotificationResult(1, NotificationResult.Failure.LOCKED)), 0x26, """{"request":1,"failure":"locked"}"""),
            Triple(PeerMessage.NotificationAnswer(NotificationResult(1, NotificationResult.Failure.FAILED)), 0x26, """{"request":1,"failure":"failed"}"""),
            Triple(PeerMessage.LoadImage(ImageRequest("1".repeat(32))), 0x27, """{"id":"${"1".repeat(32)}"}"""),
            Triple(PeerMessage.Image(NotificationImage("1".repeat(32), "iVBORw0KGgo=")), 0x28, """{"id":"${"1".repeat(32)}","png":"iVBORw0KGgo="}"""),
            Triple(PeerMessage.Image(NotificationImage("1".repeat(32))), 0x28, """{"id":"${"1".repeat(32)}"}"""),
            Triple(
                PeerMessage.Download(FileDownloadRequest(9, "DCIM/IMG_2.jpg", 4, urgent = true)), 0x1A,
                """{"id":9,"path":"DCIM/IMG_2.jpg","offset":4,"urgent":true}""",
            ),
            Triple(PeerMessage.ListPhotos(PhotoListRequest(10, PageRequest(200))), 0x29, """{"id":10,"page":{"limit":200}}"""),
            Triple(
                PeerMessage.Photos(
                    PhotoList(
                        10,
                        Page(
                            listOf(
                                Photo("42", "DCIM/Camera/IMG_2.jpg", 1_798_000_001, 5_000_000, "image/jpeg", 3000, 4000),
                                Photo("7", "Pictures/a.webp", 1_798_000_000, 9),
                            ),
                            "1798000000:7", 240,
                        ),
                    ),
                ),
                0x2A,
                """{"id":10,"page":{"items":[{"id":"42","path":"DCIM/Camera/IMG_2.jpg","taken":1798000001,"size":5000000,"type":"image/jpeg","width":3000,"height":4000},{"id":"7","path":"Pictures/a.webp","taken":1798000000,"size":9}],"next":"1798000000:7","total":240}}""",
            ),
            Triple(PeerMessage.LoadThumbnail(ThumbnailRequest(11, "42")), 0x2B, """{"id":11,"photo":"42"}"""),
            Triple(
                PeerMessage.ListPhotos(PhotoListRequest(12, PageRequest(200), "DCIM/Trips")), 0x29,
                """{"id":12,"page":{"limit":200},"album":"DCIM/Trips"}""",
            ),
            Triple(PeerMessage.ListAlbums(AlbumListRequest(13, PageRequest(200, "/camera"))), 0x2D, """{"id":13,"page":{"limit":200,"cursor":"/camera"}}"""),
            Triple(
                PeerMessage.Albums(
                    AlbumList(
                        13,
                        Page(
                            listOf(
                                PhotoAlbum("/recents", "Recents", PhotoAlbum.Kind.RECENTS, 1204, Photo("7", "Pictures/a.webp", 1_798_000_000, 9)),
                                PhotoAlbum("/camera", "Camera", PhotoAlbum.Kind.CAMERA, 1, Photo("7", "Pictures/a.webp", 1_798_000_000, 9)),
                                PhotoAlbum("/favorites", "Favorites", PhotoAlbum.Kind.FAVORITES, 0),
                                PhotoAlbum("/screenshots", "Screenshots", PhotoAlbum.Kind.SCREENSHOTS, 0),
                                PhotoAlbum("DCIM/Trips", "Trips", PhotoAlbum.Kind.FOLDER, 0),
                            ),
                            "DCIM/Trips", 9,
                        ),
                    ),
                ),
                0x2E,
                """{"id":13,"page":{"items":[{"id":"/recents","name":"Recents","kind":"recents","count":1204,"cover":{"id":"7","path":"Pictures/a.webp","taken":1798000000,"size":9}},{"id":"/camera","name":"Camera","kind":"camera","count":1,"cover":{"id":"7","path":"Pictures/a.webp","taken":1798000000,"size":9}},{"id":"/favorites","name":"Favorites","kind":"favorites","count":0},{"id":"/screenshots","name":"Screenshots","kind":"screenshots","count":0},{"id":"DCIM/Trips","name":"Trips","kind":"folder","count":0}],"next":"DCIM/Trips","total":9}}""",
            ),
            Triple(PeerMessage.TextsChanged(TextsChange(true)), 0x37, """{"access":true}"""),
            Triple(PeerMessage.MarkRead(MarkReadRequest("3", "42")), 0x38, """{"conversation":"3","text":"42"}"""),
            Triple(PeerMessage.ListConversations(ConversationListRequest(14, PageRequest(100))), 0x2F, """{"id":14,"page":{"limit":100}}"""),
            Triple(
                PeerMessage.ListConversations(ConversationListRequest(15, PageRequest(100, "1798100000000:3"), "maya")), 0x2F,
                """{"id":15,"page":{"limit":100,"cursor":"1798100000000:3"},"query":"maya"}""",
            ),
            Triple(
                PeerMessage.Conversations(
                    ConversationList(
                        15,
                        Page(
                            listOf(
                                Conversation(
                                    "3", listOf(Conversation.Recipient("+15550100", "Maya")), Text("42", "See you at 7? 👩‍💻", 1_798_100_000, false), 2, true,
                                ),
                                Conversation("9", listOf(Conversation.Recipient("AD-MYBANK")), Text("7", "Hi", 1_798_000_000, true, Text.State.FAILED), 0, false),
                            ),
                            "1798000000000:9", 12,
                        ),
                    ),
                ),
                0x30,
                """{"id":15,"page":{"items":[{"id":"3","recipients":[{"number":"+15550100","name":"Maya"}],"text":{"id":"42","text":"See you at 7? 👩‍💻","time":1798100000,"mine":false},"unread":2,"canReply":true},{"id":"9","recipients":[{"number":"AD-MYBANK"}],"text":{"id":"7","text":"Hi","time":1798000000,"mine":true,"state":"failed"},"unread":0,"canReply":false}],"next":"1798000000000:9","total":12}}""",
            ),
            Triple(PeerMessage.ListTexts(TextListRequest(16, "3", PageRequest(100))), 0x31, """{"id":16,"conversation":"3","page":{"limit":100}}"""),
            Triple(
                PeerMessage.Texts(TextList(16, Page(listOf(Text("43", "Yes", 1_798_100_001, true, Text.State.SENDING)), total = 1))), 0x32,
                """{"id":16,"page":{"items":[{"id":"43","text":"Yes","time":1798100001,"mine":true,"state":"sending"}],"total":1}}""",
            ),
            Triple(PeerMessage.ListContacts(ContactListRequest(17, PageRequest(50), "ma")), 0x33, """{"id":17,"page":{"limit":50},"query":"ma"}"""),
            Triple(
                PeerMessage.Contacts(ContactList(17, Page(listOf(Contact("Maya", "+1 555-0100", "Mobile"), Contact("Max", "5550101")), total = 2))), 0x34,
                """{"id":17,"page":{"items":[{"name":"Maya","number":"+1 555-0100","type":"Mobile"},{"name":"Max","number":"5550101"}],"total":2}}""",
            ),
            Triple(PeerMessage.SendText(SendTextRequest(5, "+15550100", "On my way")), 0x35, """{"request":5,"to":"+15550100","text":"On my way"}"""),
            Triple(PeerMessage.TextResult(SendTextResult(5, "3")), 0x36, """{"request":5,"conversation":"3"}"""),
            Triple(PeerMessage.TextResult(SendTextResult(5, failure = SendTextResult.Failure.NO_ACCESS)), 0x36, """{"request":5,"failure":"noAccess"}"""),
            Triple(PeerMessage.TextResult(SendTextResult(5, failure = SendTextResult.Failure.NO_SERVICE)), 0x36, """{"request":5,"failure":"noService"}"""),
            Triple(PeerMessage.TextResult(SendTextResult(5, failure = SendTextResult.Failure.FAILED)), 0x36, """{"request":5,"failure":"failed"}"""),
            Triple(PeerMessage.TextResult(SendTextResult(5, failure = SendTextResult.Failure.UNCONFIRMED)), 0x36, """{"request":5,"failure":"unconfirmed"}"""),
        )
    }
}
