package com.orbynx.orbynx_android.communication

import java.util.UUID
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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

    @Test fun refusesMalformedMessages() {
        val malformed = listOf(
            0x00 to "", 0x07 to "{}", 0x0F to "", 0x14 to "", 0xFF to "", // unknown types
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
        )
    }
}
