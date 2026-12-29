package com.orbynx.orbynx_android.shared

import android.content.Context
import androidx.annotation.StyleRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.orbynx.orbynx_android.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The colors of a palette that are not its accent. Every light palette shares [Light]. */
@Immutable
data class ThemeTones(
    val isDark: Boolean,
    /** Behind everything. */
    val canvas: Color,
    /** Cards, dialogs and quiet buttons. Lighter than a dark canvas, because shadows hardly show on it. */
    val surface: Color,
    val subtleSurface: Color,
    val hairline: Color,
    val secondaryInk: Color,
    val tertiaryInk: Color,
    /** Text and icons on the accent gradient. */
    val onAccent: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
) {
    companion object {
        val Light = ThemeTones(
            isDark = false,
            canvas = Color.White, surface = Color.White, subtleSurface = Color(0xFFF8F9FA), hairline = Color(0xFFE9EBEE),
            secondaryInk = Color(0xFF6B7080), tertiaryInk = Color(0xFF80838F), onAccent = Color.White,
            success = Color(0xFF0F9E6B), warning = Color(0xFFE0800D), danger = Color(0xFFDB3D47),
        )

        /** The status colors are the same in every dark palette, and brighter than the light ones. */
        fun dark(
            canvas: Long, surface: Long, subtleSurface: Long, hairline: Long,
            secondaryInk: Long, tertiaryInk: Long, onAccent: Long,
        ) = ThemeTones(
            isDark = true,
            Color(canvas), Color(surface), Color(subtleSurface), Color(hairline),
            Color(secondaryInk), Color(tertiaryInk), Color(onAccent),
            success = Color(0xFF3DDC97), warning = Color(0xFFFFB454), danger = Color(0xFFFF7B83),
        )
    }
}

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
    /** Tint behind icons. */
    val wash: Color,
    /** Text color. */
    val ink: Color,
    val tones: ThemeTones = ThemeTones.Light,
    /** The window before Compose draws, and the system's launch screen. Its color is the canvas. */
    @param:StyleRes val windowTheme: Int = R.style.Theme_Orbynx,
) {
    val isDark: Boolean get() = tones.isDark
    val gradient: Brush get() = Brush.linearGradient(listOf(primary, secondary))

    companion object {
        /** In gallery order, the light ones first. The first is the default. */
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
            ThemePalette(
                "eclipse", "Eclipse", "True black with a golden corona",
                Color(0xFFE6C78F), Color(0xFFC49C5E), Color(0xFFF9E3B8), Color(0xFF241E14), Color(0xFFF6F2EA),
                ThemeTones.dark(0xFF000000, 0xFF0F0F11, 0xFF19191C, 0xFF2A2A2F, 0xFFA9A6A1, 0xFF85827D, 0xFF1A1306),
                R.style.Theme_Orbynx_Dark_Eclipse,
            ),
            ThemePalette(
                "graphite", "Graphite", "Soft gray with cool silver",
                Color(0xFFC6D3E3), Color(0xFF90A5C0), Color(0xFF7FD4EA), Color(0xFF2B333E), Color(0xFFEFF2F6),
                ThemeTones.dark(0xFF15171B, 0xFF1E2126, 0xFF282C33, 0xFF373D46, 0xFFABB2BD, 0xFF8D94A0, 0xFF11151B),
                R.style.Theme_Orbynx_Dark_Graphite,
            ),
            ThemePalette(
                "midnight", "Midnight", "Deep navy with electric blue",
                Color(0xFF78AEFF), Color(0xFF4F80F2), Color(0xFF4FE0F5), Color(0xFF14274D), Color(0xFFEAF0FC),
                ThemeTones.dark(0xFF070C18, 0xFF0E1729, 0xFF16213A, 0xFF24345A, 0xFF9FAECA, 0xFF7F8FAE, 0xFF040E26),
                R.style.Theme_Orbynx_Dark_Midnight,
            ),
            ThemePalette(
                "aurora", "Aurora", "Northern lights over dark pines",
                Color(0xFF45E3AC), Color(0xFF22B5A5), Color(0xFFA894FF), Color(0xFF0F3029), Color(0xFFE8F7F1),
                ThemeTones.dark(0xFF04100D, 0xFF0A1B17, 0xFF112722, 0xFF1F3C35, 0xFF9ABAB0, 0xFF789A8F, 0xFF02201A),
                R.style.Theme_Orbynx_Dark_Aurora,
            ),
            ThemePalette(
                "nebula", "Nebula", "Violet space with a pink glow",
                Color(0xFFBC9BFF), Color(0xFF8F70F7), Color(0xFFFF7FC8), Color(0xFF2B1E4D), Color(0xFFF4EFFD),
                ThemeTones.dark(0xFF0D0819, 0xFF171029, 0xFF21183B, 0xFF372A57, 0xFFB3A7CC, 0xFF9387AE, 0xFF150730),
                R.style.Theme_Orbynx_Dark_Nebula,
            ),
            ThemePalette(
                "ember", "Ember", "Glowing coals on warm charcoal",
                Color(0xFFFF9F63), Color(0xFFF26B40), Color(0xFFFFD36B), Color(0xFF3B2116), Color(0xFFFCF0E9),
                ThemeTones.dark(0xFF120B08, 0xFF1D1411, 0xFF2A1D18, 0xFF442F26, 0xFFC7ADA0, 0xFFA0887C, 0xFF250C02),
                R.style.Theme_Orbynx_Dark_Ember,
            ),
        )

        /** An unknown or missing id gives the default. */
        fun named(id: String?): ThemePalette = all.firstOrNull { it.id == id } ?: all.first()
    }
}

