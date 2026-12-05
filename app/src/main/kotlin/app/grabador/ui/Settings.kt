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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import app.grabador.AUDIO_READ
import app.grabador.KeyStatus
import app.grabador.R
import app.grabador.BackupConfig
import app.grabador.SharedConfig
import app.grabador.changes
import app.grabador.conflicts
import app.grabador.forCurrent
import app.grabador.mask
import app.grabador.sameOrigin
import app.grabador.validCf
import app.grabador.validGemini

/** Passwords and keys: the password keyboard (no suggestions, no learning) and no autocorrect, so a secret never reaches the keyboard's dictionary. */
internal val SECRET_KEYBOARD = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)
/** The account id is not secret but is not a word either. */
internal val ID_KEYBOARD = KeyboardOptions(autoCorrectEnabled = false)

/** One transcription key on screen: [label] is masked, never the key. [fromServer] rows cannot be removed here. Manual rows come first, so a manual row's index is its index in the manual list. */
class KeyRow(val label: String, val status: KeyStatus, val fromServer: Boolean)

/** What "Probar conexión" found. */
enum class ServerResult { Ok, Offline, Denied, NotReceiver, Invalid }

/** [autostart] has no way to be read from the app, so it is shown without a verdict. */
class SettingsState(
    val accessibility: Boolean,
    val mic: Boolean,
    val phone: Boolean,
    val callLog: Boolean,
    val storage: Boolean,
    val notifications: Boolean,
    val battery: Boolean,
    val auto: Boolean,
    val bubble: String,
    /** HTTPS origin of the configured receiver, null when there is none. */
    val server: String?,
    /** "Usar las claves del servidor". */
    val serverKeys: Boolean = true,
    val gemini: List<KeyRow> = emptyList(),
    val cf: List<KeyRow> = emptyList(),
    /** [pendingLines]: the copies the server has not confirmed. */
    val pending: List<String> = emptyList(),
)

class SettingsActions(
    val back: () -> Unit = {},
    val accessibility: () -> Unit = {},
    val grant: (String) -> Unit = {},
    val autostart: () -> Unit = {},
    val appSettings: () -> Unit = {},
    val battery: () -> Unit = {},
    val setAuto: (Boolean) -> Unit = {},
    val setBubble: (String) -> Unit = {},
    /** Address and password as typed (blank password = keep the saved one); [done] gets the verdict, and the server is saved when it is [ServerResult.Ok]. */
    val testServer: (String, String, (ServerResult) -> Unit) -> Unit = { _, _, _ -> },
    val removeServer: () -> Unit = {},
    val setServerKeys: (Boolean) -> Unit = {},
    val addGemini: (String) -> Unit = {},
    val removeGemini: (Int) -> Unit = {},
    val addCf: (String, String) -> Unit = { _, _ -> },
    val removeCf: (Int) -> Unit = {},
    /** The argument: include the manual keys. */
    val shareConfig: (Boolean) -> Unit = {},
)

