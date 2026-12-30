package app.grabador.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallMade
import androidx.compose.material.icons.automirrored.rounded.CallReceived
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.grabador.HIT_OFF
import app.grabador.HIT_ON
import app.grabador.R
import app.grabador.SILENT_ALL
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val ES = Locale.forLanguageTag("es-ES")
private val DAY = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM", ES)
private val DAY_YEAR = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM 'de' yyyy", ES)
private val SHORT = DateTimeFormatter.ofPattern("d MMM", ES)
private val SHORT_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy", ES)
private val TIME = DateTimeFormatter.ofPattern("HH:mm")

/** One recording that answers a search, with the moments where the words are: [count] of them, the first ones in [moments]. */
class Found(val item: Item, all: List<Moment>) {
    val count = all.size
    val moments = all.take(20)
}

/** The recording being made and written while it is said: [who] null = nobody known, [words] "" = nothing yet. */
data class Ongoing(val id: String, val who: String?, val kind: String, val words: String, val saving: Boolean)

/** The recordings by day, or what the search found. [items] null = not read yet; [found] null = not searched yet. */
@Composable
fun HomeScreen(
    items: List<Item>?, query: String, found: List<Found>?, issue: Issue?, today: LocalDate, ownName: String, dock: @Composable () -> Unit,
    search: (String) -> Unit, settings: () -> Unit, fix: (Issue) -> Unit, open: (Item) -> Unit, listen: (Item, Moment) -> Unit,
    ongoing: Ongoing? = null, openOngoing: () -> Unit = {},
) = Page(dock) {
    val list = rememberLazyListState()
    val hits = rememberSaveable(query, saver = LazyListState.Saver) { LazyListState() } // another search starts at its top; the list behind it keeps its place
    val searching = query.isNotBlank()
    val slot = @Composable {
        if (searching) HomeTitle(when (val n = found?.sumOf { it.count }) { null -> stringResource(R.string.search_going); 0 -> stringResource(R.string.search_none); else -> pluralStringResource(R.plurals.search_count, n, n) })
        else if (issue != null) issueText(issue).let { (text, button) -> Notice(stringResource(text), stringResource(button)) { fix(issue) } }
        else HomeTitle(stringResource(R.string.app_name))
    }
    val field = @Composable { SearchField(query, search, settings) }
    if (LocalConfiguration.current.screenHeightDp < 480) Row(verticalAlignment = Alignment.CenterVertically) { Box(Modifier.weight(1f)) { slot() }; Box(Modifier.weight(1f)) { field() } } // a phone on its side: two rows of the list fit under it
    else { slot(); field() }
    if (ongoing != null && !searching) OngoingCard(ongoing, openOngoing)
    when {
        searching -> if (found != null) Hits(found, today, ownName, hits, listen)
        items == null -> {}
        items.isEmpty() -> if (ongoing == null) Note(stringResource(R.string.empty_body), Modifier.padding(top = Space.l))
        else -> Recordings(items, today, list, open)
    }
}

/** The recording in progress, over the list. */
@Composable
private fun OngoingCard(n: Ongoing, open: () -> Unit) {
    val s = signals
    val kind = stringResource(kindRes(n.kind))
    val tap = stringResource(R.string.ongoing_tap)
    val line = if (n.who == null) tap.replaceFirstChar { it.uppercase(ES) } else "$kind · $tap"
    Column(Modifier.padding(horizontal = Space.m).padding(top = Space.s).fillMaxWidth().testTag("ongoing").clip(Radius.block).background(s.recBlock).clickable(role = Role.Button, onClickLabel = stringResource(R.string.open), onClick = open).padding(Space.m)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(Space.s).background(s.rec, Radius.round))
            Text(n.who ?: kind, Modifier.weight(1f).padding(horizontal = Space.s), s.onRecBlock, maxLines = 1, overflow = TextOverflow.Ellipsis, style = Type.strong)
            Text(stringResource(if (n.saving) R.string.saving else R.string.ongoing), color = s.onRecBlock, maxLines = 1, style = Type.small)
        }
        if (n.words.isEmpty()) Text(line, color = s.onRecBlock, maxLines = 2, overflow = TextOverflow.Ellipsis, style = Type.small)
        else Tail(n.words, 2, s.onRecBlock, Type.small, Modifier.fillMaxWidth())
    }
}

