package com.orbynx.orbynx_android.devices

import androidx.room.Entity
import androidx.room.PrimaryKey

/** A Mac this phone has connected to. */
@Entity(tableName = "linked_macs")
data class LinkedMac(
    /** Made up by this phone. It says nothing about the Mac's identity. */
    @PrimaryKey val id: String,
    val name: String,
    /** Where the Mac was last reached. An address, not an identity. */
    val host: String,
    val port: Int,
    val status: Status,
    val firstConnectedAt: Long,
    val lastConnectedAt: Long,
) {
    /** The names are stored in the database, so never rename one. */
    enum class Status {
        /** Answered the test message. Nobody has verified who it is. */
        CONNECTED,

        /** Finished the handshake and was approved. Nothing sets this yet. */
        TRUSTED,
    }
}
