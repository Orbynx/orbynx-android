# Plan: pairing with Noise

For `orbynx-noise`, `orbynx-mac` and `orbynx-android`. Written 2026-12-22. All nine steps were done by 2026-12-23. The messages are Protocol Buffers since 2026-12-25, not JSON, and `orbynx-noise` is now part of `orbynx-shared`: see `AGENTS.md`.

This plan replaces steps 1 to 4 of [noise-and-discovery-plan.md](noise-and-discovery-plan.md). Discovery, reconnecting and the device page (steps 5 to 7 there) come after it and stay as they are.

## 1. Result

1. The Mac creates a `PairingSession`, as today, and shows its QR code.
2. The phone scans it and **validates the session**: format, local address, time.
3. Both devices run the three-message Noise XK handshake. This gives each side a `NoiseSession` and the same six-digit code.
4. The Mac **validates the session again** with its own clock: right id, still open, never used.
5. Both users confirm that the codes match. The phone stores the Mac, then the Mac stores the phone.

`PairingSession` and `NoiseSession` stay two things. The first is the short-lived permission to pair. The second is the encrypted connection.

## 2. Decisions

All five were approved on 2026-12-22.

| # | Decision | Choice | Why |
|---|---|---|---|
| 1 | Noise protocol | `Noise_XK_25519_ChaChaPoly_BLAKE2s` | The default of `orbynx-noise`, already built and tested there. |
| 2 | Key in the QR code | The Mac's **long-term** key, as payload version 2 | In XK the phone must know the key it connects to. Today's code carries a temporary key, which says nothing about which Mac it is. Noise forms the shared secret from this key, the phone's own key and fresh temporary keys. |
| 3 | User confirmation | The library's six-digit code, confirmed on both screens | It exposes someone who photographed the QR code and connected first. |
| 4 | Message format | 1 type byte, then JSON | Easy to extend. Needs `kotlinx-serialization-json` 1.13.0 on Android, maintained by JetBrains. |
| 5 | Linking the same phone again | Allowed if the id **and** key are unchanged | Today the Mac refuses until the phone is revoked, but has no button for that. Removing the Mac on the phone would block linking for good. A changed key is still refused. |

## 3. Validating the session time

**Time zones don't matter.** `exp` is Unix time: seconds since 1970 in UTC. A phone set to Chennai and a Mac set to New York read the same number at the same moment, so nothing needs converting and the devices don't need the same zone.

**The rule is the same on both devices:** the session is valid only while

```
expiry_time - current_time > 0
```

| Checked | Clock | Why there |
|---|---|---|
| Phone, before connecting | Phone | A quick, clear message, without connecting |
| Mac, when the phone sends the session id | Mac | The Mac created the session, so its answer is final |
| Mac, when its user clicks **Codes Match** | Mac | The user may have waited too long |
| Mac, in `complete`, just before the phone is stored | Mac | Nothing is stored for an expired session |

- **A wrong clock does matter.** If the phone runs more than two minutes fast, it refuses every code. The message tells the user to check the phone's clock. If the phone runs slow, it lets an old code through and the Mac refuses it with the reason `expired`.
- **"Both devices are together" is checked by the network, not the time.** The Mac accepts only peers on its local link, and the phone connects only to private addresses.
- **Comparing the codes gets its own time.** A phone that scans in second 119 would have one second left. When a phone arrives in time, the Mac extends the session to at least 60 more seconds. The same rule then applies to the new expiry time. The QR code gains nothing from this, because the session can no longer be claimed.

## 4. Shared contract

**QR code, version 2.** Same rules as version 1, but `pk` is the Mac's long-term identity key. Version 1 is refused.

```
orbynx://pair?v=2&sid=<uuid>&host=<host>&port=<port>&pk=<key>&exp=<unix>
```

**Flow.** Every line is one TCP frame (2-byte length, as today).

```
Phone (initiator)                         Mac (responder)
  validate the scanned session
  | -- Noise 1: e, es -------------------> |  only the holder of pk can read it
  | <- Noise 2: e, ee -------------------- |  proves the Mac holds pk
  | -- Noise 3: s, se -------------------> |  proves the phone's own key
  |          encrypted from here on        |
  | -- pairRequest {sid, device} --------> |  validate the session
  | <- pairDetails {device} -------------- |
  |          both show 078 484             |
  | -- pairConfirm ----------------------> |  in any order with
  | <- pairAccept ------------------------ |  the click on the Mac
  | store the Mac                          |
  | -- pairStored -----------------------> |  store the phone
```

