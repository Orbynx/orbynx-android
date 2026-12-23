package com.orbynx.orbynx_android.shared

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

/**
 * What is behind every screen. In dark palettes, their colors glow from two
 * corners, so that the cards seem to float over something.
 */
@Composable
fun Modifier.backdrop(palette: ThemePalette = Theme.palette): Modifier {
    val canvas = palette.tones.canvas
    if (!palette.isDark) return background(canvas)
    return drawBehind {
        drawRect(canvas)
        fun glow(color: Color, alpha: Float, middle: Offset, radius: Float) = drawRect(
            Brush.radialGradient(
                0f to color.copy(alpha = alpha), 0.45f to color.copy(alpha = alpha * 0.35f), 1f to Color.Transparent,
                center = middle, radius = radius,
            ),
        )
        glow(palette.primary, 0.17f, Offset(size.width * 0.95f, 0f), size.maxDimension * 0.55f)
        glow(palette.highlight, 0.09f, Offset(0f, size.height), size.maxDimension * 0.5f)
    }
}

/** A colored light around something in dark palettes, in place of the shadow it has in light ones. */
fun Modifier.glow(shape: Shape, color: Color, radius: Dp, offset: Dp = 0.dp): Modifier =
    dropShadow(shape, Shadow(radius = radius, color = color, offset = DpOffset(0.dp, offset)))

/** The standard card: rounded, hairline border, soft shadow. In dark palettes, light falls on it from above. */
@Composable
fun Modifier.card(cornerRadius: Dp = 22.dp, elevation: Dp = 10.dp): Modifier {
    val shape = RoundedCornerShape(cornerRadius)
    val surface = Theme.surface
    if (Theme.palette.isDark) {
        val hairline = Theme.hairline
        return glow(shape, Color.Black.copy(alpha = 0.45f), radius = 18.dp, offset = 8.dp)
            .background(Brush.verticalGradient(listOf(lerp(surface, Color.White, 0.045f), surface)), shape)
            .border(1.dp, Brush.verticalGradient(listOf(lerp(hairline, Color.White, 0.14f), hairline)), shape)
            .clip(shape)
    }
    val shadow = Theme.palette.ink.copy(alpha = 0.18f)
    return shadow(elevation, shape, ambientColor = shadow, spotColor = shadow)
        .background(surface, shape)
        .border(1.dp, Theme.hairline, shape)
        .clip(shape)
}

/** The filled gradient call to action. */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
) {
    val palette = Theme.palette
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, spring(dampingRatio = 0.6f, stiffness = 600f), label = "press")
    Row(
        modifier
            .scale(scale)
            .then(
                if (palette.isDark) Modifier.glow(CircleShape, palette.primary.copy(alpha = if (pressed) 0.55f else 0.34f), radius = 22.dp, offset = 4.dp)
                else Modifier.shadow(14.dp, CircleShape, ambientColor = palette.primary.copy(alpha = 0.5f), spotColor = palette.primary.copy(alpha = 0.5f)),
            )
            .background(palette.gradient, CircleShape)
            .background(Brush.verticalGradient(0f to Color.White.copy(alpha = 0.18f), 0.5f to Color.Transparent), CircleShape)
            .clip(CircleShape)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .heightIn(min = 54.dp)
            .padding(horizontal = 26.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.size(19.dp), tint = Theme.onAccent)
        Text(text, style = Theme.title, color = Theme.onAccent)
    }
}

/** A quiet, outlined secondary action. */
@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Theme.palette.ink) {
    Row(
        modifier
            .clip(CircleShape)
            .background(Theme.surface)
            .border(1.dp, Theme.hairline, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) { Text(text, style = Theme.title, color = color) }
}

/** A round icon button with a 48 dp touch target. */
@Composable
fun RoundIconButton(
    @DrawableRes icon: Int,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Theme.palette.ink,
    background: Brush? = null,
) {
    Box(
        modifier
            .size(48.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(CircleShape)
            .then(
                if (background != null) Modifier.background(background)
                else Modifier.background(Theme.surface).border(1.dp, Theme.hairline, CircleShape),
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(painterResource(icon), description, Modifier.size(20.dp), tint = tint) }
}

/** An icon on the palette's tint. */
@Composable
fun IconTile(@DrawableRes icon: Int, modifier: Modifier = Modifier, size: Dp = 48.dp, tint: Color = Theme.palette.primary) {
    val shape = RoundedCornerShape(size * 0.29f)
    Box(
        modifier
            .size(size)
            .background(Theme.palette.wash, shape)
            .border(1.dp, Theme.palette.primary.copy(alpha = if (Theme.palette.isDark) 0.22f else 0.08f), shape),
        contentAlignment = Alignment.Center,
    ) { Icon(painterResource(icon), null, Modifier.size(size * 0.46f), tint = tint) }
}

/** A colored dot and a short label. */
@Composable
fun StatusPill(text: String, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier
            .background(color.copy(alpha = if (Theme.palette.isDark) 0.15f else 0.09f), CircleShape)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val glow = if (Theme.palette.isDark) Modifier.glow(CircleShape, color.copy(alpha = 0.8f), radius = 6.dp) else Modifier
        Box(glow.size(7.dp).background(color, CircleShape))
        Text(text, style = Theme.caption, color = Theme.palette.ink, maxLines = 1)
    }
}
