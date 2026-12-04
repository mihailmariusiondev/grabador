package app.grabador.ui

import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.grabador.R


@OptIn(ExperimentalTextApi::class)
private fun variable(res: Int, weight: Int) =
    Font(res, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

val Newsreader: FontFamily = FontFamily(variable(R.font.newsreader, 400), variable(R.font.newsreader, 500))
val PublicSans: FontFamily = FontFamily(
    variable(R.font.public_sans, 400), variable(R.font.public_sans, 500), variable(R.font.public_sans, 600),
)

private fun style(
    family: FontFamily,
    size: Int,
    line: Int,
    weight: FontWeight = FontWeight.Normal,
    tracking: Double = 0.0,
    tabular: Boolean = false,
) = TextStyle(
    fontFamily = family,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.sp,
    fontFeatureSettings = if (tabular) "tnum" else null,
)

val AppTypography: Typography = Typography(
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

