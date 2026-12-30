package app.grabador.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import app.grabador.*
import app.grabador.R

/** One line of a settings page: its name, how it is now, and what a tap does. [checked] makes it a switch. */
private class Option(val glyph: ImageVector, val name: String, val now: String, val checked: Boolean? = null, val alert: Boolean = false, val go: () -> Unit)

@Composable
private fun Section(title: Int, options: List<Option>, whole: Boolean = false) {
    Header(stringResource(title))
    Options(options, whole)
}

@Composable
private fun Options(options: List<Option>, whole: Boolean = false) = Column(Modifier.padding(horizontal = Space.m), Arrangement.spacedBy(Space.seam)) {
    options.forEachIndexed { i, o ->
        // [whole]: in a list whose texts must be read to the end, each row takes the lines its own need beside a switch
        val lines = if (whole) linesFor(o.now.length, 7.4f, 144) else if (large) 2 else 1
        val names = if (whole) linesFor(o.name.length, 8.8f, 144) else if (huge) 2 else 1
        Line(o.glyph, null, o.name, AnnotatedString(o.now), i == 0, i == options.lastIndex, lines = lines, nameLines = names, glyphColor = if (o.alert) signals.alert else colors.onSurfaceVariant, checked = o.checked, goes = o.checked == null, onClick = pressed(o.name, o.go))
    }
}

/** What a row or a notice opens over the screen: the same dialog wherever it is asked from. */
enum class Panel { Languages, Name, Bubble, Key, Server, ShareConfig, Activity }

/** The five things a person changes, on one screen; everything else is under «Avanzado». */
@Composable
fun SettingsScreen(auto: Boolean, bubble: String, languages: List<String>, named: Boolean, back: () -> Unit, setAuto: (Boolean) -> Unit, open: (Panel) -> Unit, advanced: () -> Unit) = Page {
    TopBar(stringResource(R.string.settings), back = back)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(listEnd(dock = false))) {
        Section(R.string.recording_title, listOf(
            Option(Icons.Outlined.Call, stringResource(R.string.o_auto), stringResource(if (auto) R.string.o_auto_on else R.string.o_auto_off), auto) { setAuto(!auto) },
            Option(Icons.Outlined.RadioButtonChecked, stringResource(R.string.o_bubble), stringResource(bubbleRes(bubble))) { open(Panel.Bubble) },
        ))
        Section(R.string.text_title, listOf(
            Option(Icons.Outlined.Language, stringResource(R.string.lang_row), languagesText(languages)) { open(Panel.Languages) },
            Option(Icons.Outlined.Person, stringResource(R.string.own_name_row), stringResource(if (named) R.string.own_name_set else R.string.own_name_none)) { open(Panel.Name) },
        ))
        Section(R.string.more_title, listOf(Option(Icons.Outlined.Tune, stringResource(R.string.advanced), stringResource(R.string.advanced_what), go = advanced)))
    }
}

val BUBBLES = listOf("hidden", "calls", "always")
fun bubbleRes(key: String) = when (key) { "calls" -> R.string.b_calls; "always" -> R.string.b_always; else -> R.string.b_hidden }

/** One transcription key on screen: [label] is masked, never the key. A row's place is its place in the list the screen got. */
class KeyRow(val label: String, val status: KeyStatus)

class AdvancedActions(
    val back: () -> Unit = {},
    val perm: (Perm) -> Unit = {},
    val autostart: () -> Unit = {},
    val appSettings: () -> Unit = {},
    val both: BothActions = BothActions(),
    /** The index of a row to remove. */
    val removeKey: (Int) -> Unit = {},
    /** Stops copying to the server; nothing is deleted anywhere. */
    val removeServer: () -> Unit = {},
    /** Turns one kind of copy on or off; on, it asks Android for the access if it lacks it. */
    val copy: (Copy) -> Unit = {},
    /** Reads the clipboard and asks the person to confirm the configuration link it holds. */
    val paste: () -> Unit = {},
    val guide: () -> Unit = {},
    /** Opens the share sheet with the app's log. */
    val shareLog: () -> Unit = {},
    val liveText: (Boolean) -> Unit = {},
    val open: (Panel) -> Unit = {},
)

/** A kind of copy: off, on, or on without the access Android asks the person for. */
enum class CopyView(val now: Int) { Off(R.string.copy_off), On(R.string.copy_on), NoAccess(R.string.copy_no_access) }

