package com.orbynx.orbynx_android.security

import java.security.KeyPairGenerator
import java.security.MessageDigest

/**
 * This phone's long-term identity: an X25519 key pair (RFC 7748), the type
 * the Mac uses too.
 *
 * Keys are held as their 32 raw bytes, the form the Mac exchanges. Java's key
 * classes wrap them in fixed ASN.1 headers (RFC 8410), removed here.
 */
class DeviceIdentity(val publicKey: ByteArray, val privateKey: ByteArray) {
    init {
        require(publicKey.size == KEY_LENGTH && privateKey.size == KEY_LENGTH)
    }

    /** Lowercase hex SHA-256 of the raw public key. Shared contract with the Mac. */
    val fingerprint: String = fingerprint(publicKey)

    companion object {
        const val KEY_LENGTH = 32

        // SubjectPublicKeyInfo and PKCS #8 headers of a 32-byte X25519 key.
        private val PUBLIC_HEADER = "302a300506032b656e032100".hexToByteArray()
        private val PRIVATE_HEADER = "302e020100300506032b656e04220420".hexToByteArray()

        fun generate(): DeviceIdentity {
            val pair = KeyPairGenerator.getInstance("XDH").generateKeyPair()
            return DeviceIdentity(
                publicKey = rawKey(pair.public.encoded, PUBLIC_HEADER),
                privateKey = rawKey(pair.private.encoded, PRIVATE_HEADER),
            )
        }

        fun fingerprint(publicKey: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(publicKey).toHexString()

        private fun rawKey(encoded: ByteArray, header: ByteArray): ByteArray {
            check(encoded.size == header.size + KEY_LENGTH && encoded.copyOf(header.size).contentEquals(header)) {
                "The platform returned an unexpected key encoding"
            }
            return encoded.copyOfRange(header.size, encoded.size)
        }
    }
}
