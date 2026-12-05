package app.grabador.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.grabador.R
import app.grabador.STORAGE_LOCAL
import app.grabador.STORAGE_SERVER
import app.grabador.languagesText

/** What the person is asked for, in plain words: [why] is one sentence, [button] the one action. */
internal fun Perm.icon(): ImageVector = when (this) {
    Perm.Accessibility -> Icons.Rounded.Accessibility
    Perm.Mic -> Icons.Rounded.Mic
    Perm.Phone -> Icons.Rounded.PhoneAndroid
    Perm.CallLog -> Icons.Rounded.History
    Perm.Storage -> Icons.Rounded.FolderOpen
    Perm.Notifications -> Icons.Rounded.Notifications
    Perm.Battery -> Icons.Rounded.BatteryChargingFull
}

internal fun Perm.title() = when (this) {
    Perm.Accessibility -> R.string.p_accessibility
    Perm.Mic -> R.string.p_mic
    Perm.Phone -> R.string.p_phone
    Perm.CallLog -> R.string.p_calllog
    Perm.Storage -> R.string.p_storage
    Perm.Notifications -> R.string.p_notif
    Perm.Battery -> R.string.p_battery
}

private fun Perm.why() = when (this) {
    Perm.Accessibility -> R.string.p_accessibility_why
    Perm.Mic -> R.string.p_mic_why
    Perm.Phone -> R.string.p_phone_why
    Perm.CallLog -> R.string.p_calllog_why
    Perm.Storage -> R.string.p_storage_why
    Perm.Notifications -> R.string.p_notif_why
    Perm.Battery -> R.string.p_battery_why
}

internal fun Perm.button() = if (this == Perm.Accessibility) R.string.fix_accessibility_btn else R.string.allow

/** What the guide draws: [storage] is [STORAGE_LOCAL], [STORAGE_SERVER] or null; [keys] the keys the phone holds (they matter only on the phone alone). */
class SetupState(val perms: Perms, val storage: String?, val server: ServerView?, val languages: List<String> = listOf("es"), val keys: Int = 0, val languagesChosen: Boolean = true)

class SetupActions(
    /** Leaves the guide: back to where it was opened from. */
    val close: () -> Unit = {},
    val perm: (Perm) -> Unit = {},
    val appSettings: () -> Unit = {},
    val choose: (String) -> Unit = {},
    val setLanguages: (List<String>) -> Unit = {},
    /** A pasted transcription key; the provider is recognised from its format. */
    val addKey: (String) -> Unit = {},
    /** Reads the clipboard and asks the person to confirm what it holds. */
    val paste: () -> Unit = {},
    val testServer: (String, String, (ServerResult) -> Unit) -> Unit = { _, _, _ -> },
    val removeServer: () -> Unit = {},
)

private enum class Step { Todo, Done, Problem }

/**
 * The guide: permissions, the languages of the calls, where the recordings go (and, on the phone alone, a key to transcribe them), then done. Everything that is already fine
 * collapses to a line, so a phone that only lost its server shows one big card, not a form.
 */
