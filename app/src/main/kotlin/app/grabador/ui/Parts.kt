package app.grabador.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as Area
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.grabador.Live
import app.grabador.R
import app.grabador.uiLog
import kotlinx.coroutines.flow.collectLatest

// The parts every screen is made of: page, title bar, header, row, notice, search field and dock.

/** One screen: the page between the system bars and, when it has one, the dock in its fixed place, painted down to the edge. The keyboard covers the dock and shortens the page. */
@Composable
fun Page(dock: (@Composable () -> Unit)? = null, page: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxSize().background(colors.surface).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
    val under = if (dock == null) WindowInsets(0) else WindowInsets.navigationBars.add(WindowInsets(bottom = Size.dock))
    Box(Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.ime.exclude(under)), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = Size.wide).fillMaxSize(), content = page)
    }
    dock?.invoke()
}

/** What a list leaves under its last row: air, and the navigation bar when no dock has it. */
@Composable
fun listEnd(dock: Boolean = true) = PaddingValues(bottom = Space.l + if (dock) 0.dp else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())

/** Large text: what was said needs a second line to stay whole. */
val large @Composable @ReadOnlyComposable get() = LocalDensity.current.fontScale > 1.15f
/** The largest texts: what sits side by side goes one under the other. */
val huge @Composable @ReadOnlyComposable get() = LocalDensity.current.fontScale > 1.5f

/** Lines under the name in a list of recordings: at the largest sizes a date alone may take two. */
val rowLines @Composable @ReadOnlyComposable get() = if (huge) 3 else if (large) 2 else 1

/** Lines that [longest] characters take in a row, each about [wide] dp at the normal size, beside [taken] dp of other things: the same for its whole list, so its rows stay equal. */
@Composable
fun linesFor(longest: Int, wide: Float, taken: Int): Int {
    val room = minOf(LocalConfiguration.current.screenWidthDp, Size.wide.value.toInt()) - taken
    return ((longest * wide * LocalDensity.current.fontScale / room).toInt() + 1).coerceIn(1, 5)
}

/** Text over a group of rows: the day, the section. */
@Composable
fun Header(text: String) = Box(Modifier.fillMaxWidth().heightIn(min = Size.header).padding(horizontal = Space.xl).padding(top = Space.m, bottom = Space.s), Alignment.BottomStart) {
    Text(text, Modifier.semantics { heading() }, colors.onSurfaceVariant, style = Type.smallStrong)
}

/** «**Jueves 10:00** · Recoger el coche»: the date first and in ink, so dates fall in one column under the names and a long line loses its tail, never its date. */
@Composable
fun dated(day: String, rest: String): AnnotatedString = buildAnnotatedString {
    if (day.isNotEmpty()) withStyle(SpanStyle(colors.onSurface, fontWeight = FontWeight.SemiBold)) { append(day) }
    if (day.isNotEmpty() && rest.isNotEmpty()) append(if (large) "\n" else " · ")
    append(rest)
}

/**
 * The row of every list. Always the same parts in the same places: glyph, name, time, and what there is to know under them; no state changes the height. [lines] is the same for a whole list.
 * TalkBack reads it as one sentence with one action, [action]; without [onClick] it only informs. [checked] makes it a switch.
 * [fit]: a settings row, whose words are read to the end: as tall as they are, whatever [lines] and [nameLines] say.
 */
