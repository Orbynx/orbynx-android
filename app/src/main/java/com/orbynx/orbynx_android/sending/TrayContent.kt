package com.orbynx.orbynx_android.sending

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.communication.displayName
import com.orbynx.orbynx_android.devices.fileSize
import com.orbynx.orbynx_android.files.mac.fileIcon
import com.orbynx.orbynx_android.shared.IconTile
import com.orbynx.orbynx_android.shared.Meter
import com.orbynx.orbynx_android.shared.PrimaryButton
import com.orbynx.orbynx_android.shared.Theme

/**
 * The files that the user collected, the Macs to choose from, and what is on
 * its way. The panel at the edge of the screen and the Share sheet show it.
 *
 * @param isTarget whether files are being dragged over it.
 * @param onPick lets the user pick files in the system's own list.
 */
@Composable
fun TrayContent(tray: FileTray, onPick: () -> Unit, modifier: Modifier = Modifier, isTarget: Boolean = false) {
    val files by tray.files.collectAsStateWithLifecycle()
    val opening by tray.opening.collectAsStateWithLifecycle()
    val leftOut by tray.leftOut.collectAsStateWithLifecycle()
    val sendings by tray.sendings.collectAsStateWithLifecycle()
    val receivers by tray.receivers.collectAsStateWithLifecycle(emptyList())
    val receiver by tray.receiver.collectAsStateWithLifecycle(null)

    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (files.isEmpty() || isTarget) {
            DropZone(
                if (isTarget) "Drop them here" else if (opening > 0) "Adding files…" else "Drag files here, or tap to pick",
                isTarget, Modifier.fillMaxWidth().heightIn(min = 104.dp).clickable(role = Role.Button, onClick = onPick),
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (opening > 0) "Adding files…" else trayTitle(files), Modifier.weight(1f).padding(start = 4.dp),
                    style = Theme.label, color = Theme.secondaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                TextAction("Add", onPick)
                TextAction("Clear", tray::clear)
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 208.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(files, key = { it.address }) { FileRow(it) { tray.remove(it) } }
            }
        }
        leftOutText(leftOut)?.let { Text(it, Modifier.padding(horizontal = 4.dp), style = Theme.caption, color = Theme.warning) }

        if (receivers.size > 1) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (one in receivers) ReceiverChip(one, isPicked = one.id == receiver?.id) { tray.pick(one.id) }
            }
        }
        val hint = if (receiver == null) "Link a Mac in Orbynx first." else receiver?.hint
        if (hint != null) Text(hint, Modifier.padding(horizontal = 4.dp), style = Theme.caption, color = Theme.secondaryInk)
        receiver?.takeIf { it.isReady && files.isNotEmpty() }?.let {
            PrimaryButton("Send to ${it.name}", { tray.send(it) }, Modifier.fillMaxWidth(), R.drawable.ic_send)
        }

        // The newest first, and not so many that the rest has no room.
        for (sending in sendings.asReversed().take(MAX_SENDINGS)) key(sending.id) { SendingRow(sending, tray) }
    }
}

private const val MAX_SENDINGS = 3

/** Where files can be dropped. */
@Composable
fun DropZone(text: String, isTarget: Boolean, modifier: Modifier = Modifier) {
    val color = if (isTarget) Theme.palette.primary else Theme.tertiaryInk
    val shape = RoundedCornerShape(ZONE_RADIUS)
    Column(
        Modifier
            .clip(shape)
            .background(if (isTarget) Theme.palette.wash else Theme.subtleSurface)
            .drawBehind {
                val line = 1.5.dp.toPx()
                drawRoundRect(
                    color, cornerRadius = CornerRadius(ZONE_RADIUS.toPx()),
                    style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(line * 4, line * 3))),
                )
            }
            .then(modifier)
            .padding(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Icon(painterResource(if (isTarget) R.drawable.ic_send else R.drawable.ic_add), null, Modifier.size(24.dp), tint = color)
        Text(text, style = Theme.caption, color = if (isTarget) Theme.palette.ink else Theme.secondaryInk, textAlign = TextAlign.Center)
    }
}

private val ZONE_RADIUS: Dp = 18.dp

@Composable
private fun FileRow(file: TrayFile, onRemove: () -> Unit) {
    // It comes from another app.
    val name = displayName(file.name)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTile(fileIcon(file.name, file.type), size = 36.dp)
        Column(Modifier.weight(1f)) {
            Text(name, style = Theme.label, color = Theme.palette.ink, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(fileSize(file.size), style = Theme.caption, color = Theme.secondaryInk, maxLines = 1)
        }
        SmallButton(R.drawable.ic_close, "Remove $name", onRemove)
    }
}

@Composable
private fun ReceiverChip(mac: Receiver, isPicked: Boolean, onPick: () -> Unit) {
    val color = if (isPicked) Theme.palette.primary else Theme.hairline
    Row(
        Modifier
            .clip(CircleShape)
            .background(if (isPicked) Theme.palette.wash else Theme.surface)
            .border(1.dp, color, CircleShape)
            .clickable(role = Role.RadioButton, onClick = onPick)
            .semantics { selected = isPicked }
            .heightIn(min = 44.dp)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_laptop), null, Modifier.size(17.dp), tint = if (mac.isReady) Theme.palette.primary else Theme.tertiaryInk)
        Text(mac.name, style = Theme.label, color = if (mac.isReady) Theme.palette.ink else Theme.tertiaryInk, maxLines = 1)
    }
}

@Composable
private fun SendingRow(sending: Sending, tray: FileTray) {
    val state = sending.state
    val (icon, tint) = when (state) {
        is Sending.State.Finished -> R.drawable.ic_check to Theme.success
        is Sending.State.Failed -> R.drawable.ic_alert to Theme.danger
        else -> R.drawable.ic_send to Theme.palette.primary
    }
    Row(
        Modifier.fillMaxWidth().background(Theme.subtleSurface, RoundedCornerShape(16.dp)).padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, Modifier.size(20.dp), tint = tint)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(sending.shortTitle, style = Theme.label, color = Theme.palette.ink, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(sending.detail, style = Theme.caption.copy(fontFeatureSettings = "tnum"), color = Theme.secondaryInk, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!sending.isOver) Meter(sending.progress, Modifier.padding(top = 3.dp), thickness = 5.dp)
        }
        Row {
            if (state is Sending.State.Failed) SmallButton(R.drawable.ic_retry, "Try again") { tray.retry(sending.id) }
            SmallButton(R.drawable.ic_close, if (sending.isOver) "Remove from the list" else "Stop") { tray.dismiss(sending.id) }
        }
    }
}

@Composable
private fun TextAction(text: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onClick).heightIn(min = 40.dp).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Theme.label, color = Theme.palette.primary) }
}

@Composable
internal fun SmallButton(@DrawableRes icon: Int, description: String, onClick: () -> Unit) {
    Box(Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), description, Modifier.size(16.dp), tint = Theme.secondaryInk)
    }
}

/** What the handle shows: how far the files are. `null` if none are on their way. */
internal fun progress(sendings: List<Sending>): Float? {
    val open = sendings.filter { !it.isOver }
    val size = open.sumOf { it.size }
    return if (open.isEmpty()) null else if (size <= 0) 0f else (open.sumOf { it.sent }.toFloat() / size).coerceIn(0f, 1f)
}

/** The background of the handle, which must be seen on every color. */
@Composable
internal fun handleTrack(): Color = Theme.surface.copy(alpha = 0.9f)
