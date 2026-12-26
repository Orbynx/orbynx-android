package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.communication.dismissNotifications
import com.orbynx.orbynx_android.communication.fileDownloadRequest
import com.orbynx.orbynx_android.communication.fileListRequest
import com.orbynx.orbynx_android.communication.imageRequest
import com.orbynx.orbynx_android.communication.markReadRequest
import com.orbynx.orbynx_android.communication.pageRequest
import com.orbynx.orbynx_android.communication.photoListRequest
import com.orbynx.orbynx_android.communication.sendTextRequest
import com.orbynx.orbynx_android.communication.textListRequest
import com.orbynx.orbynx_android.communication.thumbnailRequest
import com.orbynx.orbynx_android.devices.session.AnswerLine
import com.orbynx.orbynx_android.devices.session.StreamLine
import com.orbynx.orbynx_android.devices.session.WhenFull
import com.orbynx.protocol.AlbumListRequest
import com.orbynx.protocol.ContactListRequest
import com.orbynx.protocol.ConversationListRequest
import com.orbynx.protocol.FileListRequest
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import com.orbynx.protocol.PhotoListRequest
import com.orbynx.protocol.PressNotification
import com.orbynx.protocol.SnoozeNotification
import com.orbynx.protocol.Subscribe
import com.orbynx.protocol.TextListRequest
import com.orbynx.protocol.peerMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What each service offers to Macs. `MacSessionsTest` has what sessions make of it. */
@OptIn(ExperimentalCoroutinesApi::class)
class ServicesTest {
    private val features = listOf(
        ReportService(emptyFlow(), emptyFlow()), testFileService(), testPhotoService(), testTextService(),
        testNotificationService(), TransferService({ emptyFlow() }) {},
    )
    private val answers = features.flatMap { it.lines }.filterIsInstance<AnswerLine>()

    private fun line(message: PeerMessage) = answers.single { message.contentCase in it.types }

    /** The limits are a contract with the Mac, or protect the phone. */
    @Test fun everyRequestHasOneLineWithItsLimit() {
        val newest = WhenFull.DropOldest(8)
        val all = WhenFull.EndSession(16)
        val expected = mapOf(
            setOf(ContentCase.LIST_FILES) to (newest to 1),
            setOf(ContentCase.LIST_ALBUMS) to (newest to 1),
            setOf(ContentCase.LIST_PHOTOS) to (newest to 1),
            setOf(ContentCase.LOAD_THUMBNAIL) to (all to 4),
            setOf(ContentCase.LIST_CONVERSATIONS, ContentCase.LIST_TEXTS, ContentCase.LIST_CONTACTS) to (newest to 1),
            setOf(ContentCase.MARK_READ) to (newest to 1),
            setOf(ContentCase.SEND_TEXT) to (all to 1),
            setOf(
                ContentCase.DISMISS_NOTIFICATIONS, ContentCase.PRESS_NOTIFICATION, ContentCase.SNOOZE_NOTIFICATION,
                ContentCase.LOAD_IMAGE,
            ) to (all to 1),
        )
        assertEquals(expected, answers.associate { it.types to (it.whenFull to it.workers) })
        val downloads = features.flatMap { it.lines }.filterIsInstance<StreamLine>().single()
        assertEquals(setOf(ContentCase.DOWNLOAD_FILE, ContentCase.CANCEL_DOWNLOAD), downloads.types)
        assertEquals(16, downloads.maxOpen)
    }

    @Test fun everyTopicHasOnePublisher() {
        assertEquals(
            listOf(
                Subscribe.Topic.TOPIC_BATTERY, Subscribe.Topic.TOPIC_SCREEN_TIME, Subscribe.Topic.TOPIC_TEXTS,
                Subscribe.Topic.TOPIC_NOTIFICATIONS,
            ),
            features.flatMap { it.publishers.keys },
        )
    }

    private val requests = listOf(
        peerMessage { listFiles = fileListRequest(1, "DCIM", pageRequest(10)) } to ContentCase.FILES_FAILED,
        peerMessage { listPhotos = photoListRequest(1, pageRequest(10)) } to ContentCase.FILES_FAILED,
        peerMessage { loadThumbnail = thumbnailRequest(1, "") } to ContentCase.THUMBNAIL,
        peerMessage { listTexts = textListRequest(1, "3", pageRequest(10)) } to ContentCase.FILES_FAILED,
        peerMessage { markRead = markReadRequest("3", "42") } to null,
        peerMessage { sendText = sendTextRequest(1, "+15550100", "Hi") } to ContentCase.TEXT_RESULT,
        peerMessage { dismissNotifications = dismissNotifications(1, listOf("a".repeat(32))) } to ContentCase.NOTIFICATION_RESULT,
        // Never checked: it has an answer for anything.
        peerMessage { loadImage = imageRequest("") } to ContentCase.IMAGE,
    )

    @Test fun validRequestsAreTakenAndAnswered() = runTest {
        for ((request, answer) in requests) {
            assertTrue("$answer", line(request).isValid(request))
            assertEquals(answer, line(request).answer(request)?.contentCase)
        }
    }

    @Test fun invalidRequestsAreRefused() {
        val invalid = listOf(
            peerMessage { listFiles = FileListRequest.getDefaultInstance() },
            peerMessage { listAlbums = AlbumListRequest.getDefaultInstance() },
            peerMessage { listPhotos = PhotoListRequest.getDefaultInstance() },
            peerMessage { listConversations = ConversationListRequest.getDefaultInstance() },
            peerMessage { listTexts = TextListRequest.getDefaultInstance() },
            peerMessage { listContacts = ContactListRequest.getDefaultInstance() },
            peerMessage { markRead = markReadRequest("3", "") },
            peerMessage { sendText = sendTextRequest(1, "12", "Hi") },
            peerMessage { dismissNotifications = dismissNotifications(1, emptyList()) },
            peerMessage { pressNotification = PressNotification.getDefaultInstance() },
            peerMessage { snoozeNotification = SnoozeNotification.getDefaultInstance() },
        )
        for (request in invalid) assertFalse("${request.contentCase}", line(request).isValid(request))
    }

    /** A phone that never sleeps is soon empty. */
    @Test fun thePhoneStaysAwakeOnlyDuringATransfer() = runTest {
        val rest = CompletableDeferred<Unit>()
        val awake = ArrayList<Pair<Long, Boolean>>()
        val service = TransferService({ flow { rest.await() } }) {
            awake += currentTime to true
            try {
                awaitCancellation()
            } finally {
                awake += currentTime to false
            }
        }
        backgroundScope.launch { service.run() }
        advanceTimeBy(5_000)
        assertTrue(awake.isEmpty())
        val line = service.lines.single()
        val request = peerMessage { downloadFile = fileDownloadRequest(1, "a") }
        val done = launch { line.answer(request).collect {} }
        val cancelled = launch { line.answer(request).collect { } }
        advanceTimeBy(2_000)
        cancelled.cancel()
        advanceTimeBy(2_000)
        assertEquals("the other one goes on", listOf(5_000L to true), awake)
        rest.complete(Unit)
        done.join()
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(listOf(5_000L to true, 10_000L to false), awake)
    }
}
