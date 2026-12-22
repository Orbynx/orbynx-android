package com.orbynx.orbynx_android

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.devices.DeviceDatabase
import com.orbynx.orbynx_android.devices.DeviceStorageManager
import com.orbynx.orbynx_android.devices.LinkedMac
import com.orbynx.orbynx_android.security.DeviceIdentity
import com.orbynx.orbynx_android.security.DeviceIdentityManager
import com.orbynx.orbynx_android.security.KeystoreStorage
import com.orbynx.orbynx_android.security.SecurityError
import java.io.File
import java.security.KeyFactory
import java.security.KeyStore
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Needs a device: Android Keystore, the platform's X25519, and SQLite. */
@RunWith(AndroidJUnit4::class)
class StorageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.cacheDir, "storage-test")
    private val alias = "com.orbynx.test"
    private fun storage() = KeystoreStorage(directory, alias)

    @Before fun prepare() {
        clean()
        directory.mkdirs()
    }

    @After fun clean() {
        directory.deleteRecursively()
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
    }

    @Test fun identitySurvivesARestartAndIsEncryptedOnDisk() {
        val created = DeviceIdentityManager(storage()).loadOrCreate()
        val loaded = DeviceIdentityManager(storage()).loadOrCreate()
        assertArrayEquals(created.publicKey, loaded.publicKey)
        assertArrayEquals(created.privateKey, loaded.privateKey)

        val file = directory.listFiles()!!.single().readBytes().toHexString()
        assertFalse(file.contains(created.privateKey.toHexString()))
    }

    @Test fun damagedIdentityIsReportedAndKept() {
        DeviceIdentityManager(storage()).loadOrCreate()
        val file = directory.listFiles()!!.single()
        val damaged = file.readBytes().also { it[20] = (it[20] + 1).toByte() }
        file.writeBytes(damaged)
        assertThrows(SecurityError.Unreadable::class.java) { DeviceIdentityManager(storage()).loadOrCreate() }
        assertArrayEquals(damaged, file.readBytes())
    }

    @Test fun lostKeystoreKeyIsReported() {
        DeviceIdentityManager(storage()).loadOrCreate()
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        assertThrows(SecurityError.Unreadable::class.java) { DeviceIdentityManager(storage()).loadOrCreate() }
    }

    @Test fun secretsAreNeverOverwrittenOrSwapped() {
        storage().create("a", byteArrayOf(1))
        assertThrows(SecurityError.AlreadyExists::class.java) { storage().create("a", byteArrayOf(2)) }
        File(directory, "a").copyTo(File(directory, "b"))
        assertThrows(SecurityError.Unreadable::class.java) { storage().load("b") }
    }

    /** The raw keys are real X25519 keys: the base point times the private key is the public key. */
    @Test fun publicKeyBelongsToPrivateKey() {
        val identity = DeviceIdentity.generate()
        val basePoint = ByteArray(32).also { it[0] = 9 }
        val factory = KeyFactory.getInstance("XDH")
        val agreement = KeyAgreement.getInstance("XDH")
        agreement.init(factory.generatePrivate(PKCS8EncodedKeySpec("302e020100300506032b656e04220420".hexToByteArray() + identity.privateKey)))
        agreement.doPhase(factory.generatePublic(X509EncodedKeySpec("302a300506032b656e032100".hexToByteArray() + basePoint)), true)
        assertArrayEquals(identity.publicKey, agreement.generateSecret())
    }

    @Test fun savesUpdatesAndRemovesMacs() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, DeviceDatabase::class.java).build()
        var now = 100L
        val manager = DeviceStorageManager(database.linkedMacs()) { now }

        val first = manager.saveConnected("192.168.1.10", 47000)
        now = 200
        val again = manager.saveConnected("192.168.1.10", 47001)
        assertEquals(first.copy(port = 47001, lastConnectedAt = 200), again)
        now = 300
        val other = manager.saveConnected("192.168.1.11", 47000)
        assertEquals(listOf(other, again), manager.devices.first())

        manager.remove(other.id)
        assertEquals(listOf(again), manager.devices.first())
        database.close()
    }

    @Test fun neverTouchesATrustedMacWithTheSameAddress() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, DeviceDatabase::class.java).build()
        val trusted = LinkedMac("trusted", "My Mac", "192.168.1.10", 47000, LinkedMac.Status.TRUSTED, 1, 1)
        database.linkedMacs().save(trusted)
        val manager = DeviceStorageManager(database.linkedMacs()) { 500 }
        manager.saveConnected("192.168.1.10", 1)
        val devices = manager.devices.first()
        assertEquals(2, devices.size)
        assertTrue(trusted in devices)
        database.close()
    }
}