private fun issueText(i: Issue) = when (i) {
    Issue.Calls -> R.string.issue_calls to R.string.activate
    Issue.LowSpace -> R.string.issue_space to R.string.issue_space_btn
    Issue.SideWifi -> R.string.issue_side to R.string.issue_side_btn
    Issue.SideStart -> R.string.issue_side to R.string.activate
    Issue.SideStep -> R.string.issue_side to R.string.issue_server_btn
    Issue.NoKeys -> R.string.issue_no_keys to R.string.issue_no_keys_btn
    Issue.KeyRefused -> R.string.issue_key_refused to R.string.change
    Issue.Password -> R.string.issue_access to R.string.issue_access_btn
    Issue.ServerSilent -> R.string.issue_server to R.string.issue_server_btn
    Issue.Languages -> R.string.issue_languages to R.string.issue_languages_btn
}

/** Every call with one person: the same rows, under their name. */
@Composable
fun PersonScreen(name: String, items: List<Item>, today: LocalDate, dock: @Composable () -> Unit, back: () -> Unit, open: (Item) -> Unit) = Page(dock) {
    TopBar(name, pluralStringResource(R.plurals.calls, items.size, items.size), back)
    Recordings(items, today, rememberLazyListState(), open)
}

@Composable
private fun Recordings(items: List<Item>, today: LocalDate, list: LazyListState, open: (Item) -> Unit) {
    val days = remember(items) {
        Snapshot.withoutReadObservation { if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) list.requestScrollToItem(0) } // at the top, a new day comes in sight instead of over the edge
        items.groupBy { it.at.toLocalDate() }.toList()
    }
    val lines = rowLines
    LazyColumn(Modifier.fillMaxSize(), list, listEnd()) {
        for ((day, rows) in days) {
            item("day$day", "day") { Header(dayTitle(day, today)) }
            itemsIndexed(rows, { _, r -> r.uri?.toString() ?: "none${r.at}${r.name}" }, { _, _ -> "row" }) { i, r ->
                Line(
                    glyph(r.kind), says(r.kind)?.let { if (r.unsaved) "$it, " + stringResource(R.string.unsaved) else it }, title(r), summary(r), i == 0, i == rows.lastIndex, Modifier.padding(horizontal = Space.m).padding(top = if (i == 0) 0.dp else Space.seam),
                    r.at.format(TIME), lines = lines, action = stringResource(R.string.open), onClick = if (r.uri == null) null else ({ open(r) }),
                )
            }
        }
    }
}

@Composable
private fun Hits(found: List<Found>, today: LocalDate, ownName: String, list: LazyListState, listen: (Item, Moment) -> Unit) {
    val lines = rowLines
    LazyColumn(Modifier.fillMaxSize(), list, listEnd()) {
        if (found.isEmpty()) item("none", "note") { Note(stringResource(R.string.search_none_body), Modifier.padding(top = Space.l)) }
        for (f in found) {
            item("of${f.item.name}", "day") { Header(title(f.item) + ", " + dayWord(f.item.at.toLocalDate(), today) + " " + f.item.at.format(TIME)) }
            itemsIndexed(f.moments, { i, _ -> "${f.item.name}#$i" }, { _, _ -> "row" }) { i, m ->
                Line(
                    Icons.Rounded.PlayArrow, null, speaker(m.speaker, ownName) ?: title(f.item), marked(m.snippet), i == 0, i == f.moments.lastIndex, Modifier.padding(horizontal = Space.m).padding(top = if (i == 0) 0.dp else Space.seam),
                    m.ms?.let(::mmss), colors.primary, lines, action = stringResource(R.string.listen_here), onClick = { listen(f.item, m) },
                )
            }
            if (f.count > f.moments.size) item("more${f.item.name}", "note") { Note(stringResource(R.string.and_more, f.count - f.moments.size)) }
        }
    }
}

