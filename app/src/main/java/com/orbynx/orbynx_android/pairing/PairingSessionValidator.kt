package com.orbynx.orbynx_android.pairing

import com.orbynx.orbynx_android.security.DeviceIdentity
import com.orbynx.orbynx_android.shared.LocalNetwork

/**
 * Checks a scanned pairing session before the phone connects to it.
 *
 * `exp` and the phone's clock both count seconds since 1970 in UTC, so the two
 * devices can be set to different time zones. The Mac repeats the time check
 * with its own clock, and its answer is final.
 */
class PairingSessionValidator(
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val isLocalAddress: (String) -> Boolean = LocalNetwork::isLocalAddress,
) {
    /** The session in [scannedText]. Throws a [PairingError] if it must not be used. */
    fun validate(scannedText: String): PairingPayload {
        val session = PairingPayload.decode(scannedText) ?: throw PairingError.InvalidCode()
        if (!isLocalAddress(session.host)) throw PairingError.NotLocal()
        val secondsLeft = session.expiresAtSeconds - nowMillis() / 1000
        if (secondsLeft <= 0) throw PairingError.ExpiredCode()
        if (!DeviceIdentity.isValidPublicKey(session.publicKey)) throw PairingError.InvalidCode()
        return session
    }
}
