package app.grabador.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallMade
import androidx.compose.material.icons.rounded.CallReceived
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import app.grabador.R
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
    val icon = when { failed -> Icons.Rounded.ErrorOutline; kind == "entrante" -> Icons.Rounded.CallReceived; kind == "saliente" -> Icons.Rounded.CallMade; kind == "llamada" -> Icons.Rounded.Call; else -> Icons.Rounded.Mic }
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
