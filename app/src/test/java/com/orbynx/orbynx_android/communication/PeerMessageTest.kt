package com.orbynx.orbynx_android.communication

import com.orbynx.protocol.BatteryStatus
import com.orbynx.protocol.BatteryStatus.Source
import com.orbynx.protocol.BatteryStatus.State
import com.orbynx.protocol.CallAction
import com.orbynx.protocol.CallAudio
import com.orbynx.protocol.CallAudioKt
import com.orbynx.protocol.CallRecord
import com.orbynx.protocol.CallResult
import com.orbynx.protocol.DeviceDescription
import com.orbynx.protocol.FileDownloadFailure
import com.orbynx.protocol.FileEntry
import com.orbynx.protocol.FileListFailure
import com.orbynx.protocol.MirrorEnded
import com.orbynx.protocol.NotificationResult
import com.orbynx.protocol.OfferEnded
import com.orbynx.protocol.PairReject
import com.orbynx.protocol.computerState
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PhoneCall
import com.orbynx.protocol.PhoneNotification
import com.orbynx.protocol.PhotoAlbum
import com.orbynx.protocol.PressKey
import com.orbynx.protocol.ScreenTime
import com.orbynx.protocol.ScreenTimeKt
import com.orbynx.protocol.SendTextResult
import com.orbynx.protocol.Subscribe
import com.orbynx.protocol.TextMessage
import com.orbynx.protocol.TouchScreen
import com.orbynx.protocol.callAudio
import com.orbynx.protocol.callState
import com.orbynx.protocol.copy
import com.orbynx.protocol.empty
import com.orbynx.protocol.fileOffer
import com.orbynx.protocol.offerEnded
import com.orbynx.protocol.offeredFile
import com.orbynx.protocol.peerMessage
import com.orbynx.protocol.phoneCall
import com.orbynx.protocol.phoneNotification
import com.orbynx.protocol.screenTime
import com.orbynx.protocol.textsChange
import com.orbynx.protocol.withdrawOffer
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bytes are a shared contract with the Mac, which tests the same ones in `PeerMessageTests`. */
class PeerMessageTest {
    private val vectors = PeerMessageVectors.HEX.trim().lines().map { it.trim().split(" ") }.associate { (name, hex) -> name to hex.hexToByteArray() }

    private fun assertRefused(hex: String) {
        assertThrows(hex, SecureChannelError.UnexpectedMessage::class.java) { decodePeerMessage(hex.hexToByteArray()) }
    }

    @Test fun everyVectorHasAMessage() {
        assertEquals(vectors.keys.sorted(), MESSAGES.keys.sorted())
        // One for each field of the message, so none is forgotten.
        val all = PeerMessage.ContentCase.entries - PeerMessage.ContentCase.CONTENT_NOT_SET
        assertEquals(all.toSet(), MESSAGES.values.map { it.contentCase }.toSet())
        assertEquals(73, all.size)
    }

    @Test fun matchesTheContract() {
        for ((name, bytes) in vectors) {
            val message = MESSAGES.getValue(name)
            assertEquals(name, bytes.toHexString(), message.toByteArray().toHexString())
            assertEquals(name, message, decodePeerMessage(bytes))
        }
    }

    // From another version

    @Test fun ignoresUnknownFields() {
        // `reason: 2`, then a field 15 that this version doesn't have.
        assertEquals(PairReject.Reason.REASON_EXPIRED, decodePeerMessage("320408027801".hexToByteArray()).pairReject.reason)
    }

    @Test fun refusesMalformedMessages() {
        val malformed = listOf(
            "", // empty
            "7a00", "a20600", // fields 15 and 100, which don't exist
            "0a", "0a05", "0a0208", // cut off
            "820103" + "0a01ff", // a name that is not UTF-8
            // Messages of an older app: a type byte and JSON, or a type byte and bytes.
            "01", "11", "13", "067b7d", "107b226964223a2270686f6e652d31227d", "177b226964223a317d", "1c0102030568656c6c6f",
            "0801", // `pair_request` as a number
        )
        for (hex in malformed) assertRefused(hex)
    }

