package com.orbynx.orbynx_android.devices

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.shared.StatusPill
import com.orbynx.orbynx_android.shared.Theme
import com.orbynx.orbynx_android.shared.glow
import com.orbynx.protocol.ComputerState

/** Green means that an encrypted session is open. */
@Composable
fun MacStatus(isConnected: Boolean) =
    if (isConnected) StatusPill("Connected", Theme.success) else StatusPill("Not connected", Theme.tertiaryInk)

/**
 * A Mac on a stage of the palette's color: what it looks like, its name, and
 * the most important numbers. It is dark in every palette, like a night sky
 * around the orbits.
 */
@Composable
fun MacHero(
    mac: TrustedMac,
    state: ComputerState?,
    isConnected: Boolean,
    modifier: Modifier = Modifier,
    /** The dashboard has them right below. */
    showsFacts: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val palette = Theme.palette
    val shape = RoundedCornerShape(30.dp)
    // Light palettes have a dark accent. The accents of dark ones are bright, so only a little of them.
    val top = if (palette.isDark) lerp(Theme.surface, palette.primary, 0.16f) else lerp(palette.secondary, Color.Black, 0.08f)
    val bottom = if (palette.isDark) lerp(Theme.surface, palette.primary, 0.04f) else lerp(palette.primary, Color.Black, 0.22f)
    val orbit = palette.highlight
    Column(
        modifier
            .fillMaxWidth()
            .then(
                if (palette.isDark) Modifier.glow(shape, palette.primary.copy(alpha = 0.13f), radius = 34.dp, offset = 8.dp)
                else Modifier.shadow(20.dp, shape, ambientColor = palette.primary.copy(alpha = 0.45f), spotColor = palette.primary.copy(alpha = 0.45f)),
            )
            .clip(shape)
            .background(Brush.verticalGradient(listOf(top, bottom)))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.2f), Color.White.copy(alpha = 0.05f))), shape)
            .drawBehind {
                val middle = Offset(size.width / 2, 136.dp.toPx())
                drawRect(Brush.radialGradient(listOf(orbit.copy(alpha = 0.26f), Color.Transparent), middle, size.width * 0.55f))
                for ((turn, scale) in listOf(-14f to 1.06f, 12f to 0.86f)) rotate(turn, middle) {
                    val box = Size(size.width * scale, size.width * scale * 0.44f)
                    drawOval(
                        Brush.horizontalGradient(listOf(orbit.copy(alpha = 0.5f), orbit.copy(alpha = 0.04f)), middle.x - box.width / 2, middle.x + box.width / 2),
                        Offset(middle.x - box.width / 2, middle.y - box.height / 2), box, style = Stroke(1.dp.toPx()),
                    )
                }
            }
            .then(if (onClick != null) Modifier.clickable(onClickLabel = "Show dashboard", role = Role.Button, onClick = onClick) else Modifier)
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier.align(Alignment.Start).background(Color.Black.copy(alpha = 0.22f), CircleShape).padding(horizontal = 11.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(7.dp).background(if (isConnected) Stage.success else Stage.faint, CircleShape))
            Text(if (isConnected) "Connected" else "Not connected", style = Theme.caption, color = Stage.ink)
        }
        Spacer(Modifier.height(10.dp))
        MacDrawing(208.dp, isPortable(mac, state), isOn = isConnected)
        Spacer(Modifier.height(22.dp))
        Text(mac.name, style = Theme.headline, color = Stage.ink, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        Text(productName(mac, state), style = Theme.caption, color = Stage.quiet, textAlign = TextAlign.Center)
        if (showsFacts && state != null && state.access) {
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.2f), RoundedCornerShape(18.dp)).padding(vertical = 13.dp)) {
                if (state.hasBattery()) {
                    Fact("${state.battery.level}%", state.battery.words)
                    Separator()
                }
                Fact(fileSize(state.storageFree), "Free")
                Separator()
                Fact(duration(state.uptime), "Since start")
            }
        }
    }
}

/** The colors on the stage, which is dark in every palette. */
private object Stage {
    val ink = Color(0xFFF7F7F9)
    val quiet = Color(0xFFF7F7F9).copy(alpha = 0.74f)
    val faint = Color(0xFFF7F7F9).copy(alpha = 0.55f)
    val success = Color(0xFF3DDC97)
}

@Composable
private fun RowScope.Fact(value: String, label: String) {
    Column(Modifier.weight(1f).padding(horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = Theme.title.copy(fontFeatureSettings = "tnum"), color = Stage.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, style = Theme.caption, color = Stage.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RowScope.Separator() =
    Box(Modifier.align(Alignment.CenterVertically).size(1.dp, 26.dp).background(Color.White.copy(alpha = 0.14f)))
