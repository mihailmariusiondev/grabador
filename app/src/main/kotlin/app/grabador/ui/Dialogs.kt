package app.grabador.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.VisualTransformation
import app.grabador.*
import app.grabador.R

/** Passwords and keys: the password keyboard (no suggestions, no learning) and no autocorrect, so a secret never reaches the keyboard's dictionary. */
internal val SECRET_KEYBOARD = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: Int, keyboard: KeyboardOptions = KeyboardOptions.Default, hint: Int? = null) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(label)) }, keyboardOptions = keyboard, placeholder = hint?.let { { Text(stringResource(it)) } },
    visualTransformation = if (keyboard == SECRET_KEYBOARD) PasswordVisualTransformation() else VisualTransformation.None,
)

@Composable
private fun Choice(text: String, press: Modifier, mark: @Composable () -> Unit) = Row(Modifier.fillMaxWidth().heightIn(min = Size.touch).then(press), Arrangement.spacedBy(Space.m), Alignment.CenterVertically) {
    mark()
    Text(text, color = colors.onSurface, style = Type.body)
}

/** One field, a Gemini key (`AIza…` or `AQ.…`); the hint says where to get one. */
@Composable
fun KeyDialog(close: () -> Unit, save: (String) -> Unit) {
    var value by remember { mutableStateOf("") } // on purpose not saveable: a secret never goes into the saved state
    val text = value.trim()
    val ok = classifyKey(text) != null
    Ask(stringResource(R.string.key_add_title), stringResource(R.string.save), close, ok, go = { save(text); close() }) {
        Field(value, { value = it }, R.string.key_label, SECRET_KEYBOARD)
        Text(stringResource(R.string.key_hint), color = if (text.isNotEmpty() && !ok) signals.alert else colors.onSurfaceVariant)
    }
}

/** «Tu nombre»: one field, empty to stop telling. */
@Composable
fun NameDialog(current: String, close: () -> Unit, save: (String) -> Unit) {
    var value by rememberSaveable { mutableStateOf(current) }
    Ask(stringResource(R.string.own_name_row), stringResource(R.string.save), close, go = { save(value); close() }) {
        Field(value, { value = it.take(40) }, R.string.own_name_field)
        Text(stringResource(R.string.own_name_help))
    }
}

@Composable
fun BubbleDialog(current: String, close: () -> Unit, save: (String) -> Unit) = Ask(stringResource(R.string.o_bubble), stringResource(R.string.cancel), close, no = false, go = close) {
    Text(stringResource(R.string.bubble_help))
    for (b in BUBBLES) Choice(stringResource(bubbleRes(b)), Modifier.selectable(b == current, role = Role.RadioButton) { save(b); close() }) { RadioButton(b == current, null) }
}

@Composable
fun ModeDialog(current: String, close: () -> Unit, save: (String) -> Unit) = Ask(stringResource(R.string.mode_row), stringResource(R.string.cancel), close, no = false, go = close) {
    for (m in MODES) Choice(stringResource(modeRes(m)), Modifier.selectable(m == current, role = Role.RadioButton) { save(m); close() }) { RadioButton(m == current, null) }
}

/** The languages of the person's calls: tick one to five; the names come from the phone. */
@Composable
fun LanguagesDialog(selected: List<String>, close: () -> Unit, save: (List<String>) -> Unit) {
    var picked by rememberSaveable { mutableStateOf(selected) }
    val all = remember(selected) { (LANGUAGE_CHOICES + selected).distinct().sortedWith(compareBy({ it !in selected }, { languageName(it) })) } // the ones already chosen first, then by name; the order does not move while ticking
    val full = picked.size >= MAX_LANGUAGES
    Ask(stringResource(R.string.lang_row), stringResource(R.string.save), close, picked.isNotEmpty(), go = { save(picked); close() }) {
        Text(stringResource(R.string.lang_help, MAX_LANGUAGES))
        for (code in all) (code in picked).let { on ->
            Choice(languageName(code), Modifier.toggleable(on, enabled = on || !full, role = Role.Checkbox) { uiLog("language $code=$it"); picked = if (it) picked + code else picked - code }) { Checkbox(on, null, enabled = on || !full) }
        }
    }
}

internal val ServerResult.res get() = when (this) {
    ServerResult.Ok -> R.string.v_ok
    ServerResult.Denied -> R.string.v_denied
    ServerResult.Offline -> R.string.v_offline
    ServerResult.Unreachable -> R.string.v_unreachable
    ServerResult.NotReceiver -> R.string.v_not_server
    ServerResult.Invalid -> R.string.v_invalid
}

/** Offline only waits; every other failure needs the person. */
internal val ServerResult.needsPerson get() = this != ServerResult.Ok && this != ServerResult.Offline

/**
 * The only place raw fields exist: address and password. [origin] is the saved server, whose password is reused (blank field) only while the address keeps its origin.
 * [test] saves the server when it connects; the dialog then closes.
 */
