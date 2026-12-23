package com.orbynx.orbynx_android.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.shared.OrbitMark
import com.orbynx.orbynx_android.shared.RoundIconButton
import com.orbynx.orbynx_android.shared.Theme
import com.orbynx.orbynx_android.shared.ThemePalette
import com.orbynx.orbynx_android.shared.backdrop
import com.orbynx.orbynx_android.shared.glow

/** Every palette in a live preview. Choosing one applies and saves it right away. */
@Composable
fun ThemesScreen(selected: ThemePalette, onSelect: (ThemePalette) -> Unit, onClose: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 12.dp),
    ) {
        RoundIconButton(R.drawable.ic_back, "Back", onClose)
        Spacer(Modifier.height(24.dp))
        Text("Themes", style = Theme.display, color = Theme.palette.ink)
        Spacer(Modifier.height(8.dp))
        Text("Pick the look of Orbynx. The same themes are on your Mac.", style = Theme.body, color = Theme.secondaryInk)
        Spacer(Modifier.height(24.dp))
        val (dark, light) = ThemePalette.all.partition { it.isDark }
        ThemeGroup("Dark", dark, selected, onSelect)
        Spacer(Modifier.height(28.dp))
        ThemeGroup("Light", light, selected, onSelect)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ThemeGroup(title: String, palettes: List<ThemePalette>, selected: ThemePalette, onSelect: (ThemePalette) -> Unit) {
    Text(title, Modifier.semantics { heading() }, style = Theme.title, color = Theme.palette.ink)
    Spacer(Modifier.height(12.dp))
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        for (pair in palettes.chunked(2)) {
            // Both as tall as the one with more text.
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                for (palette in pair) {
                    ThemeCard(palette, palette == selected, Modifier.weight(1f).fillMaxHeight()) { onSelect(palette) }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** A small piece of the app in the colors of [palette], whatever the current one is. */
@Composable
private fun ThemeCard(palette: ThemePalette, selected: Boolean, modifier: Modifier, onSelect: () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    val border by animateColorAsState(if (selected) palette.primary else palette.tones.hairline, label = "border")
    Column(
        modifier
            .then(if (selected && palette.isDark) Modifier.glow(shape, palette.primary.copy(alpha = 0.28f), radius = 18.dp) else Modifier)
            .clip(shape)
            .background(palette.tones.surface)
            .border(if (selected) 2.dp else 1.dp, border, shape)
            .selectable(selected, role = Role.RadioButton, onClick = onSelect),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(112.dp)
                .then(
                    if (palette.isDark) Modifier.backdrop(palette)
                    else Modifier.background(Brush.linearGradient(listOf(palette.wash, palette.wash.copy(alpha = 0.3f)))),
                ),
            contentAlignment = Alignment.Center,
        ) {
            OrbitMark(80.dp, animated = selected, palette = palette)
            Check(palette, selected, Modifier.align(Alignment.TopEnd).padding(10.dp))
        }
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(palette.name, style = Theme.title, color = palette.ink)
            Text(palette.summary, style = Theme.caption, color = palette.tones.secondaryInk)
        }
    }
}

@Composable
private fun Check(palette: ThemePalette, isVisible: Boolean, modifier: Modifier) {
    AnimatedVisibility(isVisible, modifier, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
        Box(Modifier.size(24.dp).background(palette.gradient, CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_check), null, Modifier.size(14.dp), tint = palette.tones.onAccent)
        }
    }
}
