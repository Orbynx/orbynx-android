package com.orbynx.orbynx_android.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.shared.OrbitMark
import com.orbynx.orbynx_android.shared.RoundIconButton
import com.orbynx.orbynx_android.shared.Theme
import com.orbynx.orbynx_android.shared.ThemePalette
import com.orbynx.orbynx_android.shared.card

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
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            for (palette in ThemePalette.all) ThemeCard(palette, palette == selected) { onSelect(palette) }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ThemeCard(palette: ThemePalette, selected: Boolean, onSelect: () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .card()
            .then(if (selected) Modifier.border(2.dp, palette.primary, shape) else Modifier)
            .selectable(selected, role = Role.RadioButton, onClick = onSelect),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(Brush.linearGradient(listOf(palette.wash, palette.wash.copy(alpha = 0.3f))))
                .padding(18.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OrbitMark(76.dp, animated = selected, palette = palette)
            Text(
                "Link to Mac",
                Modifier.background(palette.gradient, CircleShape).padding(horizontal = 16.dp, vertical = 9.dp),
                style = Theme.caption,
                color = Color.White,
            )
            Spacer(Modifier.weight(1f))
            AnimatedVisibility(selected, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
                Box(Modifier.size(26.dp).background(palette.gradient, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_check), null, Modifier.size(15.dp), tint = Color.White)
                }
            }
        }
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(palette.name, style = Theme.title, color = palette.ink)
                Text(palette.summary, style = Theme.caption, color = Theme.secondaryInk)
            }
            Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                for (color in listOf(palette.primary, palette.highlight, palette.wash)) {
                    Box(Modifier.size(22.dp).background(color, CircleShape).border(2.dp, Color.White, CircleShape))
                }
            }
        }
    }
}
