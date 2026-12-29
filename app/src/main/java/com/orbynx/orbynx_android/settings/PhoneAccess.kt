package com.orbynx.orbynx_android.settings

import androidx.annotation.DrawableRes
import com.orbynx.orbynx_android.R

/** What this phone's user has allowed in the system's settings. */
data class PhoneAccess(
    val control: Boolean = false,
    val clipboard: Boolean = false,
    val screenTime: Boolean = false,
    val files: Boolean = false,
    val notifications: Boolean = false,
    val texts: Boolean = false,
    /** For the names of those who write and call. */
    val contacts: Boolean = false,
    val calls: Boolean = false,
    /** Muting calls and choosing their microphone. Only a setup over adb allows it. */
    val callAudio: Boolean = false,
    /** Showing notifications of its own. */
    val ownNotifications: Boolean = false,
    /** Drawing over other apps, for the panel. */
    val overlay: Boolean = false,
    /** The battery optimization leaves Orbynx alone. */
    val runsWithScreenOff: Boolean = false,
)

/** Something that linked Macs get only while this phone's user allows it. */
enum class SharedFeature(
    @param:DrawableRes val icon: Int,
    val title: String,
    /** What Macs get. */
    val summary: String,
    /** Android can block the switch for an app that came from a file. */
    val canBeRestricted: Boolean,
) {
    Notifications(R.drawable.ic_bell, "Notifications", "Read, answer and clear them", true),
    Messages(R.drawable.ic_message, "Messages", "Read, search and send SMS", true),
    Calls(R.drawable.ic_call, "Calls", "Answer, decline and make them", true),
    Files(R.drawable.ic_folder, "Files and photos", "Browse and download them", false),
    Clipboard(R.drawable.ic_clipboard, "Clipboard", "Text and links that you copy", true),
    Control(R.drawable.ic_control, "Control", "Touch and type on this screen", true),
    ScreenTime(R.drawable.ic_clock, "Screen time", "The last 7 days, by app", false);

    fun isOn(access: PhoneAccess): Boolean = when (this) {
        Notifications -> access.notifications
        Messages -> access.texts && access.contacts
        Calls -> access.calls
        Files -> access.files
        Clipboard -> access.clipboard
        Control -> access.control
        ScreenTime -> access.screenTime
    }

    /** What the user should know, and what to do in the system's settings. */
    fun explanation(access: PhoneAccess): String = when (this) {
        Notifications -> "Your Macs show this phone's notifications, with their text and buttons, so that you can answer and clear them there.\n\n" +
            "Turn on Notification access for Orbynx."
        Messages ->
            if (access.texts && !access.contacts) "Your Macs see numbers without names. Allow Contacts to see who wrote, and to pick someone to write to."
            else "Read, search and send this phone's SMS on your Macs. Your mobile plan pays for what you send.\n\nAllow SMS and Contacts for Orbynx."
        Calls -> "Handle this phone's calls on your Macs. You still talk through this phone or its headset.\n\nAllow Phone, Call logs and Contacts for Orbynx."
        Files -> "Browse this phone's files and photos on your Macs, and download them. Only what you open or download there leaves this phone.\n\n" +
            "Turn on All files access for Orbynx."
        Clipboard -> "Paste on your Macs what you copy here. Android may say that Orbynx pasted from your clipboard: that is this. " +
            "Passwords that an app marks as sensitive are left out.\n\nIn the accessibility settings, turn on Orbynx Clipboard under Downloaded apps."
        Control -> "Use this phone from your Macs while they show its screen, and only then.\n\n" +
            "In the accessibility settings, turn on Orbynx under Downloaded apps."
        ScreenTime -> "Your Macs show how long you used which app in the last 7 days.\n\nTurn on Usage access for Orbynx."
    }

    fun buttonTitle(access: PhoneAccess): String = when {
        isOn(access) -> "Change in Settings"
        this == Messages && access.texts -> "Allow Contacts"
        else -> "Allow $title"
    }
}
