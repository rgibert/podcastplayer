package ca.gibert.podcastplayer.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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

// E Ink: black on white (or white on black) with a few greys, since colours become
// low-contrast greys on a greyscale panel. Containers are outlined by contrast
// rather than tint.
private val EInkLightColors = lightColorScheme(
    primary = Color.Black,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0E0E0),
    onPrimaryContainer = Color.Black,
    secondary = Color.Black,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E0E0),
    onSecondaryContainer = Color.Black,
    tertiary = Color.Black,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE0E0E0),
    onTertiaryContainer = Color.Black,
    error = Color.Black,
    onError = Color.White,
    errorContainer = Color(0xFFE0E0E0),
    onErrorContainer = Color.Black,
    background = Color.White,
    onBackground = Color.Black,
    surface = Color.White,
    onSurface = Color.Black,
    surfaceVariant = Color(0xFFEEEEEE),
    onSurfaceVariant = Color(0xFF222222),
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF4F4F4),
    surfaceContainerHigh = Color(0xFFEEEEEE),
    surfaceContainerHighest = Color(0xFFE0E0E0),
    outline = Color.Black,
    outlineVariant = Color(0xFF888888),
)

private val EInkDarkColors = darkColorScheme(
    primary = Color.White,
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF333333),
    onPrimaryContainer = Color.White,
    secondary = Color.White,
    onSecondary = Color.Black,
    secondaryContainer = Color(0xFF333333),
    onSecondaryContainer = Color.White,
    tertiary = Color.White,
    onTertiary = Color.Black,
    tertiaryContainer = Color(0xFF333333),
    onTertiaryContainer = Color.White,
    error = Color.White,
    onError = Color.Black,
    errorContainer = Color(0xFF333333),
    onErrorContainer = Color.White,
    background = Color.Black,
    onBackground = Color.White,
    surface = Color.Black,
    onSurface = Color.White,
    surfaceVariant = Color(0xFF222222),
    onSurfaceVariant = Color(0xFFDDDDDD),
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color.Black,
    surfaceContainer = Color(0xFF111111),
    surfaceContainerHigh = Color(0xFF1A1A1A),
    surfaceContainerHighest = Color(0xFF333333),
    outline = Color.White,
    outlineVariant = Color(0xFF777777),
)

private val AppTypography = Typography().let { t ->
    t.copy(
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PodcastPlayerTheme(mode: ThemeMode, eink: Boolean, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    if (eink) {
        MaterialTheme(
            colorScheme = if (dark) EInkDarkColors else EInkLightColors,
            typography = AppTypography,
        ) {
            // No ripples: each frame of one is a partial E Ink refresh that leaves ghosting.
            CompositionLocalProvider(
                LocalEInk provides true,
                LocalRippleConfiguration provides null,
                content = content,
            )
        }
        return
    }
    MaterialTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        typography = AppTypography,
    ) {
        CompositionLocalProvider(LocalEInk provides false, content = content)
    }
}