    /** Java's text can have half a character, which is not valid UTF-8. The Mac would end the session for it. */
    @Test fun halfACharacterIsReplaced() {
        val message = peerMessage { filesFailed = fileListFailure(1, FileListFailure.Reason.REASON_NOT_FOUND) }
        assertEquals(message, decodePeerMessage(message.toByteArray()))
        val broken = peerMessage { files = fileList(1, Page(listOf(FOLDER.copy { name = "a\uD83Db" }), total = 1)) }
        assertEquals("a?b", decodePeerMessage(broken.toByteArray()).files.itemsList.single().name)
    }

    // Sizes. Noise adds 16 bytes.

    private fun assertFits(message: PeerMessage) = assertTrue("${message.contentCase}: ${message.serializedSize}", message.serializedSize <= 65_535 - 16)

    @Test fun theLargestPartsFitInAFrame() {
        assertTrue(FileLimits.CHUNK_LENGTH <= MAX_CONTENT_BYTES)
        // The Mac counts its requests from 1.
        assertFits(peerMessage { fileData = fileData(Int.MAX_VALUE, ByteArray(MAX_CONTENT_BYTES)) })
        assertFits(peerMessage { thumbnail = thumbnail(Int.MAX_VALUE, ByteArray(MAX_CONTENT_BYTES)) })
        assertFits(clipboardTextMessage(Long.MAX_VALUE, "a".repeat(ClipboardLimits.MAX_BYTES), Long.MAX_VALUE))
    }

    @Test fun aLargeFrameOfTheScreenComesInParts() {
        val content = ByteArray(MirrorLimits.MAX_PART_BYTES * 2 + 1) { it.toByte() }
        val parts = mirrorFrameMessages(Int.MAX_VALUE, Int.MAX_VALUE, true, content)
        assertEquals(listOf(true, true, false), parts.map { it.mirrorFrame.more })
        assertTrue(parts.all { it.mirrorFrame.key && it.mirrorFrame.number == Int.MAX_VALUE })
        assertTrue(content.contentEquals(parts.map { it.mirrorFrame.content.toByteArray() }.reduce(ByteArray::plus)))
        parts.forEach(::assertFits)
        assertEquals(1, mirrorFrameMessages(1, 1, false, ByteArray(MirrorLimits.MAX_PART_BYTES)).size)
    }

    /** The largest week the phone can send. */
    @Test fun aFullWeekOfScreenTimeFitsInAFrame() {
        val app = screenTimeApp("p".repeat(255), "\uD83D\uDCF1".repeat(ScreenTimeLimits.MAX_NAME_LENGTH), 86_400)
        val day = DAY.copy {
            seconds = 90_000
            hours.clear()
            hours += List(24) { 7_200 }
            apps.clear()
            apps += List(ScreenTimeLimits.MAX_APPS) { app }
        }
        assertFits(peerMessage { screenTime = screenTime { access = true; days += List(ScreenTimeLimits.DAYS) { day } } })
    }

    @Test fun theLargestNotificationMessagesFitInAFrame() {
        val ids = List(NotificationLimits.MAX_NOTIFICATIONS) { "a".repeat(NotificationLimits.ID_LENGTH) }
        assertFits(peerMessage { notificationSync = notificationSync(true, ids) })
        assertFits(peerMessage { image = notificationImage(ids[0], ByteArray(NotificationLimits.MAX_IMAGE_BYTES)) })
    }

    // Input from a Mac

    @Test fun commandsOutsideTheContractAreInvalid() {
        assertTrue(dismissNotifications(1, List(200) { CHAT_ID }).isValid)
        assertTrue(pressNotification(1, CHAT_ID, "", 0, "😀".repeat(4_000)).isValid)
        assertTrue(snoozeNotification(1, CHAT_ID, 1_440).isValid)
        for (ids in listOf(emptyList(), List(201) { CHAT_ID }, listOf(CHAT_ID.uppercase()), listOf("a"))) {
            assertFalse("$ids", dismissNotifications(1, ids).isValid)
        }
        for (press in listOf(
            pressNotification(1, "", "", 0), pressNotification(1, CHAT_ID, "", 0, ""), pressNotification(1, CHAT_ID, "", 0, " \n"),
            pressNotification(1, CHAT_ID, "", 0, "a".repeat(4_001)),
        )) assertFalse(press.isValid)
        for (minutes in listOf(0, -1, 1_441)) assertFalse("$minutes", snoozeNotification(1, CHAT_ID, minutes).isValid)
        assertTrue(markReadRequest("3", "42").isValid)
        for ((conversation, text) in listOf("" to "42", "3" to "", "3" to "é".repeat(33))) assertFalse(markReadRequest(conversation, text).isValid)
    }

