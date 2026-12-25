# Plan: Noise pairing, trusted devices and mDNS discovery

For `orbynx-mac`, `orbynx-android` and `orbynx-noise`. Written 2026-12-22. This is the first plan, kept for its reasons. `AGENTS.md` says what is built. The messages are Protocol Buffers since 2026-12-25, not JSON, and `orbynx-noise` is now part of `orbynx-shared`: see `AGENTS.md`.

## 1. What the user gets

1. **Link.** Scan the Mac's QR code. Both screens show the same six-digit code, and the user confirms on both. Each device then stores the other: id, name, model, OS, kind, public key, fingerprint.
2. **See who is there.** Each linked device shows **Offline**, **Online**, **Connecting** or **Connected**. IP addresses are never stored.
3. **Connect.** Clicking an online card opens an encrypted session. On the Mac this opens a device page with the metadata in the center. On Android the card only changes status for now.

| Status | Meaning |
|---|---|
| Offline | mDNS does not see the device, or it did not answer the last attempt |
| Online | mDNS sees its name. A hint only: anyone can advertise a name |
| Connecting | Noise handshake in progress |
| Connected | The handshake proved the pinned key, and both sides sent `hello` |

## 2. What I found first

| Finding | Consequence |
|---|---|
| `orbynx-noise` can only **generate** an identity. It cannot load a saved one. | **Blocks everything.** Without it, a device would be a stranger after each restart. Step 1 adds a constructor. |
| The Mac project references the package, but the app target does not link the `OrbynxNoise` product. `import OrbynxNoise` fails to build. | Step 1: in Xcode, target **orbynx-mac > General > Frameworks, Libraries**, add `OrbynxNoise`. |
| Noise XK needs the Mac's **long-term** key before connecting. Today's QR code carries a temporary key. | The QR code becomes version 2. |
| Android 17 needs `ACCESS_LOCAL_NETWORK` for browsing, advertising **and** accepting connections. | Discovery starts only once it is granted. |
| macOS needs local network permission for Bonjour. Apple says to list the service type in `NSBonjourServices`. | Step 5 adds an `Info.plist` file, because this key is an array. |
| Android's Room table stores `host` and `port`, and has no key. The Mac's SwiftData model already has every field. | Android needs a migration. The Mac needs none. |

## 3. Decisions to approve

`AGENTS.md` says to ask before settling these. The plan assumes the recommended column.

| Decision | Recommended | Why |
|---|---|---|
| Noise protocol | `Noise_XK_25519_ChaChaPoly_BLAKE2s`, the library's default | Already built and tested there. The `AGENTS.md` candidate used SHA256, which has no advantage here. |
| User confirmation | The library's six-digit code, on both screens | It exposes someone who photographed the QR code and connected first. |
| Message format | 1 type byte, then JSON | Easy to extend, and later file transfers can use binary bodies. |
| Android JSON | New dependency: `kotlinx-serialization-json` 1.13.0 | Maintained by JetBrains, and works in JVM unit tests. `org.json` does not. |
| Who connects | Either device. The one that connects is the Noise initiator. | Both apps have cards to click. |
| Android in the background | Offline for now | Staying visible needs a foreground service and a permanent notification. A later step. |

## 4. Shared contract

### QR code, version 2

```
orbynx://pair?v=2&sid=<uuid>&host=<host>&port=<port>&pk=<key>&exp=<unix>
```

Same rules as version 1, with one change: `pk` is the Mac's long-term identity key. Version 1 is rejected. The address is used once, for this first connection.

### Pairing

```
Phone                                     Mac
  | -- TCP, Noise XK (3 messages) -------> |  phone proves the Mac's key
  | -- pairRequest {sid, device} --------> |  sid proves that it saw the QR code
  | <- pairDetails {device} -------------- |
  |      both show 482 913                 |
  | -- pairConfirm ----------------------> |  user tapped "Codes match"
  | <- pairAccept ------------------------ |  user clicked "Codes match"
  | stores the Mac                         |
  | -- pairStored -----------------------> |  stores the phone
```

The phone stores first. If the last message is lost, the Mac does not trust the phone yet, and scanning a new code repairs it.

### Reconnecting

```
Dialler                                   Listener
  | -- Noise XK with the pinned key -----> |  looks up the proven key
  | <------------- hello {device} -------> |  or notLinked, then close
  | <--- ping every 15 s, pong ----------> |  closed after 40 s of silence
```

`hello` carries current details, so a renamed device updates itself. Its id and key never change here.

### Message types

| Byte | Message | Body |
|---|---|---|
| `01` | pairRequest | `{"sid", "device"}` |
| `02` | pairDetails | device |
| `03` `04` `05` `06` | pairConfirm, pairAccept, pairStored, pairReject | none |
| `10` | hello | device |
| `11` `12` | ping, pong | none |
| `13` | notLinked | none |

`device` is `{"id", "name", "model", "os", "kind"}`. `kind` is `phone`, `tablet` or `computer`. Ignore unknown fields. Ignore unknown types in a session, and refuse them while pairing.

### mDNS

- Service type `_orbynx._tcp`. Instance name: the first 16 hex digits of the identity fingerprint. No TXT record.
- mDNS may rename a duplicate to `name (2)`, so compare only the first 16 characters.
- Because the name identifies the device, your `.bonjour(type:domain:)` and `discoverServices` snippets are enough to show who is online. An address is looked up only when connecting.

### Two sessions at once

Both users may click at the same moment. If two sessions were opened in **opposite** directions within 5 seconds, both devices keep the one opened by the device with the smaller public key (unsigned bytes). Otherwise the newer session wins.

## 5. Structure

```
             Mac                                       Android
Views        DevicesView, DevicePage, LinkDeviceView   DevicesScreen, ScanScreen
Services     PairingService + PairingExchange          PairingService
             DeviceConnectionService                   DeviceConnectionService
Discovery    DeviceBrowser (NWBrowser)                 DeviceDiscovery (NsdManager)
Session      SecureChannel, PeerMessage                SecureChannel, PeerMessage
Transport    TCPListener, TCPConnection                TCPListener (new), TCPConnection
Storage      TrustedDeviceStore (SwiftData)            DeviceStorageManager (Room)
Identity     DeviceIdentityManager (Keychain)          DeviceIdentityManager (Keystore)
Noise                     orbynx-noise (Rust, UniFFI)
```

The Mac has two listeners. **Pairing** (port 47000) runs only while Link New Device is open. The **device listener** (any free port, advertised) runs with the app and answers only keys that are already stored.

## 6. Steps

Each step is tested before the next one starts.

### Step 1. `orbynx-noise`: load a saved identity

Add this, with a test that a restored identity completes a handshake, then run `cargo apple` and `cargo android`, and link the product to the Mac target.

```rust
// src/identity.rs
pub(crate) fn from_private_key(private_key: Vec<u8>, config: &NoiseConfig) -> Result<Self, NoiseError> {
    let private_key = Zeroizing::new(private_key);
    let invalid = |reason: &str| NoiseError::InvalidPrivateKey { reason: reason.to_owned() };
    let mut dh = DefaultResolver
        .resolve_dh(&config.params()?.dh)
        .ok_or_else(|| invalid("unsupported Diffie-Hellman function"))?;
    if private_key.len() != dh.priv_len() { return Err(invalid("unexpected length")); }
    if private_key.iter().all(|byte| *byte == 0) { return Err(invalid("the key is all zeros")); }
    dh.set(&private_key);
    let public_key = dh.pubkey().to_vec();
    Ok(Self { private_key, public_key })
}

// src/ffi.rs, in `impl DeviceIdentity`
#[uniffi::constructor]
pub fn from_private_key(private_key: Vec<u8>, config: NoiseConfig) -> Result<Self, NoiseError> {
    identity::DeviceIdentity::from_private_key(private_key, &config).map(|inner| Self { inner })
}
```

