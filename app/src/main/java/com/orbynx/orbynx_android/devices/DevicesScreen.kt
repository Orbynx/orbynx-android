package com.orbynx.orbynx_android.devices

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.app.PhoneIdentity
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.shared.IconTile
import com.orbynx.orbynx_android.shared.OrbitMark
import com.orbynx.orbynx_android.shared.PrimaryButton
import com.orbynx.orbynx_android.shared.RoundIconButton
import com.orbynx.orbynx_android.shared.StatusPill
import com.orbynx.orbynx_android.shared.Theme
import com.orbynx.orbynx_android.shared.card

/** Home screen: the Macs this phone trusts, and the way to link one. */
@Composable
fun DevicesScreen(
    devices: List<TrustedMac>?,
    /** The ids of the Macs with an open session. */
    connected: Set<String>,
    identity: PhoneIdentity,
    onLink: () -> Unit,
    onOpenThemes: () -> Unit,
    onOpen: (TrustedMac) -> Unit,
    onRemove: (TrustedMac) -> Unit,
) {
    var removing by remember { mutableStateOf<TrustedMac?>(null) }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OrbitMark(34.dp, animated = false)
            Text("Orbynx", Modifier.weight(1f), style = Theme.title, color = Theme.palette.ink)
            RoundIconButton(R.drawable.ic_palette, "Themes", onOpenThemes, tint = Theme.palette.primary)
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Column(Modifier.padding(top = 16.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Your Macs", style = Theme.display, color = Theme.palette.ink)
                    Text(
                        "This phone talks to them directly over your local network, with no cloud in between.",
                        style = Theme.body,
                        color = Theme.secondaryInk,
                    )
                }
            }
            when {
                devices == null -> Unit
                devices.isEmpty() -> item { EmptyDevices() }
                else -> items(devices, key = { it.id }) { mac ->
                    MacCard(mac, mac.id in connected, Modifier.animateItem(), onOpen = { onOpen(mac) }, onRemove = { removing = mac })
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            PrimaryButton("Link to Mac", onLink, Modifier.fillMaxWidth(), R.drawable.ic_scan)
            IdentityLine(identity)
        }
    }

    removing?.let { mac ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove this Mac?", style = Theme.headline) },
            text = { Text("This phone will no longer trust ${mac.name}. You can link it again with a new code.", style = Theme.body) },
            confirmButton = {
                TextButton({ onRemove(mac); removing = null }) { Text("Remove", style = Theme.title, color = Theme.danger) }
            },
            dismissButton = {
                TextButton({ removing = null }) { Text("Keep", style = Theme.title, color = Theme.palette.ink) }
            },
        )
    }
}

@Composable
private fun EmptyDevices() {
    Column(
        Modifier.fillMaxWidth().card().padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        OrbitMark(120.dp)
        Spacer(Modifier.height(20.dp))
        Text("No Macs yet", style = Theme.headline, color = Theme.palette.ink)
        Spacer(Modifier.height(6.dp))
        Text(
            "On your Mac, open Orbynx and click Link New Device. Then scan the code it shows.",
            style = Theme.body,
            color = Theme.secondaryInk,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun MacCard(mac: TrustedMac, isConnected: Boolean, modifier: Modifier, onOpen: () -> Unit, onRemove: () -> Unit) {
    Column(modifier.fillMaxWidth().card().clickable(onClickLabel = "Show details", onClick = onOpen).padding(18.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTile(R.drawable.ic_laptop)
            Column(Modifier.weight(1f)) {
                Text(mac.name, style = Theme.title, color = Theme.palette.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${mac.model} · ${mac.operatingSystem}",
                    style = Theme.caption,
                    color = Theme.secondaryInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            RoundIconButton(R.drawable.ic_close, "Remove ${mac.name}", onRemove, tint = Theme.tertiaryInk)
        }
        Box(Modifier.padding(vertical = 16.dp).fillMaxWidth().height(1.dp).background(Theme.hairline))
        Row(verticalAlignment = Alignment.CenterVertically) {
            MacStatus(isConnected)
            Text(
                linkedSince(mac.pairedAt),
                Modifier.weight(1f),
                style = Theme.caption,
                color = Theme.tertiaryInk,
                textAlign = TextAlign.End,
            )
        }
    }
}

/** Green means that an encrypted session is open. */
@Composable
fun MacStatus(isConnected: Boolean) =
    if (isConnected) StatusPill("Connected", Theme.success) else StatusPill("Linked", Theme.tertiaryInk)

private fun linkedSince(time: Long): String {
    val now = System.currentTimeMillis()
    if (now - time < DateUtils.MINUTE_IN_MILLIS) return "Just now"
    return DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS).toString()
}

/** This phone's fingerprint, or why there is none. */
@Composable
private fun IdentityLine(identity: PhoneIdentity) {
    Row(
        Modifier.background(Theme.subtleSurface, CircleShape).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val failed = identity is PhoneIdentity.Unavailable
        Icon(
            painterResource(if (failed) R.drawable.ic_alert else R.drawable.ic_phone),
            null,
            Modifier.size(15.dp),
            tint = if (failed) Theme.danger else Theme.palette.primary,
        )
        when (identity) {
            PhoneIdentity.Loading -> Text("This phone", style = Theme.caption, color = Theme.palette.ink)
            is PhoneIdentity.Ready -> {
                Text("This phone", style = Theme.caption, color = Theme.palette.ink)
                Text(identity.fingerprint.take(16).chunked(4).joinToString(" "), style = Theme.mono, color = Theme.tertiaryInk)
            }
            is PhoneIdentity.Unavailable -> Text(identity.message, style = Theme.caption, color = Theme.danger)
        }
    }
}
