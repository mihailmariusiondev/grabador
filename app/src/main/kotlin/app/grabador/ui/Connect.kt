package app.grabador.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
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

/** The verdict as an icon and two lines. A change is announced to TalkBack. */
@Composable
fun Verdict(result: ServerResult, checking: Boolean, modifier: Modifier = Modifier) {
    val ok = result == ServerResult.Ok
    val size = 28.dp
    Row(modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.Top) {
        if (checking) CircularProgressIndicator(Modifier.size(size).padding(4.dp), strokeWidth = 3.dp)
        else Icon(
            if (ok) Icons.Rounded.CheckCircle else if (result.waiting) Icons.Rounded.Warning else Icons.Rounded.Cancel, null, Modifier.size(size),
            if (ok) MaterialTheme.extended.success else if (result.waiting) MaterialTheme.extended.warning else MaterialTheme.colorScheme.error,
        )
        Column(Modifier.padding(start = Spacing.md)) {
            Text(stringResource(if (checking) R.string.v_checking else result.titleRes()), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            if (!checking) Text(stringResource(result.why()), Modifier.padding(top = Spacing.xs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The address with a break allowed after each dot, so a long name wraps instead of running off the card. */
internal fun wrapHost(origin: String) = java.net.URI(origin).rawAuthority.replace(".", ".​")

/** The saved server on one card: "Conectado a <host>" (and the latest copy) or the plain reason it is not, with the one button that opens the address and password. */
@Composable
fun ServerRow(v: ServerView, change: () -> Unit, modifier: Modifier = Modifier, sync: SyncNow? = null) {
    val ok = v.verdict == ServerResult.Ok && !v.checking
    Surface(modifier.fillMaxWidth(), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            if (ok) Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Rounded.CheckCircle, null, Modifier.size(28.dp), MaterialTheme.extended.success)
                Column(Modifier.padding(start = Spacing.md)) {
                    Text(stringResource(R.string.connected_to, wrapHost(v.origin)), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        v.lastCopy?.let { agoText(it) }?.let { stringResource(R.string.last_copy, it) } ?: stringResource(R.string.last_copy_none),
                        Modifier.padding(top = Spacing.xs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Verdict(v.verdict, v.checking)
                Text(wrapHost(v.origin), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
            // what the backup worker is doing: copying now, or which try it is on and when the next runs
            sync?.let { n ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (n.running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(
                        if (n.running) stringResource(R.string.sync_running) else stringResource(R.string.sync_retry, n.attempt, n.next?.let { app.grabador.hhmm(it) } ?: "—"),
                        Modifier.padding(start = if (n.running) Spacing.sm else 0.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            OutlinedButton(change, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.server_change)) }
        }
    }
}

/** «libre», «en pausa hasta las 11:48» or, for a pause of more than 30 min (the day's limit, a refused key), «sin cuota hasta las 09:05». */
@Composable
fun modelStateText(until: Long?, now: Long = System.currentTimeMillis()): String = when {
    until == null || until <= now -> stringResource(R.string.model_free)
    until - now > 30 * 60_000 -> stringResource(R.string.model_quota, app.grabador.hhmm(until))
    else -> stringResource(R.string.model_paused, app.grabador.hhmm(until))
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
    var address by rememberSaveable { mutableStateOf(origin.orEmpty()) } // survives a rotation
    var password by remember { mutableStateOf("") } // on purpose not saveable: a secret never goes into the saved state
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
                result?.takeIf { it != ServerResult.Ok }?.let { Verdict(it, false, Modifier.padding(top = Spacing.xs)) }
                if (testing) Verdict(ServerResult.Ok, true, Modifier.padding(top = Spacing.xs))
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
