package com.orbynx.orbynx_android.app

import android.app.Application
import androidx.room.Room
import com.orbynx.orbynx_android.communication.SecureChannel
import com.orbynx.orbynx_android.devices.DeviceDatabase
import com.orbynx.orbynx_android.devices.DeviceStorageManager
import com.orbynx.orbynx_android.devices.ThisPhone
import com.orbynx.orbynx_android.pairing.PairingService
import com.orbynx.orbynx_android.pairing.PairingSessionValidator
import com.orbynx.orbynx_android.security.DeviceIdentityManager
import com.orbynx.orbynx_android.security.KeystoreStorage
import com.orbynx.orbynx_android.shared.LocalNetwork
import com.orbynx.orbynx_android.shared.TCPConnection
import com.orbynx.orbynx_android.shared.ThemeStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Creates the app's services, one of each. */
class OrbynxApplication : Application() {
    val themes by lazy { ThemeStore(this) }
    val identity by lazy { DeviceIdentityManager(KeystoreStorage(noBackupFilesDir)) }
    val devices by lazy {
        val database = Room.databaseBuilder(this, DeviceDatabase::class.java, "devices.db")
            .addMigrations(DeviceDatabase.MIGRATION_1_2, DeviceDatabase.MIGRATION_2_3)
            .build()
        DeviceStorageManager(database.trustedMacs())
    }
    val pairing by lazy {
        PairingService(PairingSessionValidator(), devices, ThisPhone(this)::describe) { session ->
            val (phone, connection) = withContext(Dispatchers.IO) {
                identity.loadOrCreate() to
                    TCPConnection(session.host, session.port, LocalNetwork.socketFactory(this@OrbynxApplication, session.host))
            }
            SecureChannel.initiate(connection, phone, session.publicKey)
        }
    }
}
