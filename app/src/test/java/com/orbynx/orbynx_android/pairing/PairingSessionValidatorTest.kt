package com.orbynx.orbynx_android.pairing

import com.orbynx.orbynx_android.pairing.PairingPayloadTest.Companion.GOLDEN
import com.orbynx.orbynx_android.security.DeviceIdentityTest
import java.util.Base64
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PairingSessionValidatorTest {
    private fun validateAt(millis: Long, code: String = GOLDEN) = PairingSessionValidator(nowMillis = { millis }).validate(code)

    private inline fun <reified E : PairingError> assertRefused(millis: Long, code: String = GOLDEN) {
        assertThrows(E::class.java) { validateAt(millis, code) }
    }

    /** The rule is `expiry - now > 0`, with no tolerance. */
    @Test fun acceptsOnlyWhileTimeIsLeft() {
        assertEquals("6f1e2d3c-4b5a-4978-8a6b-5c4d3e2f1a0b", validateAt(EXPIRY - 120_000).sessionId.toString())
        validateAt(EXPIRY - 1)
        assertRefused<PairingError.ExpiredCode>(EXPIRY)
        assertRefused<PairingError.ExpiredCode>(EXPIRY + 1)
        assertRefused<PairingError.ExpiredCode>(EXPIRY + 86_400_000)
    }

    /** The Mac's clock decides, so a slow phone clock is no reason to refuse. */
    @Test fun acceptsWhenThePhonesClockIsBehind() {
        validateAt(EXPIRY - 86_400_000)
    }

    @Test fun theTimeZoneMakesNoDifference() {
        val original = TimeZone.getDefault()
        try {
            for (zone in listOf("Pacific/Kiritimati", "Asia/Kolkata", "UTC", "Pacific/Pago_Pago")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone))
                validateAt(EXPIRY - 1)
                assertRefused<PairingError.ExpiredCode>(EXPIRY)
            }
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test fun usesThePhonesClockByDefault() {
        val now = System.currentTimeMillis() / 1000
        val validator = PairingSessionValidator()
        validator.validate(GOLDEN.replace("1798000000", "${now + 60}"))
        assertThrows(PairingError.ExpiredCode::class.java) { validator.validate(GOLDEN.replace("1798000000", "$now")) }
    }

    @Test fun theLargestExpiryIsAccepted() {
        validateAt(EXPIRY, GOLDEN.replace("1798000000", "${Long.MAX_VALUE}"))
    }

    @Test fun refusesOtherCodesAndOldVersions() {
        assertRefused<PairingError.InvalidCode>(0, "https://example.com")
        assertRefused<PairingError.InvalidCode>(0, GOLDEN.replace("v=2", "v=1"))
    }

    @Test fun refusesAddressesOutsideTheLocalNetwork() {
        for (host in listOf("8.8.8.8", "127.0.0.1", "my-mac.local")) {
            assertRefused<PairingError.NotLocal>(0, GOLDEN.replace("192.168.1.10", host))
        }
    }

    /** Anyone could pass a handshake as a Mac with such a key. */
    @Test fun refusesKeysThatIdentifyNobody() {
        for (key in DeviceIdentityTest.LOW_ORDER_KEYS) {
            val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(key.hexToByteArray())
            assertRefused<PairingError.InvalidCode>(0, GOLDEN.replace(Regex("pk=[^&]+"), "pk=$encoded"))
        }
    }

    private companion object {
        const val EXPIRY = 1_798_000_000_000L
    }
}