@Composable
fun SetupScreen(s: SetupState, a: SetupActions) {
    var typing by remember { mutableStateOf(false) }
    var disconnecting by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    if (typing) ServerDialog(s.server?.origin, a.testServer) { typing = false }
    if (disconnecting) DisconnectDialog({ disconnecting = false }, a.removeServer)
    if (picking) LanguagesDialog(s.languages, { picking = false }) { a.setLanguages(it) }
    if (adding) KeyDialog({ adding = false }) { a.addKey(it) }
    val missing = s.perms.missing()
    val server = s.server != null || s.storage == STORAGE_SERVER
    val where = when {
        server && s.server == null -> Step.Todo
        server -> if (s.server!!.verdict == ServerResult.Ok) Step.Done else if (s.server.verdict.waiting || s.server.checking) Step.Todo else Step.Problem
        s.storage == STORAGE_LOCAL -> if (s.keys > 0) Step.Done else Step.Todo
        else -> Step.Todo
    }
    val ready = s.perms.required && where == Step.Done && s.languagesChosen
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = Spacing.xl),
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 4.dp, end = Spacing.gutter), verticalAlignment = Alignment.CenterVertically) {
            IconButton(a.close) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
            Text(stringResource(R.string.setup_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
        }
        Text(
            stringResource(R.string.setup_intro), Modifier.padding(horizontal = Spacing.gutter).padding(bottom = Spacing.sm),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        StepHead(1, R.string.setup_perms, if (s.perms.required) Step.Done else Step.Todo)
        Column(Modifier.padding(horizontal = Spacing.gutter), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            for (p in missing) PermCard(p, a.perm)
            if (missing.any { it == Perm.Accessibility }) {
                Text(stringResource(R.string.restricted_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(a.appSettings, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.app_settings)) }
            }
            val granted = Perm.entries.filter { s.perms.has(it) }
            if (granted.isNotEmpty()) Row(Modifier.padding(vertical = Spacing.xs), verticalAlignment = Alignment.Top) {
                Icon(Icons.Rounded.CheckCircle, null, Modifier.size(20.dp), MaterialTheme.extended.success)
                Text(
                    if (missing.isEmpty()) stringResource(R.string.setup_perms_all) else stringResource(R.string.setup_perms_granted, granted.map { stringResource(it.title()) }.joinToString(", ")),
                    Modifier.padding(start = Spacing.md), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        StepHead(2, R.string.setup_languages, if (s.languagesChosen) Step.Done else Step.Todo)
        Column(Modifier.padding(horizontal = Spacing.gutter), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Text(stringResource(R.string.setup_languages_why), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(languagesText(s.languages), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                OutlinedButton({ picking = true }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.server_change)) }
            }
        }

        StepHead(3, R.string.setup_where, where)
        Column(Modifier.padding(horizontal = Spacing.gutter), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ChoiceCard(Icons.Rounded.PhoneAndroid, R.string.where_local, R.string.where_local_sub, !server && s.storage == STORAGE_LOCAL) { if (s.server != null) disconnecting = true else a.choose(STORAGE_LOCAL) }
            ChoiceCard(Icons.Rounded.Dns, R.string.where_server, R.string.where_server_sub, server) { a.choose(STORAGE_SERVER) }
            if (server && s.server != null) ServerRow(s.server, true, { typing = true })
            if (server && s.server == null) {
                Button(a.paste, Modifier.fillMaxWidth().padding(top = Spacing.sm).heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.ContentPaste, null, Modifier.padding(end = Spacing.sm).size(18.dp)); Text(stringResource(R.string.paste_link))
                }
                Text(stringResource(R.string.paste_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton({ typing = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.type_server)) }
            }
            if (!server && s.storage == STORAGE_LOCAL) {
                Text(
                    if (s.keys > 0) pluralStringResource(R.plurals.keys_held, s.keys, s.keys) else stringResource(R.string.keys_none),
                    Modifier.padding(top = Spacing.sm), style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton({ adding = true }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.add_key)) }
                Text(stringResource(R.string.keys_howto), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        StepHead(4, R.string.setup_done, if (ready) Step.Done else Step.Todo)
        Column(Modifier.padding(horizontal = Spacing.gutter), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Text(stringResource(if (ready) R.string.setup_ready else R.string.setup_not_ready), style = MaterialTheme.typography.bodyMedium)
            if (ready) Button(a.close, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.setup_start)) }
            else OutlinedButton(a.close, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.setup_later)) }
        }
    }
}

private fun Perm.isRequired() = this == Perm.Accessibility || this == Perm.Mic || this == Perm.Phone

/** A numbered step: its number turns into a tick when it is done, into a cross when it needs the person. */
@Composable
private fun StepHead(n: Int, title: Int, state: Step) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.padding(start = Spacing.gutter, end = Spacing.gutter, top = Spacing.xl, bottom = Spacing.md).semantics(mergeDescendants = true) { heading() }, verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(32.dp).clip(CircleShape).background(when (state) { Step.Done -> MaterialTheme.extended.success; Step.Problem -> cs.error; Step.Todo -> cs.primaryContainer }),
            contentAlignment = Alignment.Center,
        ) {
            when (state) {
                Step.Done -> Icon(Icons.Rounded.Check, stringResource(R.string.state_done), Modifier.size(20.dp), cs.surface)
                Step.Problem -> Icon(Icons.Rounded.Close, null, Modifier.size(20.dp), cs.onError)
                Step.Todo -> Text(n.toString(), style = MaterialTheme.typography.titleSmall, color = cs.onPrimaryContainer)
            }
        }
        Text(stringResource(title), Modifier.padding(start = Spacing.md), style = MaterialTheme.typography.titleMedium)
    }
}

/** One missing permission: what it is for and the one button that gets it. The required ones have the filled button. */
@Composable
private fun PermCard(p: Perm, onClick: (Perm) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.medium, cs.surfaceVariant) {
        Column(Modifier.padding(Spacing.lg)) {
            Row(verticalAlignment = Alignment.Top) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(cs.primaryContainer), contentAlignment = Alignment.Center) { Icon(p.icon(), null, Modifier.size(22.dp), cs.onPrimaryContainer) }
                Column(Modifier.padding(start = Spacing.md)) {
                    Text(stringResource(p.title()), style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                    Text(stringResource(p.why()), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
            }
            val modifier = Modifier.align(Alignment.End).padding(top = Spacing.md).heightIn(min = 48.dp)
            if (p.isRequired()) Button({ onClick(p) }, modifier) { Text(stringResource(p.button())) }
            else OutlinedButton({ onClick(p) }, modifier) { Text(stringResource(p.button())) }
        }
    }
}

/** One of the two answers to "where do the recordings go": the chosen one is filled and ringed, so it reads without colour too. */
@Composable
private fun ChoiceCard(icon: ImageVector, title: Int, sub: Int, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth().selectable(selected, onClick = onClick, role = Role.RadioButton), MaterialTheme.shapes.medium,
        if (selected) cs.primaryContainer else cs.surfaceVariant, border = if (selected) BorderStroke(2.dp, cs.primary) else null,
    ) {
        Row(Modifier.padding(Spacing.lg).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(24.dp), if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant)
            Column(Modifier.weight(1f).padding(horizontal = Spacing.md)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleSmall, color = if (selected) cs.onPrimaryContainer else cs.onSurface)
                Text(stringResource(sub), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant)
            }
            Box(Modifier.size(24.dp).clip(CircleShape).background(if (selected) cs.primary else cs.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), cs.onPrimary)
            }
        }
    }
}