Both apps keep the identity keys they already have. On the Mac:

```swift
extension DeviceIdentity {
    /// The same key pair, in the form the Noise library uses.
    nonisolated func noiseIdentity() throws(SecureChannelError) -> OrbynxNoise.DeviceIdentity {
        do {
            let identity = try OrbynxNoise.DeviceIdentity.fromPrivateKey(
                privateKey: privateKey.rawRepresentation,
                config: defaultNoiseConfig()
            )
            // Both libraries must derive the same public key from the stored one.
            guard identity.publicKey() == publicKeyData else { throw SecureChannelError.identityUnavailable }
            return identity
        } catch {
            throw .identityUnavailable
        }
    }
}
```

### Step 2. Encrypted channel and messages, both apps

**Mac, `Shared/Networking/SecureChannel.swift`**

```swift
nonisolated enum SecureChannelError: Error, Equatable, Sendable {
    case identityUnavailable
    /// The peer does not hold the expected key, or a message was altered.
    case handshakeFailed
    case decryptionFailed
    /// Decrypted, but not a message this step allows.
    case unexpectedMessage
    case network(NetworkError)
}

/// An authenticated, encrypted connection to one device.
///
/// A finished handshake proves which key the peer holds. It does not prove
/// that the key is trusted: the caller checks `remotePublicKey`.
nonisolated final class SecureChannel: Sendable {
    let remotePublicKey: Data
    /// Six digits, the same on both devices. Shown only while pairing.
    let verificationCode: String

    private let connection: TCPConnection
    private let session: NoiseSession
    private static let handshakeTimeout: Duration = .seconds(10)

    private init(connection: TCPConnection, handshake: Handshake) throws {
        self.connection = connection
        remotePublicKey = try handshake.remotePublicKey()
        verificationCode = try handshake.verificationCode()
        session = try NoiseSession(handshake: handshake)
    }

    /// Dials a device whose identity key is already known.
    static func initiate(
        on connection: TCPConnection, identity: OrbynxNoise.DeviceIdentity, remotePublicKey: Data
    ) async throws(SecureChannelError) -> SecureChannel {
        try await establish(on: connection) {
            try Handshake.initiator(identity: identity, remotePublicKey: remotePublicKey, config: defaultNoiseConfig())
        }
    }

    /// Answers a device that dialled this Mac.
    static func respond(
        on connection: TCPConnection, identity: OrbynxNoise.DeviceIdentity
    ) async throws(SecureChannelError) -> SecureChannel {
        try await establish(on: connection) {
            try Handshake.responder(identity: identity, config: defaultNoiseConfig())
        }
    }

    private static func establish(
        on connection: TCPConnection, _ makeHandshake: () throws -> Handshake
    ) async throws(SecureChannelError) -> SecureChannel {
        do {
            try await connection.start()
            let handshake = try makeHandshake()
            while true {
                switch handshake.state() {
                case .readyToWrite: try await connection.send(handshake.writeMessage())
                case .awaitingMessage: try handshake.readMessage(message: await connection.receive(timeout: handshakeTimeout))
                case .complete: return try SecureChannel(connection: connection, handshake: handshake)
                case .failed: throw SecureChannelError.handshakeFailed
                }
            }
        } catch {
            connection.close()
            throw (error as? NetworkError).map(SecureChannelError.network) ?? .handshakeFailed
        }
    }

    func send(_ message: PeerMessage) async throws(SecureChannelError) {
        let plaintext = message.encoded()
        do {
            // Sealing and queueing happen under one lock: the peer must
            // receive messages in the order they were encrypted.
            try await connection.send(sealing: { try self.session.encrypt(plaintext: plaintext) })
        } catch {
            close()
            throw (error as? NetworkError).map(SecureChannelError.network) ?? .handshakeFailed
        }
    }

    func receive(timeout: Duration) async throws(SecureChannelError) -> PeerMessage {
        do {
            let ciphertext = try await connection.receive(timeout: timeout)
            return try PeerMessage(decoding: session.decrypt(ciphertext: ciphertext))
        } catch {
            close()
            switch error {
            case let error as NetworkError: throw .network(error)
            case let error as SecureChannelError: throw error
            default: throw .decryptionFailed
            }
        }
    }

    func close() { connection.close() }
}
```

`TCPConnection` gains two members:

```swift
/// Like `send`, but builds the payload under a lock that is held until
/// the frame is queued, so frames leave in the order they were sealed.
func send(sealing seal: @Sendable () throws -> Data) async throws

/// An outbound connection to a Bonjour service. Network framework resolves
/// the current address and port, so none is ever stored.
convenience init(service endpoint: NWEndpoint)
```

**Mac, `Shared/Networking/PeerMessage.swift`**

```swift
/// What a device says about itself. Untrusted until validated.
nonisolated struct DeviceDescription: Codable, Equatable, Sendable {
    var id: String
    var name: String
    var model: String
    var os: String
    /// `phone` or `tablet` from Android, `computer` from a Mac.
    var kind: String
}

/// A message inside a `SecureChannel`: type (1 byte) || JSON body, which is
/// empty for most types. Shared contract with Android.
nonisolated enum PeerMessage: Equatable, Sendable {
    case pairRequest(sessionId: UUID, device: DeviceDescription) // 0x01 phone → Mac
    case pairDetails(DeviceDescription)                          // 0x02 Mac → phone
    case pairConfirm                                             // 0x03 phone → Mac: codes match
    case pairAccept                                              // 0x04 Mac → phone: codes match
    case pairStored                                              // 0x05 phone → Mac: saved
    case pairReject                                              // 0x06 either way
    case hello(DeviceDescription)                                // 0x10 first message when reconnecting
    case ping                                                    // 0x11
    case pong                                                    // 0x12
    case notLinked                                               // 0x13 sender no longer trusts the receiver
    /// From a newer version. Ignored in a session, an error while pairing.
    case unknown(UInt8)

    private struct PairRequestBody: Codable { let sid: String; let device: DeviceDescription }

    func encoded() -> Data {
        func json(_ body: some Encodable) -> Data { (try? JSONEncoder().encode(body)) ?? Data() }
        return switch self {
        case .pairRequest(let id, let device):
            [0x01] + json(PairRequestBody(sid: id.uuidString.lowercased(), device: device))
        case .pairDetails(let device): [0x02] + json(device)
        case .pairConfirm: Data([0x03])
        case .pairAccept: Data([0x04])
        case .pairStored: Data([0x05])
        case .pairReject: Data([0x06])
        case .hello(let device): [0x10] + json(device)
        case .ping: Data([0x11])
        case .pong: Data([0x12])
        case .notLinked: Data([0x13])
        case .unknown(let type): Data([type])
        }
    }

    init(decoding data: Data) throws(SecureChannelError) {
        guard let type = data.first else { throw .unexpectedMessage }
        let body = data.dropFirst()
        func json<T: Decodable>(_: T.Type) throws(SecureChannelError) -> T {
            do { return try JSONDecoder().decode(T.self, from: body) } catch { throw .unexpectedMessage }
        }
        switch type {
        case 0x01:
            let request = try json(PairRequestBody.self)
            guard let id = UUID(uuidString: request.sid) else { throw .unexpectedMessage }
            self = .pairRequest(sessionId: id, device: request.device)
        case 0x02: self = .pairDetails(try json(DeviceDescription.self))
        case 0x03: self = .pairConfirm
        case 0x04: self = .pairAccept
        case 0x05: self = .pairStored
        case 0x06: self = .pairReject
        case 0x10: self = .hello(try json(DeviceDescription.self))
        case 0x11: self = .ping
        case 0x12: self = .pong
        case 0x13: self = .notLinked
        default: self = .unknown(type)
        }
    }
}
```

