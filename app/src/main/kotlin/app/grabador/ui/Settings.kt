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
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import app.grabador.BackupConfig
import app.grabador.KeyStatus
import app.grabador.R
import app.grabador.SharedConfig
import app.grabador.changes
import app.grabador.conflicts
import app.grabador.forCurrent
import app.grabador.mask
import app.grabador.validCf
import app.grabador.validGemini

/** Passwords and keys: the password keyboard (no suggestions, no learning) and no autocorrect, so a secret never reaches the keyboard's dictionary. */
internal val SECRET_KEYBOARD = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)
/** The account id is not secret but is not a word either. */
internal val ID_KEYBOARD = KeyboardOptions(autoCorrectEnabled = false)

/** One transcription key on screen: [label] is masked, never the key. [fromServer] rows cannot be removed here. Manual rows come first, so a manual row's index is its index in the manual list. */
class KeyRow(val label: String, val status: KeyStatus, val fromServer: Boolean)

/** The state of an engine in one word: a working or untried key makes it fine, otherwise the nearest "try again" time, otherwise refused; null when it has no keys. */
fun health(rows: List<KeyRow>): KeyStatus? = rows.map { it.status }.let { all ->
    all.firstOrNull { it == KeyStatus.Works } ?: all.firstOrNull { it == KeyStatus.Untested }
        ?: all.filterIsInstance<KeyStatus.Cooling>().minByOrNull { it.untilMs } ?: all.firstOrNull()
}

private fun fine(rows: List<KeyRow>) = health(rows).let { it == KeyStatus.Works || it == KeyStatus.Untested }

/** [autostart] has no way to be read from the app, so it is shown without a verdict. [fix] is what stops the calls from being recorded, null = nothing. */
class SettingsState(
    val perms: Perms,
    val fix: Fix?,
    val auto: Boolean,
    val bubble: String,
    /** null = no server saved. */
    val server: ServerView?,
    /** "Usar también las claves de mi servidor". */
    val serverKeys: Boolean = true,
    val gemini: List<KeyRow> = emptyList(),
    val cf: List<KeyRow> = emptyList(),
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
    /** Reads the clipboard and asks the person to confirm the configuration link it holds. */
    val paste: () -> Unit = {},
    /** Address and password as typed (blank password = keep the saved one); [done] gets the verdict, and the server is saved when it is [ServerResult.Ok]. */
    val testServer: (String, String, (ServerResult) -> Unit) -> Unit = { _, _, _ -> },
    val removeServer: () -> Unit = {},
    val setServerKeys: (Boolean) -> Unit = {},
    val addGemini: (String) -> Unit = {},
    val removeGemini: (Int) -> Unit = {},
    val addCf: (String, String) -> Unit = { _, _ -> },
    val removeCf: (Int) -> Unit = {},
    /** The argument: include the keys the person typed. */
    val shareConfig: (Boolean) -> Unit = {},
)

private enum class Tone { Ok, Warn, Bad, Neutral }

