package com.orbynx.orbynx_android.shared

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * How full something is, from 0 to 1. The track has the color of the filling,
 * only fainter. It says nothing by itself: the value is always next to it.
 */
@Composable
fun Meter(value: Float, modifier: Modifier = Modifier, color: Color = Theme.palette.primary, thickness: Dp = 7.dp, track: Color = color.copy(alpha = 0.16f)) {
    val still = reduceMotion()
    val shown = remember { Animatable(if (still) value else 0f) }
    LaunchedEffect(value) {
        if (still) shown.snapTo(value) else shown.animateTo(value, spring(Spring.DampingRatioNoBouncy, Spring.StiffnessLow))
    }
    Canvas(modifier.fillMaxWidth().height(thickness)) {
        val round = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = round)
        // A little is still seen, and never narrower than it is high.
        if (shown.value > 0.001f) drawRoundRect(color, size = Size(maxOf(size.height, size.width * shown.value.coerceIn(0f, 1f)), size.height), cornerRadius = round)
    }
}
