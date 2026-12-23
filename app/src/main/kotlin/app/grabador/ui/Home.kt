package app.grabador.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.DpOffset
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grabador.*
import app.grabador.R
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the live panel shows ten times a second: elapsed ms, mic level 0..1, and the two live warnings (Android handing silence, the call on the earpiece). */
data class Pulse(val elapsedMs: Long = 0, val level: Float = 0f, val silenced: Boolean = false, val earpiece: Boolean = false,
    /** This call: both sides are being recorded (true) or only the microphone; null = nothing to say. */
    val both: Boolean? = null,
    /** The phone refuses the microphone now: nothing is being recorded. */
    val interrupted: Boolean = false)

/** Everything the main screen draws. [live] null = idle. [pulse] changes ten times a second, so only the live panel's leaves read it. */
class HomeState(
    val live: Live?,
    val pulse: State<Pulse> = mutableStateOf(Pulse()),
    val error: Int? = null,
    val fix: Fix? = null,
    val server: Server = Server(ServerKind.Ok),
    /** The keys the phone transcribes with. */
    val engines: Engines = Engines(1),
    val online: Boolean = true,
    val items: List<Item> = emptyList(),
    /** What is typed in the search field; [results] null = not searching. */
    val query: String = "",
    val results: List<Item>? = null,
    /** Free bytes where recordings are written; below LOW_SPACE the screen warns. */
    val freeBytes: Long = Long.MAX_VALUE,
    /** The languages of the calls and whether the person has picked them: until then the status line asks once. */
    val languages: List<String> = listOf("es"),
    val languagesChosen: Boolean = true,
    /** The recording loaded in the player (playing or paused), null = no player bar. */
    val playing: Playing? = null,
    /** What the transcription is doing now. */
    val tx: TxView = TxView(),
    /** A recording stopped and being saved (up to ~20 s for a call: the call log is read), null = none. */
    val saving: Live? = null,
    /** Epoch ms of the latest copy the server confirmed, null = none or no server. */
    val lastCopy: Long? = null,
    /** Which sides of the calls are recorded; null = no line. */
    val both: BothView? = null,
)

/**
 * [name] = the recording in the player (Item.name), [playing] whether the sound runs (the row's play/pause icon), [ui] where it is: read only by the player bar,
 * which redraws 5 times a second while playing; the list around it does not.
 */
class Playing(val name: String, val playing: Boolean, val ui: () -> PlayerUi) {
    constructor(name: String, ui: PlayerUi) : this(name, ui.playing, { ui })
}

class HomeActions(
    /** Grabar: always a new manual recording. */
    val start: () -> Unit = {},
    /** Parar for the recording with this id only. */
    val stop: (String) -> Unit = {},
    val settings: () -> Unit = {},
    val fix: (Fix) -> Unit = {},
    /** Play this recording in the app, or pause it when it is the one playing. */
    val play: (Item) -> Unit = {},
    val player: PlayerActions = PlayerActions(),
    /** Closes the player bar (stops the sound). */
    val closePlayer: () -> Unit = {},
    val share: (Item) -> Unit = {},
    /** Sends again what the server has not taken. */
    val retry: () -> Unit = {},
    /** Transcribes again what failed. */
    val retryTx: () -> Unit = {},
    val open: (Item) -> Unit = {},
    val search: (String) -> Unit = {},
    val setLanguages: (List<String>) -> Unit = {},
    val both: () -> Unit = {},
)


private val ES = Locale.forLanguageTag("es-ES")

/** The widest a screen's column grows: Material's medium width, so lines stay readable on a tablet or a wide window. */
val MAX_WIDTH = 640.dp
// built once: a formatter per row and redraw was an allocation for every visible row
private val DAY = DateTimeFormatter.ofPattern("EEEE d MMM", ES)
private val SHORT_DAY = DateTimeFormatter.ofPattern("d MMM", ES)

