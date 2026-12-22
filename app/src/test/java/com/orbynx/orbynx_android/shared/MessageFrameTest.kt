package com.orbynx.orbynx_android.shared

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MessageFrameTest {
    @Test fun encodesGoldenVector() {
        assertArrayEquals("000568656c6c6f".hexToByteArray(), MessageFrame.encode("hello".toByteArray()))
    }

    @Test fun readsLengthAsUnsignedBigEndian() {
        assertEquals(5, MessageFrame.payloadLength(byteArrayOf(0, 5)))
        assertEquals(256, MessageFrame.payloadLength(byteArrayOf(1, 0)))
        assertEquals(0x80FF, MessageFrame.payloadLength(byteArrayOf(0x80.toByte(), 0xFF.toByte())))
        assertEquals(65535, MessageFrame.payloadLength(byteArrayOf(-1, -1)))
    }

    @Test fun encodesLargestPayload() {
        val frame = MessageFrame.encode(ByteArray(65535))
        assertEquals(65537, frame.size)
        assertArrayEquals(byteArrayOf(-1, -1), frame.copyOf(2))
    }

    @Test fun rejectsEmptyAndOversizedPayloads() {
        assertThrows(NetworkError.EmptyFrame::class.java) { MessageFrame.encode(ByteArray(0)) }
        assertThrows(NetworkError.FrameTooLarge::class.java) { MessageFrame.encode(ByteArray(65536)) }
        assertThrows(NetworkError.EmptyFrame::class.java) { MessageFrame.payloadLength(ByteArray(2)) }
    }
}
