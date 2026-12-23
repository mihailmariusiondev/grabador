package app.grabador.ui

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grabador.R

/** The only distances the screens may use: a 4/8 grid. */
object Space {
    val seam = 2.dp // between the rows of one block
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp // screen gutter, and the padding inside a block
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

/** Fixed sizes. Rows are sized by their lines of text, so they grow with the font and stay equal. */
object Size {
    val glyph = 20.dp // says what a row is
    val icon = 24.dp // can be pressed
    val touch = 48.dp
    val main = 56.dp // the one round button of the dock
    val dock = 88.dp
    val slot = 72.dp // title, or the one thing that needs the person
    val header = 40.dp
    val wide = 640.dp // the widest a column grows: lines stay readable on a tablet
}

/** Blocks are 16, seams inside a block 4, whatever can be pressed is fully round. */
object Radius {
    private val outer = 16.dp
    private val seam = 4.dp
    val block = RoundedCornerShape(outer)
    val round = CircleShape
    /** A row of a block, set apart by a seam. */
    fun piece(first: Boolean, last: Boolean) = part(first, last, seam)
    /** A stretch of one unbroken block. */
    fun stretch(first: Boolean, last: Boolean) = part(first, last, 0.dp)
    private fun part(first: Boolean, last: Boolean, inner: Dp) = RoundedCornerShape(
        topStart = if (first) outer else inner, topEnd = if (first) outer else inner, bottomStart = if (last) outer else inner, bottomEnd = if (last) outer else inner,
    )
}

private val face = FontFamily(Font(R.font.gsf_400, FontWeight.Normal), Font(R.font.gsf_600, FontWeight.SemiBold))
private fun style(size: Int, line: Int, weight: FontWeight) =
    TextStyle(fontFamily = face, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, fontFeatureSettings = "tnum",
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)) // every line takes its full height, so rows land on the grid

/** The five text styles of the whole app. */
object Type {
    val title = style(24, 32, FontWeight.SemiBold).copy(lineBreak = LineBreak.Heading)
    val strong = style(16, 24, FontWeight.SemiBold)
    val body = style(16, 24, FontWeight.Normal)
    val smallStrong = style(14, 20, FontWeight.SemiBold)
    val small = style(14, 20, FontWeight.Normal)
}

/** Roles Material has no name for. Red exists only here, for «recording now»: `error` in the scheme is amber too. */
@Immutable
class Signals(val rec: Color, val onRec: Color, val recBlock: Color, val onRecBlock: Color, val alert: Color, val onAlert: Color, val alertBlock: Color, val onAlertBlock: Color)

val lightSignals = Signals(
    rec = Color(0xFFC4291C), onRec = Color.White, recBlock = Color(0xFFFFDFDA), onRecBlock = Color(0xFF47100A),
    alert = Color(0xFF6B4700), onAlert = Color.White, alertBlock = Color(0xFFFFE2AE), onAlertBlock = Color(0xFF352300),
)
val darkSignals = Signals(
    rec = Color(0xFFFF897B), onRec = Color(0xFF470A04), recBlock = Color(0xFF511A14), onRecBlock = Color(0xFFFFDFDA),
    alert = Color(0xFFF5BE58), onAlert = Color(0xFF352300), alertBlock = Color(0xFF453108), onAlertBlock = Color(0xFFFFE2AE),
)

/** Every role a Material component of the app reads (menus, dialogs, switches, snackbars): one left out would show Material's own violet. */
private fun ColorScheme.whole(page: Color, block: Color, high: Color, ink: Color, soft: Color) = copy(
    secondary = primary, onSecondary = onPrimary, secondaryContainer = primaryContainer, onSecondaryContainer = onPrimaryContainer,
    surface = page, background = page, onSurface = ink, onBackground = ink, surfaceVariant = high, onSurfaceVariant = soft, surfaceTint = primary,
    surfaceContainerLowest = block, surfaceContainerLow = block, surfaceContainer = high, surfaceContainerHigh = high, surfaceContainerHighest = high,
    outlineVariant = outline, inverseSurface = ink, inverseOnSurface = page,
)
val lightColors = lightColorScheme(
    primary = Color(0xFF0B5566), onPrimary = Color.White, primaryContainer = Color(0xFFCDE7ED), onPrimaryContainer = Color(0xFF06323D), outline = Color(0xFF66767B), inversePrimary = Color(0xFF86D1E3),
    error = lightSignals.alert, onError = lightSignals.onAlert, errorContainer = lightSignals.alertBlock, onErrorContainer = lightSignals.onAlertBlock,
).whole(page = Color(0xFFEFF3F4), block = Color.White, high = Color(0xFFDCE5E7), ink = Color(0xFF12191B), soft = Color(0xFF4A585C))
val darkColors = darkColorScheme(
    primary = Color(0xFF86D1E3), onPrimary = Color(0xFF00343F), primaryContainer = Color(0xFF154652), onPrimaryContainer = Color(0xFFCDE7ED), outline = Color(0xFF82949A), inversePrimary = Color(0xFF0B5566),
    error = darkSignals.alert, onError = darkSignals.onAlert, errorContainer = darkSignals.alertBlock, onErrorContainer = darkSignals.onAlertBlock,
).whole(page = Color(0xFF0B1012), block = Color(0xFF161D1F), high = Color(0xFF232C2F), ink = Color(0xFFE4EAEC), soft = Color(0xFFA9B7BB))

private val LocalSignals = staticCompositionLocalOf { lightSignals }

/** Shorthand for the roles; `surfaceContainerLowest` is what content sits on, `surface` what those blocks sit on. */
val colors @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme
val signals @Composable @ReadOnlyComposable get() = LocalSignals.current

// Material's fifteen names, all of them one of the five styles
private val typography = Typography(
    displayLarge = Type.title, displayMedium = Type.title, displaySmall = Type.title, headlineLarge = Type.title, headlineMedium = Type.title, headlineSmall = Type.title, titleLarge = Type.title,
    titleMedium = Type.strong, titleSmall = Type.smallStrong, bodyLarge = Type.body, bodyMedium = Type.small, bodySmall = Type.small, labelLarge = Type.strong, labelMedium = Type.smallStrong, labelSmall = Type.smallStrong,
)
private val shapes = Shapes(Radius.block, Radius.block, Radius.block, Radius.block, Radius.block)

/** A static scheme on purpose: the red of «recording now» must keep its meaning on every wallpaper. */
@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) {
    val scheme = if (dark) darkColors else lightColors
    MaterialTheme(scheme, shapes, typography) {
        // text and icons outside a Surface read LocalContentColor, whose default is black: without this they vanish on the dark page
        CompositionLocalProvider(LocalSignals provides if (dark) darkSignals else lightSignals, LocalContentColor provides scheme.onSurface, content = content)
    }
}
