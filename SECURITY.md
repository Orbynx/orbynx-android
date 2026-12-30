# Security policy

Orbynx gives a computer access to a phone, so security problems matter a lot. This document explains
how to report one, and what Orbynx does and doesn't protect against.

## Report a problem

Please don't open a public issue. Use
[a private report](https://github.com/Orbynx/orbynx-android/security/advisories/new) instead, and include
the following:

- What an attacker can do, and what they need for it.
- The steps to reproduce it.
- The versions of both apps, macOS, and Android, and the model of the phone.

Leave out real messages, phone numbers, and keys. If the problem is in the protocol and affects both
apps, one report is enough.

Orbynx has no older releases that get fixes. Only the current state of `main` does.

## How Orbynx protects you

- **Each device has its own key.** It's an X25519 key pair, made on the phone. The private key is encrypted
  with a key in the Android Keystore. It's never sent, logged, or part of a backup.
- **Linking needs both people.** The QR code works once, for two minutes. Both people confirm the same
  six digits, which shows if someone else is in between.
- **A QR code can't send the phone anywhere.** Orbynx accepts only addresses of a local network from it.
- **The key is the identity.** Names and addresses are never trusted. A linked Mac that shows another key is
  refused, until you remove it and link it again.
- **Everything is encrypted.** Each session is a new `Noise_XK_25519_ChaChaPoly_BLAKE2s` handshake.
  Changed or repeated messages end the session.
- **What a Mac sends is checked.** The names of its files are made safe, no file replaces another one, and
  no request can reach the app's own files, where the key is.
- **You decide what Macs get.** Everything but the battery is off until you allow it. The
  [permissions guide](docs/permissions.md) has the details.
- **You see who watches.** Android asks each time before a Mac sees the screen, and a notification names
  that Mac. It can control the phone only during that time.

## What it doesn't protect against

- A linked Mac is trusted. Anyone who can use it can also use what you allowed on the phone. Files that it
  sends are saved without a question, unless you turn on **Ask before receiving**.
- Malware on one of the devices can see what Orbynx sees there.
- Others on the same network can notice that a phone runs Orbynx, and recognize it again later: its
  announcement has a part of its public key's fingerprint. They can't read anything or link without you.
- With **Stay unlocked while charging**, anyone who can reach the phone can use it.

Orbynx uses reviewed libraries for encryption, but no one has audited the app as a whole.

## If you lose a device

On the other device, open the lost one in Orbynx and remove it. It can't connect any more after that.