@Composable
fun Line(
    glyph: ImageVector, says: String?, name: String, line: AnnotatedString, first: Boolean, last: Boolean, modifier: Modifier = Modifier, end: String? = null,
    glyphColor: Color = colors.onSurfaceVariant, lines: Int = 1, nameLines: Int = 1, action: String? = null, checked: Boolean? = null, goes: Boolean = false, fit: Boolean = false, onClick: (() -> Unit)? = null,
) = Row(
    modifier.fillMaxWidth().testTag("row").clip(Radius.piece(first, last)).background(colors.surfaceContainerLowest).then(
        if (checked != null) Modifier.toggleable(checked, role = Role.Switch) { onClick?.invoke() }
        else if (onClick != null) Modifier.clickable(onClickLabel = action, role = Role.Button, onClick = onClick) else Modifier.semantics(mergeDescendants = true) {},
    ).padding(Space.m),
) {
    // the line's height as it is drawn: Android scales large sizes less than small ones, and a line height goes with its text
    val (firstLine, otherLine) = with(LocalDensity.current) { Type.strong.fontSize.toDp() * 1.5f to Type.small.fontSize.toDp() * (20 / 14f) }
    val room = if (nameLines == 1 || fit) 0.dp else firstLine * nameLines + otherLine * (if (end != null && huge) lines + 1 else lines) + 1.dp // what a shorter name leaves goes to the foot of the row
    Box(Modifier.size(Size.glyph, firstLine), Alignment.Center) { Icon(glyph, says, Modifier.size(Size.glyph), glyphColor) }
    Spacer(Modifier.width(Space.m))
    Column(Modifier.weight(1f).heightIn(min = room)) {
        Row {
            Text(name, Modifier.weight(1f).alignByBaseline(), maxLines = if (fit) Int.MAX_VALUE else nameLines, overflow = TextOverflow.Ellipsis, style = Type.strong)
            if (end != null && !huge) Text(end, Modifier.padding(start = Space.s).alignByBaseline(), colors.onSurfaceVariant, maxLines = 1, style = Type.small)
        }
        if (end != null && huge) Text(end, color = colors.onSurfaceVariant, maxLines = 1, style = Type.small)
        Text(line, color = colors.onSurfaceVariant, minLines = if (fit) 1 else lines, maxLines = if (fit) Int.MAX_VALUE else lines, overflow = TextOverflow.Ellipsis, style = Type.small)
    }
    if (checked != null) Switch(checked, null, Modifier.padding(start = Space.m).align(Alignment.CenterVertically))
    else if (goes) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.padding(start = Space.m).size(Size.icon).align(Alignment.CenterVertically), colors.onSurfaceVariant)
}

/** [go], with a line in the log: the button [says] was pressed. Only for words of the app itself. */
@Composable
fun pressed(says: String, go: () -> Unit): () -> Unit = remember(says, go) { { uiLog("press «$says»"); go() } }

@Composable
fun Pressable(icon: ImageVector, says: String, tint: Color = LocalContentColor.current, onClick: () -> Unit) =
    IconButton(pressed(says, onClick), Modifier.size(Size.touch)) { Icon(icon, says, Modifier.size(Size.icon), tint) }

/** Top of every inner screen: same height as the title of the first one. */
@Composable
fun TopBar(title: String, under: String? = null, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) =
    Row(Modifier.fillMaxWidth().heightIn(min = Size.slot).padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Pressable(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back), onClick = back)
        Column(Modifier.weight(1f).padding(start = Space.xs)) {
            // a long name goes in two smaller lines, which take the same height
            val room = minOf(LocalConfiguration.current.screenWidthDp, Size.wide.value.toInt()) - if (under == null) 60 else 156
            val fits = title.length * with(LocalDensity.current) { Type.title.fontSize.toDp().value } * .54f < room
            Text(title, Modifier.semantics { heading() }, maxLines = if (fits) 1 else 2, overflow = TextOverflow.Ellipsis, style = if (fits) Type.title else Type.strong)
            if (under != null) Text(under, color = colors.onSurfaceVariant, maxLines = if (under.length * 7 * LocalDensity.current.fontScale < room) 1 else 2, overflow = TextOverflow.Ellipsis, style = Type.small)
        }
        actions()
    }

@Composable
fun HomeTitle(text: String) = Box(Modifier.fillMaxWidth().heightIn(min = Size.slot).padding(horizontal = Space.xl), Alignment.CenterStart) {
    Text(text, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = Type.title)
}

/** The one thing that needs the person, with the one button that fixes it. Takes the place of the title, at its same height: nothing below moves. */
@Composable
fun Notice(text: String, fix: String, go: () -> Unit) = Box(Modifier.fillMaxWidth().heightIn(min = Size.slot).padding(horizontal = Space.m, vertical = Space.s), Alignment.Center) {
    val s = signals
    @Composable fun button() = Button(pressed(fix, go), Modifier.heightIn(min = 40.dp), shape = Radius.round, colors = ButtonDefaults.buttonColors(s.alert, s.onAlert), contentPadding = PaddingValues(horizontal = Space.l)) { Text(fix, maxLines = 1, style = Type.strong) }
    Row(Modifier.fillMaxWidth().heightIn(min = Size.main).background(s.alertBlock, Radius.block).padding(start = Space.m, end = Space.s), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.WarningAmber, null, Modifier.size(Size.glyph), s.alert)
        Column(Modifier.weight(1f).padding(horizontal = Space.m, vertical = if (huge) Space.s else 0.dp)) {
            Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, s.onAlertBlock, style = Type.smallStrong.copy(lineBreak = LineBreak.Heading))
            if (huge) button()
        }
        if (!huge) button()
    }
}

