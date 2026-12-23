package com.orbynx.orbynx_android.devices.storage

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/** Only [DeviceStorageManager] uses this. */
@Dao
interface TrustedMacDao {
    @Query("SELECT * FROM trusted_macs ORDER BY pairedAt DESC")
    fun observeAll(): Flow<List<TrustedMac>>

    @Query("SELECT * FROM trusted_macs WHERE id = :id")
    suspend fun find(id: String): TrustedMac?

    @Query("SELECT * FROM trusted_macs WHERE fingerprint = :fingerprint")
    suspend fun findByFingerprint(fingerprint: String): TrustedMac?

    /** Fails if the id or the key is already stored: a pinned key is never replaced. */
    @Insert
    suspend fun insert(mac: TrustedMac)

    @Update
    suspend fun update(mac: TrustedMac)

    /** Changes nothing and returns 0 if this id is not stored with this key. */
    @Query(
        "UPDATE trusted_macs SET name = :name, model = :model, operatingSystem = :operatingSystem " +
            "WHERE id = :id AND fingerprint = :fingerprint",
    )
    suspend fun describe(id: String, fingerprint: String, name: String, model: String, operatingSystem: String): Int

    @Query("DELETE FROM trusted_macs WHERE id = :id")
    suspend fun delete(id: String)

    /** The stored Mac with this id, or `null`. Throws a [DeviceStorageError] if the id or the key conflicts. */
    @Transaction
    suspend fun findMatching(id: String, fingerprint: String): TrustedMac? {
        val known = find(id)
        if (known != null && known.fingerprint != fingerprint) throw DeviceStorageError.IdentityChanged()
        if (known == null && findByFingerprint(fingerprint) != null) throw DeviceStorageError.IdentityInUse()
        return known
    }

    /** Checks and saves in one transaction, so nothing can change in between. */
    @Transaction
    suspend fun trust(new: TrustedMac): TrustedMac {
        val known = findMatching(new.id, new.fingerprint)
        if (known == null) {
            insert(new)
            return new
        }
        val updated = TrustedMac(
            id = known.id,
            name = new.name,
            model = new.model,
            operatingSystem = new.operatingSystem,
            publicKey = known.publicKey,
            fingerprint = known.fingerprint,
            pairedAt = known.pairedAt,
        )
        update(updated)
        return updated
    }
}

@Database(entities = [TrustedMac::class], version = 3)
abstract class DeviceDatabase : RoomDatabase() {
    abstract fun trustedMacs(): TrustedMacDao

    companion object {
        /** Adds the trusted Macs. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE trusted_macs (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, model TEXT NOT NULL, " +
                        "operatingSystem TEXT NOT NULL, publicKey BLOB NOT NULL, fingerprint TEXT NOT NULL, " +
                        "pairedAt INTEGER NOT NULL)",
                )
                db.execSQL("CREATE UNIQUE INDEX index_trusted_macs_fingerprint ON trusted_macs (fingerprint)")
            }
        }

        /**
         * Deletes the Macs that only answered the connection test of earlier
         * versions. None has a key, so none can become trusted.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("DROP TABLE linked_macs")
        }
    }
}
