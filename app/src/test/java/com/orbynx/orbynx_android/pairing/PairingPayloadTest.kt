package com.orbynx.orbynx_android.pairing

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The same vectors and malformed cases as the Mac's `PairingPayloadTests`. */
class PairingPayloadTest {
    private fun withHost(host: String) = GOLDEN.replace("host=192.168.1.10", "host=$host")

    @Test fun decodesGoldenVector() {
        val payload = PairingPayload.decode(GOLDEN)!!
        assertEquals("6f1e2d3c-4b5a-4978-8a6b-5c4d3e2f1a0b", payload.sessionId.toString())
        assertEquals("192.168.1.10", payload.host)
        assertEquals(47000, payload.port)
        assertArrayEquals(ByteArray(32) { it.toByte() }, payload.publicKey)
        assertEquals(1_798_000_000L, payload.expiresAtSeconds)
    }

    @Test fun acceptsAnyOrderAndIgnoresUnknownFields() {
        val fields = GOLDEN.removePrefix("orbynx://pair?").split('&').reversed() + "name=future"
        assertEquals("192.168.1.10", PairingPayload.decode("orbynx://pair?" + fields.joinToString("&"))?.host)
    }

    @Test fun decodesEscapedHosts() {
        val hosts = mapOf(
            "%3A%3A1" to "::1",
            "fe80%3A%3A1%25en0" to "fe80::1%en0",
            "my-mac.local" to "my-mac.local",
            "a%20b%26c%3Dd" to "a b&c=d",
            "caf%C3%A9" to "café",
        )
        for ((encoded, host) in hosts) assertEquals(host, PairingPayload.decode(withHost(encoded))?.host)
    }

    @Test fun acceptsPortLimits() {
        assertNotNull(PairingPayload.decode(GOLDEN.replace("port=47000", "port=1")))
        assertNotNull(PairingPayload.decode(GOLDEN.replace("port=47000", "port=65535")))
    }

    @Test fun rejectsMalformedPayloads() {
        val malformed = mapOf(
            "empty" to "",
            "other text" to "https://example.com",
            "wrong scheme" to GOLDEN.replace("orbynx://", "https://"),
            "uppercase scheme" to GOLDEN.replace("orbynx://", "ORBYNX://"),
            "wrong action" to GOLDEN.replace("//pair?", "//join?"),
            "unsupported version" to GOLDEN.replace("v=2&", "v=3&"),
            "version 1, with a temporary key" to GOLDEN.replace("v=2&", "v=1&"),
            "leading-zero version" to GOLDEN.replace("v=2&", "v=02&"),
            "uppercase sid" to GOLDEN.replace("6f1e2d3c", "6F1E2D3C"),
            "malformed sid" to GOLDEN.replace("6f1e2d3c-", "6f1e2d3c"),
            "short sid" to GOLDEN.replace("6f1e2d3c-4b5a", "1-1"),
            "repeated field" to "$GOLDEN&port=1",
            "repeated unknown field" to "$GOLDEN&x=1&x=1",
            "empty host" to withHost(""),
            "unescaped reserved character" to withHost("a:b"),
            "unescaped plus" to withHost("a+b"),
            "unescaped non-ASCII" to withHost("café"),
            "lowercase escape" to withHost("a%3ab"),
            "escaped unreserved character" to withHost("%41"),
            "truncated escape" to withHost("a%3"),
            "invalid UTF-8" to withHost("%C3"),
            "leading whitespace" to withHost("%20a"),
            "trailing whitespace" to withHost("a%0A"),
            "port zero" to GOLDEN.replace("port=47000", "port=0"),
            "port too large" to GOLDEN.replace("port=47000", "port=65536"),
            "negative port" to GOLDEN.replace("port=47000", "port=-1"),
            "signed port" to GOLDEN.replace("port=47000", "port=+47000"),
            "leading-zero port" to GOLDEN.replace("port=47000", "port=047000"),
            "non-ASCII digits" to GOLDEN.replace("port=47000", "port=٤٧"),
            "short key" to GOLDEN.replace("Hh8&", "&"),
            "padded key" to GOLDEN.replace("Hh8&", "Hh8=&"),
            "standard base64 key" to GOLDEN.replace("AAEC", "+AEC"),
            "non-canonical key bits" to GOLDEN.replace("Hh8&", "Hh9&"),
            "non-numeric expiry" to GOLDEN.replace("exp=1798000000", "exp=soon"),
            "overflowing expiry" to GOLDEN.replace("exp=1798000000", "exp=9999999999999999999"),
            "field without a value" to "$GOLDEN&flag",
            "field without a name" to "$GOLDEN&=1",
            "empty field" to "$GOLDEN&",
        )
        for ((name, text) in malformed) assertNull(name, PairingPayload.decode(text))
    }

    @Test fun rejectsMissingFields() {
        val fields = GOLDEN.removePrefix("orbynx://pair?").split('&')
        for (field in fields) {
            assertNull("without $field", PairingPayload.decode("orbynx://pair?" + (fields - field).joinToString("&")))
        }
    }

    companion object {
        const val GOLDEN = "orbynx://pair?v=2&sid=6f1e2d3c-4b5a-4978-8a6b-5c4d3e2f1a0b&host=192.168.1.10" +
            "&port=47000&pk=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8&exp=1798000000"
    }
}
