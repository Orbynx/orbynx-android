package com.orbynx.orbynx_android.devices.storage

/** Why a Mac can't be trusted. The message can be shown to the user. */
sealed class DeviceStorageError(message: String) : Exception(message) {
    /** A trusted Mac came back with another key. Never accept it silently. */
    class IdentityChanged :
        DeviceStorageError("This Mac's identity has changed. If you expected that, remove the Mac from this phone and link it again.")

    /** Another trusted Mac has this key. */
    class IdentityInUse : DeviceStorageError("This identity already belongs to another linked Mac.")
}
