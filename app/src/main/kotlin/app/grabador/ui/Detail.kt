package app.grabador.ui

import androidx.compose.foundation.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grabador.*
import app.grabador.R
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
private val LONG_DAY = DateTimeFormatter.ofPattern("EEEE d MMM yyyy", ES)
private val DATE_TIME = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", ES)
private val DAY_TIME = DateTimeFormatter.ofPattern("d MMM, HH:mm", ES)

/**
 * One recording: a top app bar (who, the extra actions in the overflow), the header (where and when), the three ways to take it out of the app as chips,
 * the transcript set like a script (each voice's name in its own ink, a tap on a line plays from there), what the app knows, and the player docked at the bottom.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(r: Item, text: String?, place: String?, player: () -> PlayerUi, a: DetailActions, backup: Boolean = true, tx: TxView = TxView()) {
    val cs = MaterialTheme.colorScheme
    val kind = r.kind?.let { stringResource(kindRes(it)) }
    val title = when {
        r.kind == "manual" -> stringResource(R.string.kind_manual)
        r.kind == null -> stringResource(R.string.unknown_rec)
        else -> r.who ?: r.number?.let(::formatNumber) ?: stringResource(if (r.kind == "voip") R.string.kind_voip else R.string.number_hidden)
    }
    var asking by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopBar(title, a.back, TopAppBarDefaults.windowInsets) {
                IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.more_options)) }
                DropdownMenu(menu, { menu = false }) {
                    if (text != null) DropdownMenuItem({ Text(stringResource(R.string.redo)) }, { menu = false; a.redo() }, leadingIcon = { Icon(Icons.Rounded.Refresh, null) })
                    DropdownMenuItem({ Text(stringResource(R.string.delete)) }, { menu = false; asking = true }, leadingIcon = { Icon(Icons.Rounded.Delete, null) })
                }
            }
        },
        bottomBar = {
            // the only reader of the position: the rest of this screen does not redraw 5 times a second
            Surface(color = cs.surfaceContainer, tonalElevation = 3.dp) {
                PlayerBar(player, r.durationMs, a.player, Modifier.navigationBarsPadding().padding(start = Spacing.gutter, end = Spacing.md, bottom = Spacing.xs))
            }
        },
        containerColor = cs.background,
    ) { pad ->
        Box(Modifier.fillMaxSize().consumeWindowInsets(pad), contentAlignment = Alignment.TopCenter) { Column(Modifier.widthIn(max = MAX_WIDTH).fillMaxHeight().verticalScroll(rememberScrollState()).padding(pad).padding(horizontal = Spacing.gutter)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                KindBadge(r.kind, label = false, size = 48.dp)
                Column(Modifier.padding(start = Spacing.lg)) {
                    Text(place ?: kind ?: stringResource(R.string.unknown_rec), style = MaterialTheme.typography.titleMedium)
                    Text(
                        listOfNotNull(
                            kind.takeIf { place != null && r.kind != "manual" },
                            r.number?.takeIf { r.who != null }?.let(::formatNumber),
                            r.at.format(LONG_DAY).replaceFirstChar { it.uppercase(ES) } + ", " + timeSpan(r.at, r.durationMs),
                            r.durationMs.takeIf { it > 0 }?.let(::lasted),
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium.tabular, color = cs.onSurfaceVariant,
                    )
                }
            }
            Row(Modifier.padding(top = Spacing.md).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) { // one line that scrolls sideways: three chips do not fit a phone's width at every font size
                Action(Icons.Rounded.ContentCopy, R.string.copy_text, text != null, a.copy)
                Action(Icons.AutoMirrored.Rounded.Notes, R.string.share_text, text != null, a.shareText)
                Action(Icons.Rounded.AudioFile, R.string.share_audio, true, a.shareAudio)
            }
            if (r.bluetooth) Note(Icons.Rounded.Headphones, stringResource(R.string.bluetooth), MaterialTheme.extended.warning)
            if (r.earpiece) Note(Icons.Rounded.Hearing, stringResource(R.string.earpiece), MaterialTheme.extended.warning)
            r.silent?.let { Note(Icons.Rounded.MicOff, stringResource(if (it == SILENT_ALL) R.string.silent_all else R.string.silent_part), cs.error) }

            SectionTitle(Icons.AutoMirrored.Rounded.Notes, R.string.transcript, Modifier.padding(top = Spacing.xl, bottom = Spacing.sm))
            if (text != null) {
                if (text.isBlank()) Text(stringResource(R.string.transcript_empty), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
                else Script(remember(text) { turns(text) }, a.jump)
                val whisper = r.txInfo?.whisper == true
                if (whisper) Note(Icons.Rounded.Warning, stringResource(R.string.whisper_flag), MaterialTheme.extended.warning)
                val invented = remember(text, whisper) { if (whisper) hallucination(text) else null }
                invented?.let { Note(Icons.Rounded.Warning, stringResource(R.string.whisper_halluc, it), cs.error) }
                // a by-hand re-transcription running or waiting: the same card as a new one
                if (tx.progress?.key == r.key || r.wait?.redo == true) TxCard(r, tx, a.retry, Modifier.padding(top = Spacing.md))
            } else if (r.tx != TxState.Done || tx.progress?.key == r.key) { // Done with no text yet = the text is still being read
                TxCard(r, tx, a.retry)
            }
            if (backup) Row(Modifier.padding(top = Spacing.xl), verticalAlignment = Alignment.Top) {
                Icon(Icons.Rounded.CloudDone, null, Modifier.padding(top = 2.dp).size(16.dp), cs.onSurfaceVariant)
                Text(
                    stringResource(R.string.backup_line, upWord(r.up), r.textUp?.let { upWord(it) } ?: stringResource(R.string.backup_text_none)),
                    Modifier.padding(start = Spacing.sm), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                )
            }
            Info(r, backup)
            Spacer(Modifier.height(Spacing.xl))
        } }
    }
    if (asking) {
        val close = { asking = false }
        if (canDelete(r.up, r.textUp, r.tx == TxState.Running, backup)) ConfirmDialog(R.string.delete_title, if (backup) R.string.delete_body else R.string.delete_local_body, R.string.delete_confirm, close, danger = true, go = a.delete) else AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(if (backup) R.string.delete_wait_title else R.string.delete_busy_title)) },
            text = { Text(stringResource(R.string.delete_wait_body)) },
            confirmButton = { TextButton(close) { Text(stringResource(R.string.ok)) } },
        )
    }
}

/**
 * The transcript as a script: a line from a new voice opens with its name in that voice's ink and the time; the words under it in reading size.
 * A tap on a line with a time plays from there (TalkBack says so); a long press still selects text, across lines.
 */