@Composable
fun SettingsScreen(s: SettingsState, a: SettingsActions) {
    var adding by remember { mutableStateOf<String?>(null) } // "gemini" | "cf"
    var removing by remember { mutableStateOf<(() -> Unit)?>(null) }
    var sharing by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    var disconnecting by remember { mutableStateOf(false) }
    var permsOpen by remember { mutableStateOf(s.perms.missing().isNotEmpty()) } // everything granted = one line
    var advanced by remember { mutableStateOf(false) }
    val ownKeys = s.gemini.count { !it.fromServer } + s.cf.count { !it.fromServer }
    if (adding == "gemini") KeyDialog(R.string.key_gemini_label, R.string.key_gemini_hint, listOf(R.string.key_gemini_label), { validGemini(it[0]) }, { adding = null }) { a.addGemini(it[0]) }
    if (adding == "cf") KeyDialog(R.string.tx_add_cf, R.string.key_cf_hint, listOf(R.string.key_cf_account, R.string.key_cf_token), { validCf(it[0], it[1]) }, { adding = null }, plainFirst = true) { a.addCf(it[0], it[1]) }
    removing?.let { go ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.tx_remove)) }, text = { Text(stringResource(R.string.tx_remove_body)) },
            confirmButton = { TextButton({ go(); removing = null }) { Text(stringResource(R.string.tx_remove)) } },
            dismissButton = { TextButton({ removing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (sharing) ShareDialog(s.server != null, ownKeys, { sharing = false }) { a.shareConfig(it); sharing = false }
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
        item { Summary(s) }
        item { TextButton(a.openSetup, Modifier.padding(horizontal = Spacing.md).heightIn(min = 48.dp)) { BtnIcon(Icons.Rounded.RocketLaunch); Text(stringResource(R.string.open_guide)) } }

        item { Section(Icons.Rounded.Security, R.string.setup) }
        item {
            val missing = s.perms.missing().size
            Expander(permsOpen, { permsOpen = !permsOpen }, Modifier.padding(horizontal = Spacing.gutter)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (missing == 0) Icons.Rounded.CheckCircle else Icons.Rounded.Warning, null, Modifier.size(24.dp), if (missing == 0) MaterialTheme.extended.success else MaterialTheme.extended.warning)
                    Text(
                        if (missing == 0) stringResource(R.string.perms_all) else pluralStringResource(R.plurals.perms_missing, missing, missing),
                        Modifier.padding(start = Spacing.md), style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        if (permsOpen) {
            for (p in Perm.entries) item(key = p) { Check(p.icon(), p.title(), s.perms.has(p), p.button()) { a.perm(p) } }
            item { Check(Icons.Rounded.RocketLaunch, R.string.s_autostart, null, R.string.open, a.autostart) }
            item {
                Text(
                    stringResource(R.string.restricted_help), Modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.sm),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(a.appSettings, Modifier.padding(horizontal = Spacing.md).heightIn(min = 48.dp)) { BtnIcon(Icons.Rounded.Settings); Text(stringResource(R.string.app_settings)) }
            }
        }

        item { Section(Icons.Rounded.Dns, R.string.server) }
        item {
            Column(Modifier.padding(horizontal = Spacing.gutter)) {
                if (s.server != null) ServerCard(s.server, false, { typing = true }, { disconnecting = true })
                else Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.surfaceVariant) {
                    Column(Modifier.padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Text(stringResource(R.string.server_off_title), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.server_off_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(a.paste, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { BtnIcon(Icons.Rounded.ContentPaste); Text(stringResource(R.string.paste_link)) }
                        OutlinedButton({ typing = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.type_server)) }
                    }
                }
            }
        }

        item { Section(Icons.AutoMirrored.Rounded.Notes, R.string.tx_title) }
        item { EngineRow(R.string.tx_gemini_title, s.gemini) }
        item { EngineRow(R.string.tx_cf_title, s.cf) }
        item {
            Expander(advanced, { advanced = !advanced }, Modifier.padding(horizontal = Spacing.gutter)) {
                Text(stringResource(R.string.advanced), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.advanced_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (advanced) {
            if (s.server != null) item {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Spacing.gutter), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.tx_server_keys), Modifier.weight(1f).padding(vertical = Spacing.sm), style = MaterialTheme.typography.bodyMedium)
                    Switch(s.serverKeys, a.setServerKeys)
                }
            }
            item { OwnKeys(R.string.tx_gemini_title, s.gemini, R.string.tx_add, { adding = "gemini" }) { i -> removing = { a.removeGemini(i) } } }
            item { OwnKeys(R.string.tx_cf_title, s.cf, R.string.tx_add_cf, { adding = "cf" }) { i -> removing = { a.removeCf(i) } } }
        }

        item { Section(Icons.Rounded.Key, R.string.cfg_title) }
        item {
            Column(Modifier.padding(horizontal = Spacing.gutter), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(R.string.cfg_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button({ sharing = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = s.server != null || ownKeys > 0) { BtnIcon(Icons.Rounded.Share); Text(stringResource(R.string.cfg_send)) }
                if (s.server == null && ownKeys == 0) Text(stringResource(R.string.cfg_nothing), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(a.paste, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { BtnIcon(Icons.Rounded.ContentPaste); Text(stringResource(R.string.paste_link)) }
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

        item { Section(Icons.Rounded.Info, R.string.diag_title) }
        item {
            Column(Modifier.padding(horizontal = Spacing.gutter)) {
                if (s.pending.isEmpty()) Text(stringResource(R.string.diag_none), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (line in s.pending.take(20)) Text(line.replace(".", ".​"), Modifier.padding(bottom = Spacing.xs), style = MaterialTheme.typography.bodySmall) // a zero-width break lets a long name wrap
                if (s.pending.size > 20) Text(stringResource(R.string.diag_more, s.pending.size - 20), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Calls, server, transcription: one line each, the way the person would say it. */
@Composable
private fun Summary(s: SettingsState) {
    val keys = s.gemini.size + s.cf.size
    val server = s.server
    Surface(Modifier.fillMaxWidth().padding(horizontal = Spacing.gutter, vertical = Spacing.sm), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            SummaryRow(if (s.fix == null) Tone.Ok else Tone.Bad, stringResource(R.string.sum_calls), stringResource(if (s.fix == null) R.string.sum_calls_ok else fixRes(s.fix)))
            SummaryRow(
                when { server == null -> Tone.Neutral; server.checking -> Tone.Neutral; server.verdict == ServerResult.Ok -> Tone.Ok; server.verdict.waiting -> Tone.Warn; else -> Tone.Bad },
                stringResource(R.string.server),
                when {
                    server == null -> stringResource(R.string.sum_server_local)
                    server.checking -> stringResource(R.string.v_checking)
                    server.verdict != ServerResult.Ok -> stringResource(server.verdict.titleRes())
                    server.lastCopy != null -> stringResource(R.string.sum_server_ok_copy, agoText(server.lastCopy))
                    else -> stringResource(R.string.sum_server_ok)
                },
            )
            SummaryRow(
                if (keys > 0 && (fine(s.gemini) || fine(s.cf))) Tone.Ok else Tone.Warn,
                stringResource(R.string.tx_title), if (keys == 0) stringResource(R.string.tx_line_none) else enginesText(Engines(s.gemini.size, s.cf.size)),
            )
        }
    }
}

@Composable
private fun SummaryRow(tone: Tone, label: String, value: String) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
        Icon(
            when (tone) { Tone.Ok -> Icons.Rounded.CheckCircle; Tone.Neutral -> Icons.Rounded.Info; else -> Icons.Rounded.Warning }, null, Modifier.size(24.dp),
            when (tone) { Tone.Ok -> MaterialTheme.extended.success; Tone.Warn -> MaterialTheme.extended.warning; Tone.Bad -> cs.error; Tone.Neutral -> cs.onSurfaceVariant },
        )
        Column(Modifier.padding(start = Spacing.md)) {
            Text(label, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
            Text(value, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
    }
}

/** "Gemini (principal): 4 claves del servidor", fine or not; opens to one line per key with its status. */
@Composable
private fun EngineRow(title: Int, rows: List<KeyRow>) {
    var open by remember { mutableStateOf(false) }
    val h = health(rows)
    val fine = fine(rows)
    Expander(open, { open = !open }, Modifier.padding(horizontal = Spacing.gutter)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (fine) Icons.Rounded.CheckCircle else Icons.Rounded.Warning, null, Modifier.size(18.dp), if (fine) MaterialTheme.extended.success else MaterialTheme.extended.warning)
            Text(countText(rows), Modifier.padding(start = Spacing.sm), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (h != null && !fine) statusText(h).let { (text, tint) -> Text(text, style = MaterialTheme.typography.bodySmall, color = tint) }
    }
    if (open) Column(Modifier.padding(start = Spacing.gutter, end = Spacing.gutter, bottom = Spacing.sm)) {
        for (r in rows) {
            val (text, tint) = statusText(r.status)
            Text(r.label, style = MaterialTheme.typography.bodyMedium)
            Text(text + " · " + stringResource(if (r.fromServer) R.string.tx_from_server else R.string.tx_from_you), Modifier.padding(bottom = Spacing.sm), style = MaterialTheme.typography.bodySmall, color = tint)
        }
    }
}

@Composable
private fun countText(rows: List<KeyRow>): String {
    val server = rows.count { it.fromServer }
    val own = rows.size - server
    val parts = listOfNotNull(
        server.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.keys_server, it, it) },
        own.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.keys_own, it, it) },
    )
    return if (parts.isEmpty()) stringResource(R.string.tx_none) else parts.joinToString(" + ")
}

/** The keys the person typed, with the button that adds one: the server's keys are not edited here. */
@Composable
private fun OwnKeys(title: Int, rows: List<KeyRow>, add: Int, onAdd: () -> Unit, onRemove: (Int) -> Unit) {
    Column(Modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.sm)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
        val own = rows.filter { !it.fromServer } // manual rows come first: a row's place here is its place in the manual list
        if (own.isEmpty()) Text(stringResource(R.string.tx_none_own), Modifier.padding(top = Spacing.xs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        own.forEachIndexed { i, r ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.label, style = MaterialTheme.typography.bodyMedium)
                    val (text, tint) = statusText(r.status)
                    Text(text, style = MaterialTheme.typography.bodySmall, color = tint)
                }
                TextButton({ onRemove(i) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.tx_remove)) }
            }
        }
        OutlinedButton(onAdd, Modifier.padding(top = Spacing.sm).heightIn(min = 48.dp)) { Text(stringResource(add)) }
    }
}

@Composable
private fun statusText(st: KeyStatus): Pair<String, Color> = when (st) {
    KeyStatus.Works -> stringResource(R.string.key_works) to MaterialTheme.extended.success
    is KeyStatus.Cooling -> stringResource(R.string.key_cooling, DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(st.untilMs).atZone(ZoneId.systemDefault()))) to MaterialTheme.extended.warning
    KeyStatus.Refused -> stringResource(R.string.key_refused) to MaterialTheme.colorScheme.error
    KeyStatus.Untested -> stringResource(R.string.key_untested) to MaterialTheme.colorScheme.onSurfaceVariant
}

/** [labels] are the fields in order; the first is shown in clear when [plainFirst] (a Cloudflare account id), every other one is hidden like a password. [ok] gates Guardar; the hint says what a valid value looks like. */
@Composable
private fun KeyDialog(title: Int, hint: Int, labels: List<Int>, ok: (List<String>) -> Boolean, close: () -> Unit, plainFirst: Boolean = false, save: (List<String>) -> Unit) {
    var values by remember { mutableStateOf(labels.map { "" }) }
    val trimmed = values.map { it.trim() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                labels.forEachIndexed { i, label ->
                    OutlinedTextField(values[i], { v -> values = values.toMutableList().also { it[i] = v } }, Modifier.fillMaxWidth(), singleLine = true,
                        visualTransformation = if (i == 0 && plainFirst) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = if (i == 0 && plainFirst) ID_KEYBOARD else SECRET_KEYBOARD,
                        label = { Text(stringResource(label)) })
                }
                Text(stringResource(hint), style = MaterialTheme.typography.bodySmall, color = if (trimmed.any { it.isNotEmpty() } && !ok(trimmed)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton({ save(trimmed); close() }, enabled = ok(trimmed)) { Text(stringResource(R.string.key_save)) } },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * "Compartir configuración": says what the other phone gets and that the link holds the password, before it is made. The checkbox exists only when
 * there are typed keys to add ([ownKeys]); a server's own keys are never in the link (the server gives them to whoever connects).
 */
@Composable
private fun ShareDialog(hasServer: Boolean, ownKeys: Int, close: () -> Unit, share: (Boolean) -> Unit) {
    var keys by remember { mutableStateOf(ownKeys > 0) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.cfg_share)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(if (hasServer) R.string.cfg_gets else R.string.cfg_gets_keys), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(stringResource(if (hasServer) R.string.cfg_warning else R.string.cfg_warning_keys), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                if (ownKeys > 0) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(keys, role = Role.Checkbox) { keys = it }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(keys, null)
                    Text(stringResource(R.string.cfg_share_keys, ownKeys), Modifier.padding(start = Spacing.md), style = MaterialTheme.typography.bodyMedium)
                } else if (hasServer) Text(stringResource(R.string.cfg_keys_by_server), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton({ share(keys) }, enabled = hasServer || keys) { Text(stringResource(R.string.cfg_share_go)) } },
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
