package app.grabador.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grabador.R

/** Dicta's semantic colours that Material has no role for. */
@Immutable
class Extended(val success: Color, val warning: Color)

private val LightExtended = Extended(Color(0xFF2E7D5B), Color(0xFF9A5700))
private val DarkExtended = Extended(Color(0xFF7FD1A8), Color(0xFFE3B04B))
private val LocalExtended = staticCompositionLocalOf { LightExtended }

val MaterialTheme.extended: Extended
    @Composable @ReadOnlyComposable get() = LocalExtended.current

// Paper and ink with a coral accent. Only the roles the screens and the Material components in use read are set; no dynamic colour on purpose, the two apps must look alike.
private val LightColors = lightColorScheme(
    primary = Color(0xFFB3402A), onPrimary = Color(0xFFFFFFFF), primaryContainer = Color(0xFFFCEDE8), onPrimaryContainer = Color(0xFF7A2A17),
    secondary = Color(0xFF6E6B70), onSecondary = Color(0xFFFFFFFF), secondaryContainer = Color(0xFFF3F3F3), onSecondaryContainer = Color(0xFF242226),
    background = Color(0xFFFFFFFF), onBackground = Color(0xFF242226), surface = Color(0xFFFFFFFF), onSurface = Color(0xFF242226),
    surfaceVariant = Color(0xFFF5F5F5), onSurfaceVariant = Color(0xFF6E6B70),
    surfaceContainer = Color(0xFFF5F5F5), surfaceContainerHigh = Color(0xFFF3F3F3), surfaceContainerHighest = Color(0xFFECECEC),
    error = Color(0xFFB3261E), onError = Color(0xFFFFFFFF), errorContainer = Color(0xFFFCEEEE), onErrorContainer = Color(0xFF6B1A15),
    outline = Color(0xFFD8D8D8), outlineVariant = Color(0xFFECECEC),
    inverseSurface = Color(0xFF242226), inverseOnSurface = Color(0xFFFFFFFF), inversePrimary = Color(0xFFE07A5F),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFF2A48C), onPrimary = Color(0xFF2B0F08), primaryContainer = Color(0xFF3A211B), onPrimaryContainer = Color(0xFFF8DCD3),
    secondary = Color(0xFFA5A0A8), onSecondary = Color(0xFF131316), secondaryContainer = Color(0xFF2C2B33), onSecondaryContainer = Color(0xFFECE9E6),
    background = Color(0xFF131316), onBackground = Color(0xFFECE9E6), surface = Color(0xFF22212A), onSurface = Color(0xFFECE9E6),
    surfaceVariant = Color(0xFF1B1A20), onSurfaceVariant = Color(0xFFA5A0A8),
    surfaceContainer = Color(0xFF1B1A20), surfaceContainerHigh = Color(0xFF2C2B33), surfaceContainerHighest = Color(0xFF37353E),
    error = Color(0xFFF2B8B5), onError = Color(0xFF601410), errorContainer = Color(0xFF4A1A17), onErrorContainer = Color(0xFFF7DAD7),
    outline = Color(0x24FFFFFF), outlineVariant = Color(0x12FFFFFF),
    inverseSurface = Color(0xFFECE9E6), inverseOnSurface = Color(0xFF131316), inversePrimary = Color(0xFFB3402A),
)

@OptIn(ExperimentalTextApi::class)
private fun variable(res: Int, weight: Int) = Font(res, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

private val Newsreader = FontFamily(variable(R.font.newsreader, 400), variable(R.font.newsreader, 500))
private val PublicSans = FontFamily(variable(R.font.public_sans, 400), variable(R.font.public_sans, 500), variable(R.font.public_sans, 600))

private fun style(family: FontFamily, size: Int, line: Int, weight: FontWeight = FontWeight.Normal, tracking: Double = 0.0, tabular: Boolean = false) =
    TextStyle(fontFamily = family, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = tracking.sp, fontFeatureSettings = if (tabular) "tnum" else null)

private val AppTypography = Typography(
    displayLarge = style(Newsreader, 40, 48, tracking = -0.5),
    displayMedium = style(Newsreader, 36, 44, tracking = -0.5),
    displaySmall = style(Newsreader, 32, 40, tracking = -0.4),
    headlineLarge = style(Newsreader, 28, 36, FontWeight.Medium, -0.4),
    headlineMedium = style(Newsreader, 24, 32, FontWeight.Medium, -0.3),
    headlineSmall = style(Newsreader, 24, 32, FontWeight.Medium, -0.2),
    titleLarge = style(PublicSans, 20, 28, FontWeight.SemiBold),
    titleMedium = style(PublicSans, 20, 28, FontWeight.SemiBold),
    titleSmall = style(PublicSans, 17, 24, FontWeight.SemiBold, 0.1),
    bodyLarge = style(PublicSans, 16, 24, tabular = true),
    bodyMedium = style(PublicSans, 16, 24, tabular = true),
    bodySmall = style(PublicSans, 14, 20, tabular = true),
    labelLarge = style(PublicSans, 14, 20, FontWeight.Medium, 0.5),
    labelMedium = style(PublicSans, 12, 16, FontWeight.Medium, 1.2, tabular = true),
    labelSmall = style(PublicSans, 12, 16, FontWeight.Medium, 1.2, tabular = true),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(20.dp), large = RoundedCornerShape(28.dp), extraLarge = RoundedCornerShape(34.dp),
)

object Spacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    /** Side margin of the screens: titles, section heads and rows align here. */
    val gutter = 20.dp
}

@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) {
    val scheme = if (dark) DarkColors else LightColors
    // Text and icons outside a Surface read LocalContentColor, whose default is black: without this they vanish on the dark page.
    CompositionLocalProvider(LocalExtended provides if (dark) DarkExtended else LightExtended, LocalContentColor provides scheme.onBackground) {
        MaterialTheme(colorScheme = scheme, typography = AppTypography, shapes = AppShapes, content = content)
    }
}
