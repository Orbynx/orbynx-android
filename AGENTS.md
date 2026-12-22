# Orbynx Android — Agent Guide

This repository (`orbynx-android`) is the Android app of Orbynx. Its counterpart is the macOS app, `orbynx-mac`, normally checked out next to this one (`../orbynx-mac`).

Orbynx securely links a user's own devices and lets them talk directly over the local network, with no cloud server. The first goal is one Android phone linked to one Mac. This is a foundation for later features (notifications, files, clipboard), not a file-transfer app.

## 1. Current state and next task

**Android:** step 1 is built: QR scanner, TCP connection, echo test, saved Macs, themes. So is the phone's identity key (step 2), which nothing uses yet. See §8 for what is tested and what is not.

**Mac, already built:** device identity, pairing sessions, the QR code, the TCP listener, message framing and the trusted-device store. For now its listener sends every frame straight back (echo) and does not pair anything.

Build in this order. Finish and test each step before starting the next.

1. **Connection test (done).** Scan the Mac's QR code, connect over TCP, send the frame `hello from android`, and show the reply. Done when the reply equals what was sent and the Mac's log shows the message.
2. **Device identity (built).** Generate, protect and reload the long-term X25519 key.
3. **Noise handshake.** Blocked until the open decisions in §9 are made, for both apps together.
4. **Pairing.** Device details, user approval on both sides, storing the trusted Mac.
5. **Reconnect** with the stored identity, and **revoke**.

Out of scope until all five work: file transfer, notifications, clipboard, calls, automatic discovery.

Update this section and §8 whenever a step is completed.

## 2. Rules for the agent

- Implement only the requested step. Look at the existing code first and reuse it.
- The formats in §4 are a **contract with the Mac app**. Never change one here alone. If one looks wrong, stop and ask.
- If this file and the Mac code disagree, the Mac code and its tests are the reference. Report the difference.
- Treat `../orbynx-mac` as read-only while working in this repository.
- Do not choose a cryptographic library, Noise pattern or other item in §9 on your own. Compare options, recommend one, and ask.
- Do not add a dependency without saying why it is needed and that it is maintained.
- Every change to parsing, crypto, framing or trust needs unit tests.
- Say plainly what you tested and what you did not, especially anything not run on a real phone.

## 3. Security rules

- Never write your own cryptographic primitive or handshake. Use standard algorithms from reviewed libraries.
- Never log, transmit, export or back up private keys or shared secrets.
- Everything from the network **and from a QR code** is untrusted. Validate it fully before using it.
- Being able to connect is not trust. Trust needs a completed handshake and the user's approval.
- An IP address is not an identity. The public key is.
- If a known Mac presents a different key, refuse and tell the user. Never accept it silently. To link it again, the user must revoke it first.
- Pairing sessions are single use and expire. Never retry with an old QR code: scan a new one.
- Test-message logging belongs to debug builds only, and is removed when the handshake replaces the echo.
- Compare secrets and authentication tags in constant time (`MessageDigest.isEqual`).

## 4. Contracts shared with the Mac

Put every vector below in a unit test.

### 4.1 QR payload, version 1

```
orbynx://pair?v=1&sid=<uuid>&host=<host>&port=<port>&pk=<key>&exp=<unix>
```

| Field | Rule |
|---|---|
| `v` | Decimal. Only `1` is supported; reject others. |
| `sid` | Session id: a lowercase canonical UUID, exactly 36 characters. |
| `host` | UTF-8. Every byte outside `[A-Za-z0-9-._~]` is written `%XX` in uppercase hex. |
| `port` | Decimal, 1–65535, no sign or leading zeros. |
| `pk` | The session's **temporary** X25519 public key: 32 raw bytes, base64url without padding, 43 characters. It is not the Mac's long-term identity. |
| `exp` | Expiry in whole Unix seconds. Codes last 120 seconds. |

Decoder rules:
- The text must start with exactly `orbynx://pair?`.
- Accept fields in any order. Ignore unknown fields. Reject missing or repeated ones, and any part without `=` or with an empty name.
- `host`: reject unescaped reserved characters, lowercase hex, escapes of characters that need no escaping, invalid UTF-8, an empty host, and leading or trailing whitespace.
- `pk`: reject padding, any other length, and text that does not re-encode to exactly the same string.
- Expiry is separate from decoding. Reject an expired code before connecting, with its own message. The phone's clock may be wrong, so the Mac has the final say.

Golden vector:

```
orbynx://pair?v=1&sid=6f1e2d3c-4b5a-4978-8a6b-5c4d3e2f1a0b&host=192.168.1.10&port=47000&pk=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8&exp=1798000000
```

Here `pk` is the bytes `00 01 02 … 1f`. An IPv6 host `::1` is written `%3A%3A1`.

Pitfalls: do not parse with `android.net.Uri` or `URLDecoder`; they accept input this format rejects (and `URLDecoder` turns `+` into a space). `UUID.fromString` also accepts short forms, so check the format yourself. Write a small strict parser in plain Kotlin.

