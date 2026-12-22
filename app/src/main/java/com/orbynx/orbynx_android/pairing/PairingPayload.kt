package com.orbynx.orbynx_android.pairing

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.Base64
import java.util.UUID

/**
 * What the Mac puts in its pairing QR code. Shared contract with the Mac,
 * version 2:
 *
 *     orbynx://pair?v=2&sid=<uuid>&host=<host>&port=<port>&pk=<key>&exp=<unix>
 *
 * Only the Mac makes these, so this class only decodes. The code is untrusted
 * input, and each value has exactly one accepted spelling. `android.net.Uri`
 * and `URLDecoder` accept more than the format allows, so they are not used.
 */
class PairingPayload private constructor(
    val sessionId: UUID,
    val host: String,
    val port: Int,
    /** The Mac's long-term X25519 identity key, 32 raw bytes. The handshake proves that the Mac holds it. */
    val publicKey: ByteArray,
    val expiresAtSeconds: Long,
) {
    companion object {
        private const val PREFIX = "orbynx://pair?"
        private const val VERSION = 2L
        private val SESSION_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val PUBLIC_KEY = Regex("[A-Za-z0-9_-]{43}")
        private val DECIMAL = Regex("0|[1-9][0-9]{0,18}")
        private const val HEX = "0123456789ABCDEF"

        /** The payload in [text], or `null` if it breaks any rule of the format. */
        fun decode(text: String): PairingPayload? {
            if (!text.startsWith(PREFIX)) return null
            val values = HashMap<String, String>()
            for (field in text.substring(PREFIX.length).split('&')) {
                val separator = field.indexOf('=')
                if (separator <= 0) return null
                val name = field.substring(0, separator)
                if (values.put(name, field.substring(separator + 1)) != null) return null
            }

            if (decimal(values["v"]) != VERSION) return null
            val sessionId = values["sid"]?.takeIf(SESSION_ID::matches) ?: return null
            val host = values["host"]?.let(::percentDecode) ?: return null
            if (host.isEmpty() || host != host.trim()) return null
            val port = decimal(values["port"])?.takeIf { it in 1..65535 } ?: return null
            val publicKey = values["pk"]?.let(::decodeKey) ?: return null
            val expiresAt = decimal(values["exp"]) ?: return null
            return PairingPayload(UUID.fromString(sessionId), host, port.toInt(), publicKey, expiresAt)
        }

        /** Plain ASCII decimal, without a sign or leading zeros. */
        private fun decimal(text: String?): Long? = text?.takeIf(DECIMAL::matches)?.toLongOrNull()

        private fun decodeKey(text: String): ByteArray? {
            if (!PUBLIC_KEY.matches(text)) return null
            val key = try {
                Base64.getUrlDecoder().decode(text)
            } catch (_: IllegalArgumentException) {
                return null
            }
            // The last character has unused bits, which must be zero.
            return key.takeIf { Base64.getUrlEncoder().withoutPadding().encodeToString(it) == text }
        }

        private fun isUnreserved(char: Char) =
            char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char in "-._~"

        private fun percentDecode(text: String): String? {
            val bytes = ByteBuffer.allocate(text.length)
            var index = 0
            while (index < text.length) {
                val char = text[index]
                if (isUnreserved(char)) {
                    bytes.put(char.code.toByte())
                    index += 1
                    continue
                }
                if (char != '%' || index + 2 >= text.length) return null
                val high = HEX.indexOf(text[index + 1])
                val low = HEX.indexOf(text[index + 2])
                if (high < 0 || low < 0) return null
                val value = high * 16 + low
                if (isUnreserved(value.toChar())) return null
                bytes.put(value.toByte())
                index += 3
            }
            bytes.flip()
            return try {
                Charsets.UTF_8.newDecoder().decode(bytes).toString()
            } catch (_: CharacterCodingException) {
                null
            }
        }
    }
}
