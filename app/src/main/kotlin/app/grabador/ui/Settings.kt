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

/** One line of a settings page: its name, how it is now, and what a tap does; without [go] it only informs. [checked] makes it a switch. */
private class Option(val glyph: ImageVector, val name: String, val now: String, val checked: Boolean? = null, val alert: Boolean = false, val go: (() -> Unit)? = null)

@Composable
private fun Section(title: Int, options: List<Option>) {
    Header(stringResource(title))
    Column(Modifier.padding(horizontal = Space.m), Arrangement.spacedBy(Space.seam)) {
        options.forEachIndexed { i, o ->
            Line(o.glyph, null, o.name, AnnotatedString(o.now), i == 0, i == options.lastIndex, glyphColor = if (o.alert) signals.alert else colors.onSurfaceVariant, checked = o.checked, goes = o.checked == null && o.go != null, fit = true, onClick = o.go?.let { pressed(o.name, it) })
        }
    }
}

/** What a row or a notice opens over the screen: the same dialog wherever it is asked from. */
enum class Panel { Languages, Name, Bubble, Mode, Key, Server, ShareConfig, Activity }

class SettingsActions(
    val back: () -> Unit = {},
    val auto: (Boolean) -> Unit = {},
    val open: (Panel) -> Unit = {},
    val advanced: () -> Unit = {},
    val perm: (Perm) -> Unit = {},
    val autostart: () -> Unit = {},
    val appSettings: () -> Unit = {},
    val liveText: (Boolean) -> Unit = {},
    val guide: () -> Unit = {},
    /** Opens the share sheet with the app's log. */
    val shareLog: () -> Unit = {},
)

/** What a person changes or has to grant, on one screen; the technical part is under «Avanzado». [liveText] null: there is no dictation app to write it. [copiesAllowed]: every copy that is on has its access. */
@Composable
fun SettingsScreen(auto: Boolean, bubble: String, languages: List<String>, named: Boolean, perms: Set<Perm>, a: SettingsActions, liveText: Boolean? = null, mode: String = "auto", copiesAllowed: Boolean = true, version: String = "") = Page {
    TopBar(stringResource(R.string.settings), back = a.back)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(listEnd(dock = false))) {
        val missing = perms.missing()
        // what a press of the button needs, and a call recorded by itself needs the phone too
        val records = Perm.Accessibility in perms && Perm.Mic in perms && (!auto || Perm.Phone in perms)
        val noBubble = bubble != "hidden" && Perm.Accessibility !in perms
        Section(R.string.recording_title, listOf(
            Option(Icons.Outlined.Call, stringResource(R.string.o_auto), stringResource(if (!records) R.string.o_auto_cant else if (auto) R.string.o_auto_on else R.string.o_auto_off), auto, !records) { a.auto(!auto) },
            Option(Icons.Outlined.RadioButtonChecked, stringResource(R.string.o_bubble), stringResource(if (noBubble) R.string.b_cant else bubbleRes(bubble)), alert = noBubble) { a.open(Panel.Bubble) },
        ))
        Section(R.string.text_title, listOfNotNull(
            Option(Icons.Outlined.Language, stringResource(R.string.lang_row), languagesText(languages)) { a.open(Panel.Languages) },
            Option(Icons.Outlined.Person, stringResource(R.string.own_name_row), stringResource(if (named) R.string.own_name_set else R.string.own_name_none)) { a.open(Panel.Name) },
            liveText?.let { on -> Option(Icons.Outlined.Subtitles, stringResource(R.string.live_text_switch), stringResource(if (on) R.string.live_text_on else R.string.live_text_off), on) { a.liveText(!on) } },
        ))
        Section(R.string.more_title, listOf(Option(Icons.Outlined.Tune, stringResource(R.string.advanced), stringResource(R.string.advanced_what), go = a.advanced)))
        Section(R.string.look_title, listOf(Option(Icons.Outlined.DarkMode, stringResource(R.string.mode_row), stringResource(modeNowRes(mode))) { a.open(Panel.Mode) }))
        Section(R.string.perms_title,
            missing.map { p -> Option(p.icon, stringResource(p.title), stringResource(p.why), alert = p.required) { a.perm(p) } } +
                listOfNotNull(
                    Option(Icons.Outlined.AppSettingsAlt, stringResource(R.string.restricted_row), stringResource(R.string.restricted_what), go = a.appSettings).takeIf { Perm.Accessibility in missing },
                    Option(Icons.Outlined.CheckCircle, stringResource(R.string.perms_all), stringResource(R.string.perms_all_what), go = a.appSettings).takeIf { missing.isEmpty() && copiesAllowed },
                    Option(Icons.Outlined.RocketLaunch, stringResource(R.string.s_autostart), stringResource(R.string.s_autostart_what), go = a.autostart),
                ),
        )
        Section(R.string.help_title, listOf(
            Option(Icons.Outlined.Flag, stringResource(R.string.open_guide), stringResource(R.string.open_guide_what), go = a.guide),
            Option(Icons.Outlined.History, stringResource(R.string.activity), stringResource(R.string.activity_what)) { a.open(Panel.Activity) },
            Option(Icons.Outlined.Description, stringResource(R.string.log_share), stringResource(R.string.log_what), go = a.shareLog),
            Option(Icons.Outlined.Info, stringResource(R.string.version_row), version),
        ))
    }
}