/**
 * The list first: a top app bar, one status strip, the search field and the recordings by day; Grabar is the screen's one floating action.
 * While recording, the FAB gives way to the live bar pinned at the bottom (red: recording now), which turns into the saving bar after Parar; the player sits under it while a recording is loaded.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(s: HomeState, a: HomeActions, today: LocalDate = LocalDate.now()) {
    val hasServer = s.server.kind != ServerKind.Unset // no server, no upload state on any row
    val soundOn = s.playing?.takeIf { it.playing }?.name // the row whose play button says pause: a row only gets a yes or no, so the list does not follow the position
    val days = remember(s.items) { s.items.groupBy { it.at.toLocalDate() } }
    val searching = s.results != null
    val haptic = LocalHapticFeedback.current
    val bar = TopAppBarDefaults.pinnedScrollBehavior()
    val fab = s.live == null && !searching
    Scaffold(
        Modifier.nestedScroll(bar.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name), Modifier.semantics { heading() }) },
                actions = { IconButton(a.settings) { Icon(Icons.Rounded.Settings, stringResource(R.string.settings)) } },
                scrollBehavior = bar,
            )
        },
        floatingActionButton = {
            if (fab) ExtendedFloatingActionButton(
                // the FAB clears its text from the semantics: TalkBack reads the icon's description
                text = { Text(stringResource(R.string.rec_start)) }, icon = { Icon(Icons.Rounded.Mic, stringResource(R.string.rec_start)) },
                onClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); a.start() },
            )
        },
        bottomBar = {
            // each bar pads itself for the navigation bar (or the keyboard), so only the lowest one does
            if (s.live != null || s.saving != null || s.playing != null) Column {
                s.live?.let { LiveBar(it, s.pulse, last = s.saving == null && s.playing == null) { id -> haptic.performHapticFeedback(HapticFeedbackType.LongPress); a.stop(id) } }
                s.saving?.let { SavingBar(it, last = s.playing == null) } // a new call can start while the last one is still being saved: both show
                s.playing?.let { p -> PlayerCard(p, s.items.firstOrNull { it.name == p.name }, a) }
            }
        },
        // the keyboard is part of the content insets: the list's end stays above it while searching
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { pad ->
        val d = LocalLayoutDirection.current
        val padding = PaddingValues(pad.calculateStartPadding(d), pad.calculateTopPadding(), pad.calculateEndPadding(d), pad.calculateBottomPadding() + if (fab) 88.dp else Spacing.lg)
        // a phone column on any width: on a tablet or a wide window the rows keep a readable length instead of stretching
        Box(Modifier.fillMaxSize().consumeWindowInsets(pad), contentAlignment = Alignment.TopCenter) { LazyColumn(Modifier.fillMaxHeight().widthIn(max = MAX_WIDTH), contentPadding = padding) {
            // keyed: the items above the field come and go while searching, and an index-keyed field would be rebuilt (closing the keyboard) on the first key
            if (!searching) item(key = "status", contentType = "status") { Column { StatusStrip(s, a); if (s.both != null && s.fix == null) BothLine(s.both, a.both) } } // with the calls not recorded at all, which sides is not the question
            if (s.error != null && s.live == null && !searching) item(key = "error", contentType = "status") { RecordError(s.error, a.start) }
            item(key = "search", contentType = "search") { SearchField(s.query, a.search) }
            if (s.results != null) {
                if (s.results.isEmpty()) item(key = "none", contentType = "empty") {
                    EmptyState(Icons.Rounded.SearchOff, stringResource(R.string.search_none_title), stringResource(R.string.search_none_body), Modifier.padding(top = 48.dp))
                }
                items(s.results, key = { "hit" + it.name }, contentType = { "row" }) { RecRow(it, s.online, hasServer, it.name == soundOn, s.tx, a) }
                return@LazyColumn
            }
            if (s.items.isEmpty()) item(key = "empty", contentType = "empty") {
                EmptyState(Icons.Rounded.Mic, stringResource(R.string.empty_title), stringResource(R.string.empty_body), Modifier.padding(top = 48.dp))
            }
            for ((day, rows) in days) {
                item(key = "day$day", contentType = "day") { DayHeader(day, today) }
                items(rows, key = { it.uri?.toString() ?: "failed${it.at}" }, contentType = { "row" }) { RecRow(it, s.online, hasServer, it.name == soundOn, s.tx, a) }
            }
        }
        }
    }
}

/** Pinned at the bottom while a recording is in the player: who it is, the close button and the player bar. */
@Composable
private fun PlayerCard(p: Playing, r: Item?, a: HomeActions) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp) {
        Column(Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)).padding(start = Spacing.gutter, end = Spacing.xs, bottom = Spacing.xs)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(r?.let { itemTitle(it, false) } ?: stringResource(R.string.unknown_rec), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(a.closePlayer) { Icon(Icons.Rounded.Close, stringResource(R.string.player_close)) }
            }
            PlayerBar(p.ui, r?.durationMs ?: 0, a.player, Modifier.padding(end = Spacing.md))
        }
    }
}