/** The search box never moves; while there is something in it, its last button clears instead of opening the settings. */
@Composable
fun SearchField(query: String, onChange: (String) -> Unit, settings: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val hint = stringResource(R.string.search_hint)
    BasicTextField(
        query, onChange, Modifier.padding(horizontal = Space.m).fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics { contentDescription = hint },
        textStyle = Type.body.copy(colors.onSurface), singleLine = true, cursorBrush = SolidColor(colors.primary),
    ) { field ->
        Row(
            Modifier.heightIn(min = Size.touch).background(colors.surfaceContainerLowest, Radius.round)
                .then(if (focused || query.isNotEmpty()) Modifier.border(Space.seam, colors.primary, Radius.round) else Modifier).padding(start = Space.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Search, null, Modifier.size(Size.glyph), colors.onSurfaceVariant)
            Box(Modifier.weight(1f).padding(horizontal = Space.m)) {
                if (query.isEmpty()) Text(hint, Modifier.clearAndSetSemantics {}, colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, style = Type.body)
                field()
            }
            if (query.isEmpty()) Pressable(Icons.Outlined.Settings, stringResource(R.string.settings), colors.onSurfaceVariant, settings)
            else Pressable(Icons.Rounded.Close, stringResource(R.string.search_clear), colors.onSurfaceVariant) { onChange("") }
        }
    }
}

// --- the dock ---

/** What is happening now, as the dock says it: only its inside changes, never its place or height. */
sealed interface Now {
    /** [saving]: the last recording is still being saved. [quiet]: another button on the screen matters more, so this one steps back. */
    data class Idle(val saving: Boolean = false, val quiet: Boolean = false) : Now
    /** [said]: the latest words of the live text; null or empty = none. */
    data class Rec(val live: Live, val who: String?, val said: String? = null) : Now
    /** [lengthMs]: what is known of the length before the player opens the file. */
    data class Play(val lengthMs: Long) : Now
}

/** What the recording dock reads ten times a second: elapsed ms, microphone level 0..1, and what stops the voices from being heard. */
data class Pulse(val elapsedMs: Long = 0, val level: Float = 0f, val silenced: Boolean = false, val earpiece: Boolean = false, val interrupted: Boolean = false)

/** The in-app player as the screen sees it; Playback owns the MediaPlayer. */
data class PlayerUi(val playing: Boolean = false, val positionMs: Long = 0, val durationMs: Long = 0)

class DockActions(val record: () -> Unit = {}, val stop: (String) -> Unit = {}, val toggle: () -> Unit = {}, val seek: (Long) -> Unit = {}, val rewind: () -> Unit = {})

const val REWIND_MS = 10_000L

/** The only reader of what changes every second ([pulse], [player]): nothing around it redraws. */
@Composable
fun Dock(now: Now, pulse: State<Pulse>, player: () -> PlayerUi, a: DockActions) = AnimatedContent(now, transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(150)) }, contentKey = { it::class }, label = "dock") { n ->
    val haptic = LocalHapticFeedback.current
    when (n) {
        is Now.Idle -> Bar(
            colors.surfaceContainerHigh, Icons.Rounded.Mic, R.string.rec_start, if (n.quiet) colors.primaryContainer else colors.primary, if (n.quiet) colors.onPrimaryContainer else colors.onPrimary,
            { haptic.performHapticFeedback(HapticFeedbackType.LongPress); a.record() },
        ) { Text(stringResource(if (n.saving) R.string.saving else R.string.rec_start), Modifier.weight(1f).then(if (n.saving) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier.clearAndSetSemantics {}), style = Type.strong) }
        is Now.Rec -> RecordingBar(n, pulse) { haptic.performHapticFeedback(HapticFeedbackType.LongPress); a.stop(n.live.id) }
        is Now.Play -> PlayerBar(player(), n.lengthMs, a)
    }
}

