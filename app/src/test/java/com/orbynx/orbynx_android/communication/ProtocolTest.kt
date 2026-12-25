package com.orbynx.orbynx_android.communication

import com.google.protobuf.InvalidProtocolBufferException
import com.orbynx.protocol.DeviceDescription.Kind
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.deviceDescription
import com.orbynx.protocol.empty
import com.orbynx.protocol.peerMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * The generated messages of `orbynx-shared`. The bytes come from `protoc --encode`, and the Mac
 * tests the same ones (`ProtocolTests`). The app doesn't use these messages yet: see
 * `docs/protobuf-plan.md` in `orbynx-mac`.
 */
class ProtocolTest {
    private val hello = peerMessage {
        hello = deviceDescription {
            id = "phone-1"
            name = "Pixel 9"
            model = "Google Pixel 9"
            os = "Android 17"
            kind = Kind.KIND_PHONE
        }
    }

    @Test
    fun messagesMatchTheSharedVectors() {
        val vectors = listOf(
            hello to "8201300a0770686f6e652d311207506978656c20391a0e476f6f676c6520506978656c2039220a416e64726f69642031372801",
            peerMessage { ping = empty { } } to "8a0100",
        )
        for ((message, hex) in vectors) {
            val bytes = message.toByteArray()
            assertEquals(hex, bytes.joinToString("") { "%02x".format(it) })
            assertEquals(message, PeerMessage.parseFrom(bytes))
        }
    }

    @Test
    fun aJsonMessageOfAnOlderAppIsRefused() {
        val old = byteArrayOf(0x10) +
            """{"id":"phone-1","name":"Pixel 9","model":"Google Pixel 9","os":"Android 17","kind":"phone"}""".toByteArray()
        assertThrows(InvalidProtocolBufferException::class.java) { PeerMessage.parseFrom(old) }
    }
}
