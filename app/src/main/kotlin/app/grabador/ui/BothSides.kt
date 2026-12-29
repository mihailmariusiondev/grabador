package app.grabador.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import app.grabador.*
import app.grabador.R

/** «Grabar los dos lados» as the screens draw it. [old], [net], [proven]: see [BothFacts]. [stuck]: switched off, but the process would not end. [step]: what is missing. [stays]: switched off, but these debugging switches are still on. [halfway]: the setup has not got its permission yet and wireless debugging is on: left like this, it stays on. [checked]: the answer of «Comprobar», null = not asked. [home]: the switch «Depuración inalámbrica siempre en casa», null = not offered. */
class BothView(val state: BothState, val step: BothStep? = null, val stays: Stays? = null, val halfway: Boolean = false, val xiaomi: Boolean = false, val checking: Boolean = false, val checked: Checked? = null, val old: Boolean = false, val net: Boolean = false, val proven: Boolean = false, val stuck: Boolean = false, val home: Boolean? = null)

/** What the self-check found: the process opened the call's audio, there is no process, a recording is using it, or it answered with an error ([detail], a code). */
class Checked(val text: Int, val detail: String? = null, val net: Int? = null)

/** [copy]: what it said about internet calls. */
fun checked(answer: String?, copy: String? = null): Checked = when (answer) {
    CallWire.OK -> Checked(R.string.both_check_ok, copy?.takeIf { it.startsWith("open failed") }, when (copy) { CallWire.OK -> R.string.both_check_net; "old" -> R.string.both_n_old; else -> R.string.both_check_net_no })
    null -> Checked(R.string.both_check_none)
    "busy" -> Checked(R.string.both_check_busy)
    else -> Checked(R.string.both_check_error, answer)
}

class BothActions(
    val set: (Boolean) -> Unit = {},
    /** Opens the system screen of a step, or asks for what it needs. */
    val open: (BothStep) -> Unit = {},
    /** Looks again, and does the next thing. */
    val retry: () -> Unit = {},
    val autostartDone: () -> Unit = {},
    val check: () -> Unit = {},
    val home: (Boolean) -> Unit = {},
)

private fun stepTitle(s: BothStep) = when (s) {
    BothStep.Perms -> R.string.both_s_perms; BothStep.Wifi -> R.string.both_s_wifi; BothStep.Developer -> R.string.both_s_developer; BothStep.Usb -> R.string.both_s_usb
    BothStep.Wireless -> R.string.both_s_wireless; BothStep.Code -> R.string.both_s_code; BothStep.Security -> R.string.both_s_security; BothStep.Network -> R.string.both_s_network
    BothStep.UsbMode -> R.string.both_s_usbmode; BothStep.Autostart -> R.string.both_s_autostart
}

private fun stepHelp(s: BothStep, xiaomi: Boolean) = when (s) {
    BothStep.Perms -> R.string.both_h_perms; BothStep.Wifi -> R.string.both_h_wifi; BothStep.Developer -> if (xiaomi) R.string.both_h_developer_xiaomi else R.string.both_h_developer; BothStep.Usb -> R.string.both_h_usb
    BothStep.Wireless -> R.string.both_h_wireless; BothStep.Code -> R.string.both_h_code; BothStep.Security -> if (xiaomi) R.string.both_h_security_xiaomi else R.string.both_h_security; BothStep.Network -> R.string.both_h_network
    BothStep.UsbMode -> R.string.both_h_usbmode; BothStep.Autostart -> R.string.both_h_autostart
}

/**
 * Where it stands, in one or two sentences: which sides the calls have and what brings the other one back; then, with the process there, what goes for internet calls.
 * Only what has been seen is promised: both sides of phone calls after one has had them, and of internet calls if the app allows it.
 */
