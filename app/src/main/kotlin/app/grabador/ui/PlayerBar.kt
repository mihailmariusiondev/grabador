package app.grabador.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.grabador.R

/** The in-app player as the screen sees it; MainActivity owns the MediaPlayer. */
data class PlayerUi(val playing: Boolean = false, val positionMs: Long = 0, val durationMs: Long = 0)

/** What the player bar can ask for: pause/resume, a position, or a jump of [SKIP_MS] either way (negative = back). */
class PlayerActions(val toggle: () -> Unit = {}, val seek: (Long) -> Unit = {}, val skip: (Long) -> Unit = {})

const val SKIP_MS = 10_000L

/**
 * The one player, in the list and in the detail: a bar to drag (the sound follows when the finger lifts, so the bar does not fight the position updates), the time as "now / total",
 * and back 10 s, pause/resume, forward 10 s. [fallbackMs] is the length MediaStore knows, used until the player says its own.
 */
@Composable
fun PlayerBar(p: PlayerUi, fallbackMs: Long, a: PlayerActions, modifier: Modifier = Modifier) {
    val total = p.durationMs.takeIf { it > 0 } ?: fallbackMs
    var dragging by remember { mutableStateOf<Float?>(null) }
    val fraction = dragging ?: if (total > 0) (p.positionMs.toFloat() / total).coerceIn(0f, 1f) else 0f
    val bar = stringResource(R.string.player_position)
    Column(modifier.fillMaxWidth()) {
        Slider(
            value = fraction, onValueChange = { dragging = it },
            onValueChangeFinished = { dragging?.let { a.seek((it * total).toLong()) }; dragging = null },
            enabled = total > 0, modifier = Modifier.semantics { contentDescription = bar },
        )
        Text("${mmss((fraction * total).toLong())} / ${mmss(total)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            IconButton({ a.skip(-SKIP_MS) }) { Icon(Icons.Rounded.Replay10, stringResource(R.string.skip_back), Modifier.size(32.dp)) }
            FilledIconButton(a.toggle, Modifier.size(56.dp)) {
                Icon(if (p.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, stringResource(if (p.playing) R.string.pause else R.string.play), Modifier.size(32.dp))
            }
            IconButton({ a.skip(SKIP_MS) }) { Icon(Icons.Rounded.Forward10, stringResource(R.string.skip_forward), Modifier.size(32.dp)) }
        }
    }
}

/** The new position after jumping [deltaMs] from [positionMs] in a recording of [totalMs]: never before the start or past the end. */
fun skipTo(positionMs: Long, deltaMs: Long, totalMs: Long): Long = (positionMs + deltaMs).coerceIn(0, maxOf(0, totalMs))

private val STAMP = Regex("\\[(\\d{1,3}):([0-5]\\d)]")

/** Where each `[mm:ss]` stamp of a transcript is (its range in [text]) and the millisecond it points at: what a tap on it seeks to. */
fun stampSeeks(text: String): List<Pair<IntRange, Long>> = STAMP.findAll(text).map { it.range to (it.groupValues[1].toLong() * 60 + it.groupValues[2].toLong()) * 1000 }.toList()
