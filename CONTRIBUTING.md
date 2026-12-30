# Contribute to Orbynx for Android

Thanks for your interest in Orbynx. This guide explains how to set up the project, test a change, and
propose it.

## Set up

Follow [Build and install](README.md#build-and-install) in the README. Keep `orbynx-shared`,
`orbynx-mac`, and `orbynx-android` in the same folder.

If Gradle can't find `uniffi.orbynx_noise` or `com.orbynx.protocol`, the shared packages are missing or
out of date. Run `cargo android` and `cargo proto` in `orbynx-shared` again.

If the terminal can't find Java, use the one in Android Studio:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
```

## Test your change

Run the unit tests before you propose a change. They need no device:

```bash
./gradlew :app:testDebugUnitTest
```

The tests for the Keystore, the database, Noise, and the foreground service need a device or an emulator:

```bash
./gradlew :app:connectedDebugAndroidTest
```

> [!CAUTION]
> Use an emulator for these, not the phone that you use every day. They install and remove the app, which
> can delete its key and its linked Macs.

With more than one device connected, set `ANDROID_SERIAL` to pick one. `adb devices` lists them.

After you add or update a library, run a release build as well. R8 can remove code that a library needs,
which shows only then. [AGENTS.md](AGENTS.md) explains in section 7 how to sign one for testing.

### Link an emulator

An emulator has no camera for the QR code, but a debug build takes the text of a code from `adb`:

```bash
adb shell "am start -n com.orbynx.orbynx_android/.app.MainActivity --es code '<orbynx://pair?...>'"
```

From an emulator, your computer has the address `10.0.2.2`.

## Make a change

- Read the part of [AGENTS.md](AGENTS.md) about the code first. Section 8 lists the rules that it relies on
  and that the compiler can't check.
- Keep code for the protocol free of Android classes, so that fast unit tests can run it.
- Keep network, encryption, and disk work off the main thread.
- Add tests for every change to parsing, encryption, framing, or trust.
- Ask before you add a dependency or change anything about encryption.
- Never log keys, messages, names, numbers, or paths.
- A change to the database needs a migration, a device test for it, and the new file in `app/schemas`.
- Record in section 8 of `AGENTS.md` what you changed, and what was tested.

### Change what the devices say to each other

The formats in section 4 of `AGENTS.md` are a contract with the Mac app, so they need a change in all three
repositories. Follow
[Test the messages](https://github.com/Orbynx/orbynx-shared#test-the-messages) in `orbynx-shared`.

## Propose it

1. Create a branch.
2. Write commit messages like the existing ones, such as `feat(sending): send files from the Share sheet`.
3. Open a pull request that says what changed, why, and how you tested it. Name the phone and its Android
   version, and say plainly what you didn't test.

Report security problems as [the security policy](SECURITY.md) describes, not in a public issue.

By contributing, you agree that your work is available under the [MIT License](LICENSE).