/** Light or dark: "auto" is as the phone is. */
val MODES = listOf("auto", "light", "dark")
fun modeRes(key: String) = when (key) { "light" -> R.string.mode_light; "dark" -> R.string.mode_dark; else -> R.string.mode_auto }
private fun modeNowRes(key: String) = when (key) { "light" -> R.string.mode_light_now; "dark" -> R.string.mode_dark_now; else -> R.string.mode_auto_now }

val BUBBLES = listOf("hidden", "calls", "always")
fun bubbleRes(key: String) = when (key) { "calls" -> R.string.b_calls; "always" -> R.string.b_always; else -> R.string.b_hidden }

/** One transcription key on screen: [label] is masked, never the key. A row's place is its place in the list the screen got. */
class KeyRow(val label: String, val status: KeyStatus)

class AdvancedActions(
    val back: () -> Unit = {},
    val both: BothActions = BothActions(),
    /** The index of a row to remove. */
    val removeKey: (Int) -> Unit = {},
    /** Stops copying to the server; nothing is deleted anywhere. */
    val removeServer: () -> Unit = {},
    /** Turns one kind of copy on or off; on, it asks Android for the access if it lacks it. One that is on without it only asks. */
    val copy: (Copy) -> Unit = {},
    /** Reads the clipboard and asks the person to confirm the configuration link it holds. */
    val paste: () -> Unit = {},
    val open: (Panel) -> Unit = {},
)

/** A kind of copy: off, on, or on without the access Android asks the person for. */
enum class CopyView(val now: Int) { Off(R.string.copy_off), On(R.string.copy_on), NoAccess(R.string.copy_no_access) }

/** Everything technical, in plain words. [server] null = none saved. */
@Composable
fun AdvancedScreen(both: BothView, keys: List<KeyRow>, server: ServerView?, a: AdvancedActions, copies: Map<Copy, CopyView> = emptyMap()) = Page {
    var removing by rememberSaveable { mutableStateOf<Int?>(null) }
    var disconnecting by rememberSaveable { mutableStateOf(false) }
    removing?.let { i -> Ask(stringResource(R.string.key_remove_title), stringResource(R.string.key_remove), { removing = null }, go = { removing = null; a.removeKey(i) }) { Text(stringResource(R.string.key_remove_body)) } }
    if (disconnecting) Ask(stringResource(R.string.disconnect_title), stringResource(R.string.server_disconnect), { disconnecting = false }, go = { disconnecting = false; a.removeServer() }) { Text(stringResource(R.string.disconnect_body)) }
    TopBar(stringResource(R.string.advanced), back = a.back)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(listEnd(dock = false))) {
        val on = both.state != BothState.Off
        val now = when (both.state) {
            BothState.Off -> R.string.both_off
            BothState.Ready -> if (both.proven) R.string.both_on else R.string.both_unproven
            BothState.Starting -> R.string.both_starting
            else -> R.string.both_mic
        }
        Section(R.string.both_section, listOfNotNull(
            Option(Icons.Outlined.RecordVoiceOver, stringResource(R.string.both_switch), stringResource(now), on) { a.both.set(!on) },
            both.home?.let { home -> Option(Icons.Outlined.Home, stringResource(R.string.both_home), stringResource(if (home) R.string.both_home_what else R.string.both_home_off), home) { a.both.home(!home) } },
        ))
        BothStatus(both, a.both)

        Section(R.string.keys_title,
            keys.mapIndexed { i, k -> Option(Icons.Outlined.Key, k.label, stringResource(R.string.key_row, statusText(k.status)), alert = k.status == KeyStatus.Refused) { removing = i } } +
                Option(Icons.Outlined.Add, stringResource(R.string.add_key), stringResource(if (keys.isEmpty()) R.string.keys_none else R.string.keys_more)) { a.open(Panel.Key) },
        )

        Section(R.string.sync_title,
            if (server == null) listOf(Option(Icons.Outlined.Dns, stringResource(R.string.type_server), stringResource(R.string.type_server_what)) { a.open(Panel.Server) })
            else listOf(
                Option(Icons.Outlined.Dns, java.net.URI(server.origin).rawAuthority, serverText(server), alert = !server.checking && server.verdict.needsPerson) { a.open(Panel.Server) },
                Option(Icons.Outlined.LinkOff, stringResource(R.string.server_disconnect), stringResource(R.string.server_disconnect_what)) { disconnecting = true },
            ),
        )

        if (server != null) Section(R.string.copy_title, Copy.entries.map { k ->
            val v = copies[k] ?: CopyView.Off
            Option(k.glyph, stringResource(k.title), stringResource(if (v == CopyView.On) k.onText else v.now), v != CopyView.Off, alert = v == CopyView.NoAccess) { a.copy(k) }
        })

        val link = if (server == null) R.string.cfg_share_what else if (keys.isEmpty()) R.string.cfg_share_server else R.string.cfg_share_both
        Section(R.string.cfg_title, listOfNotNull(
            Option(Icons.Outlined.Share, stringResource(R.string.cfg_share), stringResource(link)) { a.open(Panel.ShareConfig) }.takeIf { server != null || keys.isNotEmpty() },
            Option(Icons.Outlined.ContentPaste, stringResource(R.string.paste_link), stringResource(R.string.paste_what), go = a.paste),
        ))
    }
}

/** What a copy that is on says: some kinds hold things back until there is Wi-Fi ([Folders.needsWifi]). */
private val Copy.onText get() = when (this) { Copy.Shots, Copy.Photos -> R.string.copy_on_videos; Copy.Downloads -> R.string.copy_on_big; else -> CopyView.On.now }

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