@Composable
private fun Script(turns: List<Turn>, jump: (Long) -> Unit) {
    val inks = MaterialTheme.extended.speakers
    val cs = MaterialTheme.colorScheme
    val body = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp)
    SelectionContainer {
        Column {
            for ((i, t) in turns.withIndex()) {
                val seek = t.ms?.let { mmss(it) }
                val label = seek?.let { stringResource(R.string.seek_to, it) }
                Column(
                    Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                        .then(if (t.ms != null) Modifier.clickable(onClickLabel = label) { jump(t.ms) } else Modifier)
                        .padding(top = if (i == 0) 0.dp else if (t.same) Spacing.xs else Spacing.md, bottom = Spacing.xs),
                ) {
                    if ((t.speaker != null && !t.same) || (t.speaker == null && seek != null)) Row(verticalAlignment = Alignment.CenterVertically) {
                        t.speaker?.let { Text(it, Modifier.padding(end = Spacing.sm), style = MaterialTheme.typography.labelLarge, color = inks[t.voice % inks.size]) }
                        seek?.let { Text(it, style = MaterialTheme.typography.labelMedium.tabular, color = cs.onSurfaceVariant) }
                    }
                    Text(t.text, style = body)
                }
            }
        }
    }
}

/** What the app knows about this recording: how it was made, who transcribed it, whether the server holds the same bytes. */
@Composable
private fun Info(r: Item, backup: Boolean) {
    val none = stringResource(R.string.info_none)
    // what the app does not know is left out, not listed as a column of dashes
    @Composable fun row(icon: ImageVector, label: Int, value: String) { if (value != none && value.isNotEmpty()) InfoRow(icon, label, value) }
    fun at(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(DATE_TIME)
    val route = r.fact?.route?.takeIf { it.isNotEmpty() }?.split(',')?.map { stringResource(routeName(it)) }?.joinToString(" → ")
        ?: listOfNotNull(if (r.bluetooth) stringResource(R.string.route_bt) else null, if (r.earpiece) stringResource(R.string.route_earpiece) else null).joinToString(" · ").ifEmpty { none }
    SectionTitle(Icons.Rounded.Info, R.string.info_title, Modifier.padding(top = Spacing.xl, bottom = Spacing.xs))
    row(Icons.Rounded.Timer, R.string.info_duration, r.durationMs.takeIf { it > 0 }?.let(::mmss) ?: none)
    row(Icons.Rounded.Storage, R.string.info_size, r.sizeBytes.takeIf { it > 0 }?.let(::sizeText) ?: none)
    row(Icons.Rounded.Mic, R.string.info_source, r.fact?.let { stringResource(sourceName(it.source)) + " (${it.source})" + if (it.fgs == "bubble") " · " + stringResource(R.string.info_fgs_bubble) else "" } ?: none)
    row(Icons.Rounded.VolumeUp, R.string.info_route, route)
    row(Icons.Rounded.SettingsVoice, R.string.info_input, r.fact?.input?.takeIf { it.isNotEmpty() }?.split(',')?.map { stringResource(inputName(it)) }?.joinToString(" → ") ?: none)
    row(Icons.Rounded.GraphicEq, R.string.info_level, listOfNotNull(
        r.silent?.let { stringResource(if (it == SILENT_ALL) R.string.silent_all else R.string.silent_part) },
        r.fact?.peak?.let(::peakText)?.let { stringResource(R.string.info_peak, it) },
    ).joinToString(" · ").ifEmpty { none })
    row(Icons.AutoMirrored.Rounded.Notes, R.string.info_tx, r.txInfo?.let { t ->
        (t.used.map(::providerName) + listOfNotNull(stringResource(R.string.info_lang, t.lang ?: stringResource(R.string.info_lang_auto)), at(t.at))).joinToString(" · ")
    } ?: none)
    if (backup) row(Icons.Rounded.CloudDone, R.string.info_server, if (r.up == Up.Done) listOfNotNull(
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

private fun sourceName(source: String) = when (source) { SOURCE_CALL -> R.string.source_both; SOURCE_NET -> R.string.source_net; "$SOURCE_CALL+$SOURCE_MIC", "$SOURCE_NET+$SOURCE_MIC" -> R.string.source_mixed; else -> R.string.source_mic }

private fun inputName(label: String) = when (label) { "mic" -> R.string.input_mic; "bt" -> R.string.input_bt; "wired" -> R.string.input_wired; else -> R.string.input_other }

private fun routeName(label: String) = when (label) {
    "speaker" -> R.string.route_speaker; "earpiece" -> R.string.route_earpiece; "bt" -> R.string.route_bt; "wired" -> R.string.route_wired; else -> R.string.route_other
}

/** One way to take the recording out of the app, as an assist chip (48 dp to touch). */
@Composable
private fun Action(icon: ImageVector, label: Int, enabled: Boolean, onClick: () -> Unit) {
    AssistChip(onClick, { Text(stringResource(label)) }, enabled = enabled, leadingIcon = { Icon(icon, null, Modifier.size(AssistChipDefaults.IconSize)) })
}

@Composable
private fun Note(icon: ImageVector, text: String, tint: Color) {
    Row(Modifier.padding(top = Spacing.md), verticalAlignment = Alignment.Top) {
        Icon(icon, null, Modifier.padding(top = 1.dp).size(18.dp), tint)
        Text(text, Modifier.padding(start = Spacing.sm), style = MaterialTheme.typography.bodyMedium, color = tint)
    }
}

/**
 * What the transcription of this recording is doing, in two lines, the rest one tap away: while it runs, the model, the piece and how long Gemini has had the request, with a bar;
 * while it waits, why (in plain words) and when it is tried again, with Reintentar. «Ver detalles» adds the passes per model, the models ruled out for it, each model's pause, the key and the last failure.
 */
@Composable
private fun TxCard(r: Item, t: TxView, retry: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val p = t.progress?.takeIf { it.key == r.key }
    val w = r.wait
    var open by rememberSaveable(r.name) { mutableStateOf(false) }
    val small = MaterialTheme.typography.bodySmall
    val red = p == null && (r.tx == TxState.Failed || r.tx == TxState.Key)
    val bg = if (p != null) cs.secondaryContainer else if (red) cs.errorContainer else cs.surfaceContainerHigh
    val ink = if (p != null) cs.onSecondaryContainer else if (red) cs.onErrorContainer else cs.onSurface
    Surface(modifier.fillMaxWidth(), MaterialTheme.shapes.medium, bg) {
        Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 4.dp).semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }) {
            if (p != null) {
                Text(p.model?.let { stringResource(R.string.tx_now_title, modelName(it)) } ?: stringResource(R.string.tx_running), style = MaterialTheme.typography.titleSmall, color = ink)
                TxNowLine(p, t.clock, small, ink)
                TxBar(p, Modifier.padding(top = Spacing.sm, end = Spacing.sm))
            } else {
                if (w?.redo == true && r.tx == TxState.Done) Text(stringResource(R.string.redo_waiting), style = MaterialTheme.typography.titleSmall, color = ink) else TxTag(r.tx)
                Text(w?.why?.let { stringResource(reasonRes(it)) } ?: stringResource(txHelp(r.tx), "Gemini"), Modifier.padding(top = 4.dp, end = 8.dp), style = small, color = ink)
                if (r.tx != TxState.Key) WhenNext(t, small, ink)
                if (r.queue > 1 && r.place > 0) Text(stringResource(R.string.tx_queue, r.place), style = small, color = ink)
            }
            if (open) TxDetails(w, p, t, small, ink)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ open = !open }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(if (open) R.string.tx_details_hide else R.string.tx_details_show)) }
                Spacer(Modifier.weight(1f))
                if (p == null) Button(retry, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.retry)) } // filled: a tonal button disappears on this card
            }
        }
    }
}

@Composable
private fun TxDetails(w: TxWait?, p: TxProgress?, t: TxView, style: androidx.compose.ui.text.TextStyle, ink: Color) {
    val now = t.clock.value
    fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(DAY_TIME)
    Column(Modifier.padding(top = Spacing.sm), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        w?.busy?.forEach { (m, n) -> Text(stringResource(R.string.tx_d_attempt, modelName(m), n, MODEL_BUSY_PASSES), style = style, color = ink) }
        w?.gone?.forEach { (m, until) -> Text(stringResource(R.string.tx_d_gone, modelName(m), day(until)), style = style, color = ink) }
        t.pauses.forEach { (m, until) -> Text(modelName(m) + ": " + modelStateText(until, now), style = style, color = ink) }
        if (p != null && p.keyIndex > 0) Text(stringResource(R.string.tx_d_key, p.keyIndex, p.keyCount), style = style, color = ink)
        if (w?.why != null && w.at > 0) Text(stringResource(R.string.tx_d_last, stringResource(reasonRes(w.why)), agoText(w.at, now)), style = style, color = ink)
    }
}

private fun txHelp(tx: TxState) = when (tx) {
    TxState.Busy -> R.string.tx_busy_help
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
