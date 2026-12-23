package com.orbynx.orbynx_android.devices.storage

import com.orbynx.orbynx_android.communication.DeviceDescription
import com.orbynx.orbynx_android.security.DeviceIdentity
import kotlinx.coroutines.flow.Flow

/**
 * Stores the Macs this phone trusts. It is the only code that reads or writes
 * the database. It holds public data only: private keys belong in `security`.
 */
class DeviceStorageManager(
    private val macs: TrustedMacDao,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    /** Every trusted Mac, most recently linked first. */
    val devices: Flow<List<TrustedMac>> = macs.observeAll()

    /**
     * Throws a [DeviceStorageError] if this id or key conflicts with a trusted
     * Mac. Pairing calls it before it asks the user. The same id with the same
     * key is fine: linking again repairs a pairing that only one side still has.
     */
    suspend fun checkCanTrust(id: String, publicKey: ByteArray) {
        macs.findMatching(id, DeviceIdentity.fingerprint(publicKey))
    }

    /**
     * Pins a Mac that both users approved. [publicKey] must be the one proven
     * in the handshake, and [mac] must be validated. If the Mac is linked
     * already, only its name, model and system change. Throws like
     * [checkCanTrust].
     */
    suspend fun trust(mac: DeviceDescription, publicKey: ByteArray): TrustedMac = macs.trust(
        TrustedMac(
            id = mac.id,
            name = mac.name.trim(),
            model = mac.model.trim(),
            operatingSystem = mac.os.trim(),
            publicKey = publicKey,
            fingerprint = DeviceIdentity.fingerprint(publicKey),
            pairedAt = nowMillis(),
        ),
    )

    /** The trusted Mac that holds [publicKey], which must be proven in a handshake. */
    suspend fun find(publicKey: ByteArray): TrustedMac? = macs.findByFingerprint(DeviceIdentity.fingerprint(publicKey))

    /**
     * Updates the name, model and system of a trusted Mac. [mac] must be
     * validated. Returns `false` if no Mac is trusted with this id and key:
     * unlike [trust], it never adds one.
     */
    suspend fun describe(mac: DeviceDescription, publicKey: ByteArray): Boolean =
        macs.describe(mac.id, DeviceIdentity.fingerprint(publicKey), mac.name.trim(), mac.model.trim(), mac.os.trim()) > 0

    /** Deletes the Mac and its pinned key. It must be linked again to be trusted. */
    suspend fun revoke(id: String) = macs.delete(id)
}
