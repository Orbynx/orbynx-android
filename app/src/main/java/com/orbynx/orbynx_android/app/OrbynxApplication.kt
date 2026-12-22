package com.orbynx.orbynx_android.app

import android.app.Application
import androidx.room.Room
import com.orbynx.orbynx_android.communication.CommunicationService
import com.orbynx.orbynx_android.devices.DeviceDatabase
import com.orbynx.orbynx_android.devices.DeviceStorageManager
import com.orbynx.orbynx_android.pairing.PairingService
import com.orbynx.orbynx_android.security.DeviceIdentityManager
import com.orbynx.orbynx_android.security.KeystoreStorage
import com.orbynx.orbynx_android.shared.LocalNetwork
import com.orbynx.orbynx_android.shared.TCPConnection
import com.orbynx.orbynx_android.shared.ThemeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Creates the app's services, one of each. */
class OrbynxApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val themes by lazy { ThemeStore(this) }
    val identity by lazy { DeviceIdentityManager(KeystoreStorage(noBackupFilesDir)) }
    val devices by lazy {
        DeviceStorageManager(Room.databaseBuilder(this, DeviceDatabase::class.java, "devices.db").build().linkedMacs())
    }
    val communication by lazy {
        CommunicationService(scope) { host, port -> TCPConnection(host, port, LocalNetwork.socketFactory(this, host)) }
    }
    val pairing by lazy { PairingService(communication, devices::saveConnected) }
}