**Mac, `Features/Devices/ThisMac.swift`**

```swift
extension DeviceDescription {
    /// This Mac, as linked phones see it.
    static func thisMac(defaults: UserDefaults = .standard) -> DeviceDescription {
        let idKey = "orbynx.installation-id" // random, made once, not a hardware id
        let id = defaults.string(forKey: idKey) ?? UUID().uuidString.lowercased()
        defaults.set(id, forKey: idKey)
        let version = ProcessInfo.processInfo.operatingSystemVersion
        return DeviceDescription(
            id: id,
            name: Host.current().localizedName ?? "Mac",
            model: hardwareModel(),
            os: "macOS \(version.majorVersion).\(version.minorVersion)",
            kind: "computer"
        )
    }

    /// Such as "Mac15,3".
    private static func hardwareModel() -> String {
        var size = 0
        guard sysctlbyname("hw.model", nil, &size, nil, 0) == 0, size > 0 else { return "Mac" }
        var bytes = [CChar](repeating: 0, count: size)
        guard sysctlbyname("hw.model", &bytes, &size, nil, 0) == 0 else { return "Mac" }
        return String(cString: bytes)
    }
}
```

**Android, `communication/SecureChannel.kt`**

```kotlin
sealed class SecureChannelError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class HandshakeFailed(cause: Throwable? = null) :
        SecureChannelError("The Mac couldn't prove its identity, so Orbynx didn't connect.", cause)
    class DecryptionFailed(cause: Throwable) : SecureChannelError("A message was damaged or altered. The connection was closed.", cause)
    class UnexpectedMessage(cause: Throwable? = null) : SecureChannelError("The Mac sent something unexpected. Update Orbynx on both devices.", cause)
}

/** What services need from a channel. Unit tests use a fake: the native library loads only on a device. */
interface MessageChannel {
    val remotePublicKey: ByteArray
    val verificationCode: String
    suspend fun send(message: PeerMessage)
    suspend fun receive(timeoutMillis: Long): PeerMessage
    fun close()
}

/**
 * An authenticated, encrypted connection to one device. The handshake proves
 * which key the peer holds, not that it is trusted: check [remotePublicKey].
 */
class SecureChannel private constructor(
    private val connection: TCPConnection,
    private val session: NoiseSession,
    override val remotePublicKey: ByteArray,
    override val verificationCode: String,
) : MessageChannel {
    private val sendLock = Mutex()

    /** Encrypts and sends under one lock: messages must arrive in the order they were encrypted. */
    override suspend fun send(message: PeerMessage) = sendLock.withLock {
        connection.send(session.encrypt(message.encode()))
    }

    override suspend fun receive(timeoutMillis: Long): PeerMessage {
        val ciphertext = connection.receive(timeoutMillis)
        try {
            return PeerMessage.decode(session.decrypt(ciphertext))
        } catch (e: NoiseException) {
            close()
            throw SecureChannelError.DecryptionFailed(e)
        }
    }

    /** Frees nothing native: the cleaner does, once no coroutine can still use the session. */
    override fun close() = connection.close()

    companion object {
        private const val HANDSHAKE_TIMEOUT_MILLIS = 10_000L

        /** Dials a device whose identity key is already known. */
        suspend fun initiate(connection: TCPConnection, identity: DeviceIdentity, remotePublicKey: ByteArray): SecureChannel =
            establish(connection, identity) { Handshake.initiator(it, remotePublicKey, defaultNoiseConfig()) }

        /** Answers a device that dialled this phone. */
        suspend fun respond(connection: TCPConnection, identity: DeviceIdentity): SecureChannel =
            establish(connection, identity) { Handshake.responder(it, defaultNoiseConfig()) }

        private suspend fun establish(
            connection: TCPConnection,
            identity: DeviceIdentity,
            handshakeFor: (NoiseIdentity) -> Handshake,
        ): SecureChannel = withContext(Dispatchers.Default) {
            try {
                connection.open()
                NoiseIdentity.fromPrivateKey(identity.privateKey, defaultNoiseConfig()).use(handshakeFor).use { handshake ->
                    while (true) {
                        when (handshake.state()) {
                            HandshakeState.READY_TO_WRITE -> connection.send(handshake.writeMessage())
                            HandshakeState.AWAITING_MESSAGE -> handshake.readMessage(connection.receive(HANDSHAKE_TIMEOUT_MILLIS))
                            HandshakeState.COMPLETE -> return@use SecureChannel(
                                connection, NoiseSession(handshake), handshake.remotePublicKey(), handshake.verificationCode(),
                            )
                            HandshakeState.FAILED -> throw SecureChannelError.HandshakeFailed()
                        }
                    }
                    @Suppress("UNREACHABLE_CODE") error("unreachable")
                }
            } catch (e: Exception) {
                connection.close()
                throw when (e) {
                    is CancellationException, is NetworkError, is SecureChannelError -> e
                    else -> SecureChannelError.HandshakeFailed(e)
                }
            }
        }
    }
}
```

**Android, `communication/PeerMessage.kt`**

```kotlin
/** What a device says about itself. Untrusted until [isValid]. */
@Serializable
data class DeviceDescription(val id: String, val name: String, val model: String, val os: String, val kind: String) {
    fun isValid(expectedKind: String): Boolean =
        DEVICE_ID.matches(id) && kind == expectedKind && listOf(name, model, os).all { text ->
            text.isNotBlank() && text.trim().length <= 100 && text.none(Char::isISOControl)
        }
}

// Not in a private companion: that breaks the generated serializer.
private val DEVICE_ID = Regex("[A-Za-z0-9._-]{1,128}")

/** A message inside a [SecureChannel]: type (1 byte) || JSON body. Shared contract with the Mac. */
sealed class PeerMessage(val type: Int) {
    @Serializable
    private data class PairRequestBody(val sid: String, val device: DeviceDescription)

    data class PairRequest(val sessionId: UUID, val device: DeviceDescription) : PeerMessage(0x01)
    data class PairDetails(val device: DeviceDescription) : PeerMessage(0x02)
    data object PairConfirm : PeerMessage(0x03)
    data object PairAccept : PeerMessage(0x04)
    data object PairStored : PeerMessage(0x05)
    data object PairReject : PeerMessage(0x06)
    data class Hello(val device: DeviceDescription) : PeerMessage(0x10)
    data object Ping : PeerMessage(0x11)
    data object Pong : PeerMessage(0x12)
    data object NotLinked : PeerMessage(0x13)
    data class Unknown(val unknownType: Int) : PeerMessage(unknownType)

    fun encode(): ByteArray = byteArrayOf(type.toByte()) + when (this) {
        is PairRequest -> json.encodeToString(PairRequestBody(sessionId.toString(), device)).toByteArray()
        is PairDetails -> json.encodeToString(device).toByteArray()
        is Hello -> json.encodeToString(device).toByteArray()
        else -> ByteArray(0)
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Throws [SecureChannelError.UnexpectedMessage] if [data] is malformed. */
        fun decode(data: ByteArray): PeerMessage {
            if (data.isEmpty()) throw SecureChannelError.UnexpectedMessage()
            val body = data.decodeToString(startIndex = 1)
            return try {
                when (val type = data[0].toInt() and 0xFF) {
                    0x01 -> json.decodeFromString<PairRequestBody>(body).let { PairRequest(UUID.fromString(it.sid), it.device) }
                    0x02 -> PairDetails(json.decodeFromString(body))
                    0x03 -> PairConfirm
                    0x04 -> PairAccept
                    0x05 -> PairStored
                    0x06 -> PairReject
                    0x10 -> Hello(json.decodeFromString(body))
                    0x11 -> Ping
                    0x12 -> Pong
                    0x13 -> NotLinked
                    else -> Unknown(type)
                }
            } catch (e: IllegalArgumentException) { // SerializationException is one too
                throw SecureChannelError.UnexpectedMessage(e)
            }
        }
    }
}
```

