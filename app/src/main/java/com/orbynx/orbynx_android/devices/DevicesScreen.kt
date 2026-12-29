package com.orbynx.orbynx_android.devices

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.app.PhoneIdentity
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.settings.PhoneAccess
import com.orbynx.orbynx_android.settings.SharedFeature
import com.orbynx.orbynx_android.shared.Group
import com.orbynx.orbynx_android.shared.GroupRow
import com.orbynx.orbynx_android.shared.IconTile
import com.orbynx.orbynx_android.shared.OrbitMark
import com.orbynx.orbynx_android.shared.Page
import com.orbynx.orbynx_android.shared.PrimaryButton
import com.orbynx.orbynx_android.shared.RoundIconButton
import com.orbynx.orbynx_android.shared.Theme
import com.orbynx.orbynx_android.shared.card
import com.orbynx.protocol.ComputerState

/** What the first screen can open. */
class HomeActions(
    val link: () -> Unit,
    val openSettings: () -> Unit,
    val openMac: (TrustedMac) -> Unit,
    val openFiles: (TrustedMac) -> Unit,
    val openDownloads: () -> Unit,
    /** Opens the tray for files to a Mac. */
    val send: () -> Unit,
)

/** The first screen: the Macs this phone trusts, how they are doing, and the way to link one. */
@Composable
fun DevicesScreen(
    /** `null` until they are loaded. */
    devices: List<TrustedMac>?,
    /** The ids of the Macs with an open session. */
    connected: Set<String>,
    /** What the Macs said last about themselves, by id. */
    computers: Map<String, ComputerState>,
    identity: PhoneIdentity,
    access: PhoneAccess,
    /** What the list of downloads is about, such as "2 on their way". `null` if it is empty. */
    downloads: String?,
    actions: HomeActions,
) {
    Page(
        title = if (devices.isNullOrEmpty()) "Orbynx" else if (devices.size == 1) "Your Mac" else "Your Macs",
        onBack = null,
        leading = { OrbitMark(34.dp, animated = false) },
        actions = { RoundIconButton(R.drawable.ic_settings, "Settings", actions.openSettings) },
        hasLargeTitle = !devices.isNullOrEmpty(),
    ) {
        if (identity is PhoneIdentity.Unavailable) {
            Group(null) { GroupRow(R.drawable.ic_alert, "No Mac can connect", detail = identity.message, iconTint = Theme.danger) }
        }
        if (devices != null) {
            if (devices.isEmpty()) Welcome(actions.link) else Macs(devices, connected, computers, downloads, actions)
        }
        if (!devices.isNullOrEmpty()) {
            Group(null) {
                GroupRow(
                    R.drawable.ic_send, "Send files",
                    detail = if (access.overlay) "Pick some, or drag them to the edge of the screen" else "Pick some, or turn on the panel in the settings",
                    onClick = actions.send,
                )
            }
            Sharing(access, actions.openSettings)
            Group(null) { GroupRow(R.drawable.ic_add, "Link another Mac", detail = "Scan the code that it shows", onClick = actions.link) }
        }
    }
}

@Composable
private fun ColumnScope.Macs(
    devices: List<TrustedMac>,
    connected: Set<String>,
    computers: Map<String, ComputerState>,
    downloads: String?,
    actions: HomeActions,
) {
    val single = devices.singleOrNull()
    if (single != null) {
        MacHero(single, computers[single.id], single.id in connected, onClick = { actions.openMac(single) })
    } else {
        for (mac in devices) MacCard(mac, computers[mac.id], mac.id in connected) { actions.openMac(mac) }
    }
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        if (single != null) QuickTile(R.drawable.ic_folder, "Files", "On ${single.name}") { actions.openFiles(single) }
        if (single != null || downloads != null) QuickTile(R.drawable.ic_download, "Downloads", downloads ?: "Nothing yet", actions.openDownloads)
    }
}

@Composable
private fun RowScope.QuickTile(@DrawableRes icon: Int, title: String, detail: String, onClick: () -> Unit) {
    Column(
        Modifier.weight(1f).fillMaxHeight().card().clickable(role = Role.Button, onClick = onClick).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        IconTile(icon, size = 42.dp)
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = Theme.title, color = Theme.palette.ink)
            Text(detail, style = Theme.caption, color = Theme.secondaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** One of several Macs. */
@Composable
private fun MacCard(mac: TrustedMac, state: ComputerState?, isConnected: Boolean, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().card().clickable(role = Role.Button, onClick = onOpen).padding(18.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MacDrawing(92.dp, isPortable(mac, state), isOn = isConnected)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column {
                Text(mac.name, style = Theme.title, color = Theme.palette.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(productName(mac, state), style = Theme.caption, color = Theme.secondaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            MacStatus(isConnected)
        }
    }
}

/** How much of this phone its Macs get. */
@Composable
private fun Sharing(access: PhoneAccess, onOpen: () -> Unit) {
    val on = SharedFeature.entries.filter { it.isOn(access) }
    Column(
        Modifier.fillMaxWidth().card().clickable(role = Role.Button, onClick = onOpen).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text("Shared from this phone", style = Theme.title, color = Theme.palette.ink)
                Text(
                    when (on.size) {
                        0 -> "Choose what your Macs can use"
                        SharedFeature.entries.size -> "Everything is on"
                        else -> "${on.size} of ${SharedFeature.entries.size} are on"
                    },
                    style = Theme.caption, color = Theme.secondaryInk,
                )
            }
            Icon(painterResource(R.drawable.ic_forward), null, Modifier.size(16.dp), tint = Theme.tertiaryInk)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            for (feature in SharedFeature.entries) {
                val isOn = feature in on
                Box(
                    Modifier.size(36.dp).background(if (isOn) Theme.palette.wash else Theme.subtleSurface, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(feature.icon), if (isOn) "${feature.title} is on" else "${feature.title} is off", Modifier.size(17.dp),
                        tint = if (isOn) Theme.palette.primary else Theme.tertiaryInk.copy(alpha = 0.55f),
                    )
                }
            }
        }
    }
}

/** No Mac is linked yet: what Orbynx is, and how to begin. */
@Composable
private fun Welcome(onLink: () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(20.dp))
        OrbitMark(176.dp)
        Spacer(Modifier.height(26.dp))
        Text("Your phone and Mac,\ntogether", style = Theme.display, color = Theme.palette.ink, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        Text(
            "They talk directly over your local network, encrypted, with no cloud in between.",
            style = Theme.body, color = Theme.secondaryInk, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(28.dp))
        Column(Modifier.fillMaxWidth().card().padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Step(1, "Open Orbynx on your Mac", "Keep both on the same Wi-Fi network.")
            Step(2, "Click Link New Device", "Your Mac shows a code.")
            Step(3, "Scan it with this phone", "Then compare six digits on both.")
        }
        Spacer(Modifier.height(22.dp))
        PrimaryButton("Link to Mac", onLink, Modifier.fillMaxWidth(), R.drawable.ic_scan)
    }
}

@Composable
private fun Step(number: Int, title: String, detail: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).background(Theme.palette.wash, CircleShape), contentAlignment = Alignment.Center) {
            Text("$number", style = Theme.title, color = Theme.palette.primary)
        }
        Column {
            Text(title, style = Theme.title, color = Theme.palette.ink)
            Text(detail, style = Theme.caption, color = Theme.secondaryInk)
        }
    }
}