@Composable
fun ServerDialog(origin: String?, test: (String, String, (ServerResult) -> Unit) -> Unit, close: () -> Unit) {
    var address by rememberSaveable { mutableStateOf(origin.orEmpty()) }
    var password by remember { mutableStateOf("") } // on purpose not saveable
    var result by remember { mutableStateOf<ServerResult?>(null) }
    var testing by remember { mutableStateOf(false) }
    Ask(
        stringResource(R.string.server_dialog_title), stringResource(R.string.server_connect), close,
        !testing && address.isNotBlank() && (password.isNotBlank() || sameOrigin(address, origin)), // the saved password goes only to the saved server
        go = { testing = true; result = null; test(address, password) { r -> testing = false; result = r; if (r == ServerResult.Ok) close() } },
    ) {
        Text(stringResource(R.string.server_dialog_help))
        Field(address, { address = it }, R.string.server_address, KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
        Field(password, { password = it }, R.string.server_password, SECRET_KEYBOARD, if (origin != null) R.string.server_password_kept else null)
        val answer = if (testing) R.string.v_checking else result?.takeIf { it != ServerResult.Ok }?.res
        if (answer != null) Text(stringResource(answer), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, if (testing) colors.onSurfaceVariant else signals.alert, style = Type.smallStrong)
    }
}

/**
 * «Compartir configuración»: says what the other phone gets and that the link holds a secret, before it is made. The link carries the typed keys and, with a [server], its address and password.
 */
@Composable
fun ShareConfigDialog(server: Boolean, close: () -> Unit, share: () -> Unit) {
    var sure by rememberSaveable { mutableStateOf(!server) } // with a server the link is the person's own password: each phone should get its own from the server's owner, so sharing needs a tick
    Ask(stringResource(R.string.cfg_share), stringResource(R.string.share), close, sure, go = { close(); share() }) {
        Text(stringResource(if (server) R.string.cfg_gets_server else R.string.cfg_gets_keys))
        Text(stringResource(if (server) R.string.cfg_warning_server else R.string.cfg_warning_keys), color = signals.alert)
        if (server) {
            Text(stringResource(R.string.cfg_own_link))
            Choice(stringResource(R.string.cfg_own_confirm), Modifier.toggleable(sure, role = Role.Checkbox) { uiLog("share confirmed=$it"); sure = it }) { Checkbox(sure, null) }
        }
    }
}

/**
 * An opened configuration link: what it will set, never the secrets. A server of another origin than the configured one is refused (the recordings would go to
 * it): [current] is the saved server, [recordings] how many the phone holds, which a new server would receive.
 */
@Composable
fun ImportDialog(link: SharedConfig, current: BackupConfig?, recordings: Int, close: () -> Unit, save: () -> Unit) {
    val c = link.forCurrent(current)
    Ask(stringResource(R.string.cfg_import_title), stringResource(R.string.save), close, c.changes(current), go = { save(); close() }) {
        link.server?.let { Text(stringResource(R.string.cfg_import_server, it.url), color = colors.onSurface, style = Type.strong) } // the whole origin, port included: it is what the person must recognise
        if (link.conflicts(current)) Text(stringResource(R.string.cfg_import_refused, current!!.url), color = signals.alert)
        else if (c.server != null && current == null) Text(if (recordings > 0) pluralStringResource(R.plurals.cfg_import_copy, recordings, recordings) else stringResource(R.string.cfg_import_copy_new), color = signals.alert)
        else if (c.server != null && c.server != current) Text(stringResource(R.string.cfg_import_password))
        if (c.gemini.isNotEmpty()) Text(stringResource(R.string.cfg_import_gemini, c.gemini.joinToString(", ", transform = ::mask)))
        Text(stringResource(R.string.cfg_import_note))
    }
}

/** «Actividad»: what still has no copy and why, then what the app did lately ([Feed], newest first). */
@Composable
fun ActivityDialog(uncopied: List<Pair<Item, Up>>, feed: List<Feed.Event>, close: () -> Unit) = Ask(stringResource(R.string.activity), stringResource(R.string.ok), close, no = false, go = close) {
    if (uncopied.isNotEmpty()) Text(stringResource(R.string.uncopied), Modifier.semantics { heading() }, colors.onSurface, style = Type.strong)
    for ((r, up) in uncopied.take(20)) {
        val why = when (up) { is Up.Failed -> upWhy(up.why) ?: R.string.up_failed; Up.Conflict -> R.string.up_conflict; else -> R.string.up_waiting }
        Text("%s, %d/%d %02d:%02d: %s".format(title(r), r.at.dayOfMonth, r.at.monthValue, r.at.hour, r.at.minute, stringResource(why)))
    }
    if (uncopied.size > 20) Text(stringResource(R.string.and_more, uncopied.size - 20))
    Text(stringResource(R.string.lately), Modifier.semantics { heading() }, colors.onSurface, style = Type.strong)
    val told = feed.mapNotNull { e -> feedRes(e)?.let { hhmm(e.at) to it } }
    if (told.isEmpty()) Text(stringResource(R.string.feed_none))
    for ((at, what) in told) Text(at + "  " + stringResource(what))
}

/** One event in words; null for what says nothing to a person (which of its helpers the app asked). */
private fun feedRes(e: Feed.Event): Int? = when (e.what) {
    Feed.SAVED -> R.string.feed_saved
    Feed.TX_OK -> R.string.feed_tx_ok
    Feed.TX_FAIL -> R.string.feed_tx_fail
    Feed.SYNC -> when (e.arg) { "ok" -> R.string.feed_sync_ok; "offline" -> R.string.feed_sync_offline; "token" -> R.string.up_why_denied; else -> R.string.up_failed }
    else -> null
}