### 4.2 TCP framing

The Mac listens. The phone connects with a plain TCP socket to `host` and `port` from the QR code. There is no TLS: the secure session will run on top.

```
frame = length (2 bytes, unsigned, big-endian) || payload (length bytes)
1 <= length <= 65535
```

- Golden vector: `hello` is `00 05 68 65 6c 6c 6f`.
- A zero length is invalid: close the connection. Refuse to send an empty or oversized payload.
- TCP is a stream. One `read` can return part of a frame, or several frames. Always read the exact number of bytes (`DataInputStream.readFully`).
- Write the header and payload in one `write`. Allow one writer at a time and one reader at a time.
- A connection that ended, timed out or got a bad header is finished. Open a new one.

How the Mac behaves today:
- It listens only while its Link New Device screen is open, normally on port 47000. Always use the port from the QR code.
- It accepts only devices on the same local network, one at a time. It closes any extra connection.
- It closes a connection that sends no complete frame for 30 seconds.

### 4.3 Device identity

- One long-term X25519 key pair for each app installation, created once and kept.
- The public key is exchanged as its **32 raw bytes**, never as X.509/SPKI. Java key APIs return an encoded form, so convert it.
- Fingerprint: lowercase hex SHA-256 of those 32 bytes.
- Vector: 32 zero bytes give `66687aadf862bd776c8fc18b8e9f8e20089714856ee233b3902a591d0d5f2925`.
- If the stored key cannot be read, report an error. Never replace it silently: that would change the phone's identity.

### 4.4 Pairing secret

This is what the Mac implements today. The Noise decision (§9) may replace it, so do not build on it before that is settled.

```
ikm  = X25519(phone long-term private key, pk from the QR code)
salt = the 16 raw bytes of sid, in the order they are written
info = UTF-8 "orbynx/pairing/v1"
out  = HKDF-SHA256(ikm, salt, info), 32 bytes
```

- The phone sends its **long-term** identity key, not a temporary one. The Mac stores that key when the user approves.
- Reject a key that is not 32 bytes, one equal to our own, and an all-zero X25519 result.

Vector (test keys only):

```
private key A  = 32 bytes of 0x11
private key B  = 32 bytes of 0x22
salt           = 00112233445566778899aabbccddeeff
info           = "orbynx/pairing/v1"
out            = 861c2487289cd5ee6c34325b85e4e47f802bdbaa832f06e59de95db2d274042e
```

The result is the same with A's private and B's public key, or B's private and A's public key.

### 4.5 What the phone reports about itself

The Mac rejects the pairing if any of these is invalid:

| Field | Rule |
|---|---|
| Device id | 1–128 ASCII characters from `[A-Za-z0-9-_.]`. Use a random UUID created once per installation, never a hardware id. |
| Name | e.g. `Pixel 9 Pro`. 1–100 characters after trimming, no control characters. |
| Model | e.g. `Google Pixel 9 Pro`. Same rule. |
| Operating system | e.g. `Android 16`. Same rule. |
| Kind | Exactly `phone` or `tablet`. |

How these are encoded inside a frame is **not defined yet**. Do not invent a format: see §9.

## 5. Project facts

- Package and namespace: `com.orbynx.orbynx_android`. One module, `:app`.
- `minSdk` 33, `compileSdk` and `targetSdk` 37, Java 11 bytecode.
- Android Gradle Plugin 9.5.3, Gradle 9.6.0. Versions live in `gradle/libs.versions.toml`.
- AGP 9 compiles Kotlin itself, so do not add the `org.jetbrains.kotlin.android` plugin.
- Compose, coroutines, Room (with KSP), CameraX and ML Kit barcode scanning.
- The Kotlin version is set in the root `build.gradle.kts` and must match the Compose compiler plugin.
- Compose BOM 2026.11 and later needs the Android 37.1 platform. The project uses 37.0, so it stays on 2026.09.00 until `compileSdk` is raised.

