package app.grabador.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.grabador.*
import app.grabador.R

/** Passwords and keys: the password keyboard (no suggestions, no learning) and no autocorrect, so a secret never reaches the keyboard's dictionary. */
internal val SECRET_KEYBOARD = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)

/** One transcription key on screen: [label] is masked, never the key; [provider] is "Gemini". A row's place is its place in the list the screen got. */
class KeyRow(val label: String, val provider: String, val status: KeyStatus)

/** [autostart] has no way to be read from the app, so it is shown without a verdict. */
class SettingsState(
    val perms: Perms,
    val auto: Boolean,
    val bubble: String,
    /** The languages of the person's calls, as codes. */
    val languages: List<String>,
    /** null = no server saved. */
    val server: ServerView?,
    val keys: List<KeyRow> = emptyList(),
    /** [pendingLines]: the copies the server has not confirmed. */
    val pending: List<String> = emptyList(),
    /** When each Gemini model can be asked again ([modelPauses]); null = free. */
    val pauses: List<Pair<String, Long?>> = GEMINI_MODELS.map { it to null },
    /** The backup worker now, null = nothing to say. */
    val sync: SyncNow? = null,
    /** What the app did lately ([Feed]), newest first. */
    val feed: List<Feed.Event> = emptyList(),
    /** «Tu nombre», empty = not set. */
    val ownName: String = "",
    val both: BothView = BothView(BothState.Off),
)

class SettingsActions(
    val back: () -> Unit = {},
    val openSetup: () -> Unit = {},
    val perm: (Perm) -> Unit = {},
    val autostart: () -> Unit = {},
    val appSettings: () -> Unit = {},
    val setAuto: (Boolean) -> Unit = {},
    val setBubble: (String) -> Unit = {},
    val setLanguages: (List<String>) -> Unit = {},
    val setOwnName: (String) -> Unit = {},
    /** Reads the clipboard and asks the person to confirm the configuration link it holds. */
    val paste: () -> Unit = {},
    /** Address and password as typed (blank password = keep the saved one); [done] gets the verdict, and the server is saved when it is [ServerResult.Ok]. */
    val testServer: (String, String, (ServerResult) -> Unit) -> Unit = { _, _, _ -> },
    /** Stops copying to the server (asks first); nothing is deleted anywhere. */
    val removeServer: () -> Unit = {},
    /** A pasted key (the provider is recognised by [app.grabador.classifyKey]) and the index of a row to remove. */
    val addKey: (String) -> Unit = {},
    val removeKey: (Int) -> Unit = {},
    val shareConfig: () -> Unit = {},
    /** Opens the share sheet with the app's log. */
    val shareLog: () -> Unit = {},
    val both: BothActions = BothActions(),
)

