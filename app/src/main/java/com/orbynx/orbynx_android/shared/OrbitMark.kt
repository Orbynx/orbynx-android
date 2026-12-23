package com.orbynx.orbynx_android.shared

import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** True when the user turned animations off in the system settings. */
@Composable
fun reduceMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return remember { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

private class Orbit(
    val width: Float,
    val height: Float,
    val tilt: Float,
    val speed: Float,
    val phase: Float,
    val dot: Float,
    val color: (ThemePalette) -> Color,
)

// The same orbits as the Mac app's OrbitMark.
private val orbits = listOf(
    Orbit(1.00f, 0.40f, -24f, 0.95f, 0.4f, 0.080f) { it.primary },
    Orbit(0.84f, 0.30f, 34f, -0.70f, 2.6f, 0.062f) { it.highlight },
    Orbit(0.66f, 0.66f, 0f, 0.55f, 4.4f, 0.046f) { it.secondary },
)

/** The Orbynx mark: a gradient core with satellites passing in front and behind. */
@Composable
fun OrbitMark(
    size: Dp,
    modifier: Modifier = Modifier,
    animated: Boolean = true,
    /** How much of each orbit is drawn (0–1), for the launch animation. */
    orbitProgress: () -> Float = { 1f },
    coreScale: () -> Float = { 1f },
    palette: ThemePalette = Theme.palette,
) {
    var time by remember { mutableFloatStateOf(0f) }
    if (animated && !reduceMotion()) {
        LaunchedEffect(Unit) {
            var last = withFrameNanos { it }
            while (true) withFrameNanos { now ->
                time += (now - last) / 1e9f
                last = now
            }
        }
    }
    Canvas(modifier.size(size)) {
        val side = this.size.width
        val progress = orbitProgress()
        for (orbit in orbits) {
            val color = orbit.color(palette)
            val box = Size(side * orbit.width, side * orbit.height)
            rotate(orbit.tilt) {
                drawArc(
                    brush = Brush.horizontalGradient(listOf(color.copy(alpha = if (palette.isDark) 0.7f else 0.42f), color.copy(alpha = 0.08f))),
                    startAngle = 0f,
                    sweepAngle = 360f * progress,
                    useCenter = false,
                    topLeft = Offset(center.x - box.width / 2, center.y - box.height / 2),
                    size = box,
                    style = Stroke(max(1f, side * 0.011f)),
                )
            }
        }
        for (orbit in orbits) if (!orbit.isInFront(time)) drawSatellite(orbit, palette, time, progress)
        drawCore(palette, side * 0.17f * coreScale())
        for (orbit in orbits) if (orbit.isInFront(time)) drawSatellite(orbit, palette, time, progress)
    }
}

private fun Orbit.angle(time: Float) = time * speed + phase
private fun Orbit.isInFront(time: Float) = sin(angle(time)) > 0

private fun DrawScope.drawCore(palette: ThemePalette, radius: Float) {
    if (radius <= 0f) return
    // A shadow below it, or its own light all around.
    val shadowCenter = if (palette.isDark) center else center + Offset(0f, radius * 0.18f)
    val reach = radius * if (palette.isDark) 2.5f else 1.55f
    drawCircle(
        Brush.radialGradient(listOf(palette.primary.copy(alpha = if (palette.isDark) 0.5f else 0.30f), Color.Transparent), shadowCenter, reach),
        reach,
        shadowCenter,
    )
    val corner = Offset(radius, radius)
    drawCircle(Brush.linearGradient(listOf(palette.primary, palette.secondary), center - corner, center + corner), radius)
    val shine = center - Offset(radius * 0.36f, radius * 0.48f)
    drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.55f), Color.Transparent), shine, radius * 1.1f), radius)
}

private fun DrawScope.drawSatellite(orbit: Orbit, palette: ThemePalette, time: Float, progress: Float) {
    val side = size.width
    val angle = orbit.angle(time)
    val depth = (sin(angle) + 1) / 2
    val radius = side * orbit.dot * (0.8f + 0.35f * depth) / 2
    val alpha = if (progress < 1f) progress else 0.55f + 0.45f * depth
    val color = orbit.color(palette)
    rotate(orbit.tilt) {
        val position = center + Offset(side * orbit.width / 2 * cos(angle), side * orbit.height / 2 * sin(angle))
        val reach = radius * if (palette.isDark) 3f else 2f
        drawCircle(Brush.radialGradient(listOf(color.copy(alpha = if (palette.isDark) 0.6f else 0.35f), Color.Transparent), position, reach), reach, position, alpha)
        drawCircle(color, radius, position, alpha)
        val shine = position - Offset(radius * 0.4f, radius * 0.4f)
        drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.6f), Color.Transparent), shine, radius), radius, position, alpha)
    }
}