/** «No se pudo grabar» after Grabar: what happened and Reintentar (none when saving failed: trying again would not save it). */
@Composable
private fun RecordError(error: Int, retry: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Banner(Icons.Rounded.Warning, cs.errorContainer, cs.onErrorContainer, cs.error) {
        Text(stringResource(error), style = MaterialTheme.typography.bodyMedium, color = cs.onErrorContainer)
        if (error != R.string.save_failed) TextButton(retry, Modifier.align(Alignment.End).heightIn(min = 48.dp)) { Text(stringResource(R.string.retry), color = cs.onErrorContainer) }
    }
}

/** A tonal card at the top of the list: an icon and what it says; the list's one place for news. */
@Composable
private fun Banner(icon: ImageVector, bg: Color, ink: Color, iconTint: Color, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(horizontal = Spacing.gutter, vertical = Spacing.xs), MaterialTheme.shapes.large, bg, ink) {
        Row(Modifier.padding(start = Spacing.lg, top = Spacing.md, end = Spacing.md, bottom = Spacing.md)) {
            Icon(icon, null, Modifier.padding(top = 2.dp).size(20.dp), iconTint)
            Column(Modifier.padding(start = Spacing.md).weight(1f).semantics(mergeDescendants = false) { liveRegion = LiveRegionMode.Polite }, content = content)
        }
    }
}

/**
 * The recording now, pinned at the bottom in the recording red: what it is and the time on one line, the mic level under it, Parar at the end, plus a live warning while Android hands
 * silence or the call is on the earpiece. [pulse] changes ten times a second: the timer reads only its seconds, the warnings only their yes/no, the level is read where it is drawn.
 */
