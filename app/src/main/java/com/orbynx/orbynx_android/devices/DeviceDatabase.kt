package com.orbynx.orbynx_android.devices

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Only [DeviceStorageManager] uses this. */
@Dao
interface LinkedMacDao {
    @Query("SELECT * FROM linked_macs ORDER BY lastConnectedAt DESC")
    fun observeAll(): Flow<List<LinkedMac>>

    @Query("SELECT * FROM linked_macs WHERE host = :host AND status = 'CONNECTED' LIMIT 1")
    suspend fun findConnected(host: String): LinkedMac?

    @Upsert
    suspend fun save(mac: LinkedMac)

    @Query("DELETE FROM linked_macs WHERE id = :id")
    suspend fun delete(id: String)

    /** Finds and saves in one transaction, so two calls cannot both insert. */
    @Transaction
    suspend fun saveConnected(new: LinkedMac): LinkedMac {
        val mac = findConnected(new.host)?.copy(port = new.port, lastConnectedAt = new.lastConnectedAt) ?: new
        save(mac)
        return mac
    }
}

@Database(entities = [LinkedMac::class], version = 1)
abstract class DeviceDatabase : RoomDatabase() {
    abstract fun linkedMacs(): LinkedMacDao
}
