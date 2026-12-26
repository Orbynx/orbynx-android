package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.devices.session.AnswerLine
import com.orbynx.orbynx_android.devices.session.MacFeature
import com.orbynx.orbynx_android.files.PhoneFiles
import com.orbynx.orbynx_android.messages.PhoneTexts
import com.orbynx.orbynx_android.messages.ReadMarks
import com.orbynx.orbynx_android.messages.StoredText
import com.orbynx.orbynx_android.messages.TextStore
import com.orbynx.orbynx_android.notifications.PhoneNotifications
import com.orbynx.orbynx_android.photos.PhonePhotos
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import com.orbynx.protocol.PhoneContact
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

// The real services, on a phone whose user allowed nothing.

fun testFileService() = FileService(PhoneFiles(File("nowhere"), { false }) { null })
fun testNotificationService() = NotificationService(PhoneNotifications({ false }, {}))
fun testTextService() = TextService(PhoneTexts(NoTexts, NoMarks) { _, _ -> null })
fun testPhotoService() = PhotoService(PhonePhotos({ false }, { null }, { null }))

/** The same feature, with its real limits and checks, but another answer to [type] and the others in its line. */
fun MacFeature.answering(type: ContentCase, answer: suspend (PeerMessage) -> PeerMessage?): MacFeature {
    val real = this
    return object : MacFeature {
        override val publishers = real.publishers
        override val lines = real.lines.map {
            if (it is AnswerLine && type in it.types) AnswerLine(it.types, it.whenFull, it.workers, it.isValid, answer) else it
        }
    }
}

private object NoTexts : TextStore {
    override fun isAllowed() = false
    override fun texts(thread: Long?): List<StoredText>? = null
    override fun contents(ids: List<Long>): Map<Long, String>? = null
    override fun search(query: String): Set<Long>? = null
    override fun contacts(): List<PhoneContact>? = null
    override fun thread(number: String): Long? = null
    override fun changes(): Flow<Unit> = emptyFlow()
}

private object NoMarks : ReadMarks {
    override fun get(thread: Long): String? = null
    override fun set(thread: Long, position: String) = Unit
}