@Composable
private fun LiveBar(live: Live, pulse: State<Pulse>, last: Boolean, onStop: (String) -> Unit) {
    val x = MaterialTheme.extended
    val call = live.kind != "manual"
    val seconds = remember(pulse) { derivedStateOf { pulse.value.elapsedMs / 1000 } }
    val silenced = remember(pulse) { derivedStateOf { pulse.value.silenced } }
    val earpiece = remember(pulse) { derivedStateOf { pulse.value.earpiece } }
    val both = remember(pulse) { derivedStateOf { pulse.value.both } }
    val interrupted = remember(pulse) { derivedStateOf { pulse.value.interrupted } }
    val level = remember { Animatable(0f) }
    LaunchedEffect(pulse) { snapshotFlow { pulse.value.level.coerceIn(0f, 1f) }.collectLatest { level.animateTo(it, tween(100)) } }
    Surface(Modifier.fillMaxWidth(), color = x.rec, contentColor = x.onRec, shape = MaterialTheme.shapes.extraLarge.copy(bottomStart = CornerSize(0), bottomEnd = CornerSize(0))) {
        Column((if (last) Modifier.navigationBarsPadding() else Modifier).padding(start = Spacing.xl, end = Spacing.lg, top = Spacing.lg, bottom = Spacing.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                    Text(stringResource(when { live.stopping -> R.string.rec_stopping; interrupted.value -> R.string.rec_interrupted; call -> R.string.rec_call; else -> R.string.recording }), style = MaterialTheme.typography.titleMedium)
                    if (call) {
                        val kind = stringResource(when (live.kind) { "entrante" -> R.string.kind_in; "saliente" -> R.string.kind_out; "voip" -> R.string.kind_voip; else -> R.string.kind_call })
                        Text(
                            if (live.kind == "voip") kind else listOf(live.number?.let(::formatNumber) ?: kind, if (live.number == null) stringResource(R.string.rec_number_later) else kind).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                LiveTimer(seconds, Modifier.padding(horizontal = Spacing.md))
            }
            LevelBar({ level.value }, Modifier.padding(top = Spacing.md))
            if (interrupted.value) Column(Modifier.padding(top = Spacing.md)) { Warning(Icons.Rounded.MicOff, R.string.live_interrupted) }
            else both.value?.let { Text(stringResource(if (it) R.string.both_live_yes else R.string.both_live_no), Modifier.padding(top = Spacing.sm), style = MaterialTheme.typography.bodyMedium) }
            LiveWarnings(silenced, earpiece)
            Button(
                { onStop(live.id) }, Modifier.fillMaxWidth().padding(top = Spacing.md).heightIn(min = 48.dp), enabled = !live.stopping,
                colors = ButtonDefaults.buttonColors(containerColor = x.onRec, contentColor = x.rec, disabledContainerColor = x.onRec.copy(alpha = .4f), disabledContentColor = x.rec),
            ) {
                Icon(Icons.Rounded.Stop, null, Modifier.size(20.dp))
                Text(stringResource(if (live.stopping) R.string.rec_stopping_hint else R.string.rec_stop), Modifier.padding(start = Spacing.sm))
            }
        }
    }
}

/** Redraws once a second, not ten times. */
@Composable
private fun LiveTimer(seconds: State<Long>, modifier: Modifier) = Text(timer(seconds.value * 1000), modifier, style = MaterialTheme.typography.headlineMedium.tabular)

/** «El micrófono recibe silencio» and «En el auricular»: what would otherwise only show on the row after the call. */
@Composable
private fun LiveWarnings(silenced: State<Boolean>, earpiece: State<Boolean>) {
    if (!silenced.value && !earpiece.value) return
    Column(Modifier.padding(top = Spacing.md).semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        if (silenced.value) Warning(Icons.Rounded.MicOff, R.string.live_silenced)
        if (earpiece.value) Warning(Icons.Rounded.Hearing, R.string.live_earpiece)
    }
}

/** A warning on the red bar: the bar's own ink on a darker veil, so it reads on the red in both themes. */
@Composable
private fun Warning(icon: ImageVector, text: Int) {
    Surface(shape = MaterialTheme.shapes.medium, color = Color.Black.copy(alpha = .22f)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.md, vertical = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(18.dp))
            Text(stringResource(text), Modifier.padding(start = Spacing.sm), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** After Parar, until the recording is in the list: closing the file, reading the call log for the number (up to ~15 s) and exporting it. Sits where the live bar was. */
@Composable
private fun SavingBar(r: Live, last: Boolean) {
    val cs = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), color = cs.secondaryContainer, contentColor = cs.onSecondaryContainer, shape = MaterialTheme.shapes.extraLarge.copy(bottomStart = CornerSize(0), bottomEnd = CornerSize(0))) {
        Column((if (last) Modifier.navigationBarsPadding() else Modifier).padding(horizontal = Spacing.xl, vertical = Spacing.lg).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            Text(stringResource(R.string.saving_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(if (r.kind == "manual" || r.kind == "voip") R.string.saving_manual else R.string.saving_call), style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = Spacing.md), color = cs.onSecondaryContainer, trackColor = cs.onSecondaryContainer.copy(alpha = .2f))
        }
    }
}

private fun timer(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
}

/** The mic level, drawn from [level] in the draw phase: ten changes a second redraw a rectangle, never the composition. */
@Composable
private fun LevelBar(level: () -> Float, modifier: Modifier = Modifier) {
    val desc = stringResource(R.string.rec_level)
    val fill = LocalContentColor.current
    Box(
        modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(fill.copy(alpha = .3f))
            .semantics { contentDescription = desc }
            .drawBehind { drawRect(fill, size = size.copy(width = size.width * level().coerceIn(0f, 1f))) },
    )
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit) {
    TextField(
        query, onChange, Modifier.fillMaxWidth().padding(horizontal = Spacing.gutter, vertical = Spacing.sm),
        placeholder = { Text(stringResource(R.string.search_hint)) },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = { if (query.isNotEmpty()) IconButton({ onChange("") }) { Icon(Icons.Rounded.Close, stringResource(R.string.search_clear)) } },
        singleLine = true, shape = CircleShape,
        colors = filledFieldColors().copy(focusedIndicatorColor = Color.Transparent, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}

/**
 * The one line under the bar. All well: «Todo funciona» in a quiet line (and when the server last took a copy). Transcribing or waiting: a calm card with what Gemini is doing now
 * and the queue. Something wrong: the one thing, and the one button that fixes it, in the error colours.
 */
@Composable
private fun StatusStrip(s: HomeState, a: HomeActions) {
    val cs = MaterialTheme.colorScheme
    val issue = issue(s.fix, s.engines, s.server, s.freeBytes < LOW_SPACE, s.languagesChosen, s.items.any { it.tx == TxState.Failed || it.tx == TxState.Key })
    var picking by rememberSaveable { mutableStateOf(false) } // survives a rotation with the dialog open
    if (picking) LanguagesDialog(s.languages, { picking = false }) { a.setLanguages(it) }
    val running = s.tx.progress
    val waiting = s.items.count { it.uri != null && it.tx != TxState.Done && it.key != running?.key }
    if (issue == null && running == null && waiting == 0) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.gutter, vertical = Spacing.xs).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.CheckCircle, null, Modifier.size(18.dp), MaterialTheme.extended.success)
            Column(Modifier.padding(start = Spacing.sm)) {
                Text(stringResource(R.string.status_ok), style = MaterialTheme.typography.bodyMedium)
                if (s.lastCopy != null && s.server.kind != ServerKind.Unset) Text(stringResource(R.string.status_ok_copy, agoText(s.lastCopy)), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        }
        return
    }
    if (issue == null) { // nothing to fix, but the transcription is working or waiting: calm, not red
        Banner(if (running != null) Icons.Rounded.Sync else Icons.Rounded.Schedule, cs.surfaceContainerHigh, cs.onSurface, cs.primary) {
            val small = MaterialTheme.typography.bodyMedium
            if (running != null) {
                Text(stringResource(R.string.status_tx_running), style = MaterialTheme.typography.titleSmall)
                TxNowLine(running, s.tx.clock, small, cs.onSurfaceVariant)
                if (waiting > 0) Text(pluralStringResource(R.plurals.status_tx_waiting, waiting, waiting), style = small, color = cs.onSurfaceVariant)
                TxBar(running, Modifier.padding(top = Spacing.sm, end = Spacing.xs))
            } else {
                Text(pluralStringResource(R.plurals.status_tx_waiting, waiting, waiting), style = MaterialTheme.typography.titleSmall)
                WhenNext(s.tx, small, cs.onSurfaceVariant, short = true)
            }
        }
        return
    }
    val (title, detail, button, act) = when (issue) {
        Issue.Calls -> Say(R.string.calls_bad, fixRes(s.fix), when (s.fix) { Fix.Accessibility, Fix.Service -> R.string.fix_accessibility_btn; Fix.Auto -> R.string.fix_auto_btn; else -> R.string.fix_grant_btn }) { s.fix?.let(a.fix) }
        Issue.LowSpace -> Say(R.string.low_space_title, R.string.low_space)
        Issue.NoKeys -> Say(R.string.issue_no_keys, R.string.issue_no_keys_body, R.string.add_key, a.settings)
        Issue.Rejected -> Say(R.string.banner_rejected_title, R.string.banner_rejected_body, R.string.banner_rejected_btn, a.settings)
        Issue.ServerDown -> Say(if (s.server.kind == ServerKind.Stale) R.string.issue_stale else R.string.issue_down, R.string.issue_down_body, R.string.retry, a.retry)
        Issue.UploadFailed -> Say(R.string.issue_upload, R.string.issue_upload_body, R.string.retry, a.retry)
        Issue.TxFailed -> Say(R.string.issue_tx, R.string.issue_tx_body, R.string.retry, a.retryTx)
        Issue.Languages -> Say(R.string.issue_languages, R.string.setup_languages_why, R.string.issue_languages_btn) { picking = true }
    }
    // a question is not a fault: the languages ask in the calm colours
    val calm = issue == Issue.Languages
    val bg = if (calm) cs.secondaryContainer else cs.errorContainer
    val ink = if (calm) cs.onSecondaryContainer else cs.onErrorContainer
    Banner(if (calm) Icons.Rounded.Translate else Icons.Rounded.Warning, bg, ink, if (calm) ink else cs.error) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
        detail?.let { d -> Text(if (issue == Issue.LowSpace) stringResource(d, "%.1f".format(ES, s.freeBytes / 1e9)) else stringResource(d), style = MaterialTheme.typography.bodyMedium) }
        if (button != null) Button(
            { act() }, Modifier.align(Alignment.End).padding(top = Spacing.sm).heightIn(min = 48.dp),
            colors = if (calm) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError),
        ) { Text(stringResource(button)) }
    }
}

