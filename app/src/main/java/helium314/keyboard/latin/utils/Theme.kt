// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

// Myna: the keyboard's settings wear Myna's colours (oat, ink, melon) and its typeface, not the phone's.
private val Oat = Color(0xFFF7F3EB)
private val Ink = Color(0xFF29231F)
private val Melon = Color(0xFFFF987C)

private val MynaLight = lightColorScheme(
    primary = Ink, onPrimary = Oat,
    primaryContainer = Melon, onPrimaryContainer = Ink,
    secondary = Ink, onSecondary = Oat,
    secondaryContainer = Color(0xFFFFD9CC), onSecondaryContainer = Ink,
    tertiary = Color(0xFFB8502F), onTertiary = Oat,
    tertiaryContainer = Color(0xFFFFD9CC), onTertiaryContainer = Ink,
    background = Oat, onBackground = Ink,
    surface = Oat, onSurface = Ink,
    surfaceVariant = Color(0xFFEAE3D5), onSurfaceVariant = Color(0xFF6B645D),
    surfaceContainerLowest = Color(0xFFFFFEFB), surfaceContainerLow = Color(0xFFFBF8F1),
    surfaceContainer = Color(0xFFF2EDE2), surfaceContainerHigh = Color(0xFFEDE7DB),
    surfaceContainerHighest = Color(0xFFEAE3D5),
    surfaceTint = Ink, outline = Color(0xFF9C9388), outlineVariant = Color(0xFFD6CEC0),
    inverseSurface = Ink, inverseOnSurface = Oat, inversePrimary = Melon,
)

private val MynaDark = darkColorScheme(
    primary = Melon, onPrimary = Ink,
    primaryContainer = Color(0xFF6B3F31), onPrimaryContainer = Oat,
    secondary = Melon, onSecondary = Ink,
    secondaryContainer = Color(0xFF4A3D36), onSecondaryContainer = Oat,
    tertiary = Melon, onTertiary = Ink,
    tertiaryContainer = Color(0xFF4A3D36), onTertiaryContainer = Oat,
    background = Color(0xFF1E1A17), onBackground = Oat,
    surface = Color(0xFF1E1A17), onSurface = Oat,
    surfaceVariant = Color(0xFF3A322D), onSurfaceVariant = Color(0xFFA59D94),
    surfaceContainerLowest = Color(0xFF181412), surfaceContainerLow = Color(0xFF24201C),
    surfaceContainer = Color(0xFF2B2521), surfaceContainerHigh = Color(0xFF332C27),
    surfaceContainerHighest = Color(0xFF3A322D),
    surfaceTint = Melon, outline = Color(0xFF857C73), outlineVariant = Color(0xFF4A413B),
    inverseSurface = Oat, inverseOnSurface = Ink, inversePrimary = Ink,
)

@OptIn(ExperimentalTextApi::class)
private val Bricolage = FontFamily(listOf(400, 500, 600, 700).map {
    Font(com.aniket.voicebubble.R.font.bricolage, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
})

private fun TextStyle.myna(bold: Boolean = false) =
    copy(fontFamily = Bricolage, fontWeight = if (bold) FontWeight.Bold else fontWeight)

@Composable
fun Theme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val m = Typography()
    MaterialTheme(
        colorScheme = if (dark) MynaDark else MynaLight,
        typography = Typography(
            displayLarge = m.displayLarge.myna(), displayMedium = m.displayMedium.myna(), displaySmall = m.displaySmall.myna(),
            headlineLarge = m.headlineLarge.myna(), headlineMedium = m.headlineMedium.myna(), headlineSmall = m.headlineSmall.myna(),
            titleLarge = m.titleLarge.myna(bold = true), titleMedium = m.titleMedium.myna(bold = true), titleSmall = m.titleSmall.myna(bold = true),
            bodyLarge = m.bodyLarge.myna(), bodyMedium = m.bodyMedium.myna(), bodySmall = m.bodySmall.myna(),
            labelLarge = m.labelLarge.myna(), labelMedium = m.labelMedium.myna(), labelSmall = m.labelSmall.myna(),
        ),
        content = content
    )
}

const val previewDark = true
