package app.grabador.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.SettingsVoice
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import app.grabador.R
import app.grabador.SILENT_ALL
import app.grabador.hallucination
import app.grabador.whisper
import java.time.format.DateTimeFormatter
import java.util.Locale

class DetailActions(
    val back: () -> Unit = {},
    val player: PlayerActions = PlayerActions(),
    /** A tap on a `[mm:ss]` stamp of the text: play from there. */
    val jump: (Long) -> Unit = {},
    val copy: () -> Unit = {},
    val shareAudio: () -> Unit = {},
    val shareText: () -> Unit = {},
    val retry: () -> Unit = {},
    val redo: () -> Unit = {},
    val delete: () -> Unit = {},
)

private val ES = Locale.forLanguageTag("es-ES")

/** One recording: who and when, the player, the text, the three ways to take it out of the app, and (top right) deleting it from the phone. */
@Composable
fun DetailScreen(r: Item, text: String?, place: String?, player: PlayerUi, a: DetailActions, backup: Boolean = true, engines: Engines = Engines()) {
    val cs = MaterialTheme.colorScheme
    val kind = r.kind?.let { stringResource(kindRes(it)) }
    val title = when {
        r.kind == "manual" -> stringResource(R.string.kind_manual)
        r.kind == null -> stringResource(R.string.unknown_rec)
        else -> r.number?.let(::formatNumber) ?: stringResource(R.string.number_hidden)
    }
    var asking by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(cs.background).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(a.back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton({ asking = true }) { Icon(Icons.Rounded.Delete, stringResource(R.string.delete)) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Spacing.gutter)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                KindBadge(r.kind, label = false, size = 48.dp)
                Column(Modifier.padding(start = Spacing.md)) {
                    Text(place ?: kind ?: stringResource(R.string.unknown_rec), style = MaterialTheme.typography.titleSmall)
                    Text(
                        listOfNotNull(
                            kind.takeIf { place != null && r.kind != "manual" },
                            r.at.format(DateTimeFormatter.ofPattern("EEEE d MMM yyyy, HH:mm", ES)).replaceFirstChar { it.uppercase(ES) },
                            r.durationMs.takeIf { it > 0 }?.let(::mmss),
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
                    )
                }
            }
            if (r.bluetooth) Note(Icons.Rounded.Headphones, stringResource(R.string.bluetooth), MaterialTheme.extended.warning)
            if (r.earpiece) Note(Icons.Rounded.Hearing, stringResource(R.string.earpiece), MaterialTheme.extended.warning)
            r.silent?.let { Note(Icons.Rounded.MicOff, stringResource(if (it == SILENT_ALL) R.string.silent_all else R.string.silent_part), cs.error) }

            PlayerBar(player, r.durationMs, a.player, Modifier.padding(top = 20.dp))

            SectionTitle(Icons.AutoMirrored.Rounded.Notes, R.string.transcript, Modifier.padding(top = Spacing.xl, bottom = Spacing.sm))
            if (text != null) {
                val jump by rememberUpdatedState(a.jump) // the links are built once per text, the action changes on every redraw
                val link = MaterialTheme.colorScheme.primary
                val words = remember(text, link) {
                    buildAnnotatedString {
                        var at = 0
                        for ((range, ms) in stampSeeks(text)) {
                            append(text.substring(at, range.first))
                            withLink(LinkAnnotation.Clickable("seek", TextLinkStyles(SpanStyle(color = link, textDecoration = TextDecoration.Underline))) { jump(ms) }) { append(text.substring(range.first, range.last + 1)) }
                            at = range.last + 1
                        }
                        append(text.substring(at))
                    }
                }
                SelectionContainer {
                    Text(if (text.isBlank()) AnnotatedString(stringResource(R.string.transcript_empty)) else words, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = MaterialTheme.typography.bodyLarge.lineHeight * 1.15f))
                }
                val whisper = r.txInfo?.whisper == true
                if (whisper) Note(Icons.Rounded.Warning, stringResource(R.string.whisper_flag), MaterialTheme.extended.warning)
                val invented = remember(text, whisper) { if (whisper) hallucination(text) else null } // the player redraws this screen 5 times a second: not on every redraw
                invented?.let { Note(Icons.Rounded.Warning, stringResource(R.string.whisper_halluc, it), cs.error) }
                TextButton(a.redo, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.redo)) }
            } else {
                Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.medium, cs.surfaceVariant) {
                    Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 4.dp)) {
                        TxTag(r.tx)
                        Text(stringResource(txHelp(r.tx), engineName(r.tx, engines)), Modifier.padding(top = 4.dp, end = 8.dp), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        if (r.tx != TxState.Running) TextButton(a.retry, Modifier.align(Alignment.End).heightIn(min = 48.dp)) { Text(stringResource(R.string.retry)) }
                        else Spacer(Modifier.height(8.dp))
                    }
                }
            }
            if (backup) Row(Modifier.padding(top = Spacing.lg), verticalAlignment = Alignment.Top) {
                Icon(Icons.Rounded.CloudDone, null, Modifier.padding(top = 2.dp).size(16.dp), cs.onSurfaceVariant)
                Text(
                    stringResource(R.string.backup_line, upWord(r.up), r.textUp?.let { upWord(it) } ?: stringResource(R.string.backup_text_none)),
                    Modifier.padding(start = Spacing.sm), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                )
            }
            Info(r, backup)
            Spacer(Modifier.height(Spacing.lg))
        }
        // the actions stay reachable at the bottom while the text scrolls
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(Icons.Rounded.ContentCopy, R.string.copy_text, text != null, a.copy, Modifier.weight(1f))
            Action(Icons.Rounded.Share, R.string.share_audio, true, a.shareAudio, Modifier.weight(1f))
            Action(Icons.Rounded.Share, R.string.share_text, text != null, a.shareText, Modifier.weight(1f))
        }
    }
    if (asking) {
        val close = { asking = false }
        if (canDelete(r.up, r.textUp, r.tx == TxState.Running, backup)) AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(R.string.delete_title)) },
            text = { Text(stringResource(if (backup) R.string.delete_body else R.string.delete_local_body)) },
            confirmButton = { TextButton({ close(); a.delete() }) { Text(stringResource(R.string.delete_confirm), color = cs.error) } },
            dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
        ) else AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(if (backup) R.string.delete_wait_title else R.string.delete_busy_title)) },
            text = { Text(stringResource(R.string.delete_wait_body)) },
            confirmButton = { TextButton(close) { Text(stringResource(R.string.ok)) } },
        )
    }
}

