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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The standard white card: rounded, hairline border, soft shadow. */
@Composable
fun Modifier.card(cornerRadius: Dp = 22.dp, elevation: Dp = 10.dp): Modifier {
    val shape = RoundedCornerShape(cornerRadius)
    val shadow = Theme.palette.ink.copy(alpha = 0.18f)
    return shadow(elevation, shape, ambientColor = shadow, spotColor = shadow)
        .background(Theme.canvas, shape)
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
            .shadow(14.dp, CircleShape, ambientColor = palette.primary.copy(alpha = 0.5f), spotColor = palette.primary.copy(alpha = 0.5f))
            .background(palette.gradient, CircleShape)
            .background(Brush.verticalGradient(0f to Color.White.copy(alpha = 0.18f), 0.5f to Color.Transparent), CircleShape)
            .clip(CircleShape)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .heightIn(min = 54.dp)
            .padding(horizontal = 26.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.size(19.dp), tint = Color.White)
        Text(text, style = Theme.title, color = Color.White)
    }
}

/** A quiet, outlined secondary action. */
@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Theme.palette.ink) {
    Row(
        modifier
            .clip(CircleShape)
            .background(Theme.canvas)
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
                else Modifier.background(Theme.canvas).border(1.dp, Theme.hairline, CircleShape),
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(painterResource(icon), description, Modifier.size(20.dp), tint = tint) }
}

/** An icon on the palette's pale tint. */
@Composable
fun IconTile(@DrawableRes icon: Int, modifier: Modifier = Modifier, size: Dp = 48.dp, tint: Color = Theme.palette.primary) {
    val shape = RoundedCornerShape(size * 0.29f)
    Box(
        modifier
            .size(size)
            .background(Theme.palette.wash, shape)
            .border(1.dp, Theme.palette.primary.copy(alpha = 0.08f), shape),
        contentAlignment = Alignment.Center,
    ) { Icon(painterResource(icon), null, Modifier.size(size * 0.46f), tint = tint) }
}

/** A colored dot and a short label. */
@Composable
fun StatusPill(text: String, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier
            .background(color.copy(alpha = 0.09f), CircleShape)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).background(color, CircleShape))
        Text(text, style = Theme.caption, color = Theme.palette.ink, maxLines = 1)
    }
}
