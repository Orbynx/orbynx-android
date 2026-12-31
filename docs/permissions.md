# Permissions

Orbynx can give your Mac a lot of your phone, so you decide about each part. This guide explains what
Orbynx asks for, why, and how to take it back.

What you allow holds for all linked Macs, and only for Macs that you linked. Everything goes directly to
them, encrypted, also while Orbynx is closed on the phone.

## What your Mac can use

Open the settings in Orbynx, and tap a feature under **Shared with your Macs**. Orbynx explains what it's
for and opens the right page of Android's settings. The following table lists the features:

| Feature | What to allow | What your Mac can do then |
| --- | --- | --- |
| Notifications | Notification access | Read, answer, snooze, and clear notifications, and press their buttons. |
| Messages | SMS and Contacts | Read, search, and send SMS. Your mobile plan pays for what you send. |
| Calls | Phone, Call logs, and Contacts | See the history, and answer, decline, end, and make calls. |
| Files and photos | All files access | Browse the storage and the photos, and download from them. |
| Clipboard | **Orbynx Clipboard** in the accessibility settings | Paste text and links that you copied on the phone. |
| Control | **Orbynx** in the accessibility settings | Touch and type on the phone, while it shows its screen there. |
| Screen time | Usage access | See how long you used which app in the last 7 days. |
| Screen | Nothing in advance | See the screen live. Android asks you each time, and no app can skip that. |
| Battery | Nothing | See the level and whether the phone charges. |

Without Contacts, your Mac shows numbers instead of names.

To take something back, open the same entry and turn it off. It ends for your Macs, too.

### If a switch is gray

Android protects some switches for apps that didn't come from a store. It says "Restricted setting" then.
To allow them, do the following:

1. Open the page of Orbynx in Android's settings. In Orbynx, it's the last entry of the settings.
2. Open the menu in the upper corner, and choose **Allow restricted settings**.
3. Go back and turn on the switch.

The words and places differ between phones.

### If a payment app refuses to work

Some payment and banking apps, such as those for UPI, don't work while an app that isn't from a store has
accessibility access. Clipboard and Control need that access. Before you pay, do the following:

1. In the settings of Orbynx, tap **Pause for payments**. While a Mac is linked, the notification of Orbynx has
   the same button. It turns off both switches in Android's settings.
2. If a Mac shows the screen, stop mirroring.
3. Close the payment app completely, open it again, and pay.
4. In Orbynx, tap **Paused for payments**, and then **Turn On Again**. Android opens the accessibility settings,
   where you turn on **Orbynx** and **Orbynx Clipboard**. No app can do that for you.

Everything else goes on during the pause. Each payment app has its own rules, so one can still refuse, for
example because of **Display over other apps** or the developer options.

## What the app itself needs

| Permission | Why |
| --- | --- |
| Camera | To scan the QR code. Codes are read on the phone. |
| Local network, since Android 17 | To reach your Mac. |
| Notifications | To show which Mac is connected, who sees the screen, and how far a transfer is. Optional. |
| Display over other apps | For the panel at the edge, where you drop files for your Mac. Optional. |
| Unrestricted battery use | So that the phone doesn't pause Orbynx while the screen is off. Optional. |

## How the sensitive ones are limited

- **Accessibility:** there are two separate switches. The one for control can send touches and typed text,
  but Orbynx doesn't ask Android for the content of your screen. The one for the clipboard is told what you
  tap, so that it notices a copy, but not what you type. Neither keeps what it's told.
- **Clipboard:** Orbynx leaves out what an app marked as sensitive, such as many password managers do. An
  app that doesn't mark its passwords can't be recognized. Android may say that Orbynx pasted from the
  clipboard.
- **Screen:** the notification of Orbynx says which Mac sees the screen, and has a button to stop it.
- **Stay unlocked while charging:** this setting is off by default. With it, anyone who can reach the phone
  can use it, so turn it on only in a safe place.
- **Messages:** Orbynx never deletes a text, and never sends one again by itself.

## Mute calls and choose the microphone

Android has no switch for this. To allow it, connect the phone with USB debugging turned on, and run the
following command in `orbynx-mac`:

```bash
scripts/install.sh --call-audio
```

To take it back, run the following command:

```bash
adb shell appops set com.orbynx.orbynx_android MANAGE_ONGOING_CALLS default
```

Some phones refuse it. On phones with ColorOS, **Disable permission monitoring** in the developer options may
be needed first. Everything else about calls works without it.