/** What is happening on the left ([info]), the one round button on the right; its colour goes down behind the navigation bar. */
@Composable
private fun Bar(color: Color, icon: ImageVector, says: Int, button: Color, onButton: Color, press: () -> Unit, enabled: Boolean = true, info: @Composable RowScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().background(color), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = Size.wide).fillMaxWidth().heightIn(min = Size.dock).testTag("dock").padding(start = Space.xl, end = Space.l).padding(vertical = if (huge) Space.s else 0.dp), verticalAlignment = Alignment.CenterVertically) {
            info()
            FilledIconButton(pressed(stringResource(says), press), Modifier.padding(start = Space.m).size(Size.main).testTag("main"), enabled, Radius.round, IconButtonDefaults.filledIconButtonColors(button, onButton, button.copy(alpha = .5f), onButton)) {
                Icon(icon, stringResource(says), Modifier.size(Size.icon))
            }
        }
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
    }

/** The end of [words], from as far back as [lines] hold: what was said last is what is read. */
@Composable
fun Tail(words: String, lines: Int, color: Color, style: TextStyle, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier) {
        val shown = remember(words, constraints.maxWidth, style, lines, LocalDensity.current) {
            var s = words
            while (' ' in s && measurer.measure(s, style, maxLines = lines, constraints = Constraints(maxWidth = constraints.maxWidth)).hasVisualOverflow) s = "…" + s.substringAfter(' ')
            s
        }
        Text(shown, color = color, maxLines = lines, overflow = TextOverflow.Ellipsis, style = style)
    }
}

@Composable
private fun RecordingBar(n: Now.Rec, pulse: State<Pulse>, stop: () -> Unit) {
    val s = signals
    // each part reads only what it shows: the clock its seconds, the line its warning, the bars their level where they are drawn
    val seconds by remember(pulse) { derivedStateOf { pulse.value.elapsedMs / 1000 } }
    val trouble by remember(pulse) { derivedStateOf { with(pulse.value) { when { interrupted -> R.string.live_interrupted; silenced -> R.string.live_silenced; earpiece -> R.string.live_earpiece; else -> null } } } }
    Bar(s.recBlock, Icons.Rounded.Stop, R.string.stop, s.rec, s.onRec, stop, enabled = !n.live.stopping) {
        if (!huge) { Level(pulse, s.rec); Spacer(Modifier.width(Space.m)) }
        val clock = @Composable { style: TextStyle -> Text(mmss(seconds * 1000), color = s.onRecBlock, maxLines = 1, style = style) }
        Column(Modifier.weight(1f)) {
            Text(stringResource(if (n.live.stopping) R.string.saving else R.string.recording), color = s.onRecBlock, maxLines = 1, overflow = TextOverflow.Ellipsis, style = Type.strong)
            if (huge) clock(Type.strong)
            else {
                val words = n.said?.takeIf { it.isNotEmpty() && trouble == null } // a warning wins the line
                val line = trouble?.let { stringResource(it) } ?: n.who ?: stringResource(kindRes(n.live.kind))
                // the words change twice a second: a screen reader is not told each time
                if (words != null) Tail(words, if (large) 2 else 1, s.onRecBlock, Type.small)
                else Text(line, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, s.onRecBlock, maxLines = if (large) 2 else 1, overflow = TextOverflow.Ellipsis, style = Type.small)
            }
        }
        if (!huge) clock(if (seconds < 3600) Type.title else Type.strong)
    }
}

/** Moves with the voice: the proof that sound is getting in. Drawn from the level in the draw phase, never recomposed. */
@Composable
private fun Level(pulse: State<Pulse>, color: Color) {
    val level = remember { Animatable(0f) }
    LaunchedEffect(pulse) { snapshotFlow { pulse.value.level.coerceIn(0f, 1f) }.collectLatest { level.animateTo(it, tween(100)) } }
    Box(Modifier.size(Size.glyph).drawBehind { bars(LEVEL, 3.dp.toPx(), size.height, color, .3f + .7f * level.value) })
}

