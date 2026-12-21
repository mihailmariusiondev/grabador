package app.grabador.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.grabador.R
import java.util.Locale

/** The in-app player as the screen sees it; MainActivity owns the MediaPlayer. */
data class PlayerUi(val playing: Boolean = false, val positionMs: Long = 0, val durationMs: Long = 0, val speed: Float = 1f)

/** What the player bar can ask for: pause/resume, a position, a jump of [SKIP_MS] either way (negative = back) or the next playback speed (1x, 1.5x, 2x). */
class PlayerActions(val toggle: () -> Unit = {}, val seek: (Long) -> Unit = {}, val skip: (Long) -> Unit = {}, val speed: () -> Unit = {})

const val SKIP_MS = 10_000L

/** "1×", "1,5×", "2×": the speed on the button. */
fun speedText(s: Float) = (if (s % 1f == 0f) s.toInt().toString() else "%.1f".format(Locale.forLanguageTag("es-ES"), s)) + "×"

/**
 * The one player, in the list and in the detail: a bar to drag (the sound follows when the finger lifts, so the bar does not fight the position updates), then one row with the time
 * as "now / total", back 10 s, pause/resume, forward 10 s and the speed. [fallbackMs] is the length MediaStore knows, used until the player says its own.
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
            enabled = total > 0, modifier = Modifier.height(36.dp).semantics { contentDescription = bar },
        )
        Text("${mmss((fraction * total).toLong())} / ${mmss(total)}", style = MaterialTheme.typography.labelLarge.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // its own line under the time, so a large font never squeezes the buttons
        Box(Modifier.fillMaxWidth()) {
            Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ a.skip(-SKIP_MS) }) { Icon(Icons.Rounded.Replay10, stringResource(R.string.skip_back)) }
                FilledIconButton(a.toggle, Modifier.padding(horizontal = Spacing.sm).size(56.dp)) {
                    Icon(if (p.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, stringResource(if (p.playing) R.string.pause else R.string.play), Modifier.size(28.dp))
                }
                IconButton({ a.skip(SKIP_MS) }) { Icon(Icons.Rounded.Forward10, stringResource(R.string.skip_forward)) }
            }
            val speed = stringResource(R.string.player_speed, speedText(p.speed))
            TextButton(a.speed, Modifier.align(Alignment.CenterEnd).heightIn(min = 48.dp).semantics { contentDescription = speed }) { Text(speedText(p.speed), style = MaterialTheme.typography.labelLarge) }
        }
    }
}

/** [PlayerBar] reading the position [p] itself: its own restart scope, so the 5 reads a second while playing redraw this bar and nothing around it. */
@Composable
fun PlayerBar(p: () -> PlayerUi, fallbackMs: Long, a: PlayerActions, modifier: Modifier = Modifier) = PlayerBar(p(), fallbackMs, a, modifier)

/** The new position after jumping [deltaMs] from [positionMs] in a recording of [totalMs]: never before the start or past the end. */
fun skipTo(positionMs: Long, deltaMs: Long, totalMs: Long): Long = (positionMs + deltaMs).coerceIn(0, maxOf(0, totalMs))

private val STAMP = Regex("\\[(\\d{1,3}):([0-5]\\d)]")

/** Where each `[mm:ss]` stamp of a transcript is (its range in [text]) and the millisecond it points at: what a tap on it seeks to. */
fun stampSeeks(text: String): List<Pair<IntRange, Long>> = STAMP.findAll(text).map { it.range to (it.groupValues[1].toLong() * 60 + it.groupValues[2].toLong()) * 1000 }.toList()
