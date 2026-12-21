package com.profilemanager

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * v0.7.0 unified design system.
 *
 * One coherent palette for the whole app: every Material 3 role is derived
 * from the user's chosen accent so containers, selections and dialogs never
 * fall back to the baseline purple. Dark mode lightens the accent so accent
 * text/icons keep readable contrast on dark surfaces; onPrimary is chosen
 * by luminance so light accents get dark text.
 */
object AppDesign {
    // Spacing / radius tokens (use these instead of one-off values).
    val ScreenPadding = 16.dp
    val CardRadius = 16.dp
    val ChipRadius = 12.dp
    val DialogRadius = 20.dp
    val MinTouchTarget = 48.dp

    val Shapes = Shapes(
        extraSmall = RoundedCornerShape(8.dp),
        small = RoundedCornerShape(12.dp),
        medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(20.dp),
        extraLarge = RoundedCornerShape(28.dp)
    )

    // Burmese script needs extra line height; keep the M3 scale but loosen
    // line heights slightly so stacked Burmese glyphs never clip.
    val Typography = Typography(
        titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold),
        titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
        titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
        bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 25.sp),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
        bodySmall = TextStyle(fontSize = 12.5.sp, lineHeight = 19.sp),
        labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
        labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
        labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)
    )

    private fun mix(a: Color, b: Color, fraction: Float): Color = Color(
        red = a.red + (b.red - a.red) * fraction,
        green = a.green + (b.green - a.green) * fraction,
        blue = a.blue + (b.blue - a.blue) * fraction,
        alpha = 1f
    )

    private fun onColorFor(background: Color): Color =
        if (background.luminance() > 0.45f) Color(0xFF10141D) else Color.White

    fun colorScheme(dark: Boolean, accent: Color): ColorScheme {
        return if (dark) {
            val primary = mix(accent, Color.White, 0.35f)
            darkColorScheme(
                primary = primary,
                onPrimary = onColorFor(primary),
                primaryContainer = mix(accent, Color(0xFF10141D), 0.62f),
                onPrimaryContainer = mix(accent, Color.White, 0.72f),
                secondary = Color(0xFF57C7B8),
                onSecondary = Color(0xFF06231F),
                secondaryContainer = Color(0xFF123B36),
                onSecondaryContainer = Color(0xFFB9EDE4),
                tertiary = Color(0xFFF2B879),
                onTertiary = Color(0xFF3A2405),
                tertiaryContainer = Color(0xFF4A3312),
                onTertiaryContainer = Color(0xFFFFE3C2),
                background = Color(0xFF10141D),
                onBackground = Color(0xFFE8EDF5),
                surface = Color(0xFF171D28),
                onSurface = Color(0xFFE8EDF5),
                surfaceVariant = Color(0xFF252D3A),
                onSurfaceVariant = Color(0xFFAEB9CA),
                surfaceContainerLowest = Color(0xFF0B0F16),
                surfaceContainerLow = Color(0xFF141A24),
                surfaceContainer = Color(0xFF1B2230),
                surfaceContainerHigh = Color(0xFF222B3B),
                surfaceContainerHighest = Color(0xFF2A3447),
                outline = Color(0xFF46536A),
                outlineVariant = Color(0xFF333E52),
                error = Color(0xFFFFB4AB),
                onError = Color(0xFF690005),
                errorContainer = Color(0xFF93000A),
                onErrorContainer = Color(0xFFFFDAD6),
                inverseSurface = Color(0xFFE8EDF5),
                inverseOnSurface = Color(0xFF1B2230),
                inversePrimary = accent,
                scrim = Color.Black
            )
        } else {
            lightColorScheme(
                primary = accent,
                onPrimary = onColorFor(accent),
                primaryContainer = mix(accent, Color.White, 0.82f),
                onPrimaryContainer = mix(accent, Color.Black, 0.45f),
                secondary = Color(0xFF0B7A6E),
                onSecondary = Color.White,
                secondaryContainer = Color(0xFFCDEEE7),
                onSecondaryContainer = Color(0xFF06332D),
                tertiary = Color(0xFF9A5B13),
                onTertiary = Color.White,
                tertiaryContainer = Color(0xFFFFE3C2),
                onTertiaryContainer = Color(0xFF3A2405),
                background = Color(0xFFF4F7FB),
                onBackground = Color(0xFF172033),
                surface = Color.White,
                onSurface = Color(0xFF172033),
                surfaceVariant = Color(0xFFEDF2F8),
                onSurfaceVariant = Color(0xFF52637A),
                surfaceContainerLowest = Color.White,
                surfaceContainerLow = Color(0xFFF7FAFD),
                surfaceContainer = Color(0xFFF0F4F9),
                surfaceContainerHigh = Color(0xFFE8EEF6),
                surfaceContainerHighest = Color(0xFFDEE7F2),
                outline = Color(0xFFB9C6D8),
                outlineVariant = Color(0xFFD8E0EB),
                error = Color(0xFFBA1A1A),
                onError = Color.White,
                errorContainer = Color(0xFFFFDAD6),
                onErrorContainer = Color(0xFF410002),
                inverseSurface = Color(0xFF1B2230),
                inverseOnSurface = Color(0xFFE8EDF5),
                inversePrimary = mix(accent, Color.White, 0.45f),
                scrim = Color.Black
            )
        }
    }
}
