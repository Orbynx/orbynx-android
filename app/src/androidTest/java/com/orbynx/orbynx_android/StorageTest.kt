package com.orbynx.orbynx_android

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.communication.deviceDescription
import com.orbynx.orbynx_android.communication.isValid
import com.orbynx.orbynx_android.devices.ThisPhone
import com.orbynx.orbynx_android.devices.storage.DeviceDatabase
import com.orbynx.orbynx_android.devices.storage.DeviceStorageError
import com.orbynx.orbynx_android.devices.storage.DeviceStorageManager
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.security.DeviceIdentity
import com.orbynx.orbynx_android.security.DeviceIdentityManager
import com.orbynx.orbynx_android.security.KeystoreStorage
import com.orbynx.orbynx_android.security.SecurityError
import com.orbynx.protocol.DeviceDescription
import com.orbynx.protocol.copy
import java.io.File
import java.security.KeyFactory
import java.security.KeyStore
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    /** The platform's X25519 must refuse the same keys as the JVM's in `DeviceIdentityTest`. */
    @Test fun publicKeysThatIdentifyNobodyAreInvalid() {
        val lowOrderKeys = listOf(
            "0000000000000000000000000000000000000000000000000000000000000000",
            "0100000000000000000000000000000000000000000000000000000000000000",
            "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800",
            "5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157",
            "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "0000000000000000000000000000000000000000000000000000000000000080",
        )
        for (key in lowOrderKeys) assertFalse(key, DeviceIdentity.isValidPublicKey(key.hexToByteArray()))
        repeat(20) { assertTrue(DeviceIdentity.isValidPublicKey(DeviceIdentity.generate().publicKey)) }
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

    private val mac = deviceDescription("mac-1", " Ana’s Mac 💻 ", "Mac16,12", "macOS 26.7", DeviceDescription.Kind.KIND_COMPUTER)
    private val key = ByteArray(32) { it.toByte() }
    private val otherKey = ByteArray(32) { 9 }

    /** Every column, because the class has no `equals`. */
    private fun row(mac: TrustedMac) =
        listOf(mac.id, mac.name, mac.model, mac.operatingSystem, mac.publicKey.toHexString(), mac.fingerprint, mac.pairedAt)

    private fun withTrustedMacs(test: suspend (DeviceStorageManager, setTime: (Long) -> Unit) -> Unit) = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, DeviceDatabase::class.java).build()
        var now = 100L
        try {
            test(DeviceStorageManager(database.trustedMacs()) { now }) { now = it }
        } finally {
            database.close()
        }
    }

    private inline fun <reified E : Exception> assertRefused(crossinline block: suspend () -> Unit) {
        assertThrows(E::class.java) { runBlocking { block() } }
    }

    @Test fun trustsListsAndRevokesMacs() = withTrustedMacs { manager, setTime ->
        val first = manager.trust(mac, key)
        assertEquals(
            listOf("mac-1", "Ana’s Mac 💻", "Mac16,12", "macOS 26.7", key.toHexString(), DeviceIdentity.fingerprint(key), 100L),
            row(first),
        )
        setTime(200)
        val second = manager.trust(mac.copy { id = "mac-2" }, otherKey)
        assertEquals(listOf(row(second), row(first)), manager.devices.first().map(::row))

        manager.revoke("mac-2")
        assertEquals(listOf(row(first)), manager.devices.first().map(::row))
    }

    @Test fun linkingAgainKeepsTheKeyAndThePairingDate() = withTrustedMacs { manager, setTime ->
        manager.trust(mac, key)
        setTime(200)
        manager.checkCanTrust("mac-1", key)
        val again = manager.trust(mac.copy { name = "New name"; model = "Mac17,1"; os = "macOS 27.0" }, key)
        assertEquals(listOf("mac-1", "New name", "Mac17,1", "macOS 27.0", key.toHexString(), DeviceIdentity.fingerprint(key), 100L), row(again))
        assertEquals(listOf(row(again)), manager.devices.first().map(::row))
    }

    @Test fun describingNeverAddsAMacOrChangesItsKey() = withTrustedMacs { manager, setTime ->
        assertFalse(manager.describe(mac, key))
        manager.trust(mac, key)
        setTime(300)
        assertFalse("another key", manager.describe(mac.copy { name = "Imposter" }, otherKey))
        assertFalse("another id", manager.describe(mac.copy { id = "mac-2" }, key))
        assertEquals(mac.name.trim(), manager.find(key)?.name)
        assertNull(manager.find(otherKey))

        assertTrue(manager.describe(mac.copy { name = " New name "; model = "Mac17,1"; os = "macOS 27.0" }, key))
        val stored = manager.devices.first().single()
        assertEquals(listOf("New name", "Mac17,1", "macOS 27.0"), listOf(stored.name, stored.model, stored.operatingSystem))
        assertEquals(key.toHexString(), stored.publicKey.toHexString())
        assertTrue("the linked date stays", stored.pairedAt < 300)
        manager.revoke(mac.id)
        assertFalse(manager.describe(mac, key))
        assertTrue(manager.devices.first().isEmpty())
    }

    @Test fun aChangedIdentityIsRefusedUntilRevoked() = withTrustedMacs { manager, _ ->
        val stored = manager.trust(mac, key)
        assertRefused<DeviceStorageError.IdentityChanged> { manager.checkCanTrust("mac-1", otherKey) }
        assertRefused<DeviceStorageError.IdentityChanged> { manager.trust(mac.copy { name = "Imposter" }, otherKey) }
        assertRefused<DeviceStorageError.IdentityInUse> { manager.checkCanTrust("mac-2", key) }
        assertRefused<DeviceStorageError.IdentityInUse> { manager.trust(mac.copy { id = "mac-2" }, key) }
        assertEquals(listOf(row(stored)), manager.devices.first().map(::row))

        manager.revoke("mac-1")
        assertEquals(otherKey.toHexString(), manager.trust(mac, otherKey).publicKey.toHexString())
    }

    /** Whoever comes first is pinned. The other must not replace it. */
    @Test fun twoKeysForOneMacAtTheSameTime() = withTrustedMacs { manager, _ ->
        repeat(30) { round ->
            val device = mac.copy { id = "mac-$round" }
            val results = coroutineScope {
                List(2) { n ->
                    async(Dispatchers.IO) {
                        val key = ByteArray(32) { (round * 2 + n + 1).toByte() }
                        runCatching { manager.trust(device, key) }
                    }
                }.awaitAll()
            }
            val pinned = results.mapNotNull { it.getOrNull() }.single()
            assertTrue(results.mapNotNull { it.exceptionOrNull() }.single() is DeviceStorageError.IdentityChanged)
            assertEquals(row(pinned), manager.devices.first().map(::row).single { it[0] == device.id })
        }
    }

    /** A database file as an earlier version left it. The tables are from schemas/…/1.json and 2.json. */
    private fun oldDatabase(version: Int): File {
        val file = File(directory, "devices.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            old.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
            val hash = if (version == 1) "742faf56f3ff67c1a473449ea8acabb9" else "b084e5344de563ff72017173d87a400e"
            old.execSQL("INSERT INTO room_master_table (id,identity_hash) VALUES(42, '$hash')")
            old.execSQL(
                "CREATE TABLE `linked_macs` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `host` TEXT NOT NULL, `port` INTEGER NOT NULL, " +
                    "`status` TEXT NOT NULL, `firstConnectedAt` INTEGER NOT NULL, `lastConnectedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            )
            old.execSQL("INSERT INTO linked_macs VALUES('a', 'Mac at 192.168.1.10', '192.168.1.10', 47000, 'CONNECTED', 1, 2)")
            if (version == 2) {
                old.execSQL(
                    "CREATE TABLE `trusted_macs` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `model` TEXT NOT NULL, " +
                        "`operatingSystem` TEXT NOT NULL, `publicKey` BLOB NOT NULL, `fingerprint` TEXT NOT NULL, " +
                        "`pairedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                )
                old.execSQL("CREATE UNIQUE INDEX `index_trusted_macs_fingerprint` ON `trusted_macs` (`fingerprint`)")
                old.execSQL(
                    "INSERT INTO trusted_macs VALUES('mac-1', 'Mac', 'Mac16,12', 'macOS 26.7', ?, ?, 100)",
                    arrayOf<Any>(key, DeviceIdentity.fingerprint(key)),
                )
            }
            old.version = version
        }
        return file
    }

    /** Runs [test] on two starts of the app: the update, then a normal one. Room checks the tables. */
    private fun afterUpdating(file: File, test: suspend (DeviceStorageManager, start: Int) -> Unit) = runBlocking {
        repeat(2) { start ->
            val database = Room.databaseBuilder(context, DeviceDatabase::class.java, file.path)
                .addMigrations(DeviceDatabase.MIGRATION_1_2, DeviceDatabase.MIGRATION_2_3)
                .build()
            test(DeviceStorageManager(database.trustedMacs()), start)
            database.close()
        }
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
            database.rawQuery("SELECT name FROM sqlite_master WHERE name = 'linked_macs'", null).use { assertEquals(0, it.count) }
        }
    }

    /** Macs that only answered the connection test have no key: they are deleted, never trusted. */
    @Test fun updatingFromVersion1StartsWithoutTrustedMacs() = afterUpdating(oldDatabase(1)) { manager, start ->
        if (start == 0) {
            assertTrue(manager.devices.first().isEmpty())
            manager.trust(mac, key)
        }
        assertEquals(key.toHexString(), manager.devices.first().single().publicKey.toHexString())
    }

    @Test fun updatingFromVersion2KeepsTrustedMacs() = afterUpdating(oldDatabase(2)) { manager, _ ->
        val expected = listOf("mac-1", "Mac", "Mac16,12", "macOS 26.7", key.toHexString(), DeviceIdentity.fingerprint(key), 100L)
        assertEquals(listOf(expected), manager.devices.first().map(::row))
    }

    @Test fun describesThisPhoneWithAStableRandomId() {
        val phone = ThisPhone(context).describe()
        assertTrue("$phone", phone.isValid(DeviceDescription.Kind.KIND_PHONE) || phone.isValid(DeviceDescription.Kind.KIND_TABLET))
        assertEquals(36, phone.id.length)
        assertEquals(phone, ThisPhone(context).describe())
    }
}
