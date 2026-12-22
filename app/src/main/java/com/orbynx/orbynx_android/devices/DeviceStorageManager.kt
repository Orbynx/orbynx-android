package com.orbynx.orbynx_android.devices

import java.util.UUID
import kotlinx.coroutines.flow.Flow

/**
 * Stores the Macs this phone knows. It is the only code that reads or writes
 * the database. It holds public data only: keys belong in `security`.
 */
class DeviceStorageManager(
    private val macs: LinkedMacDao,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    /** Every known Mac, most recently connected first. */
    val devices: Flow<List<LinkedMac>> = macs.observeAll()

    /**
     * Records a Mac that answered the test message. An address is not an
     * identity, so this never changes a trusted Mac: it only updates an
     * earlier untrusted record for the same address.
     */
    suspend fun saveConnected(host: String, port: Int): LinkedMac {
        val now = nowMillis()
        return macs.saveConnected(
            LinkedMac(
                id = UUID.randomUUID().toString(),
                // The QR code does not carry the Mac's name yet.
                name = "Mac at $host",
                host = host,
                port = port,
                status = LinkedMac.Status.CONNECTED,
                firstConnectedAt = now,
                lastConnectedAt = now,
            ),
        )
    }

    suspend fun remove(id: String) = macs.delete(id)
}
