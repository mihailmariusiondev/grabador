package app.grabador.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Dicta's semantic colours that Material has no role for. */
@Immutable
class Extended(val success: Color, val warning: Color)

private val LightExtended = Extended(Color(Palette.SUCCESS), Color(Palette.WARNING))
private val DarkExtended = Extended(Color(Palette.DARK_SUCCESS), Color(Palette.DARK_WARNING))
private val LocalExtended = staticCompositionLocalOf { LightExtended }

val MaterialTheme.extended: Extended
    @Composable @ReadOnlyComposable get() = LocalExtended.current

/** Dicta's paper-and-ink scheme with the coral accent; no dynamic colour on purpose, the two apps must look alike. */
@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) {
    val scheme = if (dark) DarkColors else LightColors
    // Text and icons outside a Surface read LocalContentColor, whose default is black: without this they vanish on the dark page.
    CompositionLocalProvider(LocalExtended provides if (dark) DarkExtended else LightExtended, LocalContentColor provides scheme.onBackground) {
        MaterialTheme(
            colorScheme = scheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content,
        )
    }
}
