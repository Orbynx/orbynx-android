package com.orbynx.orbynx_android.shared

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One selectable look. The same palettes, ids and colors as the Mac app. */
@Immutable
data class ThemePalette(
    /** Saved on the phone. Never rename an existing id. */
    val id: String,
    val name: String,
    val summary: String,
    /** Main fill: buttons and the logo core. */
    val primary: Color,
    /** Gradient partner of [primary]. */
    val secondary: Color,
    /** Detail color: second orbit, scanner frame. */
    val highlight: Color,
    /** Pale tint behind icons. */
    val wash: Color,
    /** Text color. */
    val ink: Color,
) {
    val gradient: Brush get() = Brush.linearGradient(listOf(primary, secondary))

    companion object {
        /** In gallery order. The first is the default. */
        val all = listOf(
            ThemePalette(
                "obsidian", "Obsidian", "Near-black with champagne gold",
                Color(0xFF1A1C22), Color(0xFF3B3E47), Color(0xFFC2A06E), Color(0xFFF6F1E8), Color(0xFF111318),
            ),
            ThemePalette(
                "emerald", "Emerald", "Deep green, calm and secure",
                Color(0xFF0E7A57), Color(0xFF064E3B), Color(0xFF34D399), Color(0xFFE7F4EE), Color(0xFF0F1A16),
            ),
            ThemePalette(
                "sapphire", "Sapphire", "Midnight navy to bright blue",
                Color(0xFF2563EB), Color(0xFF1E3A8A), Color(0xFF38BDF8), Color(0xFFEAF1FE), Color(0xFF0B1220),
            ),
            ThemePalette(
                "copper", "Copper", "Warm, earthy and crafted",
                Color(0xFFC2612F), Color(0xFF8A3A17), Color(0xFFE9A46A), Color(0xFFFBEFE7), Color(0xFF1C1410),
            ),
        )

        /** An unknown or missing id gives the default. */
        fun named(id: String?): ThemePalette = all.firstOrNull { it.id == id } ?: all.first()
    }
}

/** The palette in use, saved across launches. */
class ThemeStore(context: Context) {
    private val preferences = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    private val _palette = MutableStateFlow(ThemePalette.named(preferences.getString(KEY, null)))
    val palette: StateFlow<ThemePalette> = _palette.asStateFlow()

    fun select(palette: ThemePalette) {
        _palette.value = palette
        preferences.edit().putString(KEY, palette.id).apply()
    }

    private companion object {
        const val KEY = "orbynx.theme"
    }
}

val LocalPalette = staticCompositionLocalOf { ThemePalette.all.first() }

/** Design tokens. Light only: neutrals and status colors are the same in every palette. */
object Theme {
    val palette: ThemePalette
        @Composable @ReadOnlyComposable get() = LocalPalette.current

    val canvas = Color.White
    val secondaryInk = Color(0xFF6B7080)
    val tertiaryInk = Color(0xFF80838F)
    val hairline = Color(0xFFE9EBEE)
    val subtleSurface = Color(0xFFF8F9FA)

    val success = Color(0xFF0F9E6B)
    val warning = Color(0xFFE0800D)
    val danger = Color(0xFFDB3D47)

    val display = TextStyle(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.02).em)
    val headline = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.01).em)
    val title = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 15.sp, lineHeight = 22.sp)
    val caption = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium)
    val code = TextStyle(fontSize = 40.sp, lineHeight = 48.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    val mono = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, fontFamily = FontFamily.Monospace)
}