### Step 3. Storage

**Mac.** No schema change. `TrustedDeviceStore` gains:

```swift
/// The device pinned to this key, or `nil` if the key is not trusted.
func device(publicKey: Data) throws(TrustedDeviceStoreError) -> LinkedDevice?
/// The pinned key, for dialling the device.
func publicKey(of deviceId: String) throws(TrustedDeviceStoreError) -> Data
/// Updates name, model, OS and last connection. Never the id or key.
func recordConnection(deviceId: String, details: DeviceDetails) throws(TrustedDeviceStoreError)
```

`LinkedDevice.Status` becomes `offline`, `online`, `connecting`, `connected` (`reachable` is renamed; it was never stored).

**Android.** The migration deletes the Macs saved by the echo test. They have no key, so they cannot become trusted.

```kotlin
/** A Mac this phone trusts. Every row was approved on both devices. */
@Entity(tableName = "linked_macs", indices = [Index("fingerprint", unique = true)])
class LinkedMac(
    /** The id the Mac chose for its installation. */
    @PrimaryKey val id: String,
    val name: String,
    val model: String,
    val operatingSystem: String,
    /** The Mac's pinned identity: 32 raw bytes. Never updated in place. */
    val publicKey: ByteArray,
    /** Lowercase hex SHA-256 of [publicKey]. */
    val fingerprint: String,
    val pairedAt: Long,
    val lastConnectedAt: Long?,
)

/** Live state, never stored. */
enum class DeviceStatus { OFFLINE, ONLINE, CONNECTING, CONNECTED }
```

```kotlin
/** Only [DeviceStorageManager] uses this. */
@Dao
interface LinkedMacDao {
    @Query("SELECT * FROM linked_macs ORDER BY pairedAt DESC")
    fun observeAll(): Flow<List<LinkedMac>>

    @Query("SELECT * FROM linked_macs WHERE id = :id")
    suspend fun find(id: String): LinkedMac?

    @Query("SELECT * FROM linked_macs WHERE fingerprint = :fingerprint")
    suspend fun findByFingerprint(fingerprint: String): LinkedMac?

    /** Fails on a conflict. Replacing the row would replace the pinned key. */
    @Insert
    suspend fun insert(mac: LinkedMac)

    @Query("UPDATE linked_macs SET name = :name, model = :model, operatingSystem = :os, lastConnectedAt = :at WHERE id = :id")
    suspend fun recordConnection(id: String, name: String, model: String, os: String, at: Long)

    @Query("DELETE FROM linked_macs WHERE id = :id")
    suspend fun delete(id: String)

    /** Runs [check] on what is stored, then inserts [mac] in the same transaction. */
    @Transaction
    suspend fun trust(mac: LinkedMac, check: (sameId: LinkedMac?, sameKey: LinkedMac?) -> Unit) {
        val sameId = find(mac.id)
        check(sameId, findByFingerprint(mac.fingerprint))
        if (sameId != null) delete(sameId.id)
        insert(mac)
    }
}

@Database(entities = [LinkedMac::class], version = 2)
abstract class DeviceDatabase : RoomDatabase() {
    abstract fun linkedMacs(): LinkedMacDao

    companion object {
        /** Version 1 held only addresses that answered the echo test. None has a key, so none can be kept. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE linked_macs")
                db.execSQL(
                    "CREATE TABLE linked_macs (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, model TEXT NOT NULL, " +
                        "operatingSystem TEXT NOT NULL, publicKey BLOB NOT NULL, fingerprint TEXT NOT NULL, " +
                        "pairedAt INTEGER NOT NULL, lastConnectedAt INTEGER)",
                )
                db.execSQL("CREATE UNIQUE INDEX index_linked_macs_fingerprint ON linked_macs (fingerprint)")
            }
        }
    }
}
```

```kotlin
sealed class DeviceStorageError(message: String) : Exception(message) {
    class IdentityChanged : DeviceStorageError("This Mac's identity has changed. If you expected that, remove the Mac here and link it again.")
    class IdentityInUse : DeviceStorageError("This identity already belongs to another linked Mac.")
}

/** Stores the Macs this phone trusts. The only code that uses the database. Public data only. */
class DeviceStorageManager(
    private val macs: LinkedMacDao,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    val devices: Flow<List<LinkedMac>> = macs.observeAll()

    suspend fun find(id: String): LinkedMac? = macs.find(id)

    suspend fun findByKey(publicKey: ByteArray): LinkedMac? = macs.findByFingerprint(DeviceIdentity.fingerprint(publicKey))

    /**
     * Pins a Mac that both users approved. [publicKey] comes from the
     * handshake. Linking the same Mac with the same key again is allowed: it
     * repairs a pairing that only this phone saved.
     */
    suspend fun trust(mac: DeviceDescription, publicKey: ByteArray): LinkedMac {
        val record = LinkedMac(
            id = mac.id, name = mac.name.trim(), model = mac.model.trim(), operatingSystem = mac.os.trim(),
            publicKey = publicKey, fingerprint = DeviceIdentity.fingerprint(publicKey),
            pairedAt = nowMillis(), lastConnectedAt = nowMillis(),
        )
        macs.trust(record) { sameId, sameKey ->
            if (sameId != null && sameId.fingerprint != record.fingerprint) throw DeviceStorageError.IdentityChanged()
            if (sameKey != null && sameKey.id != record.id) throw DeviceStorageError.IdentityInUse()
        }
        return record
    }

    suspend fun recordConnection(id: String, mac: DeviceDescription) =
        macs.recordConnection(id, mac.name.trim(), mac.model.trim(), mac.os.trim(), nowMillis())

    suspend fun remove(id: String) = macs.delete(id)
}
```

### Step 4. Pairing

**Mac, `Features/Pairing/PairingExchange.swift`.** Replaces the echo in `PairingListener.serve`.

