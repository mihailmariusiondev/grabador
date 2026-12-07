package app.grabador.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallMade
import androidx.compose.material.icons.rounded.CallReceived
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grabador.Live
import app.grabador.R
import app.grabador.whisper
import app.grabador.HIT_OFF
import app.grabador.HIT_ON
import app.grabador.LOW_SPACE
import app.grabador.SILENT_ALL
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.SdCardAlert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.TextField
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Everything the main screen draws. [live] null = idle. [pulse] (elapsed ms, mic level) changes ten times a second, so only the live panel reads it. */
class HomeState(
    val live: Live?,
    val pulse: State<Pair<Long, Float>> = mutableStateOf(0L to 0f),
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
)

/** [name] = the recording in the player (Item.name), [ui] = where it is. */
class Playing(val name: String, val ui: PlayerUi)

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
)

private val ES = Locale.forLanguageTag("es-ES")

@Composable
fun HomeScreen(s: HomeState, a: HomeActions, today: LocalDate = LocalDate.now()) {
    val hasServer = s.server.kind != ServerKind.Unset // no server, no upload state on any row
    val soundOn = s.playing?.takeIf { it.ui.playing }?.name // the row whose play button says pause: a row only gets a yes or no, so the list does not follow the position
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
            // keyed: the items above the field come and go while searching, and an index-keyed field would be rebuilt (closing the keyboard) on the first key
            item(key = "title") {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp).height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.app_name), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                    IconButton(a.settings) { Icon(Icons.Rounded.Settings, stringResource(R.string.settings)) }
                }
            }
            if (s.live == null && s.results == null) item(key = "status") { StatusLine(s, a) }
            item(key = "search") { SearchField(s.query, a.search) }
            if (s.live != null) item(key = "live") { LivePanel(s.live, s.pulse, a.stop) }
            if (s.results != null) {
                if (s.results.isEmpty()) item(key = "none") {
                    EmptyState(Icons.Rounded.SearchOff, stringResource(R.string.search_none_title), stringResource(R.string.search_none_body), Modifier.padding(top = 48.dp))
                }
                items(s.results, key = { "hit" + it.name }) { RecRow(it, s.online, hasServer, it.name == soundOn, a) }
                return@LazyColumn
            }
            // One recording at a time: the top is either the idle panel or the live one, never both, never a start option while recording.
            if (s.live == null) item(key = "idle") { IdlePanel(s, a) }

            if (s.items.isEmpty()) item(key = "empty") {
                EmptyState(Icons.Rounded.Mic, stringResource(R.string.empty_title), stringResource(R.string.empty_body), Modifier.padding(top = 48.dp))
            }
            for ((day, rows) in s.items.groupBy { it.at.toLocalDate() }) {
                item(key = "day$day") { DayHeader(day, today) }
                items(rows, key = { it.uri?.toString() ?: "failed${it.at}" }) { RecRow(it, s.online, hasServer, it.name == soundOn, a) }
            }
        }
        s.playing?.let { p -> PlayerCard(p, s.items.firstOrNull { it.name == p.name }, a) }
    }
}

/** Pinned under the list while a recording is in the player: who it is, the close button and the player bar. */
@Composable
private fun PlayerCard(p: Playing, r: Item?, a: HomeActions) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp) {
        Column(Modifier.padding(start = 20.dp, end = 4.dp, bottom = 8.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(r?.let { itemTitle(it, false) } ?: stringResource(R.string.unknown_rec), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(a.closePlayer) { Icon(Icons.Rounded.Close, stringResource(R.string.player_close)) }
            }
            PlayerBar(p.ui, r?.durationMs ?: 0, a.player, Modifier.padding(end = 16.dp))
        }
    }
}

@Composable
private fun IdlePanel(s: HomeState, a: HomeActions) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(timer(0), style = MaterialTheme.typography.displayMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        RecordButton(live = false, level = 0f, onClick = a.start)
        Text(stringResource(R.string.rec_start), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.rec_manual_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (s.error != null) {
            Surface(Modifier.padding(horizontal = 16.dp, vertical = 16.dp), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.errorContainer) {
                Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 4.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(Icons.Rounded.Warning, null, Modifier.size(24.dp), MaterialTheme.colorScheme.error)
                        Text(
                            stringResource(s.error), Modifier.padding(start = 12.dp, end = 8.dp),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    if (s.error != R.string.save_failed) TextButton(a.start, Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.retry), color = MaterialTheme.colorScheme.onErrorContainer)
                    } else Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

@Composable
private fun LivePanel(live: Live, pulse: State<Pair<Long, Float>>, onStop: (String) -> Unit) {
    val (elapsedMs, level) = pulse.value
    val call = live.kind != "manual"
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp).padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                Spacer(Modifier.width(10.dp))
                Text(stringResource(when { live.stopping -> R.string.rec_stopping; call -> R.string.rec_call; else -> R.string.recording }), style = MaterialTheme.typography.titleLarge)
            }
            if (call) {
                val kind = stringResource(when (live.kind) { "entrante" -> R.string.kind_in; "saliente" -> R.string.kind_out; else -> R.string.kind_call })
                Text(
                    listOf(live.number?.let(::formatNumber) ?: kind, if (live.number == null) stringResource(R.string.rec_number_later) else kind).joinToString(" · "),
                    Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                )
            }
        }
        Text(timer(elapsedMs), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.displayMedium)
        LevelBar(level, Modifier.padding(top = 12.dp, bottom = 16.dp))
        RecordButton(live = true, level = level, enabled = !live.stopping, onClick = { onStop(live.id) })
        Text(stringResource(if (live.stopping) R.string.rec_stopping_hint else R.string.rec_stop), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium)
    }
}

