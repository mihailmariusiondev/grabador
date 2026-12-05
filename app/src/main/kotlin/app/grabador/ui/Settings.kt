package app.grabador.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import app.grabador.BackupConfig
import app.grabador.KeyStatus
import app.grabador.R
import app.grabador.STORAGE_LOCAL
import app.grabador.STORAGE_SERVER
import app.grabador.SharedConfig
import app.grabador.changes
import app.grabador.conflicts
import app.grabador.forCurrent
import app.grabador.languagesText
import app.grabador.mask
import app.grabador.Mode
import app.grabador.transcriber

/** Passwords and keys: the password keyboard (no suggestions, no learning) and no autocorrect, so a secret never reaches the keyboard's dictionary. */
internal val SECRET_KEYBOARD = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)

/** One transcription key on screen: [label] is masked, never the key; [provider] is "Gemini" or "Cloudflare". Gemini rows come first, so a row's place is its place in the list the screen got. */
class KeyRow(val label: String, val provider: String, val status: KeyStatus)

/** [autostart] has no way to be read from the app, so it is shown without a verdict. */
class SettingsState(
    val perms: Perms,
    val auto: Boolean,
    val bubble: String,
    /** The languages of the person's calls, as codes. */
    val languages: List<String>,
    /** [STORAGE_LOCAL] / [STORAGE_SERVER], null = not asked yet. */
    val storage: String?,
    /** null = no server saved. */
    val server: ServerView?,
    /** What the saved server said about transcribing, null = not asked yet. */
    val serverTranscribes: Boolean? = null,
    val keys: List<KeyRow> = emptyList(),
    /** [pendingLines]: the copies the server has not confirmed. */
    val pending: List<String> = emptyList(),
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
    /** [STORAGE_LOCAL] or [STORAGE_SERVER]; going back to the phone while a server is saved asks first, then calls [removeServer]. */
    val chooseStorage: (String) -> Unit = {},
    /** Reads the clipboard and asks the person to confirm the configuration link it holds. */
    val paste: () -> Unit = {},
    /** Address and password as typed (blank password = keep the saved one); [done] gets the verdict, and the server is saved when it is [ServerResult.Ok]. */
    val testServer: (String, String, (ServerResult) -> Unit) -> Unit = { _, _, _ -> },
    val removeServer: () -> Unit = {},
    /** A pasted key (the provider is recognised by [app.grabador.classifyKey]) and the index of a row to remove. */
    val addKey: (String) -> Unit = {},
    val removeKey: (Int) -> Unit = {},
    val shareConfig: () -> Unit = {},
)