```swift
/// The Mac's side of pairing on one connection. Replaces the echo in
/// `PairingListener.serve`.
struct PairingExchange {
    let service: PairingService
    let identity: OrbynxNoise.DeviceIdentity
    let thisMac: DeviceDescription

    func run(on connection: TCPConnection) async throws {
        let channel = try await SecureChannel.respond(on: connection, identity: identity)
        defer { channel.close() }

        // Knowing the session id proves that the phone saw the QR code.
        guard case .pairRequest(let sessionId, let device) = try await channel.receive(timeout: .seconds(10)),
              let kind = LinkedDevice.Kind(rawValue: device.kind)
        else { throw SecureChannelError.unexpectedMessage }

        do {
            try service.handleIncomingPairing(
                sessionId: sessionId,
                remoteDeviceId: device.id,
                remotePublicKey: channel.remotePublicKey, // proven by the handshake, never read from a message
                remoteDetails: DeviceDetails(name: device.name, model: device.model, operatingSystem: device.os, kind: kind),
                verificationCode: channel.verificationCode
            )
            try await channel.send(.pairDetails(thisMac))

            // Ends the connection as soon as the Mac's user declines or the
            // session expires, also while the phone is still deciding.
            let decision = Task {
                let approved = await service.waitForApproval(sessionId: sessionId)
                if !approved {
                    try? await channel.send(.pairReject)
                    channel.close()
                }
                return approved
            }
            defer { decision.cancel() }

            // Both users compare the code. The Mac's user may answer first.
            guard try await channel.receive(timeout: .seconds(120)) == .pairConfirm else {
                throw PairingError.rejectedByUser
            }
            guard await decision.value else { throw PairingError.rejectedByUser }

            // The phone saves first. If the last message is lost, the Mac does
            // not trust the phone, and scanning a new code repairs it.
            try await channel.send(.pairAccept)
            guard try await channel.receive(timeout: .seconds(10)) == .pairStored else {
                throw SecureChannelError.unexpectedMessage
            }
            try service.completePairing(sessionId: sessionId)
        } catch {
            try? await channel.send(.pairReject)
            if service.currentSession?.state.isCompleted == false, service.currentSession?.remotePublicKey != nil {
                _ = try? service.rejectPairing(sessionId: sessionId)
            }
            throw error
        }
    }
}
```

`PairingService` changes: `handleIncomingPairing` also takes the `verificationCode` to show, and approval splits in two.

```swift
/// The user said that the codes match. Nothing is stored until the phone
/// has confirmed and saved this Mac too.
func approvePairing(sessionId: UUID) throws(PairingError)
/// Waits for `approvePairing`. `false` if the session was declined or ended.
func waitForApproval(sessionId: UUID) async -> Bool
/// Today's `approvePairing`: stores the device, then `paired`.
func completePairing(sessionId: UUID) throws(PairingError) -> PairingSession
```

Removed on the Mac, because Noise replaces them: `KeyAgreement.swift`, the session's temporary key pair, the HKDF shared secret and the test-message logging.

**Android, `pairing/PairingService.kt`**

```kotlin
sealed class PairingError(message: String) : Exception(message) {
    class InvalidCode : PairingError("This isn't an Orbynx pairing code. Scan the code shown on your Mac.")
    class ExpiredCode : PairingError("This code has expired. Create a new one on your Mac. If it keeps happening, check this phone's clock.")
    class NotLocal : PairingError("This code points outside your local network, so Orbynx didn't connect.")
    class Declined : PairingError("The devices weren't linked. Scan a new code to try again.")
}

sealed interface PairingState {
    data object Idle : PairingState
    data object Connecting : PairingState

    /** Ask the user whether the Mac shows the same [code]. */
    data class Confirm(val mac: DeviceDescription, val code: String) : PairingState

    /** Confirmed here. Waiting for the Mac's user. */
    data class WaitingForMac(val mac: DeviceDescription, val code: String) : PairingState
    data class Linked(val mac: LinkedMac) : PairingState
    data class Failed(val error: Exception) : PairingState
}

/** Links this phone to the Mac whose QR code was scanned. */
class PairingService(
    private val thisPhone: () -> DeviceDescription,
    /** Dials an address and runs the handshake against the key in the QR code. */
    private val openChannel: suspend (host: String, port: Int, macKey: ByteArray) -> MessageChannel,
    private val trust: suspend (DeviceDescription, ByteArray) -> LinkedMac,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val isLocalAddress: (String) -> Boolean = LocalNetwork::isLocalAddress,
) {
    private val _state = MutableStateFlow<PairingState>(PairingState.Idle)
    val state: StateFlow<PairingState> = _state.asStateFlow()
    private var decision = CompletableDeferred<Boolean>()

    /** The user compared the codes. */
    fun decide(codesMatch: Boolean) = decision.complete(codesMatch)

    /** Runs one pairing. To stop it, cancel the calling coroutine, then call [reset]. */
    suspend fun link(scannedText: String) {
        decision = CompletableDeferred()
        _state.value = try {
            PairingState.Linked(pair(scannedText))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PairingState.Failed(e)
        }
    }

    fun reset() {
        _state.value = PairingState.Idle
    }

    private suspend fun pair(scannedText: String): LinkedMac {
        val code = PairingPayload.decode(scannedText) ?: throw PairingError.InvalidCode()
        if (code.expiresAtSeconds <= nowMillis() / 1000) throw PairingError.ExpiredCode()
        if (!isLocalAddress(code.host)) throw PairingError.NotLocal()

        _state.value = PairingState.Connecting
        val channel = openChannel(code.host, code.port, code.publicKey)
        try {
            channel.send(PeerMessage.PairRequest(code.sessionId, thisPhone()))
            val mac = channel.expect<PeerMessage.PairDetails>(STEP_MILLIS).device
            if (!mac.isValid(expectedKind = "computer")) throw SecureChannelError.UnexpectedMessage()

            _state.value = PairingState.Confirm(mac, channel.verificationCode)
            if (!decision.await()) {
                channel.send(PeerMessage.PairReject)
                throw PairingError.Declined()
            }
            _state.value = PairingState.WaitingForMac(mac, channel.verificationCode)
            channel.send(PeerMessage.PairConfirm)
            channel.expect<PeerMessage.PairAccept>(APPROVAL_MILLIS)

            // This phone saves first, the Mac once it hears so.
            val linked = trust(mac, channel.remotePublicKey)
            channel.send(PeerMessage.PairStored)
            return linked
        } finally {
            channel.close()
        }
    }

    private suspend inline fun <reified T : PeerMessage> MessageChannel.expect(timeoutMillis: Long): T =
        when (val message = receive(timeoutMillis)) {
            is T -> message
            PeerMessage.PairReject -> throw PairingError.Declined()
            else -> throw SecureChannelError.UnexpectedMessage()
        }

    private companion object {
        const val STEP_MILLIS = 10_000L
        const val APPROVAL_MILLIS = 120_000L
    }
}
```

Removed on Android: `CommunicationService`, `ConnectionTestScreen` and the echo test.

UI: the Mac's Link screen and Android's scan screen show the code with **Codes match** and **Cancel**.

### Step 5. Discovery and connections

**Mac, `Features/Devices/DeviceBrowser.swift`**

```swift
/// Finds linked devices with Bonjour. A name on the network is only a hint:
/// anyone can advertise it. The Noise handshake proves who answers.
@Observable
final class DeviceBrowser {
    static let serviceType = "_orbynx._tcp"

    /// Advertised endpoints by service name (see `serviceName(for:)`).
    private(set) var endpoints: [String: NWEndpoint] = [:]
    /// The user denied local network access.
    private(set) var isBlocked = false
    @ObservationIgnored private var browser: NWBrowser?

    /// The Bonjour instance name of a device: the first 16 hex digits of its fingerprint.
    nonisolated static func serviceName(for fingerprint: String) -> String { String(fingerprint.prefix(16)) }

    func start() {
        guard browser == nil else { return }
        let browser = NWBrowser(for: .bonjour(type: Self.serviceType, domain: nil), using: .tcp)
        browser.browseResultsChangedHandler = { [weak self] results, _ in
            MainActor.assumeIsolated { self?.update(results) }
        }
        browser.stateUpdateHandler = { [weak self] state in
            MainActor.assumeIsolated { self?.update(state) }
        }
        self.browser = browser
        browser.start(queue: .main)
    }

    func stop() {
        browser?.cancel()
        browser = nil
        endpoints = [:]
    }

    private func update(_ results: Set<NWBrowser.Result>) {
        var found: [String: NWEndpoint] = [:]
        for result in results {
            // Bonjour appends " (2)" if a name is taken, so compare the prefix only.
            guard case .service(let name, _, _, _) = result.endpoint else { continue }
            found[String(name.prefix(16))] = result.endpoint
        }
        endpoints = found
    }

    private func update(_ state: NWBrowser.State) {
        switch state {
        case .waiting(.dns(let code)): isBlocked = Int(code) == kDNSServiceErr_PolicyDenied
        case .ready: isBlocked = false
        case .failed:
            stop()
            start()
        default: break
        }
    }
}
```