fun bothLine(v: BothView): List<Int> {
    val net = if (v.old) R.string.both_n_old else if (v.net) R.string.both_n_yes else R.string.both_n_no
    return when (v.state) {
        BothState.Off -> listOf(R.string.both_why)
        BothState.Setup -> listOf(R.string.both_l_setup)
        BothState.Starting -> listOf(R.string.both_l_starting)
        BothState.Ready -> listOf(if (v.proven) R.string.both_l_ready else R.string.both_l_unproven, net)
        BothState.Deaf -> listOf(R.string.both_l_deaf, if (net == R.string.both_n_yes) R.string.both_n_only else net) // after «solo el micrófono», «también» would say the opposite
        BothState.NeedsWifi -> listOf(R.string.both_l_wifi)
        BothState.Down -> listOf(R.string.both_l_down)
    }
}

/** Under its switch: what it does now and the answer of «Comprobar», or the one step that is missing with its button. */
@Composable
fun BothStatus(v: BothView, a: BothActions) {
    val now = bothLine(v).map { stringResource(it) }.joinToString(" ")
    if (v.state == BothState.Off) {
        Note(now)
        v.stays?.let { Note(stringResource(when (it) { Stays.Usb -> R.string.both_stays_usb; Stays.Wireless -> R.string.both_stays_wireless; Stays.Both -> R.string.both_stays_both })) }
        if (v.stuck) Note(stringResource(R.string.both_stuck))
        return
    }
    Block(Modifier.padding(top = Space.s)) {
        val news = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        // a step that is missing with everything running (the USB mode, autostart) does not hide what runs
        if (v.step == null || v.state in listOf(BothState.Starting, BothState.Ready, BothState.Deaf)) Text(now, news, style = Type.small)
        if (v.step != null && v.state != BothState.Starting) Step(v.step, v.xiaomi, a)
        else {
            v.checked?.let { c -> Text(listOfNotNull(stringResource(c.text), c.net?.let { stringResource(it) }, c.detail).joinToString(" "), news, colors.onSurfaceVariant, style = Type.small) }
            Box(Modifier.align(Alignment.End)) {
                if (v.state == BothState.Down) TextAction(stringResource(R.string.both_try), onClick = a.retry)
                else if (v.state != BothState.Starting) TextAction(stringResource(if (v.checking) R.string.both_checking else R.string.both_check_btn), !v.checking, a.check)
            }
        }
    }
    Note(stringResource(if (v.halfway) R.string.both_note_halfway else R.string.both_note))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Step(s: BothStep, xiaomi: Boolean, a: BothActions) {
    // up to the code everyone goes through them; the rest only appear on the phones that need them
    Text(if (s <= BothStep.Code) stringResource(R.string.both_step, s.ordinal + 1, BothStep.Code.ordinal + 1) else stringResource(R.string.both_step_extra), color = colors.primary, style = Type.smallStrong)
    Text(stringResource(stepTitle(s)), Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, style = Type.strong)
    Text(stringResource(stepHelp(s, xiaomi)), color = colors.onSurfaceVariant, style = Type.small)
    if (s == BothStep.Code && xiaomi) Text(stringResource(R.string.both_h_code_xiaomi), color = colors.onSurfaceVariant, style = Type.small)
    FlowRow(Modifier.align(Alignment.End), Arrangement.spacedBy(Space.s)) {
        // what the app cannot see change by itself gets a second button; the rest is read again on coming back
        when (s) {
            BothStep.Autostart -> TextAction(stringResource(R.string.both_done_btn), onClick = a.autostartDone)
            BothStep.Security, BothStep.UsbMode -> TextAction(stringResource(R.string.both_check_btn), onClick = a.retry)
            else -> {}
        }
        val go = stringResource(when (s) { BothStep.Network -> R.string.both_ask_btn; BothStep.Perms -> R.string.both_perms_btn; else -> R.string.both_open_btn })
        Button(pressed("$go, ${s.name}") { if (s == BothStep.Network) a.retry() else a.open(s) }, Modifier.heightIn(min = Size.touch), shape = Radius.round) {
            Text(go, style = Type.strong)
        }
    }
}