@Composable
fun SettingsScreen(s: SettingsState, a: SettingsActions) {
    // dialogs stay open across a rotation; the fields that hold a secret are inside them and are never saved
    var adding by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf<Int?>(null) }
    var sharing by rememberSaveable { mutableStateOf(false) }
    var typing by rememberSaveable { mutableStateOf(false) }
    var disconnecting by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    val missing = s.perms.missing()
    if (adding) KeyDialog({ adding = false }) { a.addKey(it) }
    if (picking) LanguagesDialog(s.languages, { picking = false }) { a.setLanguages(it) }
    if (naming) NameDialog(s.ownName, { naming = false }) { a.setOwnName(it) }
    removing?.let { i -> ConfirmDialog(R.string.tx_remove, R.string.tx_remove_body, R.string.tx_remove, { removing = null }, go = { a.removeKey(i) }) }
    if (sharing) ShareDialog(s.server != null, { sharing = false }) { a.shareConfig(); sharing = false }
    if (typing) ServerDialog(s.server?.origin, a.testServer) { typing = false }
    if (disconnecting) ConfirmDialog(R.string.disconnect_title, R.string.disconnect_body, R.string.server_disconnect, { disconnecting = false }, go = a.removeServer)
    // a short, bounded page: a plain scrolling column (no lazy list to measure and prefetch), padded for the bars inside the scroll so it runs behind them
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).verticalScroll(rememberScrollState()).padding(barsPadding()),
    ) {
        TopBar(stringResource(R.string.settings), a.back)

        Section(Icons.Rounded.Mic, R.string.options)
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Spacing.gutter), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.AutoMode, null, Modifier.size(24.dp), MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.o_auto), Modifier.weight(1f).padding(horizontal = Spacing.lg, vertical = Spacing.sm), style = MaterialTheme.typography.bodyMedium)
            Switch(s.auto, a.setAuto)
        }
        Row(Modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.PictureInPictureAlt, null, Modifier.size(24.dp), MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.o_bubble), Modifier.padding(start = Spacing.lg), style = MaterialTheme.typography.bodyMedium)
        }
        for ((key, label) in listOf("hidden" to R.string.b_hidden, "calls" to R.string.b_calls, "always" to R.string.b_always)) Choice(label, s.bubble == key) { a.setBubble(key) }
        ValueRow(Icons.Rounded.Language, R.string.lang_row, languagesText(s.languages)) { picking = true }
        ValueRow(Icons.Rounded.Badge, R.string.own_name_row, s.ownName.ifEmpty { stringResource(R.string.own_name_none) }) { naming = true }

        Section(Icons.Rounded.RecordVoiceOver, R.string.both_section)
        BothCard(s.both, a.both)

        Section(Icons.Rounded.Key, R.string.keys_title)
        for ((i, r) in s.keys.withIndex()) KeyLine(r) { removing = i }
        if (s.keys.isEmpty()) InfoLine(R.string.keys_none, ok = false)
        Column(Modifier.padding(horizontal = Spacing.gutter)) {
            OutlinedButton({ adding = true }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.add_key)) }
            Text(stringResource(R.string.keys_howto), Modifier.padding(top = Spacing.sm), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        if (s.keys.isNotEmpty()) {
            Section(Icons.Rounded.Memory, R.string.models_title)
            Column(Modifier.padding(horizontal = Spacing.gutter), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                for ((m, until) in s.pauses) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(modelName(m), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(modelStateText(until), style = MaterialTheme.typography.bodySmall, color = if (until == null) MaterialTheme.extended.success else MaterialTheme.extended.warning)
                }
                Text(stringResource(R.string.models_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Section(Icons.Rounded.Dns, R.string.sync_title)
        Column(Modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            if (s.server != null) {
                ServerRow(s.server, { typing = true }, sync = s.sync)
                TextButton({ disconnecting = true }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.server_disconnect)) }
            } else {
                Text(stringResource(R.string.sync_none), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton({ typing = true }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.type_server)) }
            }
        }

        Section(Icons.Rounded.Share, R.string.cfg_title)
        Column(Modifier.padding(horizontal = Spacing.gutter), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            val can = s.server != null || s.keys.isNotEmpty()
            Button({ sharing = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = can) { BtnIcon(Icons.Rounded.Share); Text(stringResource(R.string.cfg_send)) }
            if (!can) Text(stringResource(R.string.cfg_nothing), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(a.paste, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { BtnIcon(Icons.Rounded.ContentPaste); Text(stringResource(R.string.paste_link)) }
        }

        Section(Icons.Rounded.Security, R.string.setup)
        if (missing.isEmpty()) InfoLine(R.string.perms_all, ok = true)
        else {
            InfoLine(pluralStringResource(R.plurals.perms_missing, missing.size, missing.size), ok = false)
            for (p in missing) Check(p.icon, p.title, false, p.button) { a.perm(p) }
            Check(Icons.Rounded.RocketLaunch, R.string.s_autostart, null, R.string.open, a.autostart)
            if (Perm.Accessibility in missing) {
                Text(
                    stringResource(R.string.restricted_help), Modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.sm),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(a.appSettings, Modifier.padding(horizontal = Spacing.md).heightIn(min = 48.dp)) { BtnIcon(Icons.Rounded.Settings); Text(stringResource(R.string.app_settings)) }
            }
        }

        TextButton(a.openSetup, Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm).heightIn(min = 48.dp)) { BtnIcon(Icons.Rounded.RocketLaunch); Text(stringResource(R.string.open_guide)) }
        Section(Icons.Rounded.Info, R.string.diag_title)
        Column(Modifier.padding(horizontal = Spacing.gutter)) {
            for (line in s.pending.take(20)) Text(line.replace(".", ".​"), Modifier.padding(bottom = Spacing.xs), style = MaterialTheme.typography.bodySmall) // a zero-width break lets a long name wrap
            if (s.pending.size > 20) Text(stringResource(R.string.diag_more, s.pending.size - 20), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.feed_title), Modifier.padding(top = Spacing.md, bottom = Spacing.xs), style = MaterialTheme.typography.titleSmall)
            if (s.feed.isEmpty()) Text(stringResource(R.string.feed_none), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            for (e in s.feed) Text(hhmm(e.at) + "  " + feedText(e), Modifier.padding(bottom = 2.dp), style = MaterialTheme.typography.bodySmall)
            if (s.both.state != BothState.Off) BothCheck(s.both, a.both)
            OutlinedButton(a.shareLog, Modifier.padding(top = Spacing.sm).heightIn(min = 48.dp)) { BtnIcon(Icons.Rounded.Share); Text(stringResource(R.string.log_share)) }
            Text(stringResource(R.string.log_help), Modifier.padding(top = Spacing.sm), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** One event of the activity list in words; its argument is a code or a model, never a text. */
@Composable
private fun feedText(e: Feed.Event): String = when (e.what) {
    Feed.SAVED -> stringResource(R.string.feed_saved, stringResource(kindRes(e.arg)).lowercase())
    Feed.TX_OK -> stringResource(R.string.feed_tx_ok, if (e.arg.isEmpty()) "Gemini" else modelName(e.arg))
    Feed.TX_FAIL -> stringResource(R.string.feed_tx_fail, stringResource(reasonRes(e.arg)))
    Feed.MODEL_NEXT -> stringResource(R.string.feed_model_next, modelName(e.arg))
    Feed.SYNC -> stringResource(R.string.feed_sync, stringResource(when (e.arg) { "ok" -> R.string.sync_r_ok; "offline" -> R.string.sync_r_offline; "token" -> R.string.sync_r_token; else -> R.string.sync_r_error }))
    else -> e.what
}

/** A setting with its current value under it and «Cambiar». */
@Composable
private fun ValueRow(icon: ImageVector, label: Int, value: String, change: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = Spacing.gutter, end = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(24.dp), MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(horizontal = Spacing.lg, vertical = Spacing.sm)) {
            Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
            Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(change, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.server_change)) }
    }
}

/** One line with its state icon: a tick when [ok], a warning otherwise. */
@Composable
private fun InfoLine(text: Int, ok: Boolean) = InfoLine(stringResource(text), ok)

@Composable
private fun InfoLine(text: String, ok: Boolean) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = Spacing.gutter), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.Warning, null, Modifier.size(24.dp), if (ok) MaterialTheme.extended.success else MaterialTheme.extended.warning)
        Text(text, Modifier.padding(start = Spacing.lg), style = MaterialTheme.typography.bodyMedium)
    }
}