/** «Gemini 4 Hydrogen · parte 2 de 4 · esperando respuesta 1:32»: the only part of a screen that reads the [clock] every second while a request is out. */
@Composable
internal fun TxNowLine(p: TxProgress, clock: State<Long>, style: TextStyle, color: Color) {
    val parts = listOfNotNull(
        p.model?.let(::modelName),
        if (p.pieces > 1) stringResource(R.string.tx_piece, p.piece + 1, p.pieces) else null,
        if (p.sentAt > 0) stringResource(R.string.tx_answer_wait) + " " + mmss(maxOf(0, clock.value - p.sentAt)) else stringResource(R.string.tx_turn_wait),
    )
    Text(parts.joinToString(" · "), style = style, color = color)
}

/** When a waiting recording is tried again: Gemini paused until a time (every model resting), the queued pass's time, or when the network is back; nothing when none is known. */
@Composable
internal fun WhenNext(t: TxView, style: TextStyle, color: Color, short: Boolean = false) {
    val back = geminiBackAt(t.pauses)
    val now = t.clock.value
    val text = when {
        back != null -> stringResource(R.string.tx_paused, hhmm(back))
        !t.online -> stringResource(R.string.tx_next_net)
        t.next != null -> if (short) stringResource(R.string.status_next, hhmm(t.next)) else stringResource(R.string.tx_next, hhmm(t.next), lasted(maxOf(60_000, t.next - now)))
        else -> return
    }
    Text(text, style = style, color = color)
}