@Composable
fun SettingsScreen(s: SettingsState, a: SettingsActions) {
    var adding by remember { mutableStateOf<String?>(null) } // "gemini" | "cf"
    var removing by remember { mutableStateOf<(() -> Unit)?>(null) }
    var sharing by remember { mutableStateOf(false) }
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
    if (sharing) ShareDialog(s.gemini.any { !it.fromServer } || s.cf.any { !it.fromServer }, s.server != null, { sharing = false }) { a.shareConfig(it); sharing = false }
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
        item { Section(Icons.Rounded.Security, R.string.setup) }
        item { Check(Icons.Rounded.Accessibility, R.string.s_accessibility, s.accessibility, R.string.open, a.accessibility) }
        item { Check(Icons.Rounded.Mic, R.string.s_mic, s.mic, R.string.grant) { a.grant(android.Manifest.permission.RECORD_AUDIO) } }
        item { Check(Icons.Rounded.PhoneAndroid, R.string.s_phone, s.phone, R.string.grant) { a.grant(android.Manifest.permission.READ_PHONE_STATE) } }
        item { Check(Icons.Rounded.History, R.string.s_calllog, s.callLog, R.string.grant) { a.grant(android.Manifest.permission.READ_CALL_LOG) } }
        item { Check(Icons.Rounded.FolderOpen, R.string.s_storage, s.storage, R.string.grant) { a.grant(AUDIO_READ) } }
        item { Check(Icons.Rounded.Notifications, R.string.s_notif, s.notifications, R.string.grant) { a.grant(android.Manifest.permission.POST_NOTIFICATIONS) } }
        item { Check(Icons.Rounded.RocketLaunch, R.string.s_autostart, null, R.string.open, a.autostart) }
        item { Check(Icons.Rounded.BatteryChargingFull, R.string.s_battery, s.battery, R.string.open, a.battery) }
        item {
            Text(
                stringResource(R.string.restricted_help), Modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.sm),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(a.appSettings, Modifier.padding(horizontal = Spacing.md).heightIn(min = 48.dp)) { BtnIcon(Icons.Rounded.Settings); Text(stringResource(R.string.app_settings)) }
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

        item { Section(Icons.Rounded.Dns, R.string.server) }
        item { ServerBlock(s.server, a) }

        item { Section(Icons.AutoMirrored.Rounded.Notes, R.string.tx_title) }
        if (s.server != null) item {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Spacing.gutter), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.tx_server_keys), Modifier.weight(1f).padding(vertical = Spacing.sm), style = MaterialTheme.typography.bodyMedium)
                Switch(s.serverKeys, a.setServerKeys)
            }
        }
        item { KeyGroup(R.string.tx_gemini_title, s.gemini, R.string.tx_add, { adding = "gemini" }) { i -> removing = { a.removeGemini(i) } } }
        item { KeyGroup(R.string.tx_cf_title, s.cf, R.string.tx_add_cf, { adding = "cf" }) { i -> removing = { a.removeCf(i) } } }

        item { Section(Icons.Rounded.Key, R.string.cfg_title) }
        item {
            Column(Modifier.padding(horizontal = Spacing.gutter)) {
                Text(stringResource(R.string.cfg_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button({ sharing = true }, Modifier.padding(top = Spacing.md).heightIn(min = 48.dp)) { BtnIcon(Icons.Rounded.Share); Text(stringResource(R.string.cfg_share)) }
            }
        }

        item { Section(Icons.Rounded.Info, R.string.diag_title) }
        item {
            Column(Modifier.padding(horizontal = Spacing.gutter)) {
                if (s.pending.isEmpty()) Text(stringResource(R.string.diag_none), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (line in s.pending.take(20)) Text(line.replace(".", ".\u200B"), Modifier.padding(bottom = Spacing.xs), style = MaterialTheme.typography.bodySmall) // a zero-width break lets a long name wrap
                if (s.pending.size > 20) Text(stringResource(R.string.diag_more, s.pending.size - 20), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ServerBlock(server: String?, a: SettingsActions) {
    var address by remember(server) { mutableStateOf(server.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<ServerResult?>(null) }
    var testing by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = Spacing.gutter), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(if (server != null) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff, null, Modifier.size(24.dp), if (server != null) MaterialTheme.extended.success else MaterialTheme.extended.warning)
            Text(
                if (server != null) stringResource(R.string.server_on, java.net.URI(server).host.replace(".", ".\u200B")) else stringResource(R.string.server_off),
                Modifier.padding(start = Spacing.lg), style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(stringResource(R.string.server_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.server_address)) })
        OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = SECRET_KEYBOARD,
            label = { Text(stringResource(R.string.server_password)) }, placeholder = if (server != null) ({ Text(stringResource(R.string.server_password_kept)) }) else null)
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
            Button(
                { testing = true; result = null; a.testServer(address, password) { r -> testing = false; result = r; if (r == ServerResult.Ok) password = "" } },
                Modifier.heightIn(min = 48.dp), enabled = !testing && address.isNotBlank() && (password.isNotBlank() || sameOrigin(address, server)), // the saved password goes only to the saved server
            ) { Text(stringResource(if (testing) R.string.server_testing else R.string.server_test)) }
            if (server != null) TextButton({ result = null; a.removeServer() }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.server_remove)) }
        }
        result?.let {
            Text(
                stringResource(when (it) {
                    ServerResult.Ok -> R.string.server_res_ok
                    ServerResult.Offline -> R.string.server_res_offline
                    ServerResult.Denied -> R.string.server_res_denied
                    ServerResult.NotReceiver -> R.string.server_res_not_receiver
                    ServerResult.Invalid -> R.string.server_res_invalid
                }),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** One engine's keys with their live status and the button that adds one. */
@Composable
private fun KeyGroup(title: Int, rows: List<KeyRow>, add: Int, onAdd: () -> Unit, onRemove: (Int) -> Unit) {
    Column(Modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.sm)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
        if (rows.isEmpty()) Text(stringResource(R.string.tx_none), Modifier.padding(top = Spacing.xs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        rows.forEachIndexed { i, r ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.label, style = MaterialTheme.typography.bodyMedium)
                    val (text, tint) = statusText(r.status)
                    Text(text + if (r.fromServer) " · " + stringResource(R.string.tx_from_server) else "", style = MaterialTheme.typography.bodySmall, color = tint)
                }
                if (!r.fromServer) TextButton({ onRemove(i) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.tx_remove)) }
            }
        }
        Button(onAdd, Modifier.padding(top = Spacing.sm).heightIn(min = 48.dp)) { Text(stringResource(add)) }
    }
}

@Composable
private fun statusText(st: KeyStatus): Pair<String, androidx.compose.ui.graphics.Color> = when (st) {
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

/** "Compartir configuración": says the link holds passwords before it is made. */
@Composable
private fun ShareDialog(hasKeys: Boolean, hasServer: Boolean, close: () -> Unit, share: (Boolean) -> Unit) {
    var keys by remember { mutableStateOf(hasKeys) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.cfg_share)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(R.string.cfg_warning), color = MaterialTheme.colorScheme.error)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.cfg_share_keys), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(keys, { keys = it }, enabled = hasKeys)
                }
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
