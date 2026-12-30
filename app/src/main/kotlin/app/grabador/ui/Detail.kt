package app.grabador.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import app.grabador.*
import app.grabador.R
import java.time.LocalDate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first

/** What was said, read from its file: [text] null = there is none yet, and then [draft] is the server's provisional one, if it has come: shown, never shared or copied. */
class Script(val text: String?, val draft: String? = null) { val turns = (text ?: draft)?.let(::turns).orEmpty() }

class DetailActions(
    val back: () -> Unit = {},
    /** Play from here; null while a recording is being made: the sound would get into it. */
    val listen: ((Long) -> Unit)? = {},
    /** Every call with this person; null when there is nobody to look for. */
    val person: (() -> Unit)? = null,
    /** Opens the phone's own new-contact screen with this number filled in. */
    val saveContact: () -> Unit = {},
    val copy: () -> Unit = {},
    val shareAudio: () -> Unit = {},
    val shareText: () -> Unit = {},
    val shareAgreed: () -> Unit = {},
    val redo: () -> Unit = {},
    /** true = the person was told that there is no copy on the server. */
    val delete: (Boolean) -> Unit = {},
)

/** One recording: what was agreed, then everything that was said; a tap on any of it plays from there. [script] null = still being read; [player] null = its sound is not loaded. */
@Composable
fun DetailScreen(r: Item, script: Script?, ownName: String, backup: Boolean, today: LocalDate, player: () -> PlayerUi?, dock: @Composable () -> Unit, a: DetailActions) = Page(dock) {
    var asking by rememberSaveable { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf(false) }
    if (asking) DeleteDialog(goodbye(r.up, r.textUp, r.tx == TxState.Running, backup), { asking = false }, a.delete)
    if (details) DetailsDialog(r, backup, today) { details = false }
    val text = script?.text?.takeIf { it.isNotBlank() }
    TopBar(title(r), occasion(r, today), a.back) {
        Menu(Icons.Outlined.Share, R.string.share, listOfNotNull(
            Entry(stringResource(R.string.agreed), go = a.shareAgreed).takeIf { r.points.isNotEmpty() },
            Entry(stringResource(R.string.the_text), go = a.shareText).takeIf { text != null },
            Entry(stringResource(R.string.the_audio), go = a.shareAudio),
        ))
        Menu(Icons.Rounded.MoreVert, R.string.more_options, listOfNotNull(
            a.person?.let { Entry(stringResource(R.string.all_calls, title(r)), go = it) },
            Entry(stringResource(R.string.save_contact), go = a.saveContact).takeIf { r.unsaved },
            Entry(stringResource(R.string.copy_text), go = a.copy).takeIf { text != null },
            Entry(stringResource(if (r.redo) R.string.redo_waiting else R.string.redo), !r.redo && r.tx != TxState.Running, a.redo).takeIf { script?.text != null },
            Entry(stringResource(R.string.details)) { uiLog("details"); details = true },
            Entry(stringResource(R.string.delete)) { uiLog("delete asked"); asking = true },
        ))
    }
    if (script == null) return@Page // the list keeps its place only if it is born with all its rows
    val list = rememberLazyListState()
    var following by rememberSaveable { mutableStateOf(true) }
    val listen: ((Long) -> Unit)? = a.listen?.let { go -> { ms -> following = true; go(ms) } }
    val before = remember(r.points) { // what the list holds over the first turn
        Snapshot.withoutReadObservation { if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) list.requestScrollToItem(0) } // at the top, points that arrive come in sight instead of over the edge
        if (r.points.isEmpty()) 1 else r.points.size + 2
    }
    val now by remember(script, player) { derivedStateOf { player()?.let { turnAt(script.turns, it.positionMs) } ?: -1 } } // a number that changes with the turn, not with the clock
    val playing by remember(player) { derivedStateOf { player()?.playing == true } }
    Follow(list, before + now, now >= 0 && playing, following) { following = it }
    LazyColumn(Modifier.fillMaxSize(), list, listEnd()) {
        if (r.points.isNotEmpty()) {
            item("agreed", "header") { Header(stringResource(R.string.agreed)) }
            itemsIndexed(r.points, { i, _ -> "point$i" }, { _, _ -> "point" }) { i, p ->
                Line(
                    Icons.Rounded.PlayArrow, null, p.what, AnnotatedString(under(p)), i == 0, i == r.points.lastIndex,
                    Modifier.padding(horizontal = Space.m).padding(top = if (i == 0) 0.dp else Space.seam), mmss(p.atMs), colors.primary, linesFor(r.points.maxOf { under(it).length }, 7.4f, 80), linesFor(r.points.maxOf { it.what.length }, 8.8f, if (huge) 80 else 124),
                    stringResource(R.string.listen_here), onClick = listen?.let { { it(p.atMs) } },
                )
            }
        }
        item("said", "header") {
            Header(stringResource(if (r.kind == "manual") R.string.the_text else R.string.conversation))
            if (r.redoFailed) Note(stringResource(R.string.redo_failed)) // not a row of its own: [before] counts them
        }
        val draft = script.text == null && script.turns.isNotEmpty()
        if (draft) item("draft", "none") { Note(stringResource(if (r.tx == TxState.Key) R.string.draft_note_no_key else R.string.draft_note)) }
        if (text == null && !draft) item("none", "none") {
            Block { Text(stringResource(when { r.silent == SILENT_ALL -> R.string.silent_long; script.text != null || r.tx == TxState.Done -> R.string.row_no_words; r.tx == TxState.Key -> R.string.no_key_long; else -> R.string.preparing_long }), color = colors.onSurfaceVariant, style = Type.body) }
        } else itemsIndexed(script.turns, { i, _ -> i }, { _, _ -> "turn" }) { i, t ->
            Said(t, speaker(t.speaker, ownName), isMe(t.speaker, ownName), i == now, i == 0, i == script.turns.lastIndex, t.ms?.let { ms -> listen?.let { { it(ms) } } })
        }
    }
}

