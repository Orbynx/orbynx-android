package com.orbynx.orbynx_android.shared

/**
 * Message framing on a TCP stream. Shared contract with the Mac:
 *
 *     frame = length (2 bytes, unsigned big-endian) || payload (length bytes)
 *
 * The payload is 1 to 65535 bytes. An empty frame is invalid.
 */
object MessageFrame {
    const val HEADER_LENGTH = 2
    const val MAX_PAYLOAD_LENGTH = 65535

    /** The frame for [payload]: its length header, then the payload. */
    fun encode(payload: ByteArray): ByteArray {
        val length = validate(payload.size)
        val frame = ByteArray(HEADER_LENGTH + length)
        frame[0] = (length shr 8).toByte()
        frame[1] = length.toByte()
        payload.copyInto(frame, HEADER_LENGTH)
        return frame
    }

    /** The payload length announced by a frame header. Untrusted input. */
    fun payloadLength(header: ByteArray): Int {
        require(header.size == HEADER_LENGTH)
        return validate((header[0].toInt() and 0xFF shl 8) or (header[1].toInt() and 0xFF))
    }

    private fun validate(length: Int): Int {
        if (length == 0) throw NetworkError.EmptyFrame()
        if (length > MAX_PAYLOAD_LENGTH) throw NetworkError.FrameTooLarge(length)
        return length
    }
}
