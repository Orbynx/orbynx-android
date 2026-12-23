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
    onAllowScreenTime: () -> Unit,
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
            InfoRow("Screen time", if (sharesScreenTime) "The last 7 days, by app" else "Not allowed yet")
            if (sharesScreenTime) {
                SecondaryButton("Change in Settings", onAllowScreenTime, Modifier.fillMaxWidth())
            } else {
                Text(
                    "To share it, turn on Usage access for Orbynx in the system settings.",
                    style = Theme.caption,
                    color = Theme.tertiaryInk,
                )
                PrimaryButton("Allow Screen Time", onAllowScreenTime, Modifier.fillMaxWidth())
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
