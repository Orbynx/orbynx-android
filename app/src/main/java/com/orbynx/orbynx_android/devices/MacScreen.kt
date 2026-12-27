package com.orbynx.orbynx_android.devices

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.shared.IconTile
import com.orbynx.orbynx_android.shared.PrimaryButton
import com.orbynx.orbynx_android.shared.RoundIconButton
import com.orbynx.orbynx_android.shared.SecondaryButton
import com.orbynx.orbynx_android.shared.Theme
import com.orbynx.orbynx_android.shared.card

/** The page of one linked Mac: what it is, what it gets from this phone, and the identity it is recognized by. Opened from its card. */
@Composable
fun MacScreen(
    mac: TrustedMac,
    isConnected: Boolean,
    /** Whether the user allowed it in the system settings. */
    sharesScreenTime: Boolean,
    /** The same for the files. */
    sharesFiles: Boolean,
    /** The same for the notifications. */
    sharesNotifications: Boolean,
    /** Whether the user allowed to read and send texts. */
    sharesTexts: Boolean,
    /** The same for the contacts, for the names. */
    sharesContacts: Boolean,
    /** Whether the user allowed to list, make and handle calls. */
    sharesCalls: Boolean,
    /** Whether the system lets Orbynx mute calls and choose their microphone. */
    managesCallAudio: Boolean,
    /** Whether the user allowed to share what is copied. */
    sharesClipboard: Boolean,
    /** Whether the user allowed Macs to control this phone. */
    allowsControl: Boolean,
    /** Whether the user wants this phone to stay unlocked while it charges. */
    staysUnlocked: Boolean,
    /** Whether the user exempted Orbynx from the battery optimization. */
    runsWithScreenOff: Boolean,
    onAllowScreenTime: () -> Unit,
    onAllowFiles: () -> Unit,
    onAllowNotifications: () -> Unit,
    onAllowTexts: () -> Unit,
    onAllowCalls: () -> Unit,
    onAllowClipboard: () -> Unit,
    onAllowControl: () -> Unit,
    onStayUnlocked: (Boolean) -> Unit,
    onOpenBattery: () -> Unit,
    onClose: () -> Unit,
) {
    val linked = DateUtils.formatDateTime(
        LocalContext.current,
        mac.pairedAt,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
    )
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        RoundIconButton(R.drawable.ic_back, "Back", onClose)
        Row(
            Modifier.padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconTile(R.drawable.ic_laptop, size = 64.dp)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(mac.name, style = Theme.headline, color = Theme.palette.ink)
                MacStatus(isConnected)
            }
        }
        InfoCard("Device") {
            InfoRow("Name", mac.name)
            InfoRow("Model", mac.model)
            InfoRow("System", mac.operatingSystem)
            InfoRow("Linked", linked)
        }
        InfoCard("Shared with your Macs") {
            Text(
                "Sent encrypted, directly to your linked Macs, also when Orbynx is closed on this phone.",
                style = Theme.caption,
                color = Theme.tertiaryInk,
            )
            InfoRow("Battery", "Level and charging")
            InfoRow("Screen", "Live, only after you allow it here, each time")
            SharedWithAccess(
                "Control", allowsControl, "Touch, typing and buttons, only while a Mac shows this screen",
                "To use this phone from your Macs while they show its screen, turn on Orbynx in the accessibility settings, under Downloaded apps. " +
                    "If the switch is blocked, open Orbynx's app info, tap the menu at the top and choose Allow restricted settings.",
                "Allow Control", onAllowControl,
            )
            SharedWithAccess(
                "Clipboard", sharesClipboard, "Text and links that you copy, to paste them on your Macs",
                "To paste on your Macs what you copy here, turn on Orbynx Clipboard in the accessibility settings, under Downloaded apps. " +
                    "Android may say that Orbynx pasted from your clipboard: that is this. Passwords that an app marks as sensitive are left out. " +
                    "If the switch is blocked, open Orbynx's app info, tap the menu at the top and choose Allow restricted settings.",
                "Allow Clipboard", onAllowClipboard,
            )
            SharedWithAccess(
                "Screen time", sharesScreenTime, "The last 7 days, by app",
                "To share it, turn on Usage access for Orbynx in the system settings.", "Allow Screen Time", onAllowScreenTime,
            )
            SharedWithAccess(
                "Files and photos", sharesFiles, "What you open or download on your Macs",
                "To see this phone's files and photos on your Macs, turn on All files access for Orbynx in the system settings.",
                "Allow Files", onAllowFiles,
            )
            SharedWithAccess(
                "Notifications", sharesNotifications, "Their text and buttons, to reply and clear them",
                "To see and answer this phone's notifications on your Macs, turn on Notification access for Orbynx. " +
                    "If the switch is blocked, open Orbynx's app info, tap the menu at the top and choose Allow restricted settings.",
                "Allow Notifications", onAllowNotifications,
            )
            SharedWithAccess(
                "Messages", sharesTexts && sharesContacts, "SMS and contacts, to read, search and send",
                when {
                    sharesTexts -> "Your Macs see numbers without names. Allow Contacts to see who wrote, and to pick someone to write to."
                    else -> "To read and send this phone's SMS on your Macs, allow SMS and Contacts for Orbynx. Your mobile plan pays for what you send. " +
                        "If Android blocks it, open Orbynx's app info, tap the menu at the top and choose Allow restricted settings."
                },
                if (sharesTexts) "Allow Contacts" else "Allow Messages", onAllowTexts,
            )
            SharedWithAccess(
                "Calls", sharesCalls, "Who calls, the history and contacts, to answer, decline and call",
                "To handle this phone's calls on your Macs, allow Phone, Call logs and Contacts for Orbynx. You still talk through this phone " +
                    "or its headset. If Android blocks it, open Orbynx's app info, tap the menu at the top and choose Allow restricted settings.",
                "Allow Calls", onAllowCalls,
            )
            if (sharesCalls) {
                InfoRow("Call audio", if (managesCallAudio) "Mute, and choose the microphone or headset" else "Not allowed yet")
                if (!managesCallAudio) {
                    Text(
                        "Android has no switch for it. Your Mac can allow it once: connect this phone for debugging, " +
                            "and run scripts/install.sh --call-audio there.",
                        style = Theme.caption,
                        color = Theme.tertiaryInk,
                    )
                }
            }
        }
        InfoCard("While charging") {
            val isOn = staysUnlocked && allowsControl
            InfoRow("Lock", if (isOn) "Stays unlocked" else "Locks as usual")
            Text(
                "Mirroring ends when this phone locks, and it can't be unlocked from a Mac. Orbynx can keep its screen on while it charges. " +
                    "The screen gets dark after 30 seconds without a touch, but not on your Mac.",
                style = Theme.caption,
                color = Theme.tertiaryInk,
            )
            Text(
                if (allowsControl) "Anyone who can reach this phone can use it then. Turn this on only in a safe place." else "Allow Control first.",
                style = Theme.caption,
                color = Theme.secondaryInk,
            )
            if (isOn) {
                SecondaryButton("Lock as Usual", { onStayUnlocked(false) }, Modifier.fillMaxWidth())
            } else if (allowsControl) {
                PrimaryButton("Keep Unlocked", { onStayUnlocked(true) }, Modifier.fillMaxWidth())
            }
        }
        InfoCard("With the screen off") {
            InfoRow("Connection", if (runsWithScreenOff) "Stays on" else "May stop")
            if (runsWithScreenOff) {
                SecondaryButton("Change in Settings", onOpenBattery, Modifier.fillMaxWidth())
            } else {
                Text(
                    "Some phones pause Orbynx soon after the screen turns off. Then your Macs lose the connection and get no notifications. " +
                        "To keep it on, open Battery in Orbynx's app info and choose Unrestricted.",
                    style = Theme.caption,
                    color = Theme.tertiaryInk,
                )
                PrimaryButton("Keep Connected", onOpenBattery, Modifier.fillMaxWidth())
            }
        }
        InfoCard("Identity") {
            InfoRow("Device ID", mac.id, Theme.mono)
            InfoRow("Fingerprint", mac.fingerprint.chunked(4).joinToString(" "), Theme.mono)
            Text(
                "The fingerprint belongs to this Mac's key. It stays the same for as long as the Mac is linked.",
                style = Theme.caption,
                color = Theme.tertiaryInk,
            )
        }
    }
}

/** Something that is shared only while the user allows it in the system settings. */
@Composable
private fun SharedWithAccess(
    label: String,
    isAllowed: Boolean,
    whatIsShared: String,
    howToAllow: String,
    allow: String,
    onOpenSettings: () -> Unit,
) {
    InfoRow(label, if (isAllowed) whatIsShared else "Not allowed yet")
    if (isAllowed) {
        SecondaryButton("Change in Settings", onOpenSettings, Modifier.fillMaxWidth())
    } else {
        Text(howToAllow, style = Theme.caption, color = Theme.tertiaryInk)
        PrimaryButton(allow, onOpenSettings, Modifier.fillMaxWidth())
    }
}

/** A titled card of rows. */
@Composable
private fun InfoCard(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().card().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(title, style = Theme.title, color = Theme.palette.ink)
        content()
    }
}

@Composable
private fun InfoRow(label: String, value: String, style: TextStyle = Theme.body) {
    Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.width(96.dp).alignByBaseline(), style = Theme.body, color = Theme.secondaryInk)
        SelectionContainer(Modifier.weight(1f).alignByBaseline()) { Text(value, style = style, color = Theme.palette.ink) }
    }
}
