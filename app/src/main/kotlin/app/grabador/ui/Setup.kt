package app.grabador.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.CallReceived
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import app.grabador.R

/** The steps of the guide, one per screen: three permissions and what turns the voice into text. */
enum class Step(val title: Int, val why: Int, val button: Int) {
    Calls(R.string.step_calls, R.string.step_calls_why, R.string.step_calls_btn),
    Mic(R.string.step_mic, R.string.step_mic_why, R.string.step_mic_btn),
    Phone(R.string.step_phone, R.string.step_phone_why, R.string.step_phone_btn),
    Text(R.string.step_text, R.string.step_text_why, R.string.paste_link),
}

class SetupActions(
    /** Leaves the guide, from its first step or its last. */
    val close: () -> Unit = {},
    /** Asks for what a step needs; for [Step.Text], reads the configuration the person copied. */
    val ask: (Step) -> Unit = {},
    val appSettings: () -> Unit = {},
    val typeKey: () -> Unit = {},
)

/** The guide. It moves only when the person says so: a step that is done offers «Seguir», one that was refused offers to go on without it. [keys]: how many the phone holds; [first]: the step it opens at. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetupScreen(perms: Set<Perm>, keys: Int, a: SetupActions, first: Int = 0) = Page {
    var at by rememberSaveable { mutableIntStateOf(first) }
    var asked by rememberSaveable { mutableStateOf(false) } // the button of this step was pressed once
    val go = { to: Int -> asked = false; if (to in Step.entries.indices) at = to else a.close() }
    val step = Step.entries[at]
    val done = when (step) { Step.Calls -> Perm.Accessibility in perms; Step.Mic -> Perm.Mic in perms; Step.Phone -> Perm.Phone in perms; Step.Text -> keys > 0 }
    BackHandler { go(at - 1) }
    Row(Modifier.fillMaxWidth().heightIn(min = Size.slot).padding(start = Space.xs, end = Space.xl), Arrangement.spacedBy(Space.xs), Alignment.CenterVertically) {
        Pressable(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) { go(at - 1) }
        for (i in Step.entries.indices) Box(Modifier.weight(1f).height(Space.xs).background(if (i <= at) colors.primary else colors.outline, Radius.round))
        Text(stringResource(R.string.step_of, at + 1, Step.entries.size), Modifier.padding(start = Space.s), colors.onSurfaceVariant, style = Type.small)
    }
    val tall = LocalConfiguration.current.screenHeightDp / LocalDensity.current.fontScale > 560 // else the picture would squeeze the words
    if (tall) Column(Modifier.padding(horizontal = Space.m).weight(1f).fillMaxWidth().background(colors.primaryContainer, Radius.block).padding(Space.m).clearAndSetSemantics {}) {
        Voice(Modifier.weight(1f).fillMaxWidth().padding(Space.xl))
        Example(step)
    }
    Column(Modifier.then(if (tall) Modifier else Modifier.weight(1f).verticalScroll(rememberScrollState())).padding(horizontal = Space.xl).padding(top = Space.xl, bottom = Space.m)) {
        Text(stringResource(step.title), Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, style = Type.title)
        Text(stringResource(if (done) R.string.step_done else step.why), Modifier.padding(top = Space.s), colors.onSurfaceVariant, style = Type.body)
        if (step == Step.Calls && asked && !done) Text(stringResource(R.string.restricted_help), Modifier.padding(top = Space.s), colors.onSurfaceVariant, style = Type.small)
    }
    if (!done && (asked || step == Step.Text)) FlowRow(Modifier.fillMaxWidth().padding(horizontal = Space.m), Arrangement.SpaceBetween) {
        when (step) { Step.Text -> TextAction(stringResource(R.string.type_key), onClick = a.typeKey); Step.Calls -> TextAction(stringResource(R.string.app_settings), onClick = a.appSettings); else -> Spacer(Modifier) }
        TextAction(stringResource(R.string.not_now)) { go(at + 1) }
    }
    val next = stringResource(if (!done) step.button else if (step == Step.entries.last()) R.string.setup_start else R.string.next)
    Button(pressed("$next, ${step.name}") { if (done) go(at + 1) else { asked = true; a.ask(step) } }, Modifier.navigationBarsPadding().padding(Space.m).fillMaxWidth().heightIn(min = Size.main), shape = Radius.round) {
        Text(next, style = Type.strong)
    }
}

/** What the step brings, with the app's own row: what is said becomes one line. For the first one, the switch to look for. */
@Composable
private fun Example(step: Step) = when (step) {
    Step.Calls -> Line(Icons.Rounded.Mic, null, stringResource(R.string.app_name), AnnotatedString(stringResource(R.string.example_switch)), false, false, checked = true)
    Step.Phone -> Line(Icons.AutoMirrored.Rounded.CallReceived, null, stringResource(R.string.example_name), AnnotatedString(stringResource(R.string.called_you)), false, false, end = "14:32")
    else -> Line(Icons.AutoMirrored.Rounded.CallReceived, null, stringResource(R.string.example_name), dated(stringResource(R.string.example_when), stringResource(R.string.example_what)), false, false, end = "14:32", lines = if (large) 2 else 1)
}

private val WAVE = floatArrayOf(.10f, .22f, .16f, .38f, .62f, .44f, .82f, .58f, 1f, .70f, .90f, .48f, .66f, .30f, .42f, .18f, .26f, .10f)

@Composable
private fun Voice(modifier: Modifier) {
    val color = colors.primary
    Canvas(modifier) { bars(WAVE, 6.dp.toPx(), minOf(size.height, 176.dp.toPx()), color) }
}