| Byte | Message | JSON body |
|---|---|---|
| `01` | pairRequest | `{"sid", "device"}` |
| `02` | pairDetails | device |
| `03` `04` `05` | pairConfirm, pairAccept, pairStored | none |
| `06` | pairReject | `{"reason"}`: `declined`, `expired` or `refused`. Read an unknown reason as `refused`. |

`device` is `{"id", "name", "model", "os", "kind"}`. `kind` is `phone`, `tablet` or `computer`. Ignore unknown fields. While pairing, an unknown or unexpected type ends the connection.

**Mac session states.** One is new: `approved`, when the Mac's user has confirmed and the phone has not finished.

```
waitingForDevice → exchangingKeys → verifying → approved → paired
any of the first four → expired | failed
```

## 5. Steps

Finish and test each one before the next.

### Step 1. `orbynx-noise`: load a saved identity

**Done on 2026-12-22**. Both packages are rebuilt. The Mac target links `OrbynxNoise`.

**This blocks everything else.** The library can only generate a key pair. Both apps already keep theirs in the Keychain and Keystore, and without this each would be a stranger after every start.

```rust
// src/identity.rs, with `use snow::resolvers::{CryptoResolver, DefaultResolver};`
/// Restores a key pair from a private key that [`Self::private_key`] returned earlier.
pub(crate) fn from_private_key(
    private_key: Vec<u8>,
    config: &NoiseConfig,
) -> Result<Self, NoiseError> {
    let private_key = Zeroizing::new(private_key);
    let invalid = |reason: &str| NoiseError::InvalidPrivateKey {
        reason: reason.to_owned(),
    };

    let mut dh = DefaultResolver
        .resolve_dh(&config.params()?.dh)
        .ok_or_else(|| invalid("unsupported Diffie-Hellman function"))?;
    if private_key.len() != dh.priv_len() {
        return Err(invalid("unexpected length"));
    }
    if private_key.iter().all(|byte| *byte == 0) {
        return Err(invalid("the key is all zeros"));
    }
    dh.set(&private_key);
    let public_key = dh.pubkey().to_vec();
    Ok(Self {
        private_key,
        public_key,
    })
}
```

```rust
// src/ffi.rs, in `impl DeviceIdentity`
#[uniffi::constructor]
pub fn from_private_key(private_key: Vec<u8>, config: NoiseConfig) -> Result<Self, NoiseError> {
    identity::DeviceIdentity::from_private_key(private_key, &config).map(|inner| Self { inner })
}
```

Add `NoiseError::InvalidPrivateKey { reason }`. Test it with the X25519 vector of RFC 7748, section 6.1. Then:

- Run `cargo apple` and `cargo android`.
- Link the package to the Mac target: `xcrun xcodeproj pkg link OrbynxNoise --package apple --target orbynx-mac`.

### Step 2. Mac: secure channel

**Done on 2026-12-22**. Nothing in the app uses the channel yet: that is step 4. A session id must be lowercase, as in the QR code.

`DeviceIdentityManager` gains:

```swift
/// The private key as its 32 raw bytes, for the Noise library only.
/// Never log, store or send them.
func getPrivateKeyBytes() throws(DeviceIdentityError) -> Data {
    try loadOrCreateIdentity().privateKey.rawRepresentation
}
```

`Security/DeviceIdentityManager+Noise.swift` uses it. It is the only caller:

```swift
extension DeviceIdentityManager {
    /// This Mac's identity, in the form the Noise library uses.
    nonisolated func noiseIdentity() throws(DeviceIdentityError) -> OrbynxNoise.DeviceIdentity {
        let privateKey = try getPrivateKeyBytes()
        let publicKey = try loadOrCreateIdentity().publicKeyData
        guard let identity = try? OrbynxNoise.DeviceIdentity.fromPrivateKey(
            privateKey: privateKey, config: defaultNoiseConfig()
        ), identity.publicKey() == publicKey // both libraries must agree on the public key
        else { throw .invalidKeyData }
        return identity
    }
}
```

`Shared/Networking/SecureChannel.swift`, without its error enum:

