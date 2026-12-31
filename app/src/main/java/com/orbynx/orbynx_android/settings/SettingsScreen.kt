package com.orbynx.orbynx_android.settings

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.orbynx.orbynx_android.BuildConfig
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.app.PhoneIdentity
import com.orbynx.orbynx_android.shared.Group
import com.orbynx.orbynx_android.shared.GroupRow
import com.orbynx.orbynx_android.shared.IconTile
import com.orbynx.orbynx_android.shared.Page
import com.orbynx.orbynx_android.shared.PrimaryButton
import com.orbynx.orbynx_android.shared.RowDivider
import com.orbynx.orbynx_android.shared.SecondaryButton
import com.orbynx.orbynx_android.shared.Theme

/** What the settings can open. */
class SettingsActions(
    val allow: (SharedFeature) -> Unit,
    val openAppInfo: () -> Unit,
    val openBattery: () -> Unit,
    val openOwnNotifications: () -> Unit,
    val stayUnlocked: (Boolean) -> Unit,
    /** Whether this phone asks before it takes files from a Mac. */
    val askBeforeFiles: (Boolean) -> Unit,
    /** The panel at the edge of the screen. */
    val turnPanel: (Boolean) -> Unit,
    /** Android's switch for drawing over other apps. */
    val allowPanel: () -> Unit,
    /** Turns off the accessibility switches. */
    val pauseForPayments: () -> Unit,
    /** Stops reminding the user to turn them on again. */
    val leavePaused: () -> Unit,
    val openThemes: () -> Unit,
)

/** What a sheet explains. */
private enum class Topic { Notifications, Messages, Calls, Files, Clipboard, Control, ScreenTime, Mirroring, ScreenOff, Unlocked, Panel, Paused }

private val SharedFeature.topic get() = Topic.valueOf(name)

