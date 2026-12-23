package com.orbynx.orbynx_android.devices.storage

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** A Mac this phone trusts. Every row was approved on both devices. */
@Entity(tableName = "trusted_macs", indices = [Index("fingerprint", unique = true)])
class TrustedMac(
    /** The id the Mac chose for its installation. */
    @PrimaryKey val id: String,
    val name: String,
    val model: String,
    val operatingSystem: String,
    /** The Mac's pinned identity: 32 raw bytes, proven in the handshake. */
    val publicKey: ByteArray,
    /** Lowercase hex SHA-256 of [publicKey]. */
    val fingerprint: String,
    val pairedAt: Long,
)