/** What the status line says: [title], an optional [detail] and the one [button] with what it does. */
private data class Say(val title: Int, val detail: Int? = null, val button: Int? = null, val act: () -> Unit = {})

/** What the status card says about the calls: nothing wrong, or the one thing to fix. */
internal fun fixRes(fix: Fix?) = when (fix) {
    null -> R.string.calls_ok_sub
    Fix.Accessibility -> R.string.fix_accessibility
    Fix.Service -> R.string.fix_service
    Fix.Mic -> R.string.fix_mic
    Fix.Phone -> R.string.fix_phone
    Fix.Auto -> R.string.fix_auto
}

@Composable
private fun DayHeader(day: LocalDate, today: LocalDate) {
    val text = when (day) {
        today -> stringResource(R.string.today)
        today.minusDays(1) -> stringResource(R.string.yesterday)
        else -> day.format(DAY).replaceFirstChar { it.uppercase(ES) }
    }
    Text(
        text, Modifier.padding(start = Spacing.gutter, end = Spacing.gutter, top = Spacing.xl, bottom = Spacing.xs).semantics { heading() },
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
    )
}

/** Who a recording is, for its row and the player bar: its number, or its kind when there is none. */
@Composable
private fun itemTitle(r: Item, failed: Boolean): String {
    val kind = stringResource(kindRes(r.kind))
    return when {
        r.kind == "manual" || r.kind == null || failed -> kind
        else -> r.who ?: r.number?.let(::formatNumber) ?: if (r.kind == "voip") kind else stringResource(R.string.number_hidden)
    }
}

