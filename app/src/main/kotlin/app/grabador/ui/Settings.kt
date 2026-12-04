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
import androidx.compose.material.icons.rounded.GraphicEq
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.PasswordVisualTransformation
import app.grabador.AUDIO_READ
import app.grabador.BackupConfig
import app.grabador.backupConfig
import app.grabador.R

/** The audio-source probe on the settings screen: [lines] are the last run's results (empty before the first one). */
class ProbeUi(val running: Boolean = false, val lines: List<String> = emptyList())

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
    /** HTTPS origin of the configured receiver, null when backup is disabled. */
    val server: String?,
    val probe: ProbeUi = ProbeUi(),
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
    val configureBackup: (BackupConfig?) -> Unit = {},
    val probe: () -> Unit = {},
    val shareProbe: () -> Unit = {},
)

@Composable
fun SettingsScreen(s: SettingsState, a: SettingsActions) {
    var editingBackup by remember { mutableStateOf(false) }
    if (editingBackup) BackupDialog(s.server, { editingBackup = false }) {
        a.configureBackup(it)
        editingBackup = false
    }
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
        item {
            Column(Modifier.padding(horizontal = Spacing.gutter)) {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(if (s.server != null) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff, null, Modifier.size(24.dp), if (s.server != null) MaterialTheme.extended.success else MaterialTheme.extended.warning)
                    Text(
                        if (s.server != null) stringResource(R.string.server_on, java.net.URI(s.server).host.replace(".", ".\u200B")) else stringResource(R.string.server_off),
                        Modifier.padding(start = Spacing.lg), style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Button({ editingBackup = true }, Modifier.padding(top = Spacing.md).heightIn(min = 48.dp)) { Text(stringResource(R.string.backup_edit)) }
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

        item { Section(Icons.Rounded.GraphicEq, R.string.probe_title) }
        item {
            Column(Modifier.padding(horizontal = Spacing.gutter)) {
                Text(stringResource(R.string.probe_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(a.probe, Modifier.padding(top = Spacing.md).heightIn(min = 48.dp), enabled = !s.probe.running) {
                    BtnIcon(Icons.Rounded.GraphicEq)
                    Text(stringResource(if (s.probe.running) R.string.probe_running else R.string.probe_btn))
                }
                for (line in s.probe.lines) Text(line, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                if (s.probe.lines.isNotEmpty() && !s.probe.running) {
                    Button(a.shareProbe, Modifier.padding(top = Spacing.md).heightIn(min = 48.dp)) { BtnIcon(Icons.Rounded.Share); Text(stringResource(R.string.probe_share)) }
                }
            }
        }
    }
}

@Composable
private fun BackupDialog(current: String?, close: () -> Unit, save: (BackupConfig?) -> Unit) {
    var address by remember(current) { mutableStateOf(current.orEmpty()) }
    var token by remember { mutableStateOf("") }
    val config = backupConfig(address, token)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.backup_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(R.string.backup_help))
                OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.backup_address)) })
                OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text(stringResource(R.string.backup_token)) })
                if (current != null) TextButton({ save(null) }) { Text(stringResource(R.string.backup_disable)) }
            }
        },
        confirmButton = {
            TextButton({ config?.let(save) }, enabled = config != null) { Text(stringResource(R.string.backup_save)) }
        },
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
