package com.orbynx.orbynx_android.devices

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import com.orbynx.orbynx_android.shared.Theme
import com.orbynx.orbynx_android.shared.ThemePalette

/**
 * A Mac with the palette on its screen: a laptop, or a display on a stand.
 *
 * @param isOn a screen that is off is dark, for a Mac that isn't connected.
 */
@Composable
fun MacDrawing(width: Dp, isPortable: Boolean, isOn: Boolean, modifier: Modifier = Modifier) {
    val palette = Theme.palette
    Canvas(modifier.width(width).aspectRatio(if (isPortable) 1.62f else 1.42f)) {
        if (isPortable) drawLaptop(palette, isOn) else drawDisplay(palette, isOn)
    }
}

private val metalLight = Color(0xFFE6E8EC)
private val metalDark = Color(0xFF9A9FA9)
private val glass = Color(0xFF08090B)

private fun DrawScope.drawLaptop(palette: ThemePalette, isOn: Boolean) {
    val lid = Rect(Offset(size.width * 0.105f, 0f), Size(size.width * 0.79f, size.height * 0.9f))
    drawScreen(lid, size.width * 0.032f, size.width * 0.014f, palette, isOn)
    // The notch of its camera.
    val notch = Size(size.width * 0.085f, size.height * 0.032f)
    drawRoundRect(glass, Offset(center.x - notch.width / 2, size.width * 0.010f), notch, CornerRadius(notch.height * 0.5f))
    // The half with the keyboard, seen from the front.
    val top = size.height * 0.9f
    val deck = Path().apply {
        moveTo(0f, top)
        lineTo(size.width, top)
        lineTo(size.width, top + size.height * 0.035f)
        quadraticTo(size.width * 0.985f, size.height, size.width * 0.93f, size.height)
        lineTo(size.width * 0.07f, size.height)
        quadraticTo(size.width * 0.015f, size.height, 0f, top + size.height * 0.035f)
        close()
    }
    drawPath(deck, Brush.verticalGradient(listOf(metalLight, metalDark), top, size.height))
    drawRoundRect(
        metalDark.copy(alpha = 0.75f), Offset(center.x - size.width * 0.075f, top), Size(size.width * 0.15f, size.height * 0.028f),
        CornerRadius(size.height * 0.014f),
    )
}

private fun DrawScope.drawDisplay(palette: ThemePalette, isOn: Boolean) {
    val screen = Rect(Offset(size.width * 0.04f, 0f), Size(size.width * 0.92f, size.height * 0.8f))
    drawRect(
        Brush.verticalGradient(listOf(metalDark, metalLight), size.height * 0.78f, size.height * 0.95f),
        Offset(center.x - size.width * 0.1f, size.height * 0.78f), Size(size.width * 0.2f, size.height * 0.19f),
    )
    drawRoundRect(
        Brush.verticalGradient(listOf(metalLight, metalDark), size.height * 0.95f, size.height),
        Offset(center.x - size.width * 0.17f, size.height * 0.95f), Size(size.width * 0.34f, size.height * 0.05f), CornerRadius(size.height * 0.02f),
    )
    drawScreen(screen, size.width * 0.03f, size.width * 0.018f, palette, isOn)
}

/** Glass with a wallpaper of the Orbynx orbits. */
private fun DrawScope.drawScreen(outer: Rect, radius: Float, border: Float, palette: ThemePalette, isOn: Boolean) {
    drawRoundRect(metalDark, outer.topLeft - Offset(1f, 1f), Size(outer.width + 2, outer.height + 2), CornerRadius(radius + 1))
    drawRoundRect(glass, outer.topLeft, outer.size, CornerRadius(radius))
    val inner = Rect(outer.left + border, outer.top + border, outer.right - border, outer.bottom - border)
    val shape = Path().apply { addRoundRect(RoundRect(inner, CornerRadius(radius - border * 0.6f))) }
    clipPath(shape) {
        val deep = lerp(palette.secondary, Color.Black, if (palette.isDark) 0.72f else 0.35f)
        val strength = if (isOn) 1f else 0.16f
        drawRect(Brush.linearGradient(listOf(deep, lerp(deep, palette.primary, 0.45f)), inner.topLeft, inner.bottomRight), inner.topLeft, inner.size, alpha = strength)
        drawRect(
            Brush.radialGradient(listOf(palette.highlight.copy(alpha = 0.55f), Color.Transparent), Offset(inner.right - inner.width * 0.2f, inner.top), inner.width * 0.75f),
            inner.topLeft, inner.size, alpha = strength,
        )
        val middle = inner.center
        for ((turn, scale) in listOf(-24f to 0.62f, 34f to 0.5f)) rotate(turn, middle) {
            val box = Size(inner.height * scale * 1.7f, inner.height * scale * 0.66f)
            drawOval(
                Brush.horizontalGradient(listOf(palette.highlight, palette.highlight.copy(alpha = 0.1f)), middle.x - box.width / 2, middle.x + box.width / 2),
                Offset(middle.x - box.width / 2, middle.y - box.height / 2), box, alpha = strength, style = Stroke(size.width * 0.005f),
            )
        }
        drawCircle(
            Brush.radialGradient(
                listOf(lerp(palette.highlight, Color.White, 0.7f), palette.highlight), middle - Offset(inner.height * 0.04f, inner.height * 0.05f), inner.height * 0.17f,
            ),
            inner.height * 0.1f, middle, alpha = strength,
        )
        // Light from a window falls on the glass.
        val shine = Path().apply {
            moveTo(inner.left + inner.width * 0.52f, inner.top)
            lineTo(inner.right, inner.top)
            lineTo(inner.right, inner.bottom)
            lineTo(inner.left + inner.width * 0.82f, inner.bottom)
            close()
        }
        drawPath(shine, Color.White.copy(alpha = 0.05f))
    }
}