```swift
/// An authenticated, encrypted connection to one device: a `NoiseSession` on
/// a `TCPConnection`.
///
/// The handshake proves which key the peer holds. It does not make that key
/// trusted: the caller checks `remotePublicKey`.
///
/// One task sends and one task receives at a time. Noise numbers its
/// messages, so they must leave in the order they were encrypted.
nonisolated final class SecureChannel: Sendable {
    let remotePublicKey: Data
    /// Six digits, the same on both devices.
    let verificationCode: String

    private let connection: TCPConnection
    private let session: NoiseSession

    private init(connection: TCPConnection, handshake: Handshake) throws {
        self.connection = connection
        remotePublicKey = try handshake.remotePublicKey()
        verificationCode = try handshake.verificationCode()
        session = try NoiseSession(handshake: handshake)
    }

    /// The Mac's side of the handshake with a phone that connected.
    static func respond(
        on connection: TCPConnection, identity: OrbynxNoise.DeviceIdentity
    ) async throws(SecureChannelError) -> SecureChannel {
        try await establish(on: connection) {
            try Handshake.responder(identity: identity, config: defaultNoiseConfig())
        }
    }

    /// The phone's side. Tests use it now, reconnecting will use it later.
    static func initiate(
        on connection: TCPConnection, identity: OrbynxNoise.DeviceIdentity, remotePublicKey: Data
    ) async throws(SecureChannelError) -> SecureChannel {
        try await establish(on: connection) {
            try Handshake.initiator(identity: identity, remotePublicKey: remotePublicKey, config: defaultNoiseConfig())
        }
    }

    /// Runs the three XK messages. `state()` says whose turn it is, so the
    /// same loop serves both sides.
    private static func establish(
        on connection: TCPConnection, _ makeHandshake: () throws -> Handshake
    ) async throws(SecureChannelError) -> SecureChannel {
        do {
            try await connection.start()
            let handshake = try makeHandshake()
            while true {
                switch handshake.state() {
                case .readyToWrite: try await connection.send(handshake.writeMessage())
                case .awaitingMessage: try handshake.readMessage(message: await connection.receive(timeout: .seconds(10)))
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
        do {
            try await connection.send(session.encrypt(plaintext: message.encoded()))
        } catch {
            close()
            throw (error as? NetworkError).map(SecureChannelError.network) ?? .sessionFailed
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
            default: throw .sessionFailed
            }
        }
    }

    func close() { connection.close() }
}
```

`Shared/Networking/PeerMessage.swift` holds the table from section 4. `encoded()` and `init(decoding:)` switch over the type byte:

```swift
nonisolated enum RejectReason: String, Codable, Sendable {
    /// A user said no, or left the pairing screen.
    case declined
    /// The session ran out. The Mac's clock decides.
    case expired
    /// Anything else, such as a changed identity.
    case refused
}

case pairRequest(sessionId: UUID, device: DeviceDescription) // 0x01 phone → Mac
case pairDetails(DeviceDescription)                          // 0x02 Mac → phone
case pairConfirm                                             // 0x03 phone → Mac: codes match
case pairAccept                                              // 0x04 Mac → phone: codes match
case pairStored                                              // 0x05 phone → Mac: saved
case pairReject(RejectReason)                                // 0x06 either way
```

### Step 3. Mac: session, validation, storage

**Done on 2026-12-22**. The listener still echoes: that is step 4. `KeyAgreement.swift` and its tests are removed. `DeviceIdentity.isValidPublicKey` keeps the one check that Noise does not make: it refuses low-order keys, which anyone could pass a handshake with.