/** Everything technical, in plain words. [server] null = none saved. */
@Composable
fun AdvancedScreen(perms: Set<Perm>, both: BothView, keys: List<KeyRow>, server: ServerView?, a: AdvancedActions, copies: Map<Copy, CopyView> = emptyMap(), liveText: Boolean = false) = Page {
    var removing by rememberSaveable { mutableStateOf<Int?>(null) }
    var disconnecting by rememberSaveable { mutableStateOf(false) }
    removing?.let { i -> Ask(stringResource(R.string.key_remove_title), stringResource(R.string.key_remove), { removing = null }, go = { removing = null; a.removeKey(i) }) { Text(stringResource(R.string.key_remove_body)) } }
    if (disconnecting) Ask(stringResource(R.string.disconnect_title), stringResource(R.string.server_disconnect), { disconnecting = false }, go = { disconnecting = false; a.removeServer() }) { Text(stringResource(R.string.disconnect_body)) }
    TopBar(stringResource(R.string.advanced), back = a.back)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(listEnd(dock = false))) {
        val missing = perms.missing()
        Section(R.string.perms_title,
            missing.map { p -> Option(p.icon, stringResource(p.title), stringResource(p.why), alert = p.required) { a.perm(p) } } +
                listOfNotNull(Option(Icons.Outlined.CheckCircle, stringResource(R.string.perms_all), stringResource(R.string.perms_all_what), go = a.appSettings).takeIf { missing.isEmpty() }) +
                Option(Icons.Outlined.RocketLaunch, stringResource(R.string.s_autostart), stringResource(R.string.s_autostart_what), go = a.autostart),
        )
        if (Perm.Accessibility in missing) {
            Note(stringResource(R.string.restricted_help))
            Options(listOf(Option(Icons.Outlined.AppSettingsAlt, stringResource(R.string.app_settings), stringResource(R.string.app_settings_what), go = a.appSettings)))
        }

        val on = both.state != BothState.Off
        Section(R.string.both_section, listOfNotNull(
            Option(Icons.Outlined.RecordVoiceOver, stringResource(R.string.both_switch), stringResource(if (on) R.string.both_on else R.string.both_off), on) { a.both.set(!on) },
            both.home?.let { home -> Option(Icons.Outlined.Home, stringResource(R.string.both_home), stringResource(R.string.both_home_what), home) { a.both.home(!home) } },
        ), whole = both.home != null)
        BothStatus(both, a.both)

        Section(R.string.keys_title,
            keys.mapIndexed { i, k -> Option(Icons.Outlined.Key, k.label, statusText(k.status), alert = k.status == KeyStatus.Refused) { removing = i } } +
                Option(Icons.Outlined.Add, stringResource(R.string.add_key), stringResource(R.string.keys_howto)) { a.open(Panel.Key) },
        )

        Section(R.string.live_text_title, listOf(
            Option(Icons.Outlined.Subtitles, stringResource(R.string.live_text_switch), stringResource(if (liveText) R.string.live_text_on else R.string.live_text_off), liveText) { a.liveText(!liveText) },
        ))

        Section(R.string.sync_title,
            if (server == null) listOf(Option(Icons.Outlined.Dns, stringResource(R.string.type_server), stringResource(R.string.type_server_what)) { a.open(Panel.Server) })
            else listOf(
                Option(Icons.Outlined.Dns, java.net.URI(server.origin).rawAuthority, serverText(server), alert = !server.checking && server.verdict.needsPerson) { a.open(Panel.Server) },
                Option(Icons.Outlined.LinkOff, stringResource(R.string.server_disconnect), stringResource(R.string.server_disconnect_what)) { disconnecting = true },
            ),
        )

        if (server != null) Section(R.string.copy_title, Copy.entries.map { k ->
            val v = copies[k] ?: CopyView.Off
            Option(k.glyph, stringResource(k.title), stringResource(v.now), v != CopyView.Off, alert = v == CopyView.NoAccess) { a.copy(k) }
        })

        Section(R.string.cfg_title, listOfNotNull(
            Option(Icons.Outlined.Share, stringResource(R.string.cfg_share), stringResource(R.string.cfg_share_what)) { a.open(Panel.ShareConfig) }.takeIf { server != null || keys.isNotEmpty() },
            Option(Icons.Outlined.ContentPaste, stringResource(R.string.paste_link), stringResource(R.string.paste_what), go = a.paste),
        ))

        Section(R.string.help_title, listOf(
            Option(Icons.Outlined.Flag, stringResource(R.string.open_guide), stringResource(R.string.open_guide_what), go = a.guide),
            Option(Icons.Outlined.History, stringResource(R.string.activity), stringResource(R.string.activity_what)) { a.open(Panel.Activity) },
            Option(Icons.Outlined.Description, stringResource(R.string.log_share), stringResource(R.string.log_what), go = a.shareLog),
        ))
    }
}

private val Copy.glyph get() = when (this) {
    Copy.Notices -> Icons.Outlined.Notifications; Copy.Shots -> Icons.Outlined.Screenshot; Copy.Photos -> Icons.Outlined.PhotoCamera
    Copy.Downloads -> Icons.Outlined.Download; Copy.Sms -> Icons.Outlined.Sms; Copy.Calls -> Icons.Outlined.History
}

@Composable
private fun statusText(st: KeyStatus): String = when (st) {
    KeyStatus.Works -> stringResource(R.string.key_works)
    is KeyStatus.Cooling -> stringResource(R.string.key_cooling, hhmm(st.untilMs))
    KeyStatus.Refused -> stringResource(R.string.key_refused)
    KeyStatus.Untested -> stringResource(R.string.key_untested)
}

@Composable
private fun serverText(s: ServerView): String = when {
    s.checking -> stringResource(R.string.v_checking)
    s.verdict != ServerResult.Ok -> stringResource(s.verdict.res)
    s.lastCopy != null -> stringResource(R.string.last_copy, agoText(s.lastCopy))
    else -> stringResource(R.string.last_copy_none)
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