@Composable
fun SettingsScreen(s: SettingsState, a: SettingsActions) {
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<(() -> Unit)?>(null) }
    var sharing by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    var disconnecting by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val server = transcriber(s.storage, s.server != null) == Mode.Server
    val missing = s.perms.missing()
    if (adding) KeyDialog({ adding = false }) { a.addKey(it) }
    if (picking) LanguagesDialog(s.languages, { picking = false }) { a.setLanguages(it) }
    removing?.let { go ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.tx_remove)) }, text = { Text(stringResource(R.string.tx_remove_body)) },
            confirmButton = { TextButton({ go(); removing = null }) { Text(stringResource(R.string.tx_remove)) } },
            dismissButton = { TextButton({ removing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (sharing) ShareDialog(server, { sharing = false }) { a.shareConfig(); sharing = false }
    if (typing) ServerDialog(s.server?.origin, a.testServer) { typing = false }
    if (disconnecting) DisconnectDialog({ disconnecting = false }, a.removeServer)
    LazyColumn(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding(),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 4.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(a.back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
                Text(stringResource(R.string.settings), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            }
        }

        item { Section(Icons.Rounded.Mic, R.string.options) }
        item {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Spacing.gutter), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.AutoMode, null, Modifier.size(24.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.o_auto), Modifier.weight(1f).padding(horizontal = Spacing.lg, vertical = Spacing.sm), style = MaterialTheme.typography.bodyMedium)
                Switch(s.auto, a.setAuto)
            }
        }
        item {
            Row(Modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.PictureInPictureAlt, null, Modifier.size(24.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.o_bubble), Modifier.padding(start = Spacing.lg), style = MaterialTheme.typography.bodyMedium)
            }
        }
        for ((key, label) in listOf("hidden" to R.string.b_hidden, "calls" to R.string.b_calls, "always" to R.string.b_always)) {
            item { Choice(label, s.bubble == key) { a.setBubble(key) } }
        }
        item {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = Spacing.gutter, end = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Language, null, Modifier.size(24.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.weight(1f).padding(horizontal = Spacing.lg, vertical = Spacing.sm)) {
                    Text(stringResource(R.string.lang_row), style = MaterialTheme.typography.bodyMedium)
                    Text(languagesText(s.languages), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton({ picking = true }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.server_change)) }
            }
        }

        item { Section(Icons.Rounded.Dns, R.string.where_title) }
        item { Choice(R.string.where_local, !server) { if (s.server != null) disconnecting = true else a.chooseStorage(STORAGE_LOCAL) } }
        item { Choice(R.string.where_server, server) { a.chooseStorage(STORAGE_SERVER) } }
        if (server) item {
            Column(Modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.sm)) {
                if (s.server != null) ServerRow(s.server, false, { typing = true })
                else Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.surfaceVariant) {
                    Row(Modifier.padding(start = Spacing.lg, top = Spacing.sm, bottom = Spacing.sm, end = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Warning, null, Modifier.size(24.dp), MaterialTheme.extended.warning)
                        Text(stringResource(R.string.not_connected), Modifier.weight(1f).padding(horizontal = Spacing.md), style = MaterialTheme.typography.bodyMedium)
                        Button({ typing = true }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.server_connect)) }
                    }
                }
            }
        }

        item { Section(Icons.Rounded.Key, R.string.keys_title) }
        if (server) item { InfoLine(if (s.server == null) R.string.keys_server_later else if (s.serverTranscribes == false) R.string.keys_server_no else R.string.keys_server, ok = s.server != null && s.serverTranscribes != false) }
        else {
            for ((i, r) in s.keys.withIndex()) item(key = "key$i") { KeyLine(r) { removing = { a.removeKey(i) } } }
            if (s.keys.isEmpty()) item { InfoLine(R.string.keys_none, ok = false) }
            item {
                Column(Modifier.padding(horizontal = Spacing.gutter)) {
                    OutlinedButton({ adding = true }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.add_key)) }
                    Text(stringResource(R.string.keys_howto), Modifier.padding(top = Spacing.sm), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        item { Section(Icons.Rounded.Share, R.string.cfg_title) }
        item {
            Column(Modifier.padding(horizontal = Spacing.gutter), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                val can = s.server != null || (!server && s.keys.isNotEmpty())
                Button({ sharing = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = can) { BtnIcon(Icons.Rounded.Share); Text(stringResource(R.string.cfg_send)) }
                if (!can) Text(stringResource(R.string.cfg_nothing), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(a.paste, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { BtnIcon(Icons.Rounded.ContentPaste); Text(stringResource(R.string.paste_link)) }
            }
        }

        item { Section(Icons.Rounded.Security, R.string.setup) }
        if (missing.isEmpty()) item { InfoLine(R.string.perms_all, ok = true) }
        else {
            item { InfoLine(pluralStringResource(R.plurals.perms_missing, missing.size, missing.size), ok = false) }
            for (p in missing) item(key = p) { Check(p.icon(), p.title(), false, p.button()) { a.perm(p) } }
            item { Check(Icons.Rounded.RocketLaunch, R.string.s_autostart, null, R.string.open, a.autostart) }
            if (Perm.Accessibility in missing) item {
                Text(
                    stringResource(R.string.restricted_help), Modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.sm),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(a.appSettings, Modifier.padding(horizontal = Spacing.md).heightIn(min = 48.dp)) { BtnIcon(Icons.Rounded.Settings); Text(stringResource(R.string.app_settings)) }
            }
        }

        item { TextButton(a.openSetup, Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm).heightIn(min = 48.dp)) { BtnIcon(Icons.Rounded.RocketLaunch); Text(stringResource(R.string.open_guide)) } }
        if (s.pending.isNotEmpty()) {
            item { Section(Icons.Rounded.Info, R.string.diag_title) }
            item {
                Column(Modifier.padding(horizontal = Spacing.gutter)) {
                    for (line in s.pending.take(20)) Text(line.replace(".", ".​"), Modifier.padding(bottom = Spacing.xs), style = MaterialTheme.typography.bodySmall) // a zero-width break lets a long name wrap
                    if (s.pending.size > 20) Text(stringResource(R.string.diag_more, s.pending.size - 20), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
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
    is KeyStatus.Cooling -> stringResource(R.string.key_cooling, DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(st.untilMs).atZone(ZoneId.systemDefault()))) to MaterialTheme.extended.warning
    KeyStatus.Refused -> stringResource(R.string.key_refused) to MaterialTheme.colorScheme.error
    KeyStatus.Untested -> stringResource(R.string.key_untested) to MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * "Compartir configuración": says what the other phone gets and that the link holds a secret, before it is made. With a server the link carries its address and password;
 * on the phone alone, the typed keys.
 */
@Composable
private fun ShareDialog(server: Boolean, close: () -> Unit, share: () -> Unit) {
    var sure by remember { mutableStateOf(!server) } // with a server the link is the person's own password: each phone should get its own from the server's owner, so sharing needs a tick
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.cfg_share)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(if (server) R.string.cfg_gets else R.string.cfg_gets_keys), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(stringResource(if (server) R.string.cfg_warning else R.string.cfg_warning_keys), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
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
                if (c.cf.isNotEmpty()) Text(stringResource(R.string.cfg_import_cf, c.cf.joinToString(", ") { mask(it.account) }))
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