/** Everything that can be set or allowed on this phone, for all linked Macs. */
@Composable
fun SettingsScreen(
    phoneName: String,
    identity: PhoneIdentity,
    access: PhoneAccess,
    staysUnlocked: Boolean,
    asksBeforeFiles: Boolean,
    wantsPanel: Boolean,
    paymentPause: PaymentPause.State,
    paused: Set<SharedFeature>,
    paletteName: String,
    actions: SettingsActions,
    onClose: () -> Unit,
) {
    var open by rememberSaveable { mutableStateOf<Topic?>(null) }

    Page("Settings", onClose) {
        Group("Shared with your Macs", footer = "Sent encrypted, directly to your linked Macs, also when Orbynx is closed on this phone.") {
            for (feature in SharedFeature.entries) {
                GroupRow(feature.icon, feature.title, detail = feature.summary, onClick = { open = feature.topic }) { OnOff(feature.isOn(access)) }
                RowDivider()
            }
            GroupRow(R.drawable.ic_mirror, "Screen", detail = "Live, only after you allow it here", onClick = { open = Topic.Mirroring }) { State("Asks") }
            RowDivider()
            GroupRow(R.drawable.ic_battery, "Battery", detail = "Level and charging") { State("Always") }
        }

        if (paymentPause != PaymentPause.State.Off) {
            Group(
                "Payments",
                footer = "Some payment and banking apps refuse to work while Orbynx has accessibility access. Everything else goes on during a pause.",
            ) {
                if (paymentPause == PaymentPause.State.CanPause) {
                    val on = listOf(SharedFeature.Control, SharedFeature.Clipboard).filter { it.isOn(access) }
                    GroupRow(
                        R.drawable.ic_pause, "Pause for payments", detail = "Turns off ${titles(on)}", onClick = actions.pauseForPayments, showsArrow = false,
                    ) { Action("Pause") }
                } else {
                    GroupRow(
                        R.drawable.ic_pause, "Paused for payments", detail = "${titles(paused)} ${if (paused.size == 1) "is" else "are"} off", onClick = { open = Topic.Paused },
                    ) { State("Paused", Theme.warning) }
                }
            }
        }

        Group("Connection") {
            GroupRow(
                R.drawable.ic_moon, "With the screen off",
                detail = if (access.runsWithScreenOff) "It stays connected" else "Some phones pause it",
                onClick = { open = Topic.ScreenOff },
            ) { if (access.runsWithScreenOff) OnOff(true) else State("May stop", Theme.warning) }
            RowDivider()
            GroupRow(
                R.drawable.ic_bell, "Status notification", detail = "Which Mac is connected",
                onClick = actions.openOwnNotifications,
            ) { OnOff(access.ownNotifications) }
            RowDivider()
            val isUnlocked = staysUnlocked && access.control
            GroupRow(
                R.drawable.ic_lock, "Stay unlocked while charging",
                detail = if (access.control) "So that mirroring doesn't end" else "Allow Control first",
                onClick = { if (isUnlocked) actions.stayUnlocked(false) else open = Topic.Unlocked },
                showsArrow = false,
            ) { Toggle(isUnlocked, access.control) }
        }

        Group("Files to your Macs", footer = "Select files in your file manager and drag them to the edge of the screen. Orbynx is also in the Share menu of other apps.") {
            val isOn = wantsPanel && access.overlay
            GroupRow(
                R.drawable.ic_send, "Panel at the edge", detail = if (access.overlay) "A handle over other apps" else "Not allowed yet",
                onClick = { if (access.overlay) actions.turnPanel(!isOn) else open = Topic.Panel }, showsArrow = false,
            ) { Toggle(isOn) }
        }

        Group("Files from your Macs", footer = "Saved in Download/Orbynx on this phone.") {
            GroupRow(
                R.drawable.ic_download, "Ask before receiving", detail = if (asksBeforeFiles) "You accept files before they are saved" else "Files are saved right away",
                onClick = { actions.askBeforeFiles(!asksBeforeFiles) }, showsArrow = false,
            ) { Toggle(asksBeforeFiles) }
        }

        Group("Appearance") {
            GroupRow(R.drawable.ic_palette, "Theme", detail = "The same ones are on your Mac", onClick = actions.openThemes) { State(paletteName) }
        }

        Group("This phone") {
            GroupRow(R.drawable.ic_phone, phoneName, detail = "Android ${Build.VERSION.RELEASE}")
            RowDivider()
            when (identity) {
                PhoneIdentity.Loading -> GroupRow(R.drawable.ic_key, "Fingerprint")
                is PhoneIdentity.Ready -> SelectionContainer {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        IconTile(R.drawable.ic_key, size = 40.dp)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Fingerprint", style = Theme.title, color = Theme.palette.ink)
                            Text(identity.fingerprint.chunked(4).joinToString(" "), style = Theme.mono, color = Theme.secondaryInk)
                            Text("Your Macs recognize this phone by its key, which never leaves it.", style = Theme.caption, color = Theme.tertiaryInk)
                        }
                    }
                }
                is PhoneIdentity.Unavailable ->
                    GroupRow(R.drawable.ic_alert, "This phone's key can't be read", detail = identity.message, iconTint = Theme.danger)
            }
            RowDivider()
            GroupRow(R.drawable.ic_settings, "Orbynx", detail = "Its page in Android's settings", onClick = actions.openAppInfo) {
                State("Version ${BuildConfig.VERSION_NAME}")
            }
        }
    }

    open?.let { topic -> TopicSheet(topic, access, paused, actions, onClose = { open = null }) }
}

/** The row does it, so that the whole line can be tapped. */
@Composable
private fun Toggle(isOn: Boolean, isEnabled: Boolean = true) = Switch(
    isOn, null, Modifier.semantics { contentDescription = if (isOn) "On" else "Off" },
    enabled = isEnabled,
    colors = SwitchDefaults.colors(
        checkedTrackColor = Theme.palette.primary, checkedThumbColor = Theme.onAccent, uncheckedTrackColor = Theme.subtleSurface,
        uncheckedBorderColor = Theme.hairline, uncheckedThumbColor = Theme.tertiaryInk, disabledUncheckedTrackColor = Theme.subtleSurface,
        disabledUncheckedBorderColor = Theme.hairline, disabledUncheckedThumbColor = Theme.hairline,
    ),
)