/** The recording being made and what has been said until now. It follows the end until the reader scrolls up, and again once back at it. */
@Composable
fun LiveScreen(title: String, kind: String, text: String, dock: @Composable () -> Unit, back: () -> Unit) = Page(dock) {
    TopBar(title, back = back)
    val said = remember(text) { turns(text) }
    val list = rememberLazyListState()
    var following by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(list) { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) following = false } }
    LaunchedEffect(list) { snapshotFlow { list.isScrollInProgress }.drop(1).collect { moving -> if (!moving) following = !list.canScrollForward } }
    LaunchedEffect(text) { if (following && !list.isScrollInProgress) list.scrollToItem(said.size) }
    LazyColumn(Modifier.fillMaxSize().testTag("live"), list, listEnd()) {
        item("note") { Block { Text(stringResource(if (kind == "manual") R.string.live_note_manual else R.string.live_note), color = colors.onSurfaceVariant, style = Type.small) } }
        itemsIndexed(said, { i, _ -> i }) { _, t ->
            val open = t.text.startsWith(OPEN)
            val time = SpanStyle(colors.primary, fontSize = Type.small.fontSize)
            Text(buildAnnotatedString {
                t.ms?.let { withStyle(time) { append(mmss(it)) }; append("  ") }
                t.speaker?.let { withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append("$it: ") } }
                if (open) withStyle(SpanStyle(colors.onSurfaceVariant, fontStyle = FontStyle.Italic)) { append(t.text.removePrefix(OPEN) + "▌") } else append(t.text)
            }, Modifier.padding(horizontal = Space.xl).padding(top = Space.m), colors.onSurface, style = Type.body)
        }
    }
}

/** What goes with a point: when, and the detail worth knowing. */
private fun under(p: Point) = listOf(p.whenText, p.more).filter { it.isNotEmpty() }.joinToString(" · ")

/** Keeps the turn being heard in sight until the person scrolls; pressing play or a line takes it up again. */
@Composable
private fun Follow(list: LazyListState, index: Int, on: Boolean, following: Boolean, set: (Boolean) -> Unit) {
    LaunchedEffect(list) { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) set(false) } }
    var was by rememberSaveable { mutableStateOf(on) }
    LaunchedEffect(on) { if (on && !was) set(true); was = on }
    LaunchedEffect(index, on, following) {
        if (!on || !following) return@LaunchedEffect
        val seen = snapshotFlow { list.layoutInfo }.first { it.totalItemsCount > 0 }
        val room = seen.viewportEndOffset
        if (seen.visibleItemsInfo.none { it.index == index && it.offset >= 0 && it.offset + it.size <= room * 3 / 4 }) list.animateScrollToItem(index, -room / 3)
    }
}