    companion object {
        private val PHONE = deviceDescription("phone-1", "Pixel 9", "Google Pixel 9", "Android 17", DeviceDescription.Kind.KIND_PHONE)
        private val DAY = ScreenTimeKt.day {
            date = "2026-12-23"
            seconds = 5400
            hours += List(24) { if (it == 9) 3600 else if (it == 10) 1800 else 0 }
            apps += screenTimeApp("com.example.reader", "Reader", 4000)
            apps += screenTimeApp("com.example.maps", "Maps", 1400)
        }
        private val FOLDER = fileEntry("Trips", FileEntry.Kind.KIND_FOLDER, 1_798_000_000, items = 12)
        private val PHOTO = fileEntry("IMG_2.jpg", FileEntry.Kind.KIND_FILE, 1_798_000_001, 5_000_000_000, "image/jpeg")
        private val SMALL_PHOTO = photo("7", "Pictures/a.webp", 1_798_000_000, 9)

        private const val OFFER_ID = 8070450532247928833

        private fun offerEndedMessage(why: OfferEnded.Reason) = peerMessage { offerEnded = offerEnded { id = OFFER_ID; reason = why } }

        private val VIDEO_PARAMETERS = "00000001674200000001".hexToByteArray() + "68ce".hexToByteArray()

        private const val CHAT_ID = "00112233445566778899aabbccddeeff"
        private const val MAIL_ID = "ffeeddccbbaa99887766554433221100"
        private const val REVISION = "0123456789abcdef"
        private val ICON = "1".repeat(32)
        val CHAT = phoneNotification {
            id = CHAT_ID
            revision = REVISION
            app = notificationApp("com.example.chat", "Chat", ICON)
            title = "Maya"
            text = "See you at 7?"
            avatar = "2".repeat(32)
            messages += chatMessage("Maya", "See you at 7? 👩‍💻", 1_798_100_000, mine = false)
            messages += chatMessage(null, "Yes", 1_798_100_060, mine = true)
            time = 1_798_100_060
            alerts = true
            clearable = true
            actions += notificationAction(0, "Reply", PhoneNotification.Action.Kind.KIND_REPLY, listOf("Yes", "On my way"))
            actions += notificationAction(2, "Mark as read", PhoneNotification.Action.Kind.KIND_BUTTON)
        }
        private val MAIL = phoneNotification {
            id = MAIL_ID
            revision = "fedcba9876543210"
            app = notificationApp("com.example.mail", "Mail")
            title = "Invoice"
            time = 1_798_100_001
        }

        private fun battery(level: Int, state: State, source: Source = Source.SOURCE_UNSPECIFIED) =
            peerMessage { battery = batteryStatus(level, state, source) }
        private fun listFailure(id: Int, reason: FileListFailure.Reason) = peerMessage { filesFailed = fileListFailure(id, reason) }
        private fun downloadFailure(reason: FileDownloadFailure.Reason) = peerMessage { downloadFailed = fileDownloadFailure(8, reason) }
        private fun notificationAnswer(failure: NotificationResult.Failure? = null) = peerMessage { notificationResult = notificationResult(1, failure) }
        private fun textAnswer(conversation: String? = null, failure: SendTextResult.Failure? = null) =
            peerMessage { textResult = sendTextResult(5, conversation, failure) }

        /** By the names in [PeerMessageVectors]. */
        private val MESSAGES: Map<String, PeerMessage> = mapOf(
            "pair_request" to pairRequested(UUID.fromString("6f1e2d3c-4b5a-4978-8a6b-5c4d3e2f1a0b"), PHONE),
            "pair_details" to
                peerMessage { pairDetails = deviceDescription("mac-1", "MacBook", "Mac16,1", "macOS 27.2", DeviceDescription.Kind.KIND_COMPUTER) },
            "pair_confirm" to PAIR_CONFIRM,
            "pair_accept" to PAIR_ACCEPT,
            "pair_stored" to PAIR_STORED,
            "pair_reject_declined" to pairRejected(PairReject.Reason.REASON_DECLINED),
            "pair_reject_expired" to pairRejected(PairReject.Reason.REASON_EXPIRED),
            "pair_reject_refused" to pairRejected(PairReject.Reason.REASON_REFUSED),
            "hello" to peerMessage { hello = PHONE },
            "hello_tablet" to
                peerMessage { hello = deviceDescription("tablet-1", "Tab", "Google Tab", "Android 17", DeviceDescription.Kind.KIND_TABLET) },
            "ping" to PING,
            "pong" to PONG,
            "not_linked" to NOT_LINKED,
            "subscribe" to subscribed(
                Subscribe.Topic.TOPIC_BATTERY, Subscribe.Topic.TOPIC_SCREEN_TIME, Subscribe.Topic.TOPIC_NOTIFICATIONS, Subscribe.Topic.TOPIC_TEXTS,
                Subscribe.Topic.TOPIC_MIRRORING,
            ),
            "battery_charging" to battery(82, State.STATE_CHARGING, Source.SOURCE_USB),
            "battery_not_charging" to battery(80, State.STATE_NOT_CHARGING, Source.SOURCE_WIRELESS),
            "battery_full" to battery(100, State.STATE_FULL, Source.SOURCE_AC),
            "battery_dock" to battery(50, State.STATE_CHARGING, Source.SOURCE_DOCK),
            "battery_discharging" to battery(7, State.STATE_DISCHARGING),
            "battery_empty" to peerMessage { battery = BatteryStatus.getDefaultInstance() },
            "screen_time_no_access" to peerMessage { screenTime = ScreenTime.getDefaultInstance() },
            "screen_time" to peerMessage { screenTime = screenTime { access = true; days += DAY } },
            "list_files_top" to peerMessage { listFiles = fileListRequest(1, "", pageRequest(100)) },
            "list_files" to peerMessage { listFiles = fileListRequest(2, "DCIM/Camera", pageRequest(100, "fIMG_1.jpg")) },
            // With the functions that the app uses.
            "files" to filesMessage(2, Page(listOf(FOLDER, PHOTO), "fIMG_2.jpg", 240)),
            "files_empty_file" to filesMessage(
                3,
                Page(
                    listOf(
                        fileEntry("empty", FileEntry.Kind.KIND_FILE, 0, size = 0), fileEntry("none", FileEntry.Kind.KIND_FOLDER, 0, items = 0),
                    ),
                    total = 2,
                ),
            ),
            "files_none" to filesMessage(3, Page(emptyList(), total = 0)),
            "files_failed_no_access" to listFailure(4, FileListFailure.Reason.REASON_NO_ACCESS),
            "files_failed_not_found" to listFailure(5, FileListFailure.Reason.REASON_NOT_FOUND),
            "files_failed_unreadable" to listFailed(6, FileListFailure.Reason.REASON_UNREADABLE),
            "download_file" to peerMessage { downloadFile = fileDownloadRequest(7, "DCIM/IMG_2.jpg", 4_000_000_000) },
            "download_file_urgent" to peerMessage { downloadFile = fileDownloadRequest(9, "DCIM/IMG_2.jpg", 4, urgent = true) },
            "file_start" to peerMessage { fileStart = fileStart(7, 5_000_000_000, 1_798_000_001) },
            "file_data" to peerMessage { fileData = fileData(0x01020305, "hello".toByteArray()) },
            "file_end" to fileEnded(7),
            "download_failed_no_access" to downloadFailure(FileDownloadFailure.Reason.REASON_NO_ACCESS),
            "download_failed_not_found" to downloadFailure(FileDownloadFailure.Reason.REASON_NOT_FOUND),
            "download_failed_unreadable" to downloadFailure(FileDownloadFailure.Reason.REASON_UNREADABLE),
            "download_failed_changed" to downloadFailure(FileDownloadFailure.Reason.REASON_CHANGED),
            "cancel_download" to downloadCancelled(7),
            "notification_sync" to peerMessage { notificationSync = notificationSync(true, listOf(CHAT_ID, MAIL_ID)) },
            "notification_sync_no_access" to peerMessage { notificationSync = notificationSync(false, emptyList()) },
            "notification_posted_chat" to peerMessage { notificationPosted = CHAT },
            "notification_posted_mail" to peerMessage { notificationPosted = MAIL },
            "notifications_removed" to notificationsRemoved(listOf(CHAT_ID)),
            "dismiss_notifications" to peerMessage { dismissNotifications = dismissNotifications(1, listOf(CHAT_ID)) },
            "press_notification_reply" to peerMessage { pressNotification = pressNotification(2, CHAT_ID, REVISION, 0, "On my way") },
            "press_notification_button" to peerMessage { pressNotification = pressNotification(3, CHAT_ID, REVISION, 2) },
            "snooze_notification" to peerMessage { snoozeNotification = snoozeNotification(4, CHAT_ID, 60) },
            "notification_result" to notificationAnswer(),
            "notification_result_no_access" to notificationAnswer(NotificationResult.Failure.FAILURE_NO_ACCESS),
            "notification_result_gone" to notificationAnswer(NotificationResult.Failure.FAILURE_GONE),
            "notification_result_changed" to notificationAnswer(NotificationResult.Failure.FAILURE_CHANGED),
            "notification_result_locked" to notificationAnswer(NotificationResult.Failure.FAILURE_LOCKED),
            "notification_result_failed" to notificationAnswer(NotificationResult.Failure.FAILURE_FAILED),
            "load_image" to peerMessage { loadImage = imageRequest(ICON) },
            "image" to peerMessage { image = notificationImage(ICON, "89504e470d0a1a0a".hexToByteArray()) },
            "image_gone" to peerMessage { image = notificationImage(ICON) },
            "list_photos" to peerMessage { listPhotos = photoListRequest(10, pageRequest(200)) },
            "list_photos_album" to peerMessage { listPhotos = photoListRequest(12, pageRequest(200), "DCIM/Trips") },
            "photos" to photosMessage(
                10,
                Page(listOf(photo("42", "DCIM/Camera/IMG_2.jpg", 1_798_000_001, 5_000_000, "image/jpeg", 3000, 4000), SMALL_PHOTO), "1798000000:7", 240),
            ),
            "load_thumbnail" to peerMessage { loadThumbnail = thumbnailRequest(11, "42") },
            "thumbnail" to peerMessage { thumbnail = thumbnail(0x01020305, "hello".toByteArray()) },
            "thumbnail_none" to peerMessage { thumbnail = thumbnail(1, ByteArray(0)) },
            "list_albums" to peerMessage { listAlbums = albumListRequest(13, pageRequest(200, "/camera")) },
            "albums" to albumsMessage(
                13,
                Page(
                    listOf(
                        photoAlbum("/recents", "Recents", PhotoAlbum.Kind.KIND_RECENTS, 1204, SMALL_PHOTO),
                        photoAlbum("/camera", "Camera", PhotoAlbum.Kind.KIND_CAMERA, 1, SMALL_PHOTO),
                        photoAlbum("/favorites", "Favorites", PhotoAlbum.Kind.KIND_FAVORITES, 0),
                        photoAlbum("/screenshots", "Screenshots", PhotoAlbum.Kind.KIND_SCREENSHOTS, 0),
                        photoAlbum("DCIM/Trips", "Trips", PhotoAlbum.Kind.KIND_FOLDER, 0),
                    ),
                    "DCIM/Trips", 9,
                ),
            ),
            "list_conversations" to peerMessage { listConversations = conversationListRequest(14, pageRequest(100)) },
            "list_conversations_query" to
                peerMessage { listConversations = conversationListRequest(15, pageRequest(100, "1798100000000:3"), "maya") },
            "conversations" to conversationsMessage(
                15,
                Page(
                    listOf(
                        conversation("3", listOf(recipient("+15550100", "Maya")), textMessage("42", "See you at 7? 👩‍💻", 1_798_100_000, false), 2, true),
                        conversation(
                            "9", listOf(recipient("AD-MYBANK")), textMessage("7", "Hi", 1_798_000_000, true, TextMessage.State.STATE_FAILED), 0, false,
                        ),
                    ),
                    "1798000000000:9", 12,
                ),
            ),
            "list_texts" to peerMessage { listTexts = textListRequest(16, "3", pageRequest(100)) },
            "texts" to textsMessage(16, Page(listOf(textMessage("43", "Yes", 1_798_100_001, true, TextMessage.State.STATE_SENDING)), total = 1)),
            "list_contacts" to peerMessage { listContacts = contactListRequest(17, pageRequest(50), "ma") },
            "contacts" to contactsMessage(17, Page(listOf(phoneContact("Maya", "+1 555-0100", "Mobile"), phoneContact("Max", "5550101")), total = 2)),
            "send_text" to peerMessage { sendText = sendTextRequest(5, "+15550100", "On my way") },
            "text_result" to textAnswer("3"),
            "text_result_no_access" to textAnswer(failure = SendTextResult.Failure.FAILURE_NO_ACCESS),
            "text_result_no_service" to textAnswer(failure = SendTextResult.Failure.FAILURE_NO_SERVICE),
            "text_result_failed" to textAnswer(failure = SendTextResult.Failure.FAILURE_FAILED),
            "text_result_unconfirmed" to textAnswer(failure = SendTextResult.Failure.FAILURE_UNCONFIRMED),
            "texts_changed" to peerMessage { textsChanged = textsChange { access = true } },
            "mark_read" to peerMessage { markRead = markReadRequest("3", "42") },
            "mirror_ready" to peerMessage { mirrorReady = empty { } },
            "start_mirror" to mirrorStarted(6),
            "stop_mirror" to mirrorStopped(6),
            "mirror_video" to mirrorVideo(6, 864, 1920, VIDEO_PARAMETERS, 80, listOf(400, 24, 64, 64)),
            "mirror_video_plain" to mirrorVideo(6, 1920, 1080, VIDEO_PARAMETERS),
            "mirror_frame_part" to mirrorFrameMessages(6, 1, true, "hello".toByteArray()).single().copy { mirrorFrame = mirrorFrame.copy { more = true } },
            "mirror_frame" to mirrorFrameMessages(6, 2, false, "hello".toByteArray()).single(),
            "mirror_frame_received" to mirrorFrameReceived(6, 2),
            "mirror_frame_received_needs_key" to mirrorFrameReceived(6, 2, needsKey = true),
            "mirror_ended_declined" to mirrorEndedMessage(6, MirrorEnded.Reason.REASON_DECLINED),
            "mirror_ended_no_answer" to mirrorEndedMessage(6, MirrorEnded.Reason.REASON_NO_ANSWER),
            "mirror_ended_cannot_ask" to mirrorEndedMessage(6, MirrorEnded.Reason.REASON_CANNOT_ASK),
            "mirror_ended_busy" to mirrorEndedMessage(6, MirrorEnded.Reason.REASON_BUSY),
            "mirror_ended_stopped" to mirrorEndedMessage(6, MirrorEnded.Reason.REASON_STOPPED),
            "mirror_ended_failed" to mirrorEndedMessage(6, MirrorEnded.Reason.REASON_FAILED),
            "control_state" to controlStateMessage(true),
            "control_state_no_access" to controlStateMessage(false),
            "touch_screen_down" to touch(6, TouchScreen.Phase.PHASE_DOWN, 400, 1000, 81_234_567),
            "touch_screen_move" to touch(6, TouchScreen.Phase.PHASE_MOVE, 863, 0, 81_234_583),
            "touch_screen_up" to touch(6, TouchScreen.Phase.PHASE_UP, 0, 0, 81_234_600),
            "press_key_back" to keyPressed(6, PressKey.Key.KEY_BACK),
            "press_key_power_menu" to keyPressed(6, PressKey.Key.KEY_POWER_MENU),
            "press_key_down" to keyPressed(6, PressKey.Key.KEY_DOWN),
            "type_text" to typed(6, "Hé 👩‍💻\n"),
            "call_state_no_access" to callStateMessage(callState { }),
            "call_state" to callStateMessage(
                callState {
                    access = true
                    calls += listOf(
                        phoneCall {
                            id = "c1"
                            number = "+15550100"
                            name = "Maya"
                            state = PhoneCall.State.STATE_ACTIVE
                            seconds = 0
                            actions += listOf(CallAction.CALL_ACTION_END, CallAction.CALL_ACTION_HOLD)
                        },
                        phoneCall {
                            id = "c2"
                            state = PhoneCall.State.STATE_RINGING
                            actions += listOf(CallAction.CALL_ACTION_ANSWER, CallAction.CALL_ACTION_DECLINE)
                        },
                    )
                    history = 3
                    audioAccess = true
                    audio = callAudio {
                        muted = true
                        devices += listOf(
                            CallAudioKt.device {
                                id = "e1"
                                name = "Phone"
                                kind = CallAudio.Kind.KIND_EARPIECE
                            },
                            CallAudioKt.device {
                                id = "b1"
                                name = "Buds"
                                kind = CallAudio.Kind.KIND_BLUETOOTH
                            },
                        )
                        device = "b1"
                    }
                },
            ),
            "list_calls" to peerMessage { listCalls = callListRequest(18, pageRequest(100)) },
            "list_calls_missed" to peerMessage { listCalls = callListRequest(19, pageRequest(100, "1798100000000:3"), "maya", missed = true) },
            "calls" to callsMessage(
                18,
                Page(
                    listOf(
                        callRecord("42", CallRecord.Kind.KIND_INCOMING, 1_798_100_000, 75, "+15550100", "Maya"),
                        callRecord("41", CallRecord.Kind.KIND_MISSED, 1_798_000_000),
                    ),
                    "1798000000000:41", 12,
                ),
            ),
            "place_call" to callPlaced(6, "+15550100"),
            "control_call" to callControlled(7, "c2", CallAction.CALL_ACTION_DECLINE),
            "change_call_audio_mute" to callAudioChanged(8, muted = false),
            "change_call_audio_device" to callAudioChanged(9, device = "b1"),
            "call_result" to peerMessage { callResult = callResult(7, null) },
            "call_result_no_access" to peerMessage { callResult = callResult(7, CallResult.Failure.FAILURE_NO_ACCESS) },
            "call_result_gone" to peerMessage { callResult = callResult(7, CallResult.Failure.FAILURE_GONE) },
            "call_result_failed" to peerMessage { callResult = callResult(7, CallResult.Failure.FAILURE_FAILED) },
            "clipboard_state" to clipboardStateMessage(true),
            "clipboard_state_no_access" to clipboardStateMessage(false),
            "clipboard_text" to clipboardTextMessage(1_798_100_000_123, "Hé 👩‍💻\n\thttps://example.com/?q=1&b=ü", 2),
            "clipboard_text_too_long" to clipboardTextMessage(1_798_100_000_456, "a".repeat(ClipboardLimits.MAX_BYTES + 1), -1),
            "watch_computer" to watchComputerMessage(false),
            "watch_computer_live" to watchComputerMessage(true),
            "computer_state" to peerMessage { computerState = COMPUTER },
            "computer_state_no_battery" to peerMessage {
                computerState = computerState {
                    access = true
                    storageSize = 1000
                    memorySize = 2000
                    processorLoad = 100
                }
            },
            "computer_state_no_access" to peerMessage { computerState = computerState { sharesFiles = true } },
            "offer_ready" to peerMessage { offerReady = empty {} },
            "offer_files" to peerMessage {
                offerFiles = fileOffer { id = OFFER_ID; files = 3; size = 5_000_000_000; title = "Trip 👩‍💻" }
            },
            "download_file_offered" to peerMessage {
                downloadFile = fileDownloadRequest(21, "", 65_536).copy { offered = offeredFile { offer = OFFER_ID; number = 2 } }
            },
            "file_start_offered" to peerMessage {
                fileStart = fileStart(21, 5_000_000_000, 1_798_000_001).copy { path = "Trip/IMG_2.jpg"; type = "image/jpeg" }
            },
            "offer_ended_complete" to offerEndedMessage(OfferEnded.Reason.REASON_COMPLETE).copy { offerEnded = offerEnded.copy { skipped = 1 } },
            "offer_ended_declined" to offerEndedMessage(OfferEnded.Reason.REASON_DECLINED),
            "offer_ended_stopped" to offerEndedMessage(OfferEnded.Reason.REASON_STOPPED),
            "offer_ended_no_space" to offerEndedMessage(OfferEnded.Reason.REASON_NO_SPACE),
            "offer_ended_failed" to offerEndedMessage(OfferEnded.Reason.REASON_FAILED),
            "withdraw_offer" to peerMessage { withdrawOffer = withdrawOffer { id = OFFER_ID } },
        )
    }
}
