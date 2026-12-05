package app.grabador.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.grabador.R
import app.grabador.sameOrigin

// The server, seen by a person who never typed an address: one verdict, one card, one dialog, used by the setup guide and by Settings.

internal fun ServerResult.titleRes() = when (this) {
    ServerResult.Ok -> R.string.v_ok
    ServerResult.Denied -> R.string.v_denied
    ServerResult.Offline -> R.string.v_offline
    ServerResult.Unreachable -> R.string.v_unreachable
    ServerResult.NotReceiver -> R.string.v_not_server
    ServerResult.Invalid -> R.string.v_invalid
}

private fun ServerResult.why() = when (this) {
    ServerResult.Ok -> R.string.v_ok_why
    ServerResult.Denied -> R.string.v_denied_why
    ServerResult.Offline -> R.string.v_offline_why
    ServerResult.Unreachable -> R.string.v_unreachable_why
    ServerResult.NotReceiver -> R.string.v_not_server_why
    ServerResult.Invalid -> R.string.v_invalid_why
}

/** Offline only waits; every other failure needs the person. */
internal val ServerResult.waiting get() = this == ServerResult.Offline

/** The verdict as an icon and two lines: [big] for the setup guide, small inside Settings. A change is announced to TalkBack. */
@Composable
fun Verdict(result: ServerResult, checking: Boolean, big: Boolean, modifier: Modifier = Modifier) {
    val ok = result == ServerResult.Ok
    val size = if (big) 48.dp else 28.dp
    Row(modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.Top) {
        if (checking) CircularProgressIndicator(Modifier.size(size).padding(4.dp), strokeWidth = 3.dp)
        else Icon(
            if (ok) Icons.Rounded.CheckCircle else if (result.waiting) Icons.Rounded.Warning else Icons.Rounded.Cancel, null, Modifier.size(size),
            if (ok) MaterialTheme.extended.success else if (result.waiting) MaterialTheme.extended.warning else MaterialTheme.colorScheme.error,
        )
        Column(Modifier.padding(start = Spacing.md)) {
            Text(stringResource(if (checking) R.string.v_checking else result.titleRes()), style = if (big) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            if (!checking) Text(stringResource(result.why()), Modifier.padding(top = Spacing.xs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The address with a break allowed after each dot, so a long name wraps instead of running off the card. */
internal fun wrapHost(origin: String) = java.net.URI(origin).rawAuthority.replace(".", ".​")

/** The saved server: verdict, address, the latest copy, and the two things a person can do with it. */
@Composable
fun ServerCard(v: ServerView, big: Boolean, change: () -> Unit, disconnect: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxWidth(), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Verdict(v.verdict, v.checking, big)
            Text(wrapHost(v.origin), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            if (v.verdict == ServerResult.Ok && !v.checking) Text(
                v.lastCopy?.let { agoText(it) }?.let { stringResource(R.string.last_copy, it) } ?: stringResource(R.string.last_copy_none),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(change, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.server_change)) }
                TextButton(disconnect, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.server_disconnect), color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

/** "hace 5 min" for an epoch ms in the past. */
@Composable
fun agoText(at: Long, now: Long = System.currentTimeMillis()): String {
    val (unit, n) = ago(maxOf(0, now - at))
    return when (unit) {
        Ago.Now -> stringResource(R.string.ago_now)
        Ago.Min -> stringResource(R.string.ago_min, n)
        Ago.Hour -> stringResource(R.string.ago_hour, n)
        Ago.Day -> pluralStringResource(R.plurals.ago_days, n, n)
    }
}

/**
 * The only place raw fields exist: address and password, opened by "Cambiar" or "Escribir dirección y contraseña". [origin] is the saved server, whose
 * password is reused (blank field) only while the address keeps its origin. [test] saves the server when it connects; the dialog then closes.
 */
@Composable
fun ServerDialog(origin: String?, test: (String, String, (ServerResult) -> Unit) -> Unit, close: () -> Unit) {
    var address by remember { mutableStateOf(origin.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<ServerResult?>(null) }
    var testing by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.server_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(R.string.server_dialog_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.server_address)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = SECRET_KEYBOARD,
                    label = { Text(stringResource(R.string.server_password)) }, placeholder = if (origin != null) ({ Text(stringResource(R.string.server_password_kept)) }) else null)
                result?.takeIf { it != ServerResult.Ok }?.let { Verdict(it, false, false, Modifier.padding(top = Spacing.xs)) }
                if (testing) Verdict(ServerResult.Ok, true, false, Modifier.padding(top = Spacing.xs))
            }
        },
        confirmButton = {
            TextButton(
                { testing = true; result = null; test(address, password) { r -> testing = false; result = r; if (r == ServerResult.Ok) close() } },
                enabled = !testing && address.isNotBlank() && (password.isNotBlank() || sameOrigin(address, origin)), // the saved password goes only to the saved server
            ) { Text(stringResource(R.string.server_connect)) }
        },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun DisconnectDialog(close: () -> Unit, go: () -> Unit) = AlertDialog(
    onDismissRequest = close,
    title = { Text(stringResource(R.string.disconnect_title)) }, text = { Text(stringResource(R.string.disconnect_body)) },
    confirmButton = { TextButton({ go(); close() }) { Text(stringResource(R.string.server_disconnect)) } },
    dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
)

/** A row that opens and closes what is under it; [open] is read by TalkBack as the row's state. */
@Composable
fun Expander(open: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val state = stringResource(if (open) R.string.state_open else R.string.state_closed)
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onToggle).semantics { stateDescription = state },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) { content() }
        Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.padding(start = Spacing.sm).size(24.dp), MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
