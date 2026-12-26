package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.devices.session.AnswerLine
import com.orbynx.orbynx_android.devices.session.MacFeature
import com.orbynx.orbynx_android.files.PhoneFiles
import com.orbynx.orbynx_android.photos.PhonePhotos
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import java.io.File

// The real services, on a phone whose user allowed nothing.

fun testFileService() = FileService(PhoneFiles(File("nowhere"), { false }) { null })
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