`Info.plist` for the Mac target, merged with the generated one through `INFOPLIST_FILE`:

```xml
<key>NSBonjourServices</key>
<array><string>_orbynx._tcp</string></array>
```

**Mac, `Features/Devices/DeviceConnectionService.swift`.** `TCPListener.init` gains `service: NWListener.Service? = nil`, which advertises it.

```swift
/// Keeps this Mac findable, finds linked devices, and owns the open sessions.
/// The only source of a device's status.
@Observable
final class DeviceConnectionService {
    private struct Link {
        let channel: SecureChannel
        let dialledByThisMac: Bool
        let openedAt: ContinuousClock.Instant
    }

    private var links: [String: Link] = [:]
    private var connecting: Set<String> = []
    /// Devices that just failed to answer, although Bonjour still lists them.
    private var unreachable: Set<String> = []

    let browser = DeviceBrowser()
    @ObservationIgnored private let store: TrustedDeviceStore
    @ObservationIgnored private let identity: DeviceIdentity
    @ObservationIgnored private let noise: OrbynxNoise.DeviceIdentity
    @ObservationIgnored private let thisMac: DeviceDescription
    @ObservationIgnored private var listener: TCPListener?

    init(store: TrustedDeviceStore, identity: DeviceIdentity, thisMac: DeviceDescription) throws(SecureChannelError) {
        self.store = store
        self.identity = identity
        self.thisMac = thisMac
        noise = try identity.noiseIdentity()
    }

    // MARK: - Status

    /// Every linked device with its live status, for the views.
    var devices: [LinkedDevice] {
        store.devices.map { device in
            var device = device
            device.status = status(of: device)
            return device
        }
    }

    func status(of device: LinkedDevice) -> LinkedDevice.Status {
        if links[device.id] != nil { return .connected }
        if connecting.contains(device.id) { return .connecting }
        return endpoint(of: device) != nil && !unreachable.contains(device.id) ? .online : .offline
    }

    private func endpoint(of device: LinkedDevice) -> NWEndpoint? {
        browser.endpoints[DeviceBrowser.serviceName(for: device.fingerprint)]
    }

    // MARK: - Advertising

    /// Runs for as long as the app does. Separate from `PairingListener`: an
    /// unknown device gets nothing here but a refusal.
    ///
    /// - Parameter discoverable: tests pass `false`, to stay off the network.
    @discardableResult
    func start(discoverable: Bool = true) async throws(NetworkError) -> UInt16 {
        if discoverable { browser.start() }
        let service = NWListener.Service(
            name: DeviceBrowser.serviceName(for: identity.fingerprint),
            type: DeviceBrowser.serviceType
        )
        let listener = try TCPListener(port: 0, localLinkOnly: discoverable, service: discoverable ? service : nil)
        self.listener = listener
        let port = try await listener.start()
        Task { [weak self] in
            for await connection in listener.connections {
                Task { await self?.answer(connection) }
            }
        }
        return port
    }

    private func answer(_ connection: TCPConnection) async {
        guard let channel = try? await SecureChannel.respond(on: connection, identity: noise) else { return }
        guard let device = try? store.device(publicKey: channel.remotePublicKey) else {
            try? await channel.send(.notLinked)
            channel.close()
            return
        }
        try? await open(channel, to: device.id, dialledByThisMac: false)
    }

    // MARK: - Dialling

    /// Connects to a linked device that is online. Called when its card is clicked.
    func connect(to device: LinkedDevice) async throws {
        guard links[device.id] == nil, !connecting.contains(device.id) else { return }
        guard let endpoint = endpoint(of: device) else { throw NetworkError.timedOut }
        connecting.insert(device.id)
        defer { connecting.remove(device.id) }
        do {
            let channel = try await SecureChannel.initiate(
                on: TCPConnection(service: endpoint), identity: noise, remotePublicKey: store.publicKey(of: device.id)
            )
            try await open(channel, to: device.id, dialledByThisMac: true)
        } catch {
            markUnreachable(device.id)
            throw error
        }
    }

    /// Shows the device as offline for a while. Its Bonjour entry can outlive it.
    private func markUnreachable(_ deviceId: String) {
        unreachable.insert(deviceId)
        Task {
            try? await Task.sleep(for: .seconds(30))
            unreachable.remove(deviceId)
        }
    }

    func disconnect(_ deviceId: String) {
        links.removeValue(forKey: deviceId)?.channel.close()
    }

    /// Stops trusting a device, and tells it if it is connected.
    func unlink(_ deviceId: String) async throws {
        try store.revoke(deviceId: deviceId)
        guard let link = links.removeValue(forKey: deviceId) else { return }
        try? await link.channel.send(.notLinked)
        link.channel.close()
    }

    // MARK: - Session

    /// Exchanges `hello`, so that both sides know the other accepted them,
    /// then keeps the session alive.
    private func open(_ channel: SecureChannel, to deviceId: String, dialledByThisMac: Bool) async throws {
        try await channel.send(.hello(thisMac))
        guard case .hello(let peer) = try await channel.receive(timeout: .seconds(10)), peer.id == deviceId,
              let kind = LinkedDevice.Kind(rawValue: peer.kind)
        else {
            channel.close()
            throw SecureChannelError.unexpectedMessage
        }
        try store.recordConnection(deviceId: deviceId, details: DeviceDetails(
            name: peer.name, model: peer.model, operatingSystem: peer.os, kind: kind
        ))

        let link = Link(channel: channel, dialledByThisMac: dialledByThisMac, openedAt: .now)
        if let current = links[deviceId] {
            guard replaces(current, with: link) else { return channel.close() }
            current.channel.close()
        }
        links[deviceId] = link
        unreachable.remove(deviceId)
        Task { await self.keepAlive(link, deviceId: deviceId) }
        Task { await self.receiveLoop(link, deviceId: deviceId) }
    }

    /// Both devices may dial at the same moment. Both then keep the session
    /// that the device with the smaller key opened. Otherwise the newer wins.
    private func replaces(_ current: Link, with new: Link) -> Bool {
        guard current.dialledByThisMac != new.dialledByThisMac,
              new.openedAt - current.openedAt < .seconds(5)
        else { return true }
        let thisMacWins = identity.publicKeyData.lexicographicallyPrecedes(new.channel.remotePublicKey)
        return new.dialledByThisMac == thisMacWins
    }

    private func receiveLoop(_ link: Link, deviceId: String) async {
        defer { end(link, deviceId: deviceId) }
        while let message = try? await link.channel.receive(timeout: .seconds(40)) {
            switch message {
            case .ping: try? await link.channel.send(.pong)
            case .notLinked: return
            default: break // Later features handle their messages here.
            }
        }
    }

    private func keepAlive(_ link: Link, deviceId: String) async {
        while links[deviceId]?.channel === link.channel {
            guard (try? await Task.sleep(for: .seconds(15))) != nil,
                  (try? await link.channel.send(.ping)) != nil
            else { return end(link, deviceId: deviceId) }
        }
    }

    private func end(_ link: Link, deviceId: String) {
        link.channel.close()
        if links[deviceId]?.channel === link.channel { links[deviceId] = nil }
    }
}
```

