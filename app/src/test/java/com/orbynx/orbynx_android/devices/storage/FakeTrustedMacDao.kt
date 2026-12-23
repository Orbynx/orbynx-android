package com.orbynx.orbynx_android.devices.storage

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** The table in memory. The hooks run at the start of a call, as if something else got in first. */
class FakeTrustedMacDao : TrustedMacDao {
    val rows = MutableStateFlow<List<TrustedMac>>(emptyList())
    var beforeInsert: suspend () -> Unit = {}
    var beforeDescribe: suspend () -> Unit = {}
    var beforeDelete: suspend () -> Unit = {}

    override fun observeAll(): Flow<List<TrustedMac>> = rows
    override suspend fun find(id: String) = rows.value.find { it.id == id }
    override suspend fun findByFingerprint(fingerprint: String) = rows.value.find { it.fingerprint == fingerprint }

    override suspend fun insert(mac: TrustedMac) {
        beforeInsert()
        check(rows.value.none { it.id == mac.id || it.fingerprint == mac.fingerprint })
        rows.value += mac
    }

    override suspend fun update(mac: TrustedMac) {
        rows.value = rows.value.map { if (it.id == mac.id) mac else it }
    }

    override suspend fun describe(id: String, fingerprint: String, name: String, model: String, operatingSystem: String): Int {
        beforeDescribe()
        val old = rows.value.find { it.id == id && it.fingerprint == fingerprint } ?: return 0
        update(TrustedMac(id, name, model, operatingSystem, old.publicKey, fingerprint, old.pairedAt))
        return 1
    }

    override suspend fun delete(id: String) {
        beforeDelete()
        rows.value = rows.value.filter { it.id != id }
    }
}
