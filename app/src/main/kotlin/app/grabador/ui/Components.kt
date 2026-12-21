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

/** The filled text field skin: tonal fill, no border, an accent line only while focused. */
@Composable
fun filledFieldColors(): TextFieldColors = TextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    focusedIndicatorColor = MaterialTheme.colorScheme.primary,
    unfocusedIndicatorColor = Color.Transparent,
)

/** Empty state: icon, one title, one sentence. */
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
fun KindBadge(kind: String?, failed: Boolean = false, label: Boolean = true, size: Dp = 40.dp) {
    val cs = MaterialTheme.colorScheme
    val icon = when { failed -> Icons.Rounded.ErrorOutline; kind == "entrante" -> Icons.Rounded.CallReceived; kind == "saliente" -> Icons.Rounded.CallMade; kind == "llamada" || kind == "voip" -> Icons.Rounded.Call; else -> Icons.Rounded.Mic }
    val desc = if (label) stringResource(if (failed) R.string.rec_not_recorded else kindRes(kind)) else null
    Box(Modifier.size(size).clip(CircleShape).background(if (failed) cs.errorContainer else cs.secondaryContainer), contentAlignment = Alignment.Center) {
        Icon(icon, desc, Modifier.size(size / 2), if (failed) cs.onErrorContainer else cs.onSecondaryContainer)
    }
}

/** A section title: Material's title-small in the primary ink, its icon beside it, read as a heading. */
@Composable
fun SectionTitle(icon: ImageVector, title: Int, modifier: Modifier = Modifier) {
    Row(modifier.semantics(mergeDescendants = true) { heading() }, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(20.dp), MaterialTheme.colorScheme.primary)
        Text(stringResource(title), Modifier.padding(start = Spacing.md), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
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

/**
 * The Material top app bar of every screen but the main one: back, the title and, at the end, its actions.
 * [insets]: none by default, for a bar inside a page that already pads for the status bar; a Scaffold's bar passes the status bar's.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopBar(title: String, back: () -> Unit, insets: WindowInsets = WindowInsets(0), trailing: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(
        title = { Text(title, Modifier.semantics { heading() }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = { IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
        actions = trailing, windowInsets = insets,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
    )
}