/** What the app knows about this recording: how it was made, who transcribed it, whether the server holds the same bytes. */
@Composable
private fun Info(r: Item, backup: Boolean) {
    val none = stringResource(R.string.info_none)
    val dateTime = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", ES)
    fun at(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(dateTime)
    val route = r.fact?.route?.takeIf { it.isNotEmpty() }?.split(',')?.map { stringResource(routeName(it)) }?.joinToString(" → ")
        ?: listOfNotNull(if (r.bluetooth) stringResource(R.string.route_bt) else null, if (r.earpiece) stringResource(R.string.route_earpiece) else null).joinToString(" · ").ifEmpty { none }
    SectionTitle(Icons.Rounded.Info, R.string.info_title, Modifier.padding(top = Spacing.xl, bottom = Spacing.xs))
    InfoRow(Icons.Rounded.Timer, R.string.info_duration, r.durationMs.takeIf { it > 0 }?.let(::mmss) ?: none)
    InfoRow(Icons.Rounded.Storage, R.string.info_size, r.sizeBytes.takeIf { it > 0 }?.let(::sizeText) ?: none)
    InfoRow(Icons.Rounded.Mic, R.string.info_source, r.fact?.let { it.source + if (it.fgs == "bubble") " · " + stringResource(R.string.info_fgs_bubble) else "" } ?: none)
    InfoRow(Icons.Rounded.VolumeUp, R.string.info_route, route)
    InfoRow(Icons.Rounded.SettingsVoice, R.string.info_input, r.fact?.input?.takeIf { it.isNotEmpty() }?.split(',')?.map { stringResource(inputName(it)) }?.joinToString(" → ") ?: none)
    InfoRow(Icons.Rounded.GraphicEq, R.string.info_level, listOfNotNull(
        r.silent?.let { stringResource(if (it == SILENT_ALL) R.string.silent_all else R.string.silent_part) },
        r.fact?.peak?.let(::peakText)?.let { stringResource(R.string.info_peak, it) },
    ).joinToString(" · ").ifEmpty { none })
    InfoRow(Icons.AutoMirrored.Rounded.Notes, R.string.info_tx, r.txInfo?.let { t ->
        (t.used.map(::providerName) + listOfNotNull(stringResource(R.string.info_lang, t.lang ?: stringResource(R.string.info_lang_auto)), at(t.at))).joinToString(" · ")
    } ?: none)
    if (backup) InfoRow(Icons.Rounded.CloudDone, R.string.info_server, if (r.up == Up.Done) listOfNotNull(
        stringResource(R.string.info_server_match), r.upSha?.take(12)?.let { "sha256 $it…" }, r.upAt?.let(::at),
    ).joinToString(" · ") else stringResource(R.string.info_server_not_yet))
}

@Composable
private fun InfoRow(icon: ImageVector, label: Int, value: String) {
    Row(Modifier.padding(top = Spacing.md)) {
        Icon(icon, null, Modifier.padding(top = 2.dp).size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.padding(start = Spacing.md)) {
            Text(stringResource(label), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SelectionContainer { Text(value, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

private fun inputName(label: String) = when (label) { "mic" -> R.string.input_mic; "bt" -> R.string.input_bt; "wired" -> R.string.input_wired; else -> R.string.input_other }

private fun routeName(label: String) = when (label) {
    "speaker" -> R.string.route_speaker; "earpiece" -> R.string.route_earpiece; "bt" -> R.string.route_bt; "wired" -> R.string.route_wired; else -> R.string.route_other
}

@Composable
private fun Action(icon: ImageVector, label: Int, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    FilledTonalButton(onClick, modifier.heightIn(min = 56.dp), enabled = enabled, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, Modifier.size(20.dp))
            Text(stringResource(label), style = MaterialTheme.typography.labelLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 2)
        }
    }
}

@Composable
private fun Note(icon: ImageVector, text: String, tint: Color) {
    Row(Modifier.padding(top = Spacing.md), verticalAlignment = Alignment.Top) {
        Icon(icon, null, Modifier.padding(top = 1.dp).size(18.dp), tint)
        Text(text, Modifier.padding(start = Spacing.sm), style = MaterialTheme.typography.bodyMedium, color = tint)
    }
}

private fun txHelp(tx: TxState) = when (tx) {
    TxState.Offline -> R.string.tx_offline_help
    TxState.Quota -> R.string.tx_quota_help
    TxState.Key -> R.string.tx_key_help
    TxState.Failed -> R.string.tx_failed_help
    else -> R.string.tx_waiting_help
}

@Composable
private fun upWord(u: Up) = stringResource(when (u) {
    Up.Done -> R.string.backup_done
    Up.Pending -> R.string.backup_pending
    is Up.Failed -> R.string.backup_failed
    Up.Conflict -> R.string.backup_conflict
})
