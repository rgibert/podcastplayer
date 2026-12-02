package ca.gibert.podcastplayer.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import ca.gibert.podcastplayer.data.settings.ThemeMode

// Accent colours come from the launcher icon gradient.
val Teal = Color(0xFF14B8A6)
val TealLight = Color(0xFF5EEAD4)
val Indigo = Color(0xFF4338CA)
val IndigoLight = Color(0xFFA5B4FC)

private val DarkColors = darkColorScheme(
    // White accents on dark surfaces; filled controls get dark content.
    primary = Color.White,
    onPrimary = Color(0xFF0B0F17),
    primaryContainer = Color(0xFF0F4F48),
    onPrimaryContainer = Color(0xFFB7F5EA),
    secondary = IndigoLight,
    onSecondary = Color(0xFF14104A),
    secondaryContainer = Color(0xFF2E2A7A),
    onSecondaryContainer = Color(0xFFE0E0FF),
    tertiary = Color(0xFFFDBA74),
    onTertiary = Color(0xFF3A1D00),
    background = Color(0xFF0B0F17),
    onBackground = Color(0xFFE6E9EF),
    surface = Color(0xFF0B0F17),
    onSurface = Color(0xFFE6E9EF),
    surfaceVariant = Color(0xFF1F2633),
    onSurfaceVariant = Color(0xFFA9B2C3),
    surfaceContainerLowest = Color(0xFF070A10),
    surfaceContainerLow = Color(0xFF10151F),
    surfaceContainer = Color(0xFF141A25),
    surfaceContainerHigh = Color(0xFF1A2130),
    surfaceContainerHighest = Color(0xFF222A3A),
    outline = Color(0xFF6B7587),
    outlineVariant = Color(0xFF2A3242),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF0E7C70),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB7F5EA),
    onPrimaryContainer = Color(0xFF00201C),
    secondary = Indigo,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E0FF),
    onSecondaryContainer = Color(0xFF14104A),
    tertiary = Color(0xFFC2410C),
    background = Color(0xFFF7F8FA),
    onBackground = Color(0xFF151A23),
    surface = Color(0xFFF7F8FA),
    onSurface = Color(0xFF151A23),
    surfaceVariant = Color(0xFFE3E7EE),
    onSurfaceVariant = Color(0xFF4A5363),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF1F3F6),
    surfaceContainer = Color(0xFFEBEEF2),
    surfaceContainerHigh = Color(0xFFE5E9EE),
    surfaceContainerHighest = Color(0xFFDFE3EA),
)

private val AppTypography = Typography().let { t ->
    t.copy(
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
    )
}

@Composable
fun PodcastPlayerTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        typography = AppTypography,
        content = content,
    )
}
