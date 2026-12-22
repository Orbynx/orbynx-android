package com.orbynx.orbynx_android.security

/**
 * Loads this phone's identity, or creates and stores one on first use. If the
 * stored identity cannot be read it throws: a silent replacement would make
 * this phone a stranger to every Mac that trusts it.
 */
class DeviceIdentityManager(private val storage: KeystoreStorage) {
    private var cached: DeviceIdentity? = null

    /** Blocking: call it off the main thread. Throws a [SecurityError]. */
    @Synchronized
    fun loadOrCreate(): DeviceIdentity = cached ?: (load() ?: create()).also { cached = it }

    private fun load(): DeviceIdentity? {
        val keys = storage.load(NAME) ?: return null
        if (keys.size != 2 * DeviceIdentity.KEY_LENGTH) throw SecurityError.Unreadable()
        return DeviceIdentity(
            publicKey = keys.copyOfRange(0, DeviceIdentity.KEY_LENGTH),
            privateKey = keys.copyOfRange(DeviceIdentity.KEY_LENGTH, keys.size),
        )
    }

    private fun create(): DeviceIdentity {
        val identity = DeviceIdentity.generate()
        storage.create(NAME, identity.publicKey + identity.privateKey)
        return identity
    }

    private companion object {
        const val NAME = "device-identity.x25519"
    }
}
