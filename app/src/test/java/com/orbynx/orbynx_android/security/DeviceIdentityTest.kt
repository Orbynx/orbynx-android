package com.orbynx.orbynx_android.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test fun publicKeysThatIdentifyNobodyAreInvalid() {
        for (key in LOW_ORDER_KEYS) assertFalse(key, DeviceIdentity.isValidPublicKey(key.hexToByteArray()))
        for (size in listOf(0, 31, 33)) assertFalse(DeviceIdentity.isValidPublicKey(ByteArray(size) { 9 }))
        repeat(20) { assertTrue(DeviceIdentity.isValidPublicKey(DeviceIdentity.generate().publicKey)) }
    }

    companion object {
        /** The same keys as in the Mac's `DeviceIdentityTests`, and zero with the ignored top bit set. */
        val LOW_ORDER_KEYS = listOf(
            "0000000000000000000000000000000000000000000000000000000000000000",
            "0100000000000000000000000000000000000000000000000000000000000000",
            "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800",
            "5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157",
            "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "0000000000000000000000000000000000000000000000000000000000000080",
        )
    }
}
