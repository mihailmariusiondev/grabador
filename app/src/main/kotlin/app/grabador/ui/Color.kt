package app.grabador.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color


val LightColors: ColorScheme = lightColorScheme(
    primary = Color(Palette.ACCENT),
    onPrimary = Color(Palette.ON_ACCENT),
    primaryContainer = Color(Palette.ACCENT_SOFT),
    onPrimaryContainer = Color(Palette.ON_ACCENT_SOFT),

    secondary = Color(Palette.MUTED),
    onSecondary = Color(Palette.ON_ACCENT),
    secondaryContainer = Color(Palette.CARD_SUNKEN),
    onSecondaryContainer = Color(Palette.INK),

    tertiary = Color(Palette.ACCENT),
    onTertiary = Color(Palette.ON_ACCENT),
    tertiaryContainer = Color(Palette.ACCENT_SOFT_2),
    onTertiaryContainer = Color(Palette.ON_ACCENT_SOFT),

    background = Color(Palette.PAGE),
    onBackground = Color(Palette.INK),
    surface = Color(Palette.CARD),
    onSurface = Color(Palette.INK),
    surfaceVariant = Color(Palette.PAGE_TINT),
    onSurfaceVariant = Color(Palette.MUTED),

    surfaceDim = Color(Palette.PAGE_TINT),
    surfaceBright = Color(Palette.CARD),
    surfaceContainerLowest = Color(Palette.CARD),
    surfaceContainerLow = Color(Palette.PAGE_TINT),
    surfaceContainer = Color(Palette.PAGE_TINT),
    surfaceContainerHigh = Color(Palette.CARD_SUNKEN),
    surfaceContainerHighest = Color(Palette.HAIRLINE),

    error = Color(Palette.ERROR),
    onError = Color(Palette.ON_ACCENT),
    errorContainer = Color(Palette.ERROR_SOFT),
    onErrorContainer = Color(Palette.ON_ERROR_SOFT),

    outline = Color(Palette.DIVIDER),
    outlineVariant = Color(Palette.HAIRLINE),
    scrim = Color(0xFF000000),
    surfaceTint = Color(Palette.ACCENT),
    inverseSurface = Color(Palette.INK),
    inverseOnSurface = Color(Palette.PAGE),
    inversePrimary = Color(Palette.ACCENT_LIGHT),
)

val DarkColors: ColorScheme = darkColorScheme(
    primary = Color(Palette.DARK_ACCENT),
    onPrimary = Color(Palette.DARK_ON_ACCENT),
    primaryContainer = Color(Palette.DARK_ACCENT_SOFT),
    onPrimaryContainer = Color(Palette.DARK_ON_ACCENT_SOFT),

    secondary = Color(Palette.DARK_MUTED),
    onSecondary = Color(Palette.DARK_PAGE),
    secondaryContainer = Color(Palette.DARK_CARD_SUNKEN),
    onSecondaryContainer = Color(Palette.DARK_INK),

    tertiary = Color(Palette.DARK_ACCENT),
    onTertiary = Color(Palette.DARK_ON_ACCENT),
    tertiaryContainer = Color(Palette.DARK_ACCENT_SOFT_2),
    onTertiaryContainer = Color(Palette.DARK_ON_ACCENT_SOFT),

    background = Color(Palette.DARK_PAGE),
    onBackground = Color(Palette.DARK_INK),
    surface = Color(Palette.DARK_CARD),
    onSurface = Color(Palette.DARK_INK),
    surfaceVariant = Color(Palette.DARK_PAGE_TINT),
    onSurfaceVariant = Color(Palette.DARK_MUTED),

    surfaceDim = Color(Palette.DARK_PAGE),
    surfaceBright = Color(Palette.DARK_CARD_HIGH),
    surfaceContainerLowest = Color(Palette.DARK_PAGE),
    surfaceContainerLow = Color(Palette.DARK_PAGE_TINT),
    surfaceContainer = Color(Palette.DARK_PAGE_TINT),
    surfaceContainerHigh = Color(Palette.DARK_CARD_SUNKEN),
    surfaceContainerHighest = Color(Palette.DARK_CARD_HIGH),

    error = Color(Palette.DARK_ERROR),
    onError = Color(Palette.DARK_ON_ERROR),
    errorContainer = Color(Palette.DARK_ERROR_SOFT),
    onErrorContainer = Color(Palette.DARK_ON_ERROR_SOFT),

    outline = Color(Palette.DARK_DIVIDER),
    outlineVariant = Color(Palette.DARK_HAIRLINE),
    scrim = Color(0xFF000000),
    surfaceTint = Color(Palette.DARK_ACCENT),
    inverseSurface = Color(Palette.DARK_INK),
    inverseOnSurface = Color(Palette.DARK_PAGE),
    inversePrimary = Color(Palette.ACCENT),
)
