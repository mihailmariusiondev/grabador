package app.grabador.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

/**
 * The colours Material has no role for: [success] and [warning] for states, [rec] the one red that means «recording now» (the live bar and the dot, nothing else),
 * [speakers] one ink per voice in a transcript, in the order the voices first speak.
 */
@Immutable
class Extended(val success: Color, val warning: Color, val rec: Color, val onRec: Color, val speakers: List<Color>)

private val LightExtended = Extended(
    Color(0xFF1E6B47), Color(0xFF8A5100), Color(0xFFC62828), Color.White,
    listOf(Color(0xFF2B4BA6), Color(0xFF8A4B00), Color(0xFF006A5F), Color(0xFF7A4479), Color(0xFF5B5F00)),
)
private val DarkExtended = Extended(
    Color(0xFF7CD8A4), Color(0xFFF2B866), Color(0xFFC62828), Color.White,
    listOf(Color(0xFFB4C5FF), Color(0xFFFFB77C), Color(0xFF5CDBC8), Color(0xFFF0B3EC), Color(0xFFD3D86B)),
)
private val LocalExtended = staticCompositionLocalOf { LightExtended }

val MaterialTheme.extended: Extended
    @Composable @ReadOnlyComposable get() = LocalExtended.current

// Ballpoint ink on a cool page: a blue primary for what the person does (play, search, links), neutral tonal surfaces, and red kept for recording and errors only.
// A static scheme on purpose: the recording red and the speaker inks must keep their meaning on every wallpaper.
private val LightColors = lightColorScheme(
    primary = Color(0xFF2B4BA6), onPrimary = Color(0xFFFFFFFF), primaryContainer = Color(0xFFDCE1FF), onPrimaryContainer = Color(0xFF0B215F),
    secondary = Color(0xFF575E71), onSecondary = Color(0xFFFFFFFF), secondaryContainer = Color(0xFFDCE2F9), onSecondaryContainer = Color(0xFF141B2C),
    tertiary = Color(0xFF8A5100), onTertiary = Color(0xFFFFFFFF), tertiaryContainer = Color(0xFFFFDCBE), onTertiaryContainer = Color(0xFF2D1600),
    background = Color(0xFFF9F9FC), onBackground = Color(0xFF1A1B21), surface = Color(0xFFF9F9FC), onSurface = Color(0xFF1A1B21),
    surfaceVariant = Color(0xFFE2E2EC), onSurfaceVariant = Color(0xFF45464F), surfaceTint = Color(0xFF2B4BA6),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF3F3F8), surfaceContainer = Color(0xFFEDEDF3),
    surfaceContainerHigh = Color(0xFFE7E7ED), surfaceContainerHighest = Color(0xFFE2E2E8),
    error = Color(0xFFBA1A1A), onError = Color(0xFFFFFFFF), errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF767680), outlineVariant = Color(0xFFC6C6D0),
    inverseSurface = Color(0xFF2F3036), inverseOnSurface = Color(0xFFF1F0F7), inversePrimary = Color(0xFFB4C5FF),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB4C5FF), onPrimary = Color(0xFF11296F), primaryContainer = Color(0xFF2C4487), onPrimaryContainer = Color(0xFFDCE1FF),
    secondary = Color(0xFFBFC6DC), onSecondary = Color(0xFF293042), secondaryContainer = Color(0xFF3F4759), onSecondaryContainer = Color(0xFFDCE2F9),
    tertiary = Color(0xFFFFB77C), onTertiary = Color(0xFF4A2800), tertiaryContainer = Color(0xFF6A3C00), onTertiaryContainer = Color(0xFFFFDCBE),
    background = Color(0xFF121318), onBackground = Color(0xFFE3E2E9), surface = Color(0xFF121318), onSurface = Color(0xFFE3E2E9),
    surfaceVariant = Color(0xFF45464F), onSurfaceVariant = Color(0xFFC6C5D0), surfaceTint = Color(0xFFB4C5FF),
    surfaceContainerLowest = Color(0xFF0D0E13), surfaceContainerLow = Color(0xFF1A1B21), surfaceContainer = Color(0xFF1E1F25),
    surfaceContainerHigh = Color(0xFF292A2F), surfaceContainerHighest = Color(0xFF34343A),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005), errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF90909A), outlineVariant = Color(0xFF45464F),
    inverseSurface = Color(0xFFE3E2E9), inverseOnSurface = Color(0xFF2F3036), inversePrimary = Color(0xFF2B4BA6),
)

/** Figures that line up: times, lengths, the timer and the player read with tabular digits. */
val TextStyle.tabular get() = copy(fontFeatureSettings = "tnum")

object Spacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    /** Side margin of the screens: titles, section heads and rows align here (Material's 16 dp). */
    val gutter = 16.dp
}

/** Material 3's own type scale and shapes in the system face (Roboto): the app reads like the phone it runs on, and every text follows the font size setting. */
@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) {
    val scheme = if (dark) DarkColors else LightColors
    // Text and icons outside a Surface read LocalContentColor, whose default is black: without this they vanish on the dark page.
    CompositionLocalProvider(LocalExtended provides if (dark) DarkExtended else LightExtended, LocalContentColor provides scheme.onBackground) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