/**
 * One recording, as a Material list row: the direction in a disc, who on the first line, when and how long on the second (with the quiet marks), then the first words of the text or
 * what its transcription is doing; play/pause at the end. A long press offers sharing the audio. A line in a state colour appears only for what needs a look.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecRow(r: Item, online: Boolean, hasServer: Boolean, on: Boolean, t: TxView, a: HomeActions) {
    val cs = MaterialTheme.colorScheme
    val failed = r.uri == null
    val kind = stringResource(kindRes(r.kind))
    val title = itemTitle(r, failed)
    var menu by remember { mutableStateOf(false) }
    val actions = stringResource(R.string.rec_actions)
    // the direction is the badge (described to TalkBack); the word stays only where the badge is generic
    val meta = listOfNotNull(
        r.number?.takeIf { r.who != null }?.let(::formatNumber),
        r.at.takeIf { r.snippet != null }?.format(SHORT_DAY),
        timeSpan(r.at, r.durationMs),
        r.durationMs.takeIf { it > 0 }?.let(::lasted),
        kind.takeIf { r.kind == "llamada" && !failed },
    ).joinToString(" · ")
    Box {
        Row(
            Modifier.fillMaxWidth()
                .combinedClickable(enabled = !failed, onLongClickLabel = actions, onLongClick = { menu = true }) { a.open(r) }
                .padding(start = Spacing.gutter, end = Spacing.xs, top = Spacing.md, bottom = Spacing.md),
        ) {
            KindBadge(r.kind, failed)
            // read as one item by TalkBack, except when it holds the Reintentar button
            Column(Modifier.weight(1f).padding(start = Spacing.lg).semantics(mergeDescendants = r.up !is Up.Failed || failed) {}) {
                Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(meta, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium.tabular, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!failed) Marks(r, online, hasServer)
                }
                val words = r.snippet?.let { highlighted(it) } ?: r.preview?.let { AnnotatedString(it) }
                words?.let { Text(it, Modifier.padding(top = Spacing.xs), style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, maxLines = if (r.snippet != null) 3 else 2, overflow = TextOverflow.Ellipsis) }
                if (failed) {
                    Tag(Icons.Rounded.Warning, stringResource(R.string.rec_not_recorded), cs.error)
                    r.failWhy?.let { Text(stringResource(failText(it)), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
                    return@Column
                }
                if (hasServer) UpProblem(r.up, a.retry)
                val now = t.progress?.takeIf { it.key == r.key && it.kind == "new" }
                if (now != null) {
                    Tag(Icons.AutoMirrored.Rounded.Notes, stringResource(R.string.tx_running), cs.primary)
                    TxNowLine(now, t.clock, MaterialTheme.typography.bodySmall, cs.onSurfaceVariant)
                    TxBar(now, Modifier.padding(top = Spacing.sm, end = Spacing.md))
                } else if (r.tx != TxState.Done) {
                    TxTag(r.tx)
                    if (r.queue > 1 && r.place > 0) Text(stringResource(R.string.tx_queue, r.place), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                r.silent?.let { Tag(Icons.Rounded.MicOff, stringResource(if (it == SILENT_ALL) R.string.silent_all else R.string.silent_part), cs.error) }
                if (r.interrupted) Tag(Icons.Rounded.Warning, stringResource(R.string.interrupted), cs.error)
            }
            if (!failed) IconButton({ a.play(r) }) {
                Icon(if (on) Icons.Rounded.PauseCircle else Icons.Rounded.PlayCircle, stringResource(if (on) R.string.pause else R.string.play), Modifier.size(32.dp), cs.primary)
            }
        }
        DropdownMenu(menu, { menu = false }, offset = DpOffset(Spacing.xl * 3, 0.dp)) {
            DropdownMenuItem({ Text(stringResource(R.string.share_audio)) }, { menu = false; a.share(r) }, leadingIcon = { Icon(Icons.Rounded.Share, null) })
        }
    }
}

/** The quiet icons after the time: backup state (when it is not an error) and the marks that only inform. Each one is described to TalkBack. */
@Composable
private fun Marks(r: Item, online: Boolean, hasServer: Boolean) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.padding(start = Spacing.sm), horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
        if (hasServer) when (r.up) {
            Up.Done -> Mark(Icons.Rounded.CloudDone, R.string.u_done, MaterialTheme.extended.success)
            Up.Pending -> if (online) Mark(Icons.Rounded.CloudUpload, R.string.u_pending, cs.onSurfaceVariant) else Mark(Icons.Rounded.CloudOff, R.string.u_offline, MaterialTheme.extended.warning)
            else -> {}
        }
        if (r.bluetooth) Mark(Icons.Rounded.Headphones, R.string.bluetooth, cs.onSurfaceVariant)
        if (r.earpiece) Mark(Icons.Rounded.Hearing, R.string.earpiece, cs.onSurfaceVariant)
        if (r.recovered) Mark(Icons.Rounded.Restore, R.string.recovered, cs.onSurfaceVariant)
        if (r.txInfo?.whisper == true) Mark(Icons.Rounded.Warning, R.string.whisper_flag, MaterialTheme.extended.warning)
    }
}