Permissions and backup:
- `CAMERA` and, on API 37 and later, `ACCESS_LOCAL_NETWORK` are requested when the scanner opens. Android 17 blocks local network access without the second one ([official guide](https://developer.android.com/privacy-and-security/local-network-permission)). Do not request it on older versions.
- Backup and device transfer are off for everything, so a restored phone cannot copy another's identity.

## 6. Code layout and conventions

One folder for each area, with no nesting below it:

```
app/src/main/java/com/orbynx/orbynx_android/
  app/            OrbynxApplication (creates the services), MainActivity, MainViewModel, splash, themes screen
  security/       DeviceIdentity, DeviceIdentityManager, KeystoreStorage
  pairing/        PairingPayload, PairingService, ScanScreen, CameraScanner
  devices/        LinkedMac, DeviceDatabase, DeviceStorageManager, DevicesScreen
  communication/  CommunicationService, ConnectionTestScreen
  shared/         TCPConnection, MessageFrame, NetworkError, LocalNetwork, theme, common UI
app/src/test/          unit tests, same folders
app/src/androidTest/   tests that need a device (Keystore, X25519, Room)
```

- Kotlin only. Keep protocol code (payload, framing, key derivation) free of Android classes, so it runs in fast JVM unit tests.
- Use `java.util.Base64`. `android.util.Base64` does not work in plain JVM tests.
- No network, crypto or disk work on the main thread. Use coroutines with `Dispatchers.IO`.
- Blocking socket calls ignore coroutine cancellation. Close the socket when the coroutine is cancelled.
- Set a connect timeout (10 s) and a read timeout. `soTimeout` applies to each read, not the whole frame, so enforce a deadline for the whole frame as well.
- Close the connection when the screen that owns it goes away.
- Use one sealed error type per layer, each with a message a user can understand. Do not swallow exceptions, and always rethrow `CancellationException`.
- Screens show state from a `ViewModel`. They never touch sockets or keys.

## 7. Build and test

```bash
./gradlew :app:testDebugUnitTest
```

```bash
./gradlew :app:installDebug
```

```bash
./gradlew :app:connectedDebugAndroidTest
```

Without a camera (emulator), a debug build takes the text of a QR code from adb. It is checked like a scanned one. `10.0.2.2` is the computer that runs the emulator:

```bash
adb shell "am start -n com.orbynx.orbynx_android/.app.MainActivity --es code '<orbynx://pair?...>'"
```

Manual test with the Mac:
1. In `orbynx-mac`, run `scripts/run.sh`. It starts the app and follows its log.
2. Put the phone on the same Wi-Fi as the Mac. Guest and campus networks often block devices from reaching each other; a phone hotspot is a good fallback.
3. Click Link New Device on the Mac and scan the code within two minutes.
4. The Mac's log should show `Device connected from …` and `Test message (18 bytes): "hello from android"`.

Unit tests for step 1 must cover:
- The golden QR vector, and a rejected case for every decoder rule in §4.1.
- The golden frame, maximum size, empty and oversized payloads.
- Reading a frame that arrives one byte at a time, two frames in one read, and a connection that closes in the middle of a frame.
- A full exchange with a local `ServerSocket` that echoes frames.

## 8. Implementation log

Record what exists and which decisions were made (date, decision, reason). Keep it current: later sessions rely on it.

**Services**
- `PairingService`: `connect(scannedText)`, `cancel()` and `state`. It decodes the code, checks expiry and that the address is a private IPv4 one, connects, checks the echo and saves the Mac. The phone never creates sessions, so there is nothing for that here.
- `CommunicationService`: owns the only connection. `connect`, `exchange` (send one message, get the next one back), `disconnect`, `state`. The Noise session belongs here. Any failed exchange ends the connection, because a late reply would be taken for the next answer.
- `TCPConnection`: frames over a socket. Cancelling or timing out closes it. Reads are not buffered, so nothing can be read after a close.
- `DeviceStorageManager`: the only code that uses the database. A Mac that passed the echo test is stored as `CONNECTED`, which is **not** trust. Nothing sets `TRUSTED` yet. Saving by address never changes a trusted record.
- `KeystoreStorage`: secrets in `noBackupFilesDir`, encrypted with a Keystore AES key. It never overwrites a secret.

**Tested:** unit tests (payload, framing, TCP, services) and device tests (Keystore, X25519, Room) on an Android 17 emulator. The app was run there against a local echo server.
**Confirmed by the user on 2026-12-22:** scanning the Mac app's code and exchanging the test message, on a real phone (CPH2603, Android 15).
**Not tested yet:** a real phone with Android 17 (local network permission), and running the release build.

**Decisions**
- **2026-12-22: JCA for cryptography, not Tink.** Tink marks its `X25519` class as alpha and not for production. JCA has X25519 from API 33, so `minSdk` is 33.
- **2026-12-22: The identity key is encrypted by a Keystore key, not created inside Keystore.** Noise libraries usually need the raw private key. The file holds the 32-byte public key followed by the 32-byte private key.
- **2026-12-22: Room for saved Macs.** Columns for the Mac's public key and fingerprint will be added, with a migration, when the handshake can fill them.
- **2026-12-22: Jetpack Compose for the UI, light only, with the Mac's four palettes and ids.**
- **2026-12-22: CameraX with the bundled ML Kit model.** Codes are read on the phone and the scanner screen can follow the theme.
- **2026-12-22: Only private or link-local IPv4 addresses are accepted from a QR code**, so a code cannot send the phone to an internet server. The Mac only offers IPv4 today.

## 9. Open decisions

Ask before settling any of these. They affect both apps.

- **Noise configuration.** Noise is the preferred protocol, but the pattern, cipher and hash are not chosen. A candidate is `Noise_XK_25519_ChaChaPoly_SHA256`, where the phone learns the Mac's long-term key from the QR code. The QR code does not carry that key today, so this would need payload version 2.
- **Message format** inside frames for the device id, identity key and device details.
- **How the user confirms** they are linking the right device, for example by comparing a short code on both screens.
