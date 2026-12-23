package com.orbynx.orbynx_android.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orbynx.orbynx_android.shared.OrbitMark
import com.orbynx.orbynx_android.shared.Theme
import com.orbynx.orbynx_android.shared.backdrop
import com.orbynx.orbynx_android.shared.reduceMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The launch animation: the core grows in, the orbits draw, the name settles. */
@Composable
fun SplashScreen(onFinished: () -> Unit) {
    val finish by rememberUpdatedState(onFinished)
    val still = reduceMotion()
    val start = if (still) 1f else 0f
    val core = remember { Animatable(start) }
    val orbits = remember { Animatable(start) }
    val name = remember { Animatable(start) }
    val tagline = remember { Animatable(start) }

    LaunchedEffect(Unit) {
        if (still) {
            delay(700)
        } else {
            launch { core.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 90f)) }
            delay(150)
            launch { orbits.animateTo(1f, tween(1000, easing = FastOutSlowInEasing)) }
            delay(400)
            launch { name.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = 70f)) }
            delay(250)
            launch { tagline.animateTo(1f, tween(500)) }
            delay(1000)
        }
        finish()
    }

    val palette = Theme.palette
    Column(
        Modifier
            .fillMaxSize()
            .backdrop()
            .drawBehind {
                val middle = center - Offset(0f, 60.dp.toPx())
                val radius = 260.dp.toPx()
                val strength = if (palette.isDark) 1.8f else 1f
                val colors = listOf(palette.primary.copy(alpha = 0.10f * strength), palette.secondary.copy(alpha = 0.04f * strength), Color.Transparent)
                drawCircle(Brush.radialGradient(colors, middle, radius), radius, middle, alpha = core.value.coerceIn(0f, 1f))
            },
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        OrbitMark(
            176.dp,
            Modifier.graphicsLayer { alpha = core.value.coerceIn(0f, 1f) },
            orbitProgress = { orbits.value },
            coreScale = { 0.3f + 0.7f * core.value },
        )
        Spacer(Modifier.height(34.dp))
        Text(
            "Orbynx",
            Modifier.graphicsLayer {
                alpha = name.value.coerceIn(0f, 1f)
                translationY = (1 - name.value) * 16.dp.toPx()
            },
            style = Theme.display.copy(fontSize = 40.sp, lineHeight = 46.sp),
            color = palette.ink,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "Your devices, in one orbit.",
            Modifier.graphicsLayer {
                alpha = tagline.value
                translationY = (1 - tagline.value) * 8.dp.toPx()
            },
            style = Theme.body,
            color = Theme.secondaryInk,
        )
    }
}