**Android, `communication/DeviceDiscovery.kt`**

```kotlin
/**
 * Advertises this phone and finds Macs with mDNS. A name on the network is
 * only a hint, because anyone can advertise it. The handshake proves who answers.
 */
class DeviceDiscovery(private val nsd: NsdManager) {
    private val _found = MutableStateFlow<Map<String, NsdServiceInfo>>(emptyMap())

    /** Advertised devices by [serviceName]. */
    val found: StateFlow<Map<String, NsdServiceInfo>> = _found.asStateFlow()

    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null

    /** Needs `ACCESS_LOCAL_NETWORK` on Android 17. */
    fun start(fingerprint: String, port: Int) {
        if (discovery != null) return
        val service = NsdServiceInfo().apply {
            serviceName = serviceName(fingerprint)
            serviceType = SERVICE_TYPE
            this.port = port
        }
        registration = Registration().also { nsd.registerService(service, NsdManager.PROTOCOL_DNS_SD, it) }
        discovery = Discovery().also { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, it) }
    }

    fun stop() {
        // Android throws if a listener failed to register in the first place.
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        registration?.let { runCatching { nsd.unregisterService(it) } }
        discovery = null
        registration = null
        _found.value = emptyMap()
    }

    /** Looks up where a device is right now. The address is used once and never stored. */
    suspend fun connectionTo(service: NsdServiceInfo): TCPConnection {
        val info = withTimeoutOrNull(RESOLVE_MILLIS) { resolve(service) } ?: throw NetworkError.TimedOut()
        val address = addresses(info).filter { it.isSiteLocalAddress || it.isLinkLocalAddress }
            .minByOrNull { if (it is Inet4Address) 0 else 1 }
            ?: throw NetworkError.Unreachable()
        val sockets = info.network?.socketFactory ?: SocketFactory.getDefault()
        return TCPConnection(address.hostAddress.orEmpty(), info.port, sockets)
    }

    @Suppress("DEPRECATION") // The replacement keeps watching. One answer is enough, and it works on Android 13.
    private suspend fun resolve(service: NsdServiceInfo): NsdServiceInfo = suspendCancellableCoroutine { continuation ->
        nsd.resolveService(service, object : NsdManager.ResolveListener {
            override fun onServiceResolved(info: NsdServiceInfo) = continuation.resume(info)
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) =
                continuation.resumeWithException(NetworkError.Unreachable())
        })
    }

    @Suppress("DEPRECATION")
    private fun addresses(info: NsdServiceInfo): List<InetAddress> =
        if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else listOfNotNull(info.host)

    private inner class Discovery : NsdManager.DiscoveryListener {
        // Android renames a taken name to "name (2)", so only the prefix counts.
        override fun onServiceFound(info: NsdServiceInfo) = _found.update { it + (info.serviceName.take(NAME_LENGTH) to info) }
        override fun onServiceLost(info: NsdServiceInfo) = _found.update { it - info.serviceName.take(NAME_LENGTH) }
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStartDiscoveryFailed(type: String, errorCode: Int) = stop()
        override fun onStopDiscoveryFailed(type: String, errorCode: Int) = Unit
    }

    private class Registration : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) = Unit
        override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
        override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
    }

    companion object {
        const val SERVICE_TYPE = "_orbynx._tcp"
        private const val NAME_LENGTH = 16
        private const val RESOLVE_MILLIS = 5_000L

        /** Shared contract: the first 16 hex digits of the identity fingerprint. */
        fun serviceName(fingerprint: String): String = fingerprint.take(NAME_LENGTH)
    }
}
```

**Android, `shared/TCPListener.kt`**

```kotlin
/** Accepts connections from the local network on a free port. Nothing here is trusted. */
class TCPListener : AutoCloseable {
    private val server = ServerSocket(0)
    val port: Int get() = server.localPort

    val connections: Flow<TCPConnection> = callbackFlow {
        launch(Dispatchers.IO) {
            try {
                while (true) {
                    val socket = server.accept()
                    val peer = socket.inetAddress
                    val isLocal = peer.isSiteLocalAddress || peer.isLinkLocalAddress
                    if (!isLocal || trySend(TCPConnection(socket)).isFailure) socket.close()
                }
            } catch (_: IOException) {
                this@callbackFlow.close() // `close` ends the blocking accept.
            }
        }
        awaitClose { close() }
    }.flowOn(Dispatchers.IO)

    override fun close() = server.close()
}
```

**Android, `communication/DeviceConnectionService.kt`**

```kotlin
/**
 * Makes this phone findable, finds linked Macs and owns the open sessions.
 * The only source of a Mac's status.
 *
 * @param scope confined to the main thread. Every function runs on it.
 */
class DeviceConnectionService(
    private val scope: CoroutineScope,
    private val storage: DeviceStorageManager,
    private val discovery: DeviceDiscovery,
    private val identity: suspend () -> DeviceIdentity,
    private val thisPhone: () -> DeviceDescription,
) {
    private class Link(val channel: SecureChannel, val dialledByThisPhone: Boolean) {
        val openedAt = System.nanoTime()
    }

    private val links = MutableStateFlow<Map<String, Link>>(emptyMap())
    private val connecting = MutableStateFlow<Set<String>>(emptySet())
    private var running: Job? = null

    /** Every linked Mac with its live status. */
    val devices: Flow<List<Pair<LinkedMac, DeviceStatus>>> =
        combine(storage.devices, discovery.found, links, connecting) { macs, found, links, connecting ->
            macs.map { mac ->
                mac to when {
                    mac.id in links -> DeviceStatus.CONNECTED
                    mac.id in connecting -> DeviceStatus.CONNECTING
                    DeviceDiscovery.serviceName(mac.fingerprint) in found -> DeviceStatus.ONLINE
                    else -> DeviceStatus.OFFLINE
                }
            }
        }

    /** Called when the app comes to the foreground. */
    fun start() {
        if (running?.isActive == true) return
        running = scope.launch {
            val identity = identity()
            val listener = withContext(Dispatchers.IO) { TCPListener() }
            try {
                discovery.start(identity.fingerprint, listener.port)
                listener.connections.collect { launch { answer(it) } }
            } finally {
                discovery.stop()
                listener.close()
            }
        }
    }

    /** Called when the app leaves the foreground: Macs then show this phone as offline. */
    fun stop() {
        running?.cancel()
        links.value.keys.forEach(::disconnect)
    }

    /** Throws a [NetworkError] or [SecureChannelError]. */
    suspend fun connect(mac: LinkedMac) {
        if (mac.id in links.value || mac.id in connecting.value) return
        val service = discovery.found.value[DeviceDiscovery.serviceName(mac.fingerprint)] ?: throw NetworkError.Unreachable()
        connecting.update { it + mac.id }
        try {
            val channel = SecureChannel.initiate(discovery.connectionTo(service), identity(), mac.publicKey)
            open(channel, mac.id, dialledByThisPhone = true)
        } finally {
            connecting.update { it - mac.id }
        }
    }

    fun disconnect(id: String) {
        links.value[id]?.let { end(id, it) }
    }

    /** Stops trusting a Mac, and tells it if it is connected. */
    suspend fun unlink(id: String) {
        storage.remove(id)
        val link = links.value[id] ?: return
        runCatching { link.channel.send(PeerMessage.NotLinked) }
        end(id, link)
    }

    private suspend fun answer(connection: TCPConnection) {
        try {
            val channel = SecureChannel.respond(connection, identity())
            val mac = storage.findByKey(channel.remotePublicKey)
            if (mac == null) {
                channel.send(PeerMessage.NotLinked)
                channel.close()
                return
            }
            open(channel, mac.id, dialledByThisPhone = false)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            connection.close() // An unknown or broken peer. There is nobody to tell.
        }
    }

    /** Exchanges `hello`, so both sides know that the other accepted them, then keeps the session alive. */
    private suspend fun open(channel: SecureChannel, id: String, dialledByThisPhone: Boolean) {
        channel.send(PeerMessage.Hello(thisPhone()))
        val mac = (channel.receive(10_000) as? PeerMessage.Hello)?.device
        if (mac == null || mac.id != id || !mac.isValid(expectedKind = "computer")) {
            channel.close()
            throw SecureChannelError.UnexpectedMessage()
        }
        storage.recordConnection(id, mac)

        val link = Link(channel, dialledByThisPhone)
        links.value[id]?.let { current ->
            if (!replaces(current, link)) return channel.close()
            current.channel.close()
        }
        links.update { it + (id to link) }
        scope.launch { keepAlive(id, link) }
        scope.launch { receiveLoop(id, link) }
    }

    /** The same rule as on the Mac: see "Two sessions at once" in the contract. */
    private suspend fun replaces(current: Link, new: Link): Boolean {
        val bothDialled = current.dialledByThisPhone != new.dialledByThisPhone &&
            new.openedAt - current.openedAt < 5_000_000_000
        if (!bothDialled) return true
        val thisPhoneWins = Arrays.compareUnsigned(identity().publicKey, new.channel.remotePublicKey) < 0
        return new.dialledByThisPhone == thisPhoneWins
    }

    private suspend fun receiveLoop(id: String, link: Link) = whileOpen(id, link) {
        when (link.channel.receive(40_000)) {
            PeerMessage.Ping -> link.channel.send(PeerMessage.Pong)
            PeerMessage.NotLinked -> end(id, link)
            else -> Unit // Later features handle their messages here.
        }
    }

    private suspend fun keepAlive(id: String, link: Link) = whileOpen(id, link) {
        delay(15_000)
        link.channel.send(PeerMessage.Ping)
    }

    private suspend fun whileOpen(id: String, link: Link, step: suspend () -> Unit) {
        try {
            while (links.value[id] === link) step()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The link is over. Its status says so.
        } finally {
            end(id, link)
        }
    }

    private fun end(id: String, link: Link) {
        link.channel.close()
        links.update { if (it[id] === link) it - id else it }
    }
}
```

