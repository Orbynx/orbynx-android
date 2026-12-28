package com.orbynx.orbynx_android.devices

import android.text.format.DateUtils
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.shared.Group
import com.orbynx.orbynx_android.shared.GroupRow
import com.orbynx.orbynx_android.shared.Meter
import com.orbynx.orbynx_android.shared.Page
import com.orbynx.orbynx_android.shared.RowDivider
import com.orbynx.orbynx_android.shared.SecondaryButton
import com.orbynx.orbynx_android.shared.Theme
import com.orbynx.orbynx_android.shared.card
import com.orbynx.protocol.ComputerState

/** The dashboard of one linked Mac: how it is doing now, its files, and what is known about it. */
@Composable
fun MacScreen(
    mac: TrustedMac,
    isConnected: Boolean,
    /** `null` if it hasn't said anything since this app started. */
    state: ComputerState?,
    /** What the list of downloads is about. `null` if it is empty. */
    downloads: String?,
    onOpenFiles: () -> Unit,
    onOpenDownloads: () -> Unit,
    onRemove: () -> Unit,
    onClose: () -> Unit,
) {
    var isRemoving by rememberSaveable { mutableStateOf(false) }

    Page(mac.name, onClose, hasLargeTitle = false) {
        MacHero(mac, state, isConnected, showsFacts = false)

        when {
            state != null && state.access -> Column(
                // The last numbers of a Mac that is away are not true any more.
                Modifier.alpha(if (isConnected) 1f else 0.6f), verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Tiles(state)
                if (!isConnected) Note("From the last connection.")
            }
            state != null -> Note("${mac.name} doesn't share how it is doing. Its user can turn that on in the settings of Orbynx there.")
            isConnected -> Note("${mac.name} hasn't said how it is doing. Update Orbynx there if nothing appears.")
            else -> Note("Orbynx connects by itself once this phone and ${mac.name} are on the same network and Orbynx runs on both.")
        }

        Group(null) {
            GroupRow(
                R.drawable.ic_folder, "Files",
                detail = if (state?.sharesFiles == false) "It shares no folders yet" else "Browse and download what it shares",
                onClick = onOpenFiles,
            )
            if (downloads != null) {
                RowDivider()
                GroupRow(R.drawable.ic_download, "Downloads", detail = downloads, onClick = onOpenDownloads)
            }
        }

        Group("About this Mac") {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Detail("Model", listOfNotNull(state?.product?.ifBlank { null }, mac.model).distinct().joinToString("\n"))
                state?.processor?.ifBlank { null }?.let { Detail("Processor", it) }
                Detail("System", mac.operatingSystem)
                if (state != null && state.access) Detail("Running", "For ${duration(state.uptime)}")
                Detail(
                    "Linked",
                    DateUtils.formatDateTime(
                        LocalContext.current, mac.pairedAt,
                        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
                    ),
                )
            }
        }
        Group("Identity", footer = "The fingerprint belongs to this Mac's key. It stays the same for as long as the Mac is linked.") {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Detail("Fingerprint", mac.fingerprint.chunked(4).joinToString(" "), Theme.mono)
                Detail("Device ID", mac.id, Theme.mono)
            }
        }
        SecondaryButton("Remove This Mac", { isRemoving = true }, Modifier.fillMaxWidth().padding(top = 6.dp), color = Theme.danger)
    }

    if (isRemoving) {
        AlertDialog(
            onDismissRequest = { isRemoving = false },
            title = { Text("Remove this Mac?", style = Theme.headline) },
            text = { Text("This phone will no longer trust ${mac.name}. You can link it again with a new code.", style = Theme.body) },
            confirmButton = {
                TextButton({ isRemoving = false; onRemove() }) { Text("Remove", style = Theme.title, color = Theme.danger) }
            },
            dismissButton = {
                TextButton({ isRemoving = false }) { Text("Keep", style = Theme.title, color = Theme.palette.ink) }
            },
        )
    }
}

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(horizontal = 6.dp), style = Theme.caption, color = Theme.secondaryInk)

@Composable
private fun Tiles(state: ComputerState) {
    val battery: (@Composable (Modifier) -> Unit)? = if (!state.hasBattery()) null else { modifier ->
        StatTile(
            R.drawable.ic_battery, "Battery", "${state.battery.level}%", state.battery.words, state.battery.level / 100f, modifier,
            // The words say it too.
            warning = if (state.battery.isLow) Theme.danger else null,
        )
    }
    val processor: @Composable (Modifier) -> Unit = { modifier ->
        val load = if (state.hasProcessorLoad()) state.processorLoad else null
        StatTile(
            R.drawable.ic_processor, "Processor", load?.let { "$it%" } ?: "–", if (load == null) "Measuring" else "In use now", (load ?: 0) / 100f, modifier,
        )
    }
    val memory: @Composable (Modifier) -> Unit = { modifier ->
        StatTile(
            R.drawable.ic_memory, "Memory", memorySize(state.memoryUsed), "Used of ${memorySize(state.memorySize)}",
            fraction(state.memoryUsed, state.memorySize), modifier,
        )
    }
    val storage: @Composable (Modifier) -> Unit = { modifier ->
        StatTile(
            R.drawable.ic_storage, "Storage", fileSize(state.storageUsed),
            // The meter shows the same thing as the number: how much is used.
            if (state.isAlmostFull) "Used, only ${fileSize(state.storageFree)} free" else "Used of ${fileSize(state.storageSize)}",
            fraction(state.storageUsed, state.storageSize), modifier, warning = if (state.isAlmostFull) Theme.warning else null,
        )
    }
    val uptime: @Composable (Modifier) -> Unit = { modifier -> StatTile(R.drawable.ic_clock, "Running", duration(state.uptime), "Since the last start", null, modifier) }
    val tiles = if (battery != null) listOf(battery, processor, memory, storage) else listOf(processor, memory, storage, uptime)
    // Large text needs the whole width.
    val columns = if (LocalDensity.current.fontScale > 1.4f) 1 else 2
    for (row in tiles.chunked(columns)) {
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            for (tile in row) tile(Modifier.weight(1f).fillMaxHeight())
        }
    }
}

/** One number, what it means, and how much of the whole it is. */
@Composable
private fun StatTile(
    @DrawableRes icon: Int, title: String, value: String, detail: String, fraction: Float?, modifier: Modifier, warning: Color? = null,
) {
    val color by animateColorAsState(warning ?: Theme.palette.primary, label = "meter")
    Column(modifier.card().padding(16.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(if (warning != null) R.drawable.ic_alert else icon), null, Modifier.size(18.dp), tint = color)
            Text(title, style = Theme.label, color = Theme.secondaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(Modifier.weight(1f)) {
            Text(value, style = Theme.figure, color = Theme.palette.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = Theme.caption, color = Theme.secondaryInk)
        }
        if (fraction != null) Meter(fraction, color = color)
    }
}

@Composable
private fun Detail(label: String, value: String, style: TextStyle = Theme.body) {
    Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.width(92.dp).alignByBaseline(), style = Theme.body, color = Theme.secondaryInk)
        SelectionContainer(Modifier.weight(1f).alignByBaseline()) { Text(value, style = style, color = Theme.palette.ink) }
    }
}