private fun timer(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
}

/** The one big button: Grabar (microphone) when idle, Parar (square) while recording, its halo breathing with the mic level. */
@Composable
private fun RecordButton(live: Boolean, level: Float, enabled: Boolean = true, onClick: () -> Unit) {
    val halo by animateFloatAsState(1f + 0.3f * level, tween(120), label = "halo")
    Box(Modifier.size(136.dp), contentAlignment = Alignment.Center) {
        if (live) Box(Modifier.size(96.dp).scale(halo).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer))
        Surface(
            onClick, Modifier.size(96.dp).semantics { role = Role.Button }, enabled = enabled, shape = CircleShape,
            color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = if (enabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    if (live) Icons.Rounded.Stop else Icons.Rounded.Mic,
                    stringResource(if (live) R.string.rec_stop else R.string.rec_start), Modifier.size(44.dp),
                )
            }
        }
    }
}

@Composable
private fun LevelBar(level: Float, modifier: Modifier = Modifier) {
    val v by animateFloatAsState(level.coerceIn(0f, 1f), tween(100), label = "level")
    val desc = stringResource(R.string.rec_level)
    Box(
        modifier.fillMaxWidth(0.6f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .semantics { contentDescription = desc; progressBarRangeInfo = ProgressBarRangeInfo(v, 0f..1f) },
    ) {
        Box(Modifier.fillMaxWidth(v).fillMaxSize().background(MaterialTheme.colorScheme.primary))
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit) {
    TextField(
        query, onChange, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        placeholder = { Text(stringResource(R.string.search_hint)) },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = { if (query.isNotEmpty()) IconButton({ onChange("") }) { Icon(Icons.Rounded.Close, stringResource(R.string.search_clear)) } },
        singleLine = true, shape = MaterialTheme.shapes.large, colors = filledFieldColors().copy(focusedIndicatorColor = Color.Transparent),
    )
}

/** The one line under the title: "Todo funciona", or the one thing that does not, with the one button that fixes it. */
@Composable
private fun StatusLine(s: HomeState, a: HomeActions) {
    val cs = MaterialTheme.colorScheme
    val issue = issue(s.fix, s.engines, s.server, s.freeBytes < LOW_SPACE, s.languagesChosen, s.items.any { it.tx == TxState.Failed || it.tx == TxState.Key })
    val ok = issue == null
    var picking by remember { mutableStateOf(false) }
    if (picking) LanguagesDialog(s.languages, { picking = false }) { a.setLanguages(it) }
    val (title, detail, button, act) = when (issue) {
        null -> Say(R.string.status_ok)
        Issue.Calls -> Say(R.string.calls_bad, fixRes(s.fix), when (s.fix) { Fix.Accessibility, Fix.Service -> R.string.fix_accessibility_btn; Fix.Auto -> R.string.fix_auto_btn; else -> R.string.fix_grant_btn }) { s.fix?.let(a.fix) }
        Issue.LowSpace -> Say(R.string.low_space_title, R.string.low_space)
        Issue.NoKeys -> Say(R.string.issue_no_keys, R.string.issue_no_keys_body, R.string.add_key, a.settings)
        Issue.Rejected -> Say(R.string.banner_rejected_title, R.string.banner_rejected_body, R.string.banner_rejected_btn, a.settings)
        Issue.ServerDown -> Say(if (s.server.kind == ServerKind.Stale) R.string.issue_stale else R.string.issue_down, R.string.issue_down_body, R.string.retry, a.retry)
        Issue.UploadFailed -> Say(R.string.issue_upload, R.string.issue_upload_body, R.string.retry, a.retry)
        Issue.TxFailed -> Say(R.string.issue_tx, R.string.issue_tx_body, R.string.retry, a.retryTx)
        Issue.Languages -> Say(R.string.issue_languages, R.string.setup_languages_why, R.string.issue_languages_btn) { picking = true }
    }
    val ink = if (ok) cs.onSurface else cs.onErrorContainer
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), MaterialTheme.shapes.medium, if (ok) cs.surfaceVariant else cs.errorContainer) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Icon(if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.Warning, null, Modifier.size(24.dp), if (ok) MaterialTheme.extended.success else cs.error)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(stringResource(title), style = MaterialTheme.typography.titleSmall, color = ink)
                    detail?.let { d -> Text(if (issue == Issue.LowSpace) stringResource(d, "%.1f".format(ES, s.freeBytes / 1e9)) else stringResource(d), style = MaterialTheme.typography.bodySmall, color = ink) }
                }
            }
            if (button != null) Button(
                { act() }, Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError),
            ) { Text(stringResource(button)) }
        }
    }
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
        else -> day.format(DateTimeFormatter.ofPattern("EEEE d MMM", ES)).uppercase(ES)
    }
    Text(
        text, Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Who a recording is, for its row and the player bar: its number, or its kind when there is none. */
@Composable
private fun itemTitle(r: Item, failed: Boolean): String {
    val kind = stringResource(kindRes(r.kind))
    return when {
        r.kind == "manual" || r.kind == null || failed -> kind
        else -> r.number?.let(::formatNumber) ?: stringResource(R.string.number_hidden)
    }
}

/**
 * One recording. Icons say what is fine (backup, Bluetooth, recovered: small, no words); a line of text appears only for what needs a look
 * (upload failed, transcription stuck, silenced, interrupted). The first words of the transcript sit under the time.
 */
@Composable
private fun RecRow(r: Item, online: Boolean, hasServer: Boolean, on: Boolean, a: HomeActions) {
    val cs = MaterialTheme.colorScheme
    val failed = r.uri == null
    val kind = stringResource(kindRes(r.kind))
    val title = itemTitle(r, failed)
    // the direction is the icon (described to TalkBack); the word stays only where the icon is generic
    val meta = listOfNotNull(
        "%02d:%02d".format(r.at.hour, r.at.minute), r.durationMs.takeIf { it > 0 }?.let(::mmss), kind.takeIf { r.kind == "llamada" && !failed },
    ).joinToString(" · ")
    Row(Modifier.fillMaxWidth().clickable(enabled = !failed) { a.open(r) }.padding(start = Spacing.lg, end = Spacing.xs, top = Spacing.md, bottom = Spacing.md)) {
        Box(Modifier.padding(top = Spacing.xs)) { KindBadge(r.kind, failed) }
        // read as one item by TalkBack, except when it holds the Reintentar button
        Column(Modifier.weight(1f).padding(start = Spacing.md).semantics(mergeDescendants = r.up !is Up.Failed || failed) {}) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (r.snippet != null) "${r.at.format(DateTimeFormatter.ofPattern("d MMM", ES))} · $meta" else meta, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                if (!failed) Marks(r, online, hasServer)
            }
            val words = r.snippet?.let { highlighted(it) } ?: r.preview?.let { AnnotatedString(it) }
            words?.let { Text(it, Modifier.padding(top = Spacing.xs), style = MaterialTheme.typography.bodyMedium, color = if (r.snippet != null) cs.onSurface else cs.onSurfaceVariant, maxLines = if (r.snippet != null) 3 else 2, overflow = TextOverflow.Ellipsis) }
            if (failed) {
                Tag(Icons.Rounded.Warning, stringResource(R.string.rec_not_recorded), cs.error)
                r.failWhy?.let { Text(stringResource(failText(it)), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
                return@Column
            }
            if (hasServer) UpProblem(r.up, a.retry)
            if (r.tx != TxState.Done) TxTag(r.tx)
            r.silent?.let { Tag(Icons.Rounded.MicOff, stringResource(if (it == SILENT_ALL) R.string.silent_all else R.string.silent_part), cs.error) }
            if (r.interrupted) Tag(Icons.Rounded.Warning, stringResource(R.string.interrupted), cs.error)
        }
        if (!failed) {
            IconButton({ a.play(r) }) { Icon(if (on) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, stringResource(if (on) R.string.pause else R.string.play)) }
            IconButton({ a.share(r) }) { Icon(Icons.Rounded.Share, stringResource(R.string.share)) }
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
            Up.Pending -> if (online) Mark(Icons.Rounded.Schedule, R.string.u_pending, cs.onSurfaceVariant) else Mark(Icons.Rounded.CloudOff, R.string.u_offline, MaterialTheme.extended.warning)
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
        Text(up.why, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
        TxState.Offline -> Triple(Icons.Rounded.CloudOff, R.string.tx_offline, MaterialTheme.extended.warning)
        TxState.Quota -> Triple(Icons.Rounded.Schedule, R.string.tx_quota, MaterialTheme.extended.warning)
        TxState.Key -> Triple(Icons.Rounded.Warning, R.string.tx_key, cs.error)
        TxState.Failed -> Triple(Icons.Rounded.Warning, R.string.tx_failed, cs.error)
    }
    Tag(icon, stringResource(text), tint)
}

@Composable
private fun Tag(icon: ImageVector, text: String, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Row(Modifier.padding(top = Spacing.xs), verticalAlignment = Alignment.Top) {
        Icon(icon, null, Modifier.padding(top = 2.dp).size(16.dp), tint)
        Text(text, Modifier.padding(start = Spacing.sm), style = MaterialTheme.typography.bodySmall, color = tint)
    }
}
