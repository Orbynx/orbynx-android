<p align="center">
  <img src="docs/images/banner.webp" alt="Orbynx for Android: your phone and your Mac, linked directly" width="100%">
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-9A7842?style=flat-square" alt="License: MIT"></a>
  <img src="https://img.shields.io/badge/Android-13%2B-1A1C22?style=flat-square&logo=android&logoColor=white" alt="Android 13 or later">
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-1A1C22?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin and Jetpack Compose">
  <img src="https://img.shields.io/badge/encryption-Noise%20XK-C2A06E?style=flat-square" alt="Encrypted with Noise XK">
  <img src="https://img.shields.io/badge/cloud-none-3B3E47?style=flat-square" alt="No cloud">
</p>

<p align="center">
  <a href="https://github.com/Orbynx/orbynx-mac">Mac app</a> ·
  <b>Android app</b> ·
  <a href="https://github.com/Orbynx/orbynx-shared">Shared protocol</a>
</p>

Orbynx links your Android phone with your Mac. You scan a QR code once. After that, the two find each
other on your local network and talk directly, through an encrypted connection. There is no account
and no server in between.

It also brings an AirDrop-like way to send files between them, from Android to Mac and from Mac to Android.

This repository has the Android app. You also need the
[Mac app](https://github.com/Orbynx/orbynx-mac) on your computer.

<p align="center">
  <img src="docs/images/hero.webp" alt="A phone with Orbynx next to a MacBook that shows the phone's screen live" width="92%">
</p>

## Watch the video

<p align="center">
  <a href="docs/video/orbynx.mp4"><img src="docs/images/video.webp" alt="Play the video: Orbynx, one private link between your Android phone and your Mac" width="92%"></a>
</p>

It takes a bit more than two minutes, with sound, and shows how to link the devices and what you can do afterwards.
The screens, people, and files in it are made up.

## Send files, like AirDrop

Send files between your Android phone and your Mac, in both directions.

<p align="center">
  <img src="docs/images/send-both-ways.webp" alt="The send box on the Mac and the send sheet on the phone, with arrows in both directions" width="100%">
</p>

| Direction | How to send | Where the files arrive |
| --- | --- | --- |
| **Android to Mac** | Drag them to the panel at the edge of the screen, or use Android's Share sheet. Pick a Mac, and tap **Send**. | `~/orbynx/downloads` on the Mac, or the folder that you chose |
| **Mac to Android** | Drop them on the Orbynx icon in the menu bar, or use the Share menu of another app. Pick a phone, and click **Send**. | `Download/Orbynx` on the phone |

Both directions work the same way:

- Only devices that you linked can send. Files are saved without a question, and a notification shows them.
- Files go directly from one device to the other, encrypted, without a cloud and without a copy in between.
- If the connection drops, sending goes on where it stopped once the devices see each other again.
- Several files and whole folders can go at once from the Mac, and several files from the phone.

Orbynx uses its own connection for this, so it can't send to devices that have only Apple's AirDrop.

To use the panel, turn on **Panel at the edge** in the settings of Orbynx. If you want to accept files first,
turn on **Ask before receiving** there.

## Screenshots

The people, devices, and files in these pictures are made up.

<table>
  <tr>
    <td align="center" width="33%"><img src="docs/images/home.webp" alt="The linked Mac on the first page" width="250"><br><b>Your Mac</b></td>
    <td align="center" width="33%"><img src="docs/images/mac-dashboard.webp" alt="Battery, storage, memory, and processor of the Mac" width="250"><br><b>How it's doing</b></td>
    <td align="center" width="33%"><img src="docs/images/files.webp" alt="A shared folder of the Mac with three selected files" width="250"><br><b>Files of the Mac</b></td>
  </tr>
</table>

<table>
  <tr>
    <td align="center" width="33%"><img src="docs/images/send.webp" alt="The send sheet with two files for the Mac" width="250"><br><b>Send to your Mac</b></td>
    <td align="center" width="33%"><img src="docs/images/downloads.webp" alt="Downloads from the Mac" width="250"><br><b>Downloads</b></td>
    <td align="center" width="33%"><img src="docs/images/settings.webp" alt="What the phone shares with Macs" width="250"><br><b>What you share</b></td>
  </tr>
</table>

## What you can do

On the phone, you can do the following:

- **See your Mac:** its battery, storage, memory, and processor, live while the page is open.
- **Get files from your Mac:** browse the folders that you shared there, and download from them.
- **Send and receive files:** in both directions, [like AirDrop](#send-files-like-airdrop).

On your Mac, you can use what you allowed on the phone:

| Feature | What your Mac gets |
| --- | --- |
| **Screen** | A live picture of the phone. Android asks you each time. |
| **Control** | Touch, keys, and typing, only while your Mac shows the screen. |
| **Notifications** | Read, answer, snooze, and clear them. |
| **Messages** | Read, search, and send SMS. |
| **Calls** | The history and contacts, and answering, declining, ending, and making calls. |
| **Files and photos** | Browse and download them. |
| **Clipboard** | Text and links that you copy on the phone. |
| **Screen time** | The last 7 days, by app. |
| **Battery** | Level and charging. |

Everything but the battery is off until you allow it. The [permissions guide](docs/permissions.md)
explains what each one needs and how to take it back.

## Get started

To install only the Android app, download the APK from the
[latest release](https://github.com/Orbynx/orbynx-android/releases/latest), and open it on your phone. The
following steps build the app yourself.

### What you need

- A phone with Android 13 (API 33) or later. An emulator works too, but has no camera for the QR code.
- Android Studio with the Android 37 SDK and the NDK.
- Rust and the Protocol Buffers tools.
  [Install the tools](https://github.com/Orbynx/orbynx-shared#install-the-tools) lists the commands.
- A Mac with the [Mac app](https://github.com/Orbynx/orbynx-mac), on the same local network. For now, you
  [build the Mac app from source](https://github.com/Orbynx/orbynx-mac#get-started). A ready-made DMG is
  planned for later.

### Build and install

1. Clone the repositories into the same folder. The app finds the shared packages by their relative
   path.

   ```bash
   git clone https://github.com/Orbynx/orbynx-shared.git
   git clone https://github.com/Orbynx/orbynx-android.git
   ```

2. Generate the shared packages. Git ignores them, so do this again whenever `orbynx-shared` changes.

   ```bash
   cd orbynx-shared
   cargo android
   cargo proto
   ```

3. Connect the phone with USB debugging turned on, and install the app:

   ```bash
   cd ../orbynx-android
   ./gradlew :app:installDebug
   ```

   If Gradle can't find Java, use the one in Android Studio:

   ```bash
   export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
   ```

You can also open the folder in Android Studio. To build and install both apps at once, use
`scripts/install.sh` in `orbynx-mac`.

### Link your Mac

1. On the Mac, click **Link New Device**. A QR code appears, which is valid for two minutes.
2. On the phone, tap **Link to Mac**, and point the camera at the code.
3. Compare the six digits on both screens. If they are the same, choose **Codes Match** on both.
4. Open the settings in Orbynx, and allow what you want to use on your Mac.

From then on, the Mac connects by itself whenever both are on the same network, also while the app is
closed. A notification on the phone says which Mac is connected.

> [!TIP]
> Some phones pause apps soon after the screen turns off, which ends the connection. If yours does,
> open **With the screen off** in the settings of Orbynx, which shows how to choose **Unrestricted** for
> its battery use.

## How it works

```mermaid
flowchart LR
    subgraph phone["Android phone"]
        service["ForegroundService"] --> sessions["MacSessions"]
        sessions --> channel["SecureChannel"]
        announcer["PhoneAnnouncer"]
    end
    subgraph mac["Mac"]
        orbynx["Orbynx for Mac"]
    end
    announcer -. "announces itself with Bonjour" .-> orbynx
    orbynx == "connects, encrypted with Noise" ==> channel
```

- **Identity:** the phone has its own X25519 key pair. The private key is encrypted with a key in the
  Android Keystore and left out of backups.
- **Trust:** a Mac is stored only after both people confirmed the code. If it later shows another key,
  Orbynx refuses it.
- **Encryption:** every session uses `Noise_XK_25519_ChaChaPoly_BLAKE2s`.
- **In the background:** one foreground service keeps the connection while a Mac is linked, and stops
  after the last one was removed.

For more detail, read [the architecture](docs/architecture.md),
[the protocol](https://github.com/Orbynx/orbynx-shared/blob/main/docs/protocol.md), and
[the security policy](SECURITY.md).

## Good to know

Orbynx is under active development. These limits are known:

- Both devices must be on the same local network. Guest and campus networks often keep devices apart. A
  hotspot of the phone works as well.
- After a restart of the phone, open Orbynx once to connect again.
- Messages are SMS only, without MMS, RCS, or group chats. Photos don't include videos, and an SD card
  isn't shown.
- The sound of calls and of the screen stays on the phone.
- Muting a call and choosing its microphone from the Mac need a setup over `adb`, and some phones refuse
  it.
- The clipboard goes only from the phone to the Mac.
- Many details have been tried with one phone model only. [AGENTS.md](AGENTS.md) says what has been
  tested and what hasn't.

## Documentation

| Document | What's in it |
| --- | --- |
| [Permissions](docs/permissions.md) | What Orbynx asks for, why, and how to turn it on and off. |
| [Architecture](docs/architecture.md) | The parts of the app, how they fit together, and where to add a feature. |
| [Contributing](CONTRIBUTING.md) | How to set up, test, and propose a change. |
| [Security policy](SECURITY.md) | What Orbynx protects against, and how to report a problem. |
| [AGENTS.md](AGENTS.md) | The detailed reference: contracts with the Mac, rules for each part, and every decision. |
| [Protocol](https://github.com/Orbynx/orbynx-shared/blob/main/docs/protocol.md) | How the devices find each other, link, and talk. |

## License

Orbynx is available under the [MIT License](LICENSE).

AirDrop, Mac, and macOS are trademarks of Apple Inc., and Android is a trademark of Google LLC. Orbynx is an
independent project and isn't connected with either company.