/** One key: masked, its provider and its state in one line, and the button that removes it. */
@Composable
private fun KeyLine(r: KeyRow, onRemove: () -> Unit) {
    val (state, tint) = statusText(r.status)
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = Spacing.gutter, end = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = Spacing.xs)) {
            Text(r.label + " · " + r.provider, style = MaterialTheme.typography.bodyMedium)
            Text(state, style = MaterialTheme.typography.bodySmall, color = tint)
        }
        TextButton(onRemove, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.tx_remove)) }
    }
}

@Composable
private fun statusText(st: KeyStatus): Pair<String, Color> = when (st) {
    KeyStatus.Works -> stringResource(R.string.key_works) to MaterialTheme.extended.success
    is KeyStatus.Cooling -> stringResource(R.string.key_cooling, hhmm(st.untilMs)) to MaterialTheme.extended.warning
    KeyStatus.Refused -> stringResource(R.string.key_refused) to MaterialTheme.colorScheme.error
    KeyStatus.Untested -> stringResource(R.string.key_untested) to MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * "Compartir configuración": says what the other phone gets and that the link holds a secret, before it is made. The link carries the typed keys and, with a [server], its address and password.
 */
@Composable
private fun ShareDialog(server: Boolean, close: () -> Unit, share: () -> Unit) {
    var sure by remember { mutableStateOf(!server) } // with a server the link is the person's own password: each phone should get its own from the server's owner, so sharing needs a tick
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.cfg_share)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(if (server) R.string.cfg_gets_server else R.string.cfg_gets_keys), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(stringResource(if (server) R.string.cfg_warning_server else R.string.cfg_warning_keys), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                if (server) {
                    Text(stringResource(R.string.cfg_own_link), style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(sure, role = Role.Checkbox) { sure = it }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(sure, null)
                        Text(stringResource(R.string.cfg_own_confirm), Modifier.padding(start = Spacing.md), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(share, enabled = sure) { Text(stringResource(R.string.cfg_share_go)) } },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * An opened configuration link: what it will set, never the secrets. A server of another origin than the configured one is refused (the recordings would go to
 * it): [current] is the saved server, [recordings] how many the phone holds, which a new server would receive.
 */
@Composable
fun ImportDialog(link: SharedConfig, current: BackupConfig?, recordings: Int, close: () -> Unit, save: () -> Unit) {
    val c = link.forCurrent(current)
    val refused = link.conflicts(current)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.cfg_import_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                link.server?.let { Text(stringResource(R.string.cfg_import_server, it.url), style = MaterialTheme.typography.titleMedium) } // the whole origin, port included: it is what the person must recognise
                if (refused) Text(stringResource(R.string.cfg_import_refused, current!!.url), color = MaterialTheme.colorScheme.error)
                else if (c.server != null && current == null) Text(if (recordings > 0) pluralStringResource(R.plurals.cfg_import_copy, recordings, recordings) else stringResource(R.string.cfg_import_copy_new), color = MaterialTheme.colorScheme.error)
                else if (c.server != null && c.server != current) Text(stringResource(R.string.cfg_import_password))
                if (c.gemini.isNotEmpty()) Text(stringResource(R.string.cfg_import_gemini, c.gemini.joinToString(", ", transform = ::mask)))
                Text(stringResource(R.string.cfg_import_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton({ save(); close() }, enabled = c.changes(current)) { Text(stringResource(R.string.key_save)) } },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Section(icon: ImageVector, title: Int) = SectionTitle(icon, title, Modifier.padding(start = Spacing.gutter, end = Spacing.gutter, top = Spacing.xl, bottom = Spacing.sm))

/** [ok] null = cannot be read from the app, no verdict. A done row ends in a tick; a missing one has its icon in the warning colour and its button. */
@Composable
private fun Check(icon: ImageVector, label: Int, ok: Boolean?, action: Int, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = Spacing.gutter, end = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(24.dp), if (ok == false) MaterialTheme.extended.warning else cs.onSurfaceVariant)
        Text(stringResource(label), Modifier.weight(1f).padding(horizontal = Spacing.lg, vertical = Spacing.sm), style = MaterialTheme.typography.bodyMedium)
        if (ok == true) Icon(Icons.Rounded.CheckCircle, stringResource(R.string.state_done), Modifier.padding(end = Spacing.md).size(24.dp), MaterialTheme.extended.success)
        else TextButton(onClick, Modifier.heightIn(min = 48.dp)) { Text(stringResource(action)) }
    }
}

/** The icon inside a button, before its label. */
@Composable
private fun BtnIcon(icon: ImageVector) = Icon(icon, null, Modifier.padding(end = Spacing.sm).size(18.dp))

/** Dicta's selection dot: a filled disc for the chosen one, a quiet disc for the rest, no ring. */
@Composable
private fun Choice(label: Int, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, onClick = onClick, role = Role.RadioButton).padding(start = Spacing.gutter + 24.dp + Spacing.lg, end = Spacing.gutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Box(Modifier.size(24.dp).clip(CircleShape).background(if (selected) cs.primary else cs.surfaceContainerHighest), contentAlignment = Alignment.Center) {
            if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), cs.onPrimary)
        }
    }
}
