# Architecture of Orbynx for Android

This document gives an overview of the app for people who are new to the code. The rules for each part are
in [AGENTS.md](../AGENTS.md), and
[the protocol](https://github.com/Orbynx/orbynx-shared/blob/main/docs/protocol.md) is described in
`orbynx-shared`.

## The three repositories

| Repository | What's in it |
| --- | --- |
| `orbynx-android` | This app, in Kotlin with Jetpack Compose. |
| [`orbynx-mac`](https://github.com/Orbynx/orbynx-mac) | The app for the Mac, in Swift with SwiftUI. |
| [`orbynx-shared`](https://github.com/Orbynx/orbynx-shared) | The Noise library in Rust, and the messages as Protocol Buffers. Both apps import packages that it generates. |

## The parts

The app has one folder for each area, below `app/src/main/java/com/orbynx/orbynx_android`:

| Folder | What's in it |
| --- | --- |
| `app` | The application, which creates the services, the main activity, and its view model. |
| `background` | The foreground service, and the services that run in it. |
| `communication` | The encrypted channel, and the checks for messages. |
| `security` | The phone's key, and how it's stored. |
| `pairing` | The scanner, the QR code's format, and linking a Mac. |
| `devices` | The pages for Macs, the sessions with them, and where linked ones are stored. |
| `files`, `sending` | The phone's files, those of a Mac, and sending in both directions. |
| `photos`, `notifications`, `messages`, `calls`, `clipboard` | One feature each. |
| `mirroring`, `control` | Showing the screen, and using it from the Mac. |
| `settings` | The settings page, and what is allowed. |
| `shared` | TCP, frames, the theme, and common parts of pages. |

Unit tests are in `app/src/test`, and those that need a device in `app/src/androidTest`.

## In the background

The app must answer the Mac while no page is open. So one Android service, `ForegroundService`, runs while
a Mac is linked, and has several smaller services in it:

```mermaid
flowchart TD
    FG["ForegroundService<br/>one notification, one process"]
    FG --> Presence["PresenceService<br/>keeps the phone online"]
    FG --> Files["FileService, PhotoService,<br/>TransferService"]
    FG --> People["NotificationService, TextService,<br/>CallService"]
    FG --> Screen["MirrorService, ControlService"]
    FG --> Others["ClipboardService, ComputerService,<br/>OfferService, SendService, …"]
    Presence --> Announcer["PhoneAnnouncer<br/>Bonjour, and the open port"]
    Announcer --> Sessions["MacSessions<br/>one session for each Mac"]
    Files --> Sessions
    People --> Sessions
    Screen --> Sessions
    Others --> Sessions
    Sessions --> Channel["SecureChannel<br/>Noise and Protocol Buffers"]
    Channel --> TCP["TCPConnection<br/>frames over a socket"]
```

- `PhoneAnnouncer` announces the phone and hands each visitor to `MacSessions`. The Mac always connects to
  the phone, never the other way round.
- `MacSessions` proves who the visitor is, and then sorts its requests. Each kind has a line of its own, so
  a slow folder or a long download never holds up the heartbeat.
- Each small service answers one kind of request. It has no knowledge of the others.

## Features without Android classes

Most features have two parts: one that decides, in plain Kotlin, and one that talks to Android. For example,
`PhoneTexts` decides which texts to send and which are unread, and `SystemTexts` reads them from the system.
An interface connects the two, so the first part runs in fast unit tests with a made-up phone.

| Feature | Decides | Talks to Android |
| --- | --- | --- |
| Messages | `PhoneTexts` | `SystemTexts`, `TextSender` |
| Calls | `PhoneCalls` | `SystemCalls`, `PhoneCallService` |
| Notifications | `PhoneNotifications` | `PhoneNotificationListener`, `NotificationReader` |
| Mirroring | `PhoneMirror` | `ScreenCapture`, `MirrorConsent` |
| Control | `PhoneControl` | `PhoneControlService` |
| Clipboard | `PhoneClipboard` | `ClipboardWatchService` |
| Photos | `PhonePhotos` | `MediaStorePhotos` |
| Sending files | `FileTray` | `SharedFiles`, `EdgePanel`, `SendActivity` |

## What is stored

| What | Where |
| --- | --- |
| The phone's key | A file outside of backups, encrypted with a key in the Android Keystore |
| Linked Macs and their public keys | A Room database |
| The phone's random id, the theme, and other choices | Preferences |
| Up to where texts were read on a Mac | Preferences, without names, numbers, or texts |
| Files from a Mac | `Download/Orbynx` |

Everything else stays in memory. Backups and transfers to a new phone are turned off, so that no other phone
can take over the identity of this one.

## Add a feature

1. Add its messages in `orbynx-shared`, and update both apps.
2. Put the checks for them in `communication`.
3. Create a folder with the part that decides, and an interface for what it needs from Android.
4. Let `MacSessions` sort the new requests, in a line of their own.
5. Write a `BackgroundService`, and add it to `createServices()` in `ForegroundService`.
6. If it needs a permission, add it to `PhoneAccess` and the settings page, and describe it in
   [the permissions guide](permissions.md).
7. Add tests, and describe the feature in `AGENTS.md`.

A Mac subscribes to topics, and the phone sends nothing about a topic before that. So a new feature gets a
topic of its own, and older versions of the apps keep working together.

## Plans

These documents record how larger parts were built, and why:

- [Discovery and Noise](noise-and-discovery-plan.md)
- [Linking](noise-pairing-plan.md)
- [Work in the background](background-services-plan.md)