@Composable
private fun OnOff(isOn: Boolean) = State(if (isOn) "On" else "Off", if (isOn) Theme.success else null)

/** Such as "Clipboard and Control", always in the same order. */
private fun titles(features: Collection<SharedFeature>) = features.sorted().joinToString(" and ") { it.title }

/** What a tap on the row does at once. */
@Composable
private fun Action(text: String) = Text(
    text, Modifier.background(Theme.subtleSurface, CircleShape).padding(horizontal = 14.dp, vertical = 7.dp), style = Theme.caption, color = Theme.palette.ink,
    maxLines = 1,
)

/** @param color of a dot before the words. The words always say it too. */
@Composable
private fun State(text: String, color: Color? = null) {
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        if (color != null) Box(Modifier.size(7.dp).background(color, CircleShape))
        Text(text, style = Theme.caption, color = if (color != null) Theme.palette.ink else Theme.tertiaryInk, maxLines = 1)
    }
}

@Composable
private fun TopicSheet(topic: Topic, access: PhoneAccess, paused: Set<SharedFeature>, actions: SettingsActions, onClose: () -> Unit) {
    // Android's settings are in front then, and the user comes back to the list.
    fun leaving(action: () -> Unit): () -> Unit = {
        onClose()
        action()
    }
    val feature = SharedFeature.entries.firstOrNull { it.topic == topic }
    Sheet(onClose) {
        when {
            feature != null -> {
                val isOn = feature.isOn(access)
                SheetTitle(feature.icon, feature.title) { OnOff(isOn) }
                Text(feature.explanation(access), style = Theme.body, color = Theme.secondaryInk)
                if (feature == SharedFeature.Calls && isOn) CallAudio(access.callAudio)
                if (!isOn && feature.canBeRestricted) {
                    Hint(RESTRICTED)
                }
                if (isOn) {
                    SecondaryButton(feature.buttonTitle(access), leaving { actions.allow(feature) }, Modifier.fillMaxWidth())
                } else {
                    PrimaryButton(feature.buttonTitle(access), leaving { actions.allow(feature) }, Modifier.fillMaxWidth())
                    if (feature.canBeRestricted) SecondaryButton("Open App Info", leaving(actions.openAppInfo), Modifier.fillMaxWidth())
                }
            }
            topic == Topic.Mirroring -> {
                SheetTitle(R.drawable.ic_mirror, "Screen") { State("Asks") }
                Text(
                    "A Mac can show this screen live. Android asks you here each time, and nothing is shown before you say yes. " +
                        "The notification of Orbynx says which Mac sees it, and ends it.",
                    style = Theme.body, color = Theme.secondaryInk,
                )
                SecondaryButton("Done", onClose, Modifier.fillMaxWidth())
            }
            topic == Topic.ScreenOff -> {
                SheetTitle(R.drawable.ic_moon, "With the screen off") {
                    if (access.runsWithScreenOff) OnOff(true) else State("May stop", Theme.warning)
                }
                Text(
                    "Some phones pause Orbynx soon after the screen turns off. Then your Macs lose the connection and get no notifications.\n\n" +
                        "To keep it on, open Battery in Orbynx's app info and choose Unrestricted.",
                    style = Theme.body, color = Theme.secondaryInk,
                )
                if (access.runsWithScreenOff) SecondaryButton("Change in Settings", leaving(actions.openBattery), Modifier.fillMaxWidth())
                else PrimaryButton("Keep Connected", leaving(actions.openBattery), Modifier.fillMaxWidth())
            }
            topic == Topic.Panel -> {
                SheetTitle(R.drawable.ic_send, "Panel at the edge") { OnOff(false) }
                Text(
                    "A small handle stays at the edge of the screen, over other apps. Drag files to it, pick a Mac, and send them. " +
                        "You can move it along the edge.\n\nTurn on Display over other apps for Orbynx.",
                    style = Theme.body, color = Theme.secondaryInk,
                )
                Hint(RESTRICTED)
                PrimaryButton(
                    "Allow the Panel",
                    leaving {
                        actions.turnPanel(true)
                        actions.allowPanel()
                    },
                    Modifier.fillMaxWidth(),
                )
                SecondaryButton("Open App Info", leaving(actions.openAppInfo), Modifier.fillMaxWidth())
            }
            topic == Topic.Paused -> {
                SheetTitle(R.drawable.ic_pause, "Paused for payments") { State("Paused", Theme.warning) }
                Text(
                    "Once you have paid, turn on ${titles(paused)} again. Android lets only you do that, not Orbynx.\n\n" +
                        "In the accessibility settings, look under Downloaded apps: Orbynx is for Control, and Orbynx Clipboard is for the clipboard.",
                    style = Theme.body, color = Theme.secondaryInk,
                )
                Hint("If a payment app still refuses, close it completely and open it again. Some also refuse while a Mac shows this screen.")
                PrimaryButton("Turn On Again", leaving { actions.allow(SharedFeature.Control) }, Modifier.fillMaxWidth())
                SecondaryButton("Leave Off", leaving(actions.leavePaused), Modifier.fillMaxWidth())
            }
            topic == Topic.Unlocked -> {
                SheetTitle(R.drawable.ic_lock, "Stay unlocked while charging") {}
                Text(
                    "Mirroring ends when this phone locks, and it can't be unlocked from a Mac. Orbynx can keep its screen on while it charges. " +
                        "The screen gets dark after 30 seconds without a touch, but not on your Mac.",
                    style = Theme.body, color = Theme.secondaryInk,
                )
                if (access.control) {
                    Hint("Anyone who can reach this phone can use it then. Turn this on only in a safe place.")
                    PrimaryButton("Keep Unlocked", leaving { actions.stayUnlocked(true) }, Modifier.fillMaxWidth())
                } else {
                    Hint("It needs Control, which is still off.")
                    PrimaryButton("Allow Control", leaving { actions.allow(SharedFeature.Control) }, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

private const val RESTRICTED = "If Android blocks it, open Orbynx's app info, tap the menu at the top and choose Allow restricted settings."

@Composable
private fun CallAudio(isAllowed: Boolean) = Hint(
    if (isAllowed) "Your Macs can also mute calls, and choose the microphone or headset."
    else "Muting calls and choosing the microphone from a Mac is not allowed yet. Android has no switch for it. Your Mac can allow it once: " +
        "connect this phone for debugging, and run scripts/install.sh --call-audio there.",
)

/** Slides up from the bottom, for a short explanation with what to do about it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onClose: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        containerColor = Theme.surface,
        contentColor = Theme.palette.ink,
        dragHandle = {
            Box(Modifier.padding(top = 12.dp, bottom = 8.dp).size(36.dp, 4.dp).background(Theme.hairline, CircleShape))
        },
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(top = 10.dp, bottom = 20.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) { content() }
    }
}

@Composable
private fun SheetTitle(icon: Int, title: String, state: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTile(icon, size = 56.dp)
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = Theme.headline, color = Theme.palette.ink)
            state()
        }
    }
    Spacer(Modifier.height(2.dp))
}

/** Something to know, apart from the explanation. */
@Composable
private fun Hint(text: String) = Text(
    text, Modifier.fillMaxWidth().background(Theme.subtleSurface, RoundedCornerShape(16.dp)).padding(14.dp), style = Theme.caption, color = Theme.secondaryInk,
)
