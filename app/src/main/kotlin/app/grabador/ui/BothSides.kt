package app.grabador.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.grabador.*
import app.grabador.R

/** «Grabar los dos lados» as the screens draw it. [old], [net], [proven]: see [BothFacts]. [stuck]: switched off, but the process would not end. [step]: what is missing. [stays]: switched off, but these debugging switches are still on. [halfway]: the setup has not got its permission yet and wireless debugging is on: left like this, it stays on. [checked]: the answer of Diagnóstico › Comprobar, null = not asked. */
class BothView(val state: BothState, val step: BothStep? = null, val stays: Stays? = null, val halfway: Boolean = false, val xiaomi: Boolean = false, val checking: Boolean = false, val checked: Checked? = null, val old: Boolean = false, val net: Boolean = false, val proven: Boolean = false, val stuck: Boolean = false)

/** What the self-check found: the process opened the call's audio, there is no process, a recording is using it, or it answered with an error ([detail], a code). */
class Checked(val text: Int, val detail: String? = null, val ok: Boolean = false, val net: Int? = null)

/** [copy]: what it said about internet calls. */
fun checked(answer: String?, copy: String? = null): Checked = when (answer) {
    CallWire.OK -> Checked(R.string.both_check_ok, copy?.takeIf { it.startsWith("open failed") }, true, when (copy) { CallWire.OK -> R.string.both_check_net; "old" -> R.string.both_n_old; else -> R.string.both_check_net_no })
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
 * The quiet line of the main screen, in one or two sentences: which sides the calls have and what brings the other one back; then, with the process there, what goes for internet calls.
 * Only what has been seen is promised: both sides of phone calls after one has had them, and of internet calls if the app allows it.
 */
fun bothLine(v: BothView): List<Int> {
    val net = if (v.old) R.string.both_n_old else if (v.net) R.string.both_n_yes else R.string.both_n_no
    return when (v.state) {
        BothState.Off -> listOf(R.string.both_l_off)
        BothState.Setup -> listOf(R.string.both_l_setup)
        BothState.Starting -> listOf(R.string.both_l_starting)
        BothState.Ready -> listOf(if (v.proven) R.string.both_l_ready else R.string.both_l_unproven, net)
        BothState.Deaf -> listOf(R.string.both_l_deaf, if (net == R.string.both_n_yes) R.string.both_n_only else net) // after «solo el micrófono», «también» would say the opposite
        BothState.NeedsWifi -> listOf(R.string.both_l_wifi)
        BothState.Down -> listOf(R.string.both_l_down)
    }
}

@Composable
private fun bothText(v: BothView) = bothLine(v).map { stringResource(it) }.joinToString(" ")

/** On the main screen, under the status: small, never red (the calls are recorded either way); a tap leads to its settings. */
@Composable
fun BothLine(v: BothView, open: () -> Unit) {
    val on = v.state == BothState.Ready && v.proven
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = stringResource(R.string.settings), onClick = open).padding(horizontal = Spacing.gutter).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (on) Icons.Rounded.RecordVoiceOver else Icons.Rounded.Mic, null, Modifier.size(18.dp), if (on) MaterialTheme.extended.success else MaterialTheme.colorScheme.onSurfaceVariant)
        Text(bothText(v), Modifier.padding(start = Spacing.sm).weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The switch and, under it, where it stands: the one step that is missing with its button, or what it does now. The same card in the guide and in Ajustes. */
@Composable
fun BothCard(v: BothView, a: BothActions) {
    val cs = MaterialTheme.colorScheme
    val on = v.state != BothState.Off
    Column(Modifier.padding(horizontal = Spacing.gutter), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.RecordVoiceOver, null, Modifier.size(24.dp), cs.onSurfaceVariant)
            Text(stringResource(R.string.both_switch), Modifier.weight(1f).padding(horizontal = Spacing.lg), style = MaterialTheme.typography.bodyMedium)
            val label = stringResource(R.string.both_switch)
            Switch(on, a.set, Modifier.semantics { contentDescription = label })
        }
        if (!on) {
            Text(stringResource(R.string.both_why), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            if (v.stays != null) Text(stringResource(when (v.stays) { Stays.Usb -> R.string.both_stays_usb; Stays.Wireless -> R.string.both_stays_wireless; Stays.Both -> R.string.both_stays_both }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.extended.warning)
            if (v.stuck) Text(stringResource(R.string.both_stuck), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.extended.warning)
            return
        }
        // the state, unless the step under it says the same
        if (v.state != BothState.Setup && !(v.state == BothState.NeedsWifi && v.step == BothStep.Wifi)) Row(verticalAlignment = Alignment.CenterVertically) {
            val (icon, tint) = when (v.state) { BothState.Ready -> if (v.proven) Icons.Rounded.CheckCircle to MaterialTheme.extended.success else Icons.Rounded.Schedule to cs.primary; BothState.Starting -> Icons.Rounded.Sync to cs.primary; else -> Icons.Rounded.Warning to MaterialTheme.extended.warning }
            Icon(icon, null, Modifier.size(20.dp), tint)
            Text(bothText(v), Modifier.padding(start = Spacing.md).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
        }
        if (v.state == BothState.Starting) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (v.step != null) StepCard(v.step, v.xiaomi, a)
        else if (v.state == BothState.Down || v.state == BothState.Deaf) OutlinedButton(if (v.state == BothState.Deaf) a.check else a.retry, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.both_try)) }
        Text(stringResource(if (v.halfway) R.string.both_note_halfway else R.string.both_note), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
    }
}

@Composable
private fun StepCard(s: BothStep, xiaomi: Boolean, a: BothActions) {
    val cs = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.medium, cs.surfaceVariant) {
        Column(Modifier.padding(Spacing.lg)) {
            // up to the code everyone goes through them; the rest only appear on the phones that need them
            Text(if (s <= BothStep.Code) stringResource(R.string.both_step, s.ordinal + 1, BothStep.Code.ordinal + 1) else stringResource(R.string.both_step_extra), style = MaterialTheme.typography.labelMedium, color = cs.primary)
            Text(stringResource(stepTitle(s)), Modifier.padding(top = 2.dp).semantics { heading(); liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
            Text(stringResource(stepHelp(s, xiaomi)), Modifier.padding(top = Spacing.xs), style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
            if (s == BothStep.Code && xiaomi) Text(stringResource(R.string.both_h_code_xiaomi), Modifier.padding(top = Spacing.sm), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(Modifier.fillMaxWidth().padding(top = Spacing.md), horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End)) {
                // what the app cannot see change by itself gets a second button; the rest is read again on coming back
                when (s) {
                    BothStep.Autostart -> OutlinedButton(a.autostartDone, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.both_done_btn)) }
                    BothStep.Security, BothStep.UsbMode -> OutlinedButton(a.retry, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.both_check_btn)) }
                    else -> {}
                }
                if (s == BothStep.Network) Button(a.retry, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.both_ask_btn)) }
                else Button({ a.open(s) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(if (s == BothStep.Perms) R.string.both_perms_btn else R.string.both_open_btn)) }
            }
        }
    }
}

/** Diagnóstico: whether the process can open the call's audio, asked now. */
@Composable
fun BothCheck(v: BothView, a: BothActions) {
    val cs = MaterialTheme.colorScheme
    Text(stringResource(R.string.both_check_title), Modifier.padding(top = Spacing.md, bottom = Spacing.xs), style = MaterialTheme.typography.titleSmall)
    val c = v.checked
    if (c == null) Text(stringResource(R.string.both_check_help), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
    else {
        Text(stringResource(c.text), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall, color = if (c.ok) MaterialTheme.extended.success else MaterialTheme.extended.warning)
        if (c.net != null) Text(stringResource(c.net), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        if (c.detail != null) Text(c.detail, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
    }
    OutlinedButton(a.check, Modifier.padding(top = Spacing.sm).heightIn(min = 48.dp), enabled = !v.checking) { Text(stringResource(if (v.checking) R.string.both_checking else R.string.both_check_btn)) }
}