`PairingSession` loses `localKeyPair` and `sharedSecret`. It gains `localPublicKey` (this Mac's identity key, for the QR code) and `verificationCode`. `PairingPayload.currentVersion` becomes 2.

**The validator on the Mac is `PairingSessionManager`.** It already checks id, time and single use in one locked step, so a second type would only give the same rules two homes. The time rule lives in `PairingSession`, and one helper applies it everywhere:

```swift
/// Valid only while `expiresAt - date > 0`.
func isExpired(at date: Date) -> Bool { expiresAt.timeIntervalSince(date) <= 0 }
```

```swift
private func ensureNotExpired(_ session: inout PairingSession) throws(PairingError) {
    expireIfNeeded(&session)
    if session.state == .expired { throw .sessionExpired }
}
```

These parts change:

```swift
/// A phone finished the Noise handshake and named this session:
/// `waitingForDevice → exchangingKeys → verifying`.
///
/// The session must be unexpired and unused. Invalid input fails it for good.
@discardableResult
func receiveRemoteDevice(
    sessionId: UUID,
    remoteDeviceId: String,
    remotePublicKey: Data,
    remoteDetails: DeviceDetails,
    verificationCode: String
) throws(PairingError) -> PairingSession {
    try sessions.updateValue(forKey: sessionId, ifMissing: .sessionNotFound(sessionId)) { (session) throws(PairingError) in
        try ensureNotExpired(&session)
        try Self.transition(&session, to: .exchangingKeys)
        do throws(PairingError) {
            session.remoteDeviceId = try Self.validateDeviceId(remoteDeviceId)
            do throws(TrustedDeviceStoreError) {
                session.remoteDetails = try remoteDetails.validated()
            } catch {
                throw .invalidRemoteDeviceDetails
            }
            guard DeviceIdentity.isValidPublicKey(remotePublicKey), remotePublicKey != session.localPublicKey else {
                throw .invalidRemotePublicKey
            }
            session.remotePublicKey = remotePublicKey
            session.verificationCode = verificationCode
            // The code was scanned in time. Comparing takes a moment too.
            session.expiresAt = max(session.expiresAt, now().addingTimeInterval(Self.approvalTime))
            try Self.transition(&session, to: .verifying)
        } catch {
            Self.fail(&session, reason: error)
            throw error
        }
        return session
    }
}

/// This Mac's user approved: `verifying → approved`.
@discardableResult
func approve(sessionId: UUID) throws(PairingError) -> PairingSession {
    try sessions.updateValue(forKey: sessionId, ifMissing: .sessionNotFound(sessionId)) { (session) throws(PairingError) in
        try ensureNotExpired(&session)
        try Self.transition(&session, to: .approved)
        return session
    }
}

/// The phone approved too: checks the time once more, runs `store`, then
/// `approved → paired`. The session is consumed.
///
/// An expired session throws `sessionExpired` and `store` never runs. The
/// time is not checked again after `store`: a stored device must not end
/// up with an expired session.
@discardableResult
func complete(
    sessionId: UUID, store: (PairingSession) throws(PairingError) -> Void
) throws(PairingError) -> PairingSession {
    let approved = try sessions.updateValue(forKey: sessionId, ifMissing: .sessionNotFound(sessionId)) { (session) throws(PairingError) in
        try ensureNotExpired(&session)
        guard session.isApprovedByBoth else { throw .invalidStateTransition(from: session.state, to: .paired) }
        return session
    }
    try store(approved)
    return try sessions.updateValue(forKey: sessionId, ifMissing: .sessionNotFound(sessionId)) { (session) throws(PairingError) in
        try Self.transition(&session, to: .paired)
        return session
    }
}
```

`PairingService.approvePairing` now only records the click. Storing moves to `completePairing`:

```swift
/// This Mac's user said that the codes match. Nothing is stored until
/// the phone has confirmed and saved this Mac too.
@discardableResult
func approvePairing(sessionId: UUID) throws(PairingError) -> PairingSession {
    try requireCurrent(sessionId)
    do {
        return publish(try sessionManager.approve(sessionId: sessionId))
    } catch {
        refresh(sessionId)
        throw error
    }
}

/// The phone's user said that the codes match, before or after this Mac's
/// user. The network layer calls it for the phone's message.
func confirmFromPhone(sessionId: UUID) throws(PairingError)

/// Both users approved and the phone saved this Mac: stores the phone as
/// a trusted device, then the session is `paired`.
@discardableResult
func completePairing(sessionId: UUID) throws(PairingError) -> PairingSession {
    try requireCurrent(sessionId)
    do throws(PairingError) {
        let session = try sessionManager.complete(sessionId: sessionId) { (session) throws(PairingError) in
            guard let id = session.remoteDeviceId, let key = session.remotePublicKey, let details = session.remoteDetails
            else { throw .invalidRemoteDeviceDetails }
            do throws(TrustedDeviceStoreError) {
                try deviceStore.addTrustedDevice(id: id, details: details, publicKey: key)
            } catch {
                throw failSession(sessionId, reason: .trustedDeviceStore(error))
            }
        }
        return publish(session)
    } catch {
        refresh(sessionId)
        throw error
    }
}

/// The connection ended the pairing. Does nothing if it already ended.
func failPairing(sessionId: UUID, reason: PairingError) {
    guard currentSession?.sessionId == sessionId, currentSession?.state.isCompleted == false else { return }
    _ = failSession(sessionId, reason: reason)
    refresh(sessionId)
}

/// What to tell the phone about a session that did not succeed.
func rejectReason(for sessionId: UUID) -> PeerMessage.RejectReason {
    // Replaced by a newer code, or the screen closed: this code is over too.
    guard let session = currentSession, session.sessionId == sessionId, session.state != .expired else { return .expired }
    return session.failure == .rejectedByUser ? .declined : .refused
}
```

`handleIncomingPairing` must call `scheduleExpiry(for: session)` again. The old timer would otherwise wake at the old time, find the session still open, and loop without pause.

`TrustedDeviceStore` accepts a known id with an unchanged key, and updates its name, model and OS (decision 5).

### Step 4. Mac: replace the echo

**Done on 2026-12-22**. It paired with the Kotlin prototype over TCP. Two things differ from the first version of this plan:

- The session records both approvals (`approvePairing` and `confirmFromPhone`), and `completePairing` needs both. `waitForApproval` is gone: the exchange follows `currentSession` instead.
- `pairAccept` is never sent for an expired session, and the connection ends as soon as the session does.

`Features/Pairing/PairingExchange.swift`:

```swift
struct PairingExchange {
    let service: PairingService
    let identity: OrbynxNoise.DeviceIdentity
    /// What the phone shows and stores about this Mac.
    let thisMac: DeviceDescription
    /// How long the phone may take for each handshake message and its request.
    var replyTimeout: Duration = .seconds(10)

    /// Longer than any session lasts: the session's own expiry ends the wait.
    private static let decisionTimeout: Duration = .seconds(300)

    /// Runs the exchange, and closes `connection` when it is over.
    ///
    /// - Throws: why the phone was not linked.
    func run(on connection: TCPConnection) async throws {
        let channel = try await SecureChannel.respond(on: connection, identity: identity, timeout: replyTimeout)
        defer { channel.close() }

        // Knowing the session id proves that the phone saw the QR code.
        guard case .pairRequest(let sessionId, let device) = try await channel.receive(timeout: replyTimeout)
        else { throw SecureChannelError.unexpectedMessage }
        do {
            try accept(device, for: sessionId, from: channel)
        } catch {
            await sendReject(for: sessionId, on: channel)
            throw error
        }

        let reader = Task { await passMessagesToService(from: channel, sessionId: sessionId) }
        defer { reader.cancel() }
        try? await followSession(sessionId, on: channel)
        // Still open only if sending failed or this task was cancelled.
        service.failPairing(sessionId: sessionId, reason: .connectionLost)

        let session = service.currentSession.flatMap { $0.sessionId == sessionId ? $0 : nil }
        guard session?.state == .paired else {
            await sendReject(for: sessionId, on: channel)
            throw session?.failure ?? (session == nil ? .cancelled : PairingError.sessionExpired)
        }
    }

    /// Checks the session id, its time, that it was never used, and that the
    /// phone does not conflict with a linked one.
    private func accept(
        _ device: DeviceDescription, for sessionId: UUID, from channel: SecureChannel
    ) throws(PairingError) {
        guard let kind = LinkedDevice.Kind(rawValue: device.kind) else {
            service.failPairing(sessionId: sessionId, reason: .invalidRemoteDeviceDetails)
            throw .invalidRemoteDeviceDetails
        }
        try service.handleIncomingPairing(
            sessionId: sessionId,
            remoteDeviceId: device.id,
            remotePublicKey: channel.remotePublicKey, // proven by the handshake, never read from a message
            remoteDetails: DeviceDetails(name: device.name, model: device.model, operatingSystem: device.os, kind: kind),
            verificationCode: channel.verificationCode
        )
    }

    /// Tells the phone about this Mac, then that both users approved. Returns
    /// when the session has ended.
    private func followSession(_ sessionId: UUID, on channel: SecureChannel) async throws {
        try await channel.send(.pairDetails(thisMac))
        var accepted = false
        for await session in Observations({ service.currentSession }) {
            guard let session, session.sessionId == sessionId, !session.state.isCompleted else { return }
            if session.isApprovedByBoth, !accepted {
                accepted = true
                try await channel.send(.pairAccept)
            }
        }
    }

    /// Returns when the phone has nothing more to say. Every way out ends the
    /// session, so this Mac's user never waits for a phone that is gone.
    private func passMessagesToService(from channel: SecureChannel, sessionId: UUID) async {
        do {
            while true {
                switch try await channel.receive(timeout: Self.decisionTimeout) {
                case .pairConfirm:
                    try service.confirmFromPhone(sessionId: sessionId)
                case .pairStored:
                    try service.completePairing(sessionId: sessionId)
                    return
                case .pairReject:
                    service.failPairing(sessionId: sessionId, reason: .declinedOnPhone)
                    return
                case .pairRequest, .pairDetails, .pairAccept:
                    throw SecureChannelError.unexpectedMessage
                }
            }
        } catch {
            service.failPairing(sessionId: sessionId, reason: .connectionLost)
        }
    }

    private func sendReject(for sessionId: UUID, on channel: SecureChannel) async {
        // The phone may be gone already.
        try? await channel.send(.pairReject(service.rejectReason(for: sessionId)))
    }
}
```

`PairingListener` keeps its one-connection rule and lifecycle. It takes `handle: (TCPConnection) async throws -> Void` in place of the echo, and the test-message logging goes away. `RootView` connects the parts:

```swift
let identities = DeviceIdentityManager()
let identity = try identities.loadOrCreateIdentity()
let service = PairingService(deviceStore: store, localPublicKey: identity.publicKeyData)
let exchange = PairingExchange(service: service, identity: try identities.noiseIdentity(), thisMac: .thisMac())
pairingListener = PairingListener(handle: exchange.run)
```

`DeviceDescription.thisMac()` uses a random id kept in user defaults, the computer name, `hw.model` and the macOS version.

`LinkDeviceView` shows the phone's name, the six digits, **Codes Match** and **They Don't Match** while the session is `verifying`, and "Now confirm on your phone" while it is `approved`.

### Step 5. Android: session validator

**Done on 2026-12-23**. One check was added to this plan: the validator refuses a low-order key (`DeviceIdentity.isValidPublicKey`, the same rule as on the Mac), because the phone will save the scanned key.

Until step 8 the app still sends the old test message, which the new Mac app does not answer.

`pairing/PairingSessionValidator.kt`. It takes over the three checks at the top of `PairingService.link`:

```kotlin
/**
 * Checks a scanned pairing session before the phone connects to it.
 *
 * `exp` and the phone's clock both count seconds since 1970 in UTC, so the two
 * devices can be set to different time zones. The Mac repeats the time check
 * with its own clock, and its answer is final.
 */
class PairingSessionValidator(
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val isLocalAddress: (String) -> Boolean = LocalNetwork::isLocalAddress,
) {
    /** The session in [scannedText]. Throws a [PairingError] if it must not be used. */
    fun validate(scannedText: String): PairingPayload {
        val session = PairingPayload.decode(scannedText) ?: throw PairingError.InvalidCode()
        if (!isLocalAddress(session.host)) throw PairingError.NotLocal()
        val secondsLeft = session.expiresAtSeconds - nowMillis() / 1000
        if (secondsLeft <= 0) throw PairingError.ExpiredCode()
        if (!DeviceIdentity.isValidPublicKey(session.publicKey)) throw PairingError.InvalidCode()
        return session
    }
}
```

`PairingPayload` changes `VERSION` to `2L`.

### Step 6. Android: secure channel

**Done on 2026-12-23**. On the emulator it paired with the real Mac code. Differences from the first version of this plan:

- Every error closes the channel, also an unexpected message. So does cancelling a call, because Noise can't continue after a lost message.
- Encryption runs off the main thread.
- `CommunicationService` and `ConnectionTestScreen` stay until step 8, because `PairingService` still uses them.

`communication/SecureChannel.kt`, without its errors:

```kotlin
/**
 * What services need from a channel. JVM unit tests use a fake, because the
 * native Noise library loads only on a device.
 */
interface MessageChannel {
    /** The key the peer proved in the handshake. */
    val remotePublicKey: ByteArray

    /** Six digits, the same on both devices. */
    val verificationCode: String

    suspend fun send(message: PeerMessage)
    suspend fun receive(timeoutMillis: Long): PeerMessage

    /** Safe to call more than once, from any thread. */
    fun close()
}

/**
 * An authenticated, encrypted connection to one Mac: a [NoiseSession] on a
 * [TCPConnection].
 *
 * - The handshake proves which key the peer holds. It does not make that key
 *   trusted.
 * - One coroutine sends and one receives at a time. Noise numbers its
 *   messages, so they must leave in the order they were encrypted.
 * - Any error closes the channel, and so does cancelling a call: a message
 *   that was encrypted but not sent leaves a gap that Noise can't cross.
 */
class SecureChannel private constructor(
    private val connection: TCPConnection,
    private val session: NoiseSession,
    override val remotePublicKey: ByteArray,
    override val verificationCode: String,
) : MessageChannel {
    override suspend fun send(message: PeerMessage) = closingOnError(connection, SecureChannelError::SessionFailed) {
        connection.send(session.encrypt(message.encode()))
    }

    override suspend fun receive(timeoutMillis: Long): PeerMessage =
        closingOnError(connection, SecureChannelError::SessionFailed) {
            PeerMessage.decode(session.decrypt(connection.receive(timeoutMillis)))
        }

    /** The session's native memory is freed once nothing can use it any more. */
    override fun close() = connection.close()

    companion object {
        /**
         * Connects as the Noise initiator to the Mac that holds
         * [remotePublicKey]. Each step must finish within [timeoutMillis].
         */
        suspend fun initiate(
            connection: TCPConnection,
            identity: DeviceIdentity,
            remotePublicKey: ByteArray,
            timeoutMillis: Long = 10_000,
        ): SecureChannel = closingOnError(connection, SecureChannelError::HandshakeFailed) {
            connection.open(timeoutMillis)
            val config = defaultNoiseConfig()
            NoiseIdentity.fromPrivateKey(identity.privateKey, config)
                .use { Handshake.initiator(it, remotePublicKey, config) }
                .use { establish(connection, it, timeoutMillis) }
        }

        /** The three XK messages. `state()` says whose turn it is. */
        private suspend fun establish(connection: TCPConnection, handshake: Handshake, timeoutMillis: Long): SecureChannel {
            while (true) {
                when (handshake.state()) {
                    HandshakeState.READY_TO_WRITE -> connection.send(handshake.writeMessage(), timeoutMillis)
                    HandshakeState.AWAITING_MESSAGE -> handshake.readMessage(connection.receive(timeoutMillis))
                    HandshakeState.COMPLETE -> return SecureChannel(
                        connection, NoiseSession(handshake), handshake.remotePublicKey(), handshake.verificationCode(),
                    )
                    HandshakeState.FAILED -> throw SecureChannelError.HandshakeFailed()
                }
            }
        }

        /**
         * Runs [block] off the main thread. The `try` is outside
         * `withContext`, which can still throw when [block] has succeeded, if
         * the caller was cancelled meanwhile.
         */
        private suspend fun <T> closingOnError(
            connection: TCPConnection,
            wrap: (Exception) -> SecureChannelError,
            block: suspend () -> T,
        ): T = try {
            withContext(Dispatchers.Default) { block() }
        } catch (e: Exception) {
            connection.close()
            throw when (e) {
                is CancellationException, is NetworkError, is SecureChannelError -> e
                else -> wrap(e)
            }
        }
    }
}
```

`PeerMessage.kt` mirrors the Mac's messages with `kotlinx-serialization`.

### Step 7. Android: storage

**Done on 2026-12-23**. Nothing uses it until step 8. Differences from the first version of this plan:

- Trusted Macs have their own table, `trusted_macs`. The first version replaced `linked_macs` and deleted the Macs saved by the echo test. **Now the migration deletes nothing.** Step 8 deletes those old entries, as you decided.
- Linking the same Mac again keeps its pairing date, as on the Mac.
- The check and the write are one database transaction, and an existing key is never overwritten.

```kotlin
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
```

`TrustedMacDao`:

```kotlin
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
```

`DeviceStorageManager` offers `trustedMacs`, `checkCanTrust(id, publicKey)`, `trust(mac, publicKey)` and `revoke(id)`. The database moves to version 2:

```kotlin
/** Adds the trusted Macs. Those that only answered the connection test stay as they are. */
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
```

### Step 8. Android: pairing service

**Done on 2026-12-23**. The app on the emulator, with its real screens, paired with the real Mac code. On the same day you linked your real phone with the Mac app. Differences from the first version of this plan:

- The phone listens to the Mac while the user compares. A decline or an expired session shows at once, without a tap.
- An early `PairAccept` ends the pairing. It never counts as this phone's approval.
- After `PairStored` the phone waits for the Mac to hang up. If the Mac could not save the phone, the user is asked to scan a new code.
- Leaving the screen while the Mac is being saved does not leave the two sides different, and the old attempt can't change the new screen.
- `CommunicationService`, `ConnectionTestScreen` and the Macs saved by that test are gone (database version 3).

```kotlin
private suspend fun link(scannedText: String, decision: Deferred<Boolean>): TrustedMac {
    val session = withContext(Dispatchers.IO) { validator.validate(scannedText) }
    _state.value = PairingState.Connecting(session.host)
    val channel = openChannel(session)
    try {
        channel.send(PeerMessage.PairRequest(session.sessionId, withContext(Dispatchers.IO) { describeThisPhone() }))
        val mac = channel.expect<PeerMessage.PairDetails>(STEP_MILLIS).device
        if (!mac.isValid(expectedKind = "computer")) throw SecureChannelError.UnexpectedMessage()
        try {
            devices.checkCanTrust(mac.id, channel.remotePublicKey)
        } catch (e: DeviceStorageError) {
            channel.tell(PeerMessage.PairReject(RejectReason.REFUSED))
            throw e
        }
        awaitBothUsers(mac.name.trim(), channel, decision)
        return save(mac, channel)
    } finally {
        channel.close()
    }
}

/**
 * Returns once this phone's user and then the Mac approved. It listens to
 * the Mac all the time, so the user finds out at once if the Mac's user
 * declines, the session expires or the connection ends.
 */
private suspend fun awaitBothUsers(macName: String, channel: MessageChannel, decision: Deferred<Boolean>) = coroutineScope {
    val accepted = async { channel.expect<PeerMessage.PairAccept>(APPROVAL_MILLIS) }
    _state.value = PairingState.Confirm(macName, channel.verificationCode)
    val codesMatch = select {
        // First, so that an early answer never counts as this user's approval.
        accepted.onAwait { throw SecureChannelError.UnexpectedMessage() }
        decision.onAwait { it }
    }
    if (!codesMatch) {
        channel.tell(PeerMessage.PairReject(RejectReason.DECLINED))
        throw PairingError.Declined()
    }
    _state.value = PairingState.WaitingForMac(macName, channel.verificationCode)
    channel.tell(PeerMessage.PairConfirm)
    accepted.await()
}

/** Saves the Mac, tells it so, and waits for it to save this phone. */
private suspend fun save(mac: DeviceDescription, channel: MessageChannel): TrustedMac {
    // Leaving the screen must not stop it between the two.
    val saved = withContext(NonCancellable) {
        val saved = devices.trust(mac, channel.remotePublicKey)
        try {
            channel.send(PeerMessage.PairStored)
        } catch (_: NetworkError) {
            throw PairingError.NotFinished()
        }
        saved
    }
    // The Mac hangs up when it is done, and says so first if it failed.
    try {
        channel.receive(STEP_MILLIS)
    } catch (_: NetworkError.ConnectionClosed) {
        return saved
    } catch (_: NetworkError) {
        throw PairingError.NotFinished()
    }
    throw PairingError.NotFinished()
}
```

`ScanScreen` shows the digits with the same two buttons as the Mac, which call `decide(codesMatch)`. `OrbynxApplication` connects the parts:

```kotlin
val pairing by lazy {
    PairingService(PairingSessionValidator(), devices, ThisPhone(this)::describe) { session ->
        val (phone, connection) = withContext(Dispatchers.IO) {
            identity.loadOrCreate() to
                TCPConnection(session.host, session.port, LocalNetwork.socketFactory(this@OrbynxApplication, session.host))
        }
        SecureChannel.initiate(connection, phone, session.publicKey)
    }
}
```

### Step 9. Finish

**Done on 2026-12-23**.

- You linked a real phone (Android 15) with the Mac app.
- The release build was run for the first time, and crashed twice: on start, and when the scanner opened. Both came from R8's settings, not from Noise. `packageScope` is removed from `app/build.gradle.kts`, and `app/proguard-rules.pro` keeps the constructors that ML Kit needs. It now pairs with the real Mac code on the emulator.
- Both `AGENTS.md` files are up to date, and `orbynx-mac/docs/orbynx-android-AGENTS.md` is a copy of the Android guide.

## 6. Tests

| Where | What |
|---|---|
| Rust | Restored key gives the known public key. Wrong length and all zeros are refused. |
| Both, unit | QR version 2 golden vector, version 1 refused. Same golden bytes for each message. Malformed messages. |
| Validator | One second left, zero left, slow clock, four time zones, huge `exp`. |
| Mac, session | `complete` with 1 s left, 0 s left and past the end. Nothing is stored in the last two. `getPrivateKeyBytes` returns the stored key. |
| Mac, loopback | Pair. Decline on either side. Phone disappears. Wrong session id, wrong key, expired, used twice, late scan, same key again, changed key. |
| Android, fake channel | Pair. Decline. Mac says expired. Changed identity refused before asking. Messages out of order. Leaving the screen. |
| Android, on a device | Handshake with the native library. Migrations 1 to 3 and 2 to 3. |
| Real phone and Mac | The whole flow, and a phone clock set 5 minutes wrong in each direction (the clock is not tried yet). |

## 7. What I checked

This was checked before step 1, in scratch copies of the three repositories. What was tested since is in §8 of the Android `AGENTS.md`.

| Checked | Result |
|---|---|
| Rust tests, with the new constructor | Passed |
| Mac: 117 tests, including every loopback case above with the real Noise library | Passed |
| Android: 39 JVM tests, including the validator and pairing service | Passed |
| **Kotlin phone code pairing with the Swift Mac code over TCP:** same six digits, both stored the right key | Passed |
| Android debug APK builds and contains the native library | Passed |

**Not checked at that time:** a real phone or emulator, the release build, the camera, the new screens by eye, and the Room migration on a device (I compared its SQL with Room's generated schema by reading). I left out the old tests of `PairingService`, `PairingSessionManager`, `PairingSession` and `KeyAgreement` on the Mac, and of `PairingService` and `CommunicationService` on Android. They test the removed key agreement and echo. Port the cases that still apply, such as the expiry timer, during steps 3 and 8.

## 8. Known limits

- If the last message (`pairStored`) is lost, or the session expires just before it arrives, the phone lists the Mac but the Mac does not trust the phone. The phone says that linking didn't finish. Scanning a new code repairs it.
- Someone on the same network can hold the Mac's single pairing connection for about 10 seconds at a time. They can't pair.
- A linked device can't connect again yet. The channel closes after pairing, and reconnecting is the next plan.
- The Mac has no button to remove a phone. A phone whose key changed under the same id can't be linked until it has one.