private val LEVEL = floatArrayOf(.35f, .8f, 1f, .55f)

/** Round bars standing on the middle line, spread over the width; [tall] is the height of a bar of 1. */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.bars(heights: FloatArray, w: Float, tall: Float, color: Color, scale: Float = 1f) {
    val step = (size.width - w) / (heights.size - 1)
    heights.forEachIndexed { i, b -> (tall * b * scale).let { h -> drawRoundRect(color, Offset(i * step, (size.height - h) / 2), Area(w, h), CornerRadius(w / 2)) } }
}

/** The position follows the finger while it drags and the sound follows when it lifts, so the bar does not fight the position updates. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerBar(p: PlayerUi, lengthMs: Long, a: DockActions) = Bar(
    colors.surfaceContainerHigh, if (p.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (p.playing) R.string.pause else R.string.play, colors.primary, colors.onPrimary, a.toggle,
) {
    val total = p.durationMs.takeIf { it > 0 } ?: lengthMs
    var dragging by remember { mutableStateOf<Float?>(null) }
    val part = dragging ?: if (total > 0) (p.positionMs.toFloat() / total).coerceIn(0f, 1f) else 0f
    val at = mmss((part * total).toLong())
    val says = stringResource(R.string.player_position)
    val state = stringResource(R.string.player_state, at, mmss(total))
    Column(Modifier.weight(1f)) {
        Slider(
            part, { dragging = it }, Modifier.layout { m, c -> // half a thumb wider on each side, so the track lines up with the times under it
                val half = (Space.l / 2).roundToPx()
                val placed = m.measure(c.copy(minWidth = c.maxWidth + 2 * half, maxWidth = c.maxWidth + 2 * half))
                layout(c.maxWidth, placed.height) { placed.place(-half, 0) }
            }.height(Size.touch).semantics { contentDescription = says; stateDescription = state },
            enabled = total > 0, onValueChangeFinished = { dragging?.let { a.seek((it * total).toLong()) }; dragging = null },
            thumb = { Box(Modifier.size(Space.l, Size.touch), Alignment.Center) { Box(Modifier.size(Space.l).background(colors.primary, Radius.round)) } }, // as tall as a finger: the slider takes its height from here
            track = { Box(Modifier.fillMaxWidth().height(Space.xs).clip(Radius.round).background(colors.outline)) { Box(Modifier.fillMaxWidth(part).fillMaxHeight().background(colors.primary)) } },
        )
        Row(Modifier.offset(y = -Space.s).clearAndSetSemantics {}) { // the bar says it
            Text(at, Modifier.weight(1f), maxLines = 1, style = Type.smallStrong)
            Text(mmss(total), color = colors.onSurfaceVariant, maxLines = 1, style = Type.small)
        }
    }
    Spacer(Modifier.width(Space.s))
    Pressable(Icons.Rounded.Replay10, stringResource(R.string.skip_back), onClick = a.rewind)
}

// --- blocks and dialogs ---

/** A sentence that explains the rows above or below it. */
@Composable
fun Note(text: String, modifier: Modifier = Modifier) = Text(text, modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.s), colors.onSurfaceVariant, style = Type.small)

/** One block of text where a list would be. */
@Composable
fun Block(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.padding(horizontal = Space.m).fillMaxWidth().background(colors.surfaceContainerLowest, Radius.block).padding(Space.m), Arrangement.spacedBy(Space.s), content = content)

@Composable
fun TextAction(text: String, enabled: Boolean = true, onClick: () -> Unit) = TextButton(pressed(text, onClick), Modifier.heightIn(min = Size.touch), enabled) { Text(text, style = Type.strong) }

/** A question with what it changes, the one button that does it, and Cancelar. Without [no], only an answer to read. */
@Composable
fun Ask(title: String, yes: String, close: () -> Unit, enabled: Boolean = true, no: Boolean = true, go: () -> Unit, content: @Composable ColumnScope.() -> Unit) = AlertDialog(
    onDismissRequest = pressed("$title: closed", close),
    title = { Text(title) }, text = { Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(Space.s), content = content) },
    confirmButton = { TextAction(yes, enabled) { go() } },
    dismissButton = if (no) ({ TextAction(stringResource(R.string.cancel)) { close() } }) else null,
)
