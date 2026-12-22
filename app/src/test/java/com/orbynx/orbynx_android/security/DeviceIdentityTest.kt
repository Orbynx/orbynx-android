package com.orbynx.orbynx_android.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DeviceIdentityTest {
    @Test fun fingerprintMatchesTheMac() {
        assertEquals(
            "66687aadf862bd776c8fc18b8e9f8e20089714856ee233b3902a591d0d5f2925",
            DeviceIdentity.fingerprint(ByteArray(32)),
        )
    }

    @Test fun generatesDifferentKeys() {
        val first = DeviceIdentity.generate()
        val second = DeviceIdentity.generate()
        assertFalse(first.publicKey.contentEquals(second.publicKey))
        assertFalse(first.privateKey.contentEquals(first.publicKey))
    }
}