/** The palette on the way from [from] to [to]. Everything that isn't a color is already that of [to]. */
private fun mix(from: ThemePalette, to: ThemePalette, fraction: Float): ThemePalette {
    if (fraction >= 1f) return to
    fun of(color: (ThemePalette) -> Color) = lerp(color(from), color(to), fraction)
    return to.copy(
        primary = of { it.primary },
        secondary = of { it.secondary },
        highlight = of { it.highlight },
        wash = of { it.wash },
        ink = of { it.ink },
        tones = to.tones.copy(
            canvas = of { it.tones.canvas },
            surface = of { it.tones.surface },
            subtleSurface = of { it.tones.subtleSurface },
            hairline = of { it.tones.hairline },
            secondaryInk = of { it.tones.secondaryInk },
            tertiaryInk = of { it.tones.tertiaryInk },
            onAccent = of { it.tones.onAccent },
            success = of { it.tones.success },
            warning = of { it.tones.warning },
            danger = of { it.tones.danger },
        ),
    )
}

/** Fades to a newly selected palette, so that the screen doesn't flash between light and dark. */
@Composable
fun animatedPalette(target: ThemePalette): ThemePalette {
    val still = reduceMotion()
    var from by remember { mutableStateOf(target) }
    var shown by remember { mutableStateOf(target) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(target) {
        if (shown == target) return@LaunchedEffect
        from = shown
        if (!still) {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(380)) { shown = mix(from, target, value) }
        }
        shown = target
    }
    return shown
}

/** Everything on the screen is in one. */
@Composable
fun OrbynxTheme(palette: ThemePalette, content: @Composable () -> Unit) {
    val tones = palette.tones
    val colors = (if (palette.isDark) darkColorScheme() else lightColorScheme()).copy(
        primary = palette.primary,
        onPrimary = tones.onAccent,
        onSurface = palette.ink,
        onSurfaceVariant = tones.secondaryInk,
        surface = tones.surface,
        background = tones.canvas,
        surfaceContainerHigh = tones.surface,
    )
    CompositionLocalProvider(LocalPalette provides palette) { MaterialTheme(colors, content = content) }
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

/** Design tokens. The colors are those of the palette in use. */
object Theme {
    val palette: ThemePalette
        @Composable @ReadOnlyComposable get() = LocalPalette.current
    private val tones: ThemeTones
        @Composable @ReadOnlyComposable get() = LocalPalette.current.tones

    val canvas: Color @Composable @ReadOnlyComposable get() = tones.canvas
    val surface: Color @Composable @ReadOnlyComposable get() = tones.surface
    val subtleSurface: Color @Composable @ReadOnlyComposable get() = tones.subtleSurface
    val hairline: Color @Composable @ReadOnlyComposable get() = tones.hairline
    val secondaryInk: Color @Composable @ReadOnlyComposable get() = tones.secondaryInk
    val tertiaryInk: Color @Composable @ReadOnlyComposable get() = tones.tertiaryInk
    val onAccent: Color @Composable @ReadOnlyComposable get() = tones.onAccent

    val success: Color @Composable @ReadOnlyComposable get() = tones.success
    val warning: Color @Composable @ReadOnlyComposable get() = tones.warning
    val danger: Color @Composable @ReadOnlyComposable get() = tones.danger

    val display = TextStyle(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.02).em)
    val headline = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.01).em)
    /** A value on the dashboard. All digits are equally wide, so that it doesn't shake while it changes. */
    val figure = TextStyle(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.02).em, fontFeatureSettings = "tnum")
    val title = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 15.sp, lineHeight = 22.sp)
    val caption = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium)
    /** Above a group of rows. */
    val label = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
    val code = TextStyle(fontSize = 40.sp, lineHeight = 48.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    val mono = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, fontFamily = FontFamily.Monospace)
}