/** One thing somebody said: a tap plays from it (TalkBack says so), a long press selects its words. */
@Composable
private fun Said(t: Turn, who: String?, mine: Boolean, now: Boolean, first: Boolean, last: Boolean, listen: (() -> Unit)?) = Box(
    Modifier.padding(horizontal = Space.m).background(colors.surfaceContainerLowest, Radius.stretch(first, last)).padding(horizontal = Space.xs).padding(top = if (first) Space.xs else 0.dp, bottom = if (last) Space.xs else 0.dp),
) {
    val soft = if (now) colors.onPrimaryContainer else colors.onSurfaceVariant
    val hearing = stringResource(R.string.hearing)
    SelectionContainer {
        Column(
            Modifier.fillMaxWidth().clip(Radius.block).background(if (now) colors.primaryContainer else Color.Transparent)
                .then(if (listen != null) Modifier.clickable(onClickLabel = t.ms?.let { stringResource(R.string.seek_to, mmss(it)) }, role = Role.Button, onClick = listen) else Modifier)
                .semantics { if (now) stateDescription = hearing }.padding(horizontal = Space.s).padding(top = if (t.same) 0.dp else Space.s, bottom = Space.s),
        ) {
            if (!t.same && (who != null || t.ms != null)) Row {
                Text(who.orEmpty(), Modifier.weight(1f), if (now || mine) soft else colors.primary, style = Type.smallStrong)
                if (t.ms != null) Text(mmss(t.ms), color = soft, style = Type.small)
            }
            Text(t.text, color = if (now) colors.onPrimaryContainer else colors.onSurface, style = Type.body)
        }
    }
}

private class Entry(val label: String, val enabled: Boolean = true, val go: () -> Unit)

/** A button that opens a short list. */
@Composable
private fun Menu(icon: ImageVector, says: Int, entries: List<Entry>) = Box {
    var open by remember { mutableStateOf(false) }
    Pressable(icon, stringResource(says)) { open = true }
    DropdownMenu(open, { open = false }) { for (e in entries) DropdownMenuItem({ Text(e.label, style = Type.body) }, { open = false; e.go() }, enabled = e.enabled) }
}

@Composable
private fun DeleteDialog(g: Goodbye, close: () -> Unit, delete: (Boolean) -> Unit) {
    if (g == Goodbye.Busy) return Ask(stringResource(R.string.delete_busy_title), stringResource(R.string.ok), close, no = false, go = close) { Text(stringResource(R.string.delete_busy)) }
    Ask(stringResource(if (g == Goodbye.NoCopy) R.string.delete_no_copy_title else R.string.delete_title), stringResource(if (g == Goodbye.Copied) R.string.delete_confirm else R.string.delete_forever), close, go = { close(); delete(g == Goodbye.NoCopy) }) {
        Text(stringResource(when (g) { Goodbye.Copied -> R.string.delete_copied; Goodbye.NoCopy -> R.string.delete_no_copy; else -> R.string.delete_only }))
    }
}

/** What the app knows about the recording, in plain words; what it does not know is left out. */
@Composable
private fun DetailsDialog(r: Item, backup: Boolean, today: LocalDate, close: () -> Unit) = Ask(stringResource(R.string.details), stringResource(R.string.ok), close, no = false, go = close) {
    val number = r.number?.takeIf { r.kind != "voip" }
    val sound = listOfNotNull(
        when (r.source) { null -> null; SOURCE_MIC -> R.string.source_mic; SOURCE_CALL, SOURCE_NET -> R.string.source_both; else -> R.string.source_mixed },
        R.string.bluetooth.takeIf { r.bluetooth }, R.string.earpiece.takeIf { r.earpiece }, R.string.silent_part.takeIf { r.silent == SILENT_PART }, R.string.interrupted.takeIf { r.interrupted }, R.string.recovered.takeIf { r.recovered },
    )
    for ((label, value) in listOf(
        R.string.d_day to (says(r.kind)?.let { "$it · " } ?: "") + longDay(r.at.toLocalDate(), today) + ", " + r.at.toLocalTime().toString().take(5),
        R.string.d_length to r.durationMs.takeIf { it > 0 }?.let(::lasted),
        R.string.d_number to number?.let { listOfNotNull(formatNumber(it), place(it)).joinToString(" · ") },
        R.string.d_sound to sound.map { stringResource(it) }.joinToString(" ").ifEmpty { null },
        R.string.d_text to if (r.oldText) stringResource(R.string.old_text) else null,
        R.string.d_copy to if (!backup) null else if (r.up == Up.Done) stringResource(R.string.copied_at, r.upAt?.let { agoText(it) }.orEmpty()).trim() else stringResource(R.string.not_copied),
        R.string.d_size to r.sizeBytes.takeIf { it > 0 }?.let(::sizeText),
    )) if (value != null) Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text(stringResource(label), color = colors.onSurfaceVariant)
        Text(value, color = colors.onSurface, style = Type.body)
    }
}