`MainActivity.onStart` calls `connections.start()` once the local network permission is granted, and `onStop` calls `connections.stop()` unless the activity is only rotating.

Also in this step: allow at most 4 unauthenticated connections at a time on both device listeners. The code above does not do this yet.

**Android, `app/OrbynxApplication.kt`**

```kotlin
/** Creates the app's services, one of each. */
class OrbynxApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val themes by lazy { ThemeStore(this) }
    val identity by lazy { DeviceIdentityManager(KeystoreStorage(noBackupFilesDir)) }
    val devices by lazy {
        DeviceStorageManager(
            Room.databaseBuilder(this, DeviceDatabase::class.java, "devices.db")
                .addMigrations(DeviceDatabase.MIGRATION_1_2)
                .build().linkedMacs(),
        )
    }
    val connections by lazy {
        DeviceConnectionService(
            scope, devices, DeviceDiscovery(getSystemService(NsdManager::class.java)), ::loadIdentity, ::describeThisPhone,
        )
    }
    val pairing by lazy {
        PairingService(
            thisPhone = ::describeThisPhone,
            openChannel = { host, port, macKey ->
                SecureChannel.initiate(TCPConnection(host, port, LocalNetwork.socketFactory(this, host)), loadIdentity(), macKey)
            },
            trust = devices::trust,
        )
    }

    private suspend fun loadIdentity() = withContext(Dispatchers.IO) { identity.loadOrCreate() }

    private fun describeThisPhone() = DeviceDescription(
        id = installationId,
        name = Build.MODEL,
        model = "${Build.MANUFACTURER} ${Build.MODEL}",
        os = "Android ${Build.VERSION.RELEASE}",
        kind = if (resources.configuration.smallestScreenWidthDp >= 600) "tablet" else "phone",
    )

    /** Random, made once per installation. Not a hardware id. */
    private val installationId: String by lazy {
        val preferences = getSharedPreferences("device", Context.MODE_PRIVATE)
        preferences.getString("id", null)
            ?: UUID.randomUUID().toString().also { preferences.edit().putString("id", it).apply() }
    }
}
```

### Step 6. Mac device page

`RootView` gets a route and one action. This part is not compiled yet:

```swift
private enum Route: Equatable { case devices, linkDevice, device(id: String) }

private func open(_ device: LinkedDevice) {
    Task {
        do {
            if device.status != .connected { try await connections.connect(to: device) }
            navigate(to: .device(id: device.id))
        } catch {
            connectionError = error.localizedDescription // stays on the list
        }
    }
}
```

The page centers the name, model, OS, kind, status, fingerprint, device id, linked date and last connection. If the session drops, the page stays open, shows the status and offers **Reconnect**. It also has **Unlink**.

### Step 7. Finish

- Unlink on both apps, with a confirmation.
- Update both `AGENTS.md` files (contracts, decisions, implementation log) and `orbynx-mac/docs/orbynx-android-AGENTS.md`.
- Test on a real phone.

## 7. Tests

| Where | What |
|---|---|
| Rust | Restored key gives the same public key and completes a handshake. Wrong length and all zeros are refused. |
| Both apps, unit | QR version 2 golden vector, version 1 refused. The same JSON golden messages. Malformed messages. |
| Mac, loopback | Pair, decline on either side, wrong session id, expired session, wrong key, reconnect, rename, unlink, two sessions at once. |
| Android, unit | Pairing against a fake channel: accept, decline on either side, changed identity. |
| Android, on a device | Handshake with the native library, migration 1 to 2. |
| Real phone and Mac | mDNS both ways, a changed IP address, Wi-Fi off, app in background, permission denied, Android 17. |

## 8. What has been checked

I built the code in this plan in scratch copies of the three repositories, not in your repositories.

| Checked | Result |
|---|---|
| Restored identity gives the same public key as Apple's CryptoKit, and completes a handshake | Passed |
| Mac services, over loopback with a simulated phone: pair, decline, reconnect, rename, unlink, refuse an unlinked phone, refuse a wrong key, keep 300 concurrent messages in order | Passed |
| Android message format and pairing flow, as JVM unit tests with a fake channel | Passed |

**Compiled but not run:** `SecureChannel`, `DeviceDiscovery`, `DeviceConnectionService`, `TCPListener` and the Room migration on Android; Bonjour browsing, advertising, dialling and the two-session rule on the Mac. **Never tested together:** a real phone and the Mac.

The prototype did not include the UI, and the Mac's existing tests were not run against the changed services.

## 9. Known limits

- Anyone on the same Wi-Fi can see the 16-digit mDNS name and recognize the device again later. Rotating names can come later.
- If a device vanishes without saying goodbye (Wi-Fi lost, crash), mDNS can show it as Online for a while. The Mac shows it as Offline for 30 seconds after a failed attempt. Android needs the same rule.
- If the phone unlinks while the Mac is not connected, the Mac still lists the phone until the next connection, or until it is unlinked there too.
- Codes last 120 seconds, including the time to compare them. If that feels short in testing, give the comparison its own 60 seconds.