/** A search fragment with the words found painted. */
@Composable
private fun marked(snippet: String): AnnotatedString {
    val mark = SpanStyle(colors.onPrimaryContainer, fontWeight = FontWeight.SemiBold, background = colors.primaryContainer)
    return buildAnnotatedString { snippet.split(HIT_ON, HIT_OFF).forEachIndexed { i, part -> if (i % 2 == 1) withStyle(mark) { append(part) } else append(part) } }
}

private fun glyph(kind: String?) = when (kind) { "entrante" -> Icons.AutoMirrored.Rounded.CallReceived; "saliente" -> Icons.AutoMirrored.Rounded.CallMade; "llamada", "voip" -> Icons.Rounded.Call; else -> Icons.Rounded.Mic }

/** What the glyph says: who called whom; nothing for a note, whose name already says it. */
@Composable
internal fun says(kind: String?): String? = when (kind) { "entrante" -> R.string.called_you; "saliente" -> R.string.you_called; "llamada" -> R.string.kind_call; "voip" -> R.string.kind_voip; else -> null }?.let { stringResource(it) }

/** Who a recording is with, or what it is. */
@Composable
internal fun title(r: Item): String = when {
    r.kind == "manual" || r.kind == null || r.uri == null -> stringResource(kindRes(r.kind))
    else -> r.who ?: r.caller ?: r.number?.let(::formatNumber) ?: stringResource(if (r.kind == "voip") R.string.kind_voip else R.string.number_hidden)
}

/** The name over what somebody said: «Tú» for the person who records, null when the text names nobody. */
@Composable
internal fun speaker(label: String?, ownName: String): String? = if (isMe(label, ownName)) stringResource(R.string.you) else label

/** A row's second line: what came out of the recording, or one plain sentence. */
@Composable
private fun summary(r: Item): AnnotatedString {
    r.points.firstOrNull()?.let { return dated(it.whenText, it.what) }
    val plain = when {
        r.uri == null -> when (r.failWhy) { "mic" -> R.string.fail_mic; "fgs" -> R.string.fail_android; "unsaved" -> R.string.row_unsaved; else -> R.string.fail_nothing }
        r.silent == SILENT_ALL -> R.string.row_silent
        r.words != null -> return AnnotatedString(r.words)
        r.tx == TxState.Done -> R.string.row_no_words
        r.tx == TxState.Key -> R.string.row_no_key
        else -> R.string.preparing
    }
    return AnnotatedString(stringResource(plain))
}

@Composable
private fun dayTitle(day: LocalDate, today: LocalDate) = when (day) {
    today -> stringResource(R.string.today)
    today.minusDays(1) -> stringResource(R.string.yesterday)
    else -> longDay(day, today)
}

internal fun longDay(day: LocalDate, today: LocalDate) = day.format(if (day.year == today.year) DAY else DAY_YEAR).replaceFirstChar { it.uppercase(ES) }

/** «hoy», «ayer», «el 28 nov»: the day inside a sentence. */
@Composable
private fun dayWord(day: LocalDate, today: LocalDate) = when (day) {
    today -> stringResource(R.string.today).lowercase(ES)
    today.minusDays(1) -> stringResource(R.string.yesterday).lowercase(ES)
    else -> stringResource(R.string.on_day, day.format(if (day.year == today.year) SHORT else SHORT_YEAR))
}

/** «Te llamó hoy, 14:32»; with a name taken from the call, the number it stands for: «600 001 001 · hoy, 14:32». */
@Composable
internal fun occasion(r: Item, today: LocalDate): String {
    if (r.caller != null) return formatNumber(r.number!!).removePrefix("+34 ") + " · " + dayWord(r.at.toLocalDate(), today).removePrefix("el ") + ", " + r.at.format(TIME)
    val day = dayWord(r.at.toLocalDate(), today) + ", " + r.at.format(TIME)
    return says(r.kind)?.let { "$it $day" } ?: day.replaceFirstChar { it.uppercase(ES) }
}
