package app.grabador.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.grabador.R

/** Dicta's text field skin: tonal fill, no border, an accent line only while focused. */
@Composable
fun filledFieldColors(): TextFieldColors = TextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    focusedIndicatorColor = MaterialTheme.colorScheme.primary,
    unfocusedIndicatorColor = Color.Transparent,
)

/** Dicta's empty state: icon, one title, one sentence. */
@Composable
fun EmptyState(icon: ImageVector, title: String, subtitle: String, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = Spacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, Modifier.size(48.dp), MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(Spacing.md))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Spacing.xs))
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

/** Direction of a recording as an icon in a tonal disc, the same in the list and in the detail. [label] = describe it to TalkBack (off where text beside it already says it). */
@Composable
fun KindBadge(kind: String?, failed: Boolean = false, label: Boolean = true, size: Dp = 44.dp) {
    val cs = MaterialTheme.colorScheme
    val icon = when { failed -> Icons.Rounded.ErrorOutline; kind == "entrante" -> Icons.Rounded.CallReceived; kind == "saliente" -> Icons.Rounded.CallMade; kind == "llamada" || kind == "voip" -> Icons.Rounded.Call; else -> Icons.Rounded.Mic }
    val desc = if (label) stringResource(if (failed) R.string.rec_not_recorded else kindRes(kind)) else null
    Box(Modifier.size(size).clip(CircleShape).background(if (failed) cs.errorContainer else cs.primaryContainer), contentAlignment = Alignment.Center) {
        Icon(icon, desc, Modifier.size(size / 2), if (failed) cs.onErrorContainer else cs.onPrimaryContainer)
    }
}

/** A section title with its icon in the accent colour. */
@Composable
fun SectionTitle(icon: ImageVector, title: Int, modifier: Modifier = Modifier) {
    Row(modifier.semantics(mergeDescendants = true) { heading() }, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(24.dp), MaterialTheme.colorScheme.primary)
        Text(stringResource(title), Modifier.padding(start = Spacing.md), style = MaterialTheme.typography.titleMedium)
    }
}

/**
 * Padding for a list that scrolls behind the system bars: the bars' size at its edges (not at the bottom when something below already has it), and [extra] after the last item.
 * [ime]: the screen has a text field and no parent pads for the keyboard: the bottom is the navigation bar or the keyboard, whichever is taller, never both added (with a bar below, that bar pads for both).
 */
@Composable
fun barsPadding(extra: Dp = 24.dp, bottomBar: Boolean = true, ime: Boolean = false): PaddingValues {
    val b = WindowInsets.systemBars.asPaddingValues()
    val d = LocalLayoutDirection.current
    val bottom = when {
        ime && bottomBar -> WindowInsets.navigationBars.union(WindowInsets.ime).asPaddingValues().calculateBottomPadding()
        bottomBar -> b.calculateBottomPadding()
        else -> 0.dp
    }
    return PaddingValues(b.calculateStartPadding(d), b.calculateTopPadding(), b.calculateEndPadding(d), bottom + extra)
}

/** The bar every screen but the main one starts with: back, the title and, at the end, an action. */
@Composable
fun TopBar(title: String, back: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing()
    }
}