@Composable
private fun Mark(icon: ImageVector, desc: Int, tint: Color) = Icon(icon, stringResource(desc), Modifier.size(18.dp), tint)

/** Upload failed or in conflict: the one backup state that needs a line, with Reintentar beside it. */
@Composable
private fun UpProblem(up: Up, retry: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    if (up !is Up.Failed && up != Up.Conflict) return
    Tag(Icons.Rounded.Warning, stringResource(if (up is Up.Failed) R.string.u_error else R.string.u_conflict), cs.error)
    if (up is Up.Failed) {
        Text(upWhy(up.why)?.let { stringResource(it) } ?: up.why, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        TextButton(retry, Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(end = Spacing.md)) { Text(stringResource(R.string.retry)) }
    }
}

/** Search fragment: the matched words in the accent's weight and tint. */
@Composable
fun highlighted(snippet: String): AnnotatedString {
    val mark = SpanStyle(fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer, background = MaterialTheme.colorScheme.primaryContainer)
    return buildAnnotatedString {
        var on = false
        for (part in snippet.split(HIT_ON, HIT_OFF)) {
            if (on) withStyle(mark) { append(part) } else append(part)
            on = !on
        }
    }
}

@Composable
fun TxTag(tx: TxState) {
    val cs = MaterialTheme.colorScheme
    val (icon, text, tint) = when (tx) {
        TxState.Done -> return
        TxState.Running -> Triple(Icons.AutoMirrored.Rounded.Notes, R.string.tx_running, cs.onSurfaceVariant)
        TxState.Waiting -> Triple(Icons.Rounded.Schedule, R.string.tx_waiting, cs.onSurfaceVariant)
        TxState.Busy -> Triple(Icons.Rounded.HourglassTop, R.string.tx_busy, MaterialTheme.extended.warning)
        TxState.Offline -> Triple(Icons.Rounded.CloudOff, R.string.tx_offline, MaterialTheme.extended.warning)
        TxState.Quota -> Triple(Icons.Rounded.Schedule, R.string.tx_quota, MaterialTheme.extended.warning)
        TxState.Key -> Triple(Icons.Rounded.Warning, R.string.tx_key, cs.error)
        TxState.Failed -> Triple(Icons.Rounded.Warning, R.string.tx_failed, cs.error)
    }
    Tag(icon, stringResource(text), tint)
}

/** A thin bar for the recording being transcribed: over its pieces when it has more than one, moving otherwise (one request, no way to know how far Gemini is). */
@Composable
internal fun TxBar(p: TxProgress, modifier: Modifier = Modifier) {
    if (p.pieces > 1) LinearProgressIndicator({ (p.piece.toFloat() / p.pieces).coerceIn(0f, 1f) }, modifier.fillMaxWidth())
    else LinearProgressIndicator(modifier.fillMaxWidth())
}

@Composable
private fun Tag(icon: ImageVector, text: String, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Row(Modifier.padding(top = Spacing.xs), verticalAlignment = Alignment.Top) {
        Icon(icon, null, Modifier.padding(top = 2.dp).size(16.dp), tint)
        Text(text, Modifier.padding(start = Spacing.sm), style = MaterialTheme.typography.bodySmall, color = tint)
    }
}
