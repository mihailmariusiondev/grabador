package app.grabador

import android.Manifest
import android.app.Activity
import android.app.UiModeManager
import android.content.*
import android.content.pm.PackageManager
import android.net.*
import android.os.*
import android.provider.ContactsContract
import android.provider.Settings
import androidx.activity.*
import androidx.activity.compose.*
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.work.WorkManager
import app.grabador.ui.*
import java.io.File
import java.time.*
import kotlinx.coroutines.*

class MainActivity : ComponentActivity() {
    private val playback by viewModels<Playback>() // outlives a rotation: the sound keeps going
    /** A grabador://config link waiting for the person's answer; singleTop delivers a second one to [onNewIntent]. */
    private var link by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        uiLog("opened restored=${savedInstanceState != null}")
        enableEdgeToEdge()
        if (savedInstanceState == null) take(intent) // a recreated activity (rotation) must not ask again
        setContent { AppTheme(isSystemInDarkTheme()) { App(link, playback) { link = null } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    /** Shows the link once; the intent keeps no data afterwards, so re-opening the task from the recents list cannot ask again. */
    private fun take(i: Intent?) {
        configLink(i)?.let { link = it; uiLog("configuration link opened") }
        if (i?.data != null) setIntent(Intent(i).setData(null))
    }
}

/** The grabador://config link an intent carries, none for anything else or for an activity relaunched from the recents list (its old intent still holds the link). */
internal fun configLink(i: Intent?): Uri? = i?.takeIf { it.action == Intent.ACTION_VIEW && (it.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0 }
    ?.data?.takeIf { it.scheme == "grabador" && it.host == "config" }

private fun Context.granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

/** Where the person is: the screen on top and the dialog over it, for [uiLog]. */
@Volatile private var uiScreen: String? = null
@Volatile private var uiPanel: String? = null

/** A line of what was pressed or seen, with the screen it was on. Not a name nor a word of a call: a recording goes by its [tag]. */
internal fun uiLog(what: String, vararg more: Pair<String, Any?>) {
    val at = mapOf("screen" to uiScreen, "panel" to uiPanel, "recording" to (GrabadorService.live != null), "service" to (GrabadorService.instance != null))
    diag("ui $what") { at + more }
}

/** What Android lets the app do right now. */
private fun Context.perms(): Set<Perm> = setOfNotNull(
    Perm.Accessibility.takeIf { accessibilityOn(this) }, Perm.Mic.takeIf { granted(Manifest.permission.RECORD_AUDIO) }, Perm.Phone.takeIf { granted(Manifest.permission.READ_PHONE_STATE) },
    Perm.CallLog.takeIf { granted(Manifest.permission.READ_CALL_LOG) }, Perm.Storage.takeIf { granted(AUDIO_READ) },
    Perm.Notifications.takeIf { Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS) }, // before Android 13 nobody has to allow them
    Perm.Battery.takeIf { getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) },
)

/** A screen of the system; false when the phone has none like it. */
private fun Context.open(i: Intent): Boolean = runCatching { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { diag("no system screen ${i.action}", it) }.isSuccess

private fun Context.appSettings() { uiLog("app settings"); open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }

/** The system's one-tap "let Grabador run in the background" dialog (REQUEST_IGNORE_BATTERY_OPTIMIZATIONS); the app's settings page if the ROM has no such dialog. */
private fun Context.batteryExemption() { if (!open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))) appSettings() }

/** Android's screen with this app's access to notifications, or the list of all apps where the phone has no screen of one. */
private fun Context.noticeAccess() {
    val own = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, Notices.component(this).flattenToString())
    if (!open(own)) open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
}

/** Android's screen that lets this app read every file, or the list of all apps where the phone has no screen of one. */
private fun Context.fileAccess() { if (!open(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))) open(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }

/** Xiaomi/HyperOS autostart list; falls back to the app's own settings page on other ROMs. */
private fun Context.autostart() { if (!open(Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")))) appSettings() }

/** The system screen of a step of «Grabar los dos lados»; the plain Settings when the phone has no such screen. */
private fun Context.openBoth(s: BothStep) {
    // the extra scrolls Android's own list to a switch and does nothing on a list that does not know it (as Shizuku does)
    fun developer(key: String) = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).putExtra(":settings:fragment_args_key", key)
    val opened = when (s) {
        BothStep.Wifi -> open(Intent(Settings.ACTION_WIFI_SETTINGS))
        BothStep.Developer -> open(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
        BothStep.Usb, BothStep.Security -> open(developer("enable_adb"))
        BothStep.Wireless, BothStep.Code, BothStep.Network -> open(developer("toggle_adb_wireless"))
        BothStep.UsbMode -> open(developer("default_usb_configuration"))
        BothStep.Autostart -> { autostart(); true }
        BothStep.Perms -> true // asked by the screen
    }
    if (!opened) open(Intent(Settings.ACTION_SETTINGS))
}

/** The share sheet for a [stream] (a content URI, read access granted to the app chosen) or a [text]. */
private fun Context.share(mime: String, stream: Uri? = null, text: String? = null) = try {
    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).apply { stream?.let { putExtra(Intent.EXTRA_STREAM, it) }; text?.let { putExtra(Intent.EXTRA_TEXT, it) } }, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
} catch (e: Exception) { diag("share sheet not opened", e) }

/** Android's own new-contact screen, filled in: the person looks at it and saves it, or not. */
internal fun newContact(name: String?, number: String) = Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI).putExtra(ContactsContract.Intents.Insert.NAME, name).putExtra(ContactsContract.Intents.Insert.PHONE, number)

internal const val HOME = "home"
internal const val SETUP = "setup"
private const val SETTINGS = "settings"
private const val ADVANCED = "advanced"
private const val DETAIL = "detail:" // + the recording's name
private const val PERSON = "person:" // + Item.person
private const val LIVE = "live:" // + the id of a recording being written while it is made

/** The dialog that fixes a notice; null for the ones fixed elsewhere. */
internal fun panelOf(i: Issue): Panel? = when (i) {
    Issue.NoKeys, Issue.KeyRefused -> Panel.Key
    Issue.Password, Issue.ServerSilent -> Panel.Server
    Issue.Languages -> Panel.Languages
    Issue.Calls, Issue.LowSpace, Issue.SideWifi, Issue.SideStart, Issue.SideStep -> null
}

/** The screens to begin with. The guide comes by itself only on a phone where the app has never been set up, and only the first time the app is opened. */
internal fun firstScreens(c: Context, prefs: Prefs, perms: Set<Perm>): List<String> {
    val ui = c.getSharedPreferences("ui", Context.MODE_PRIVATE)
    val known = ui.getBoolean("known", false) || prefs.everConnected || prefs.refused.isNotEmpty()
    ui.edit().putBoolean("known", true).apply()
    return if (firstRun(perms, known) { runCatching { Library.list(c, 1).isNotEmpty() }.getOrDefault(false) }) listOf(HOME, SETUP) else listOf(HOME)
}

/** The screens open, the last one on top, and the place each one was left at while another is over it or the phone turns. */
internal class Screens(first: List<String>, private val forget: (String) -> Unit) {
    var open by mutableStateOf(first)
        private set
    val top get() = open.last()
    init { seen() }
    private fun seen() { uiScreen = top.substringBefore(':') }
    /** From [from] to [to] (null = back). Only the screen on top moves: a second tap that lands while it is leaving does nothing. */
    fun go(from: String, to: String? = null) {
        if (top != from) return
        uiLog("screen ${to?.substringBefore(':') ?: "back"}", "of" to to?.takeIf { it.startsWith(DETAIL) }?.let { tag(idOf(it) ?: it.removePrefix(DETAIL)) })
        if (to != null) open = open + to else if (open.size > 1) { open = open.dropLast(1); forget(from) }
        seen()
    }
}

@Composable
private fun App(link: Uri?, playback: Playback, clearLink: () -> Unit) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val host = remember { SnackbarHostState() }
    fun say(text: Int) { scope.launch { host.showSnackbar(ctx.getString(text)) } }
    val prefs = remember { Prefs(ctx) }
    var tick by remember { mutableIntStateOf(0) } // bumped on resume and after each change, re-reads everything
    val perms = remember(tick) { ctx.perms() }

    val places = rememberSaveableStateHolder()
    val screens = rememberSaveable(saver = androidx.compose.runtime.saveable.listSaver({ it.open }, { Screens(it, places::removeState) })) { Screens(firstScreens(ctx, prefs, perms), places::removeState) }
    var query by rememberSaveable { mutableStateOf("") }
    var panel by rememberSaveable { mutableStateOf<Panel?>(null) }
    SideEffect { uiPanel = panel?.name }
    BackHandler(query.isNotEmpty() || screens.open.size > 1) { if (screens.open.size > 1) screens.go(screens.top) else query = "" }

    // --- permissions ---
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        uiLog("permission answer ${res.entries.joinToString { "${it.key.substringAfterLast('.')}=${it.value}" }}")
        tick++; GrabadorService.instance?.refresh(); diagState(ctx, "permission answer")
        val before = prefs.refused
        if (blocked(res, { it in before }) { (ctx as? Activity)?.shouldShowRequestPermissionRationale(it) == true }) ctx.appSettings() // Android will not ask again: the button leads to the app's settings instead of doing nothing
        prefs.refused = before + res.filterValues { !it }.keys - res.filterValues { it }.keys
    }
    val askPerm: (Perm) -> Unit = {
        uiLog("ask permission $it")
        when (it) {
            Perm.Accessibility -> ctx.open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Perm.Mic -> ask.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            Perm.Phone -> ask.launch(arrayOf(Manifest.permission.READ_PHONE_STATE))
            Perm.CallLog -> ask.launch(arrayOf(Manifest.permission.READ_CALL_LOG))
            Perm.Storage -> ask.launch(arrayOf(AUDIO_READ))
            Perm.Notifications -> ask.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            Perm.Battery -> ctx.batteryExemption()
        }
    }

    // --- what changes from outside the screen ---
    val uploads = remember { Uploads(ctx) }
    DisposableEffect(Unit) { // workers write copy and transcription states from the background
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> tick++ }
        val tx = TxStates(ctx).sp
        uploads.sp.registerOnSharedPreferenceChangeListener(l)
        tx.registerOnSharedPreferenceChangeListener(l)
        onDispose { uploads.sp.unregisterOnSharedPreferenceChangeListener(l); tx.unregisterOnSharedPreferenceChangeListener(l) }
    }
    var check by remember { mutableStateOf<ServerResult?>(null) } // the latest server check, until the server or the app state changes
    var asking by rememberSaveable { mutableStateOf<Copy?>(null) } // a copy that was on without its access, just asked for again
    LifecycleResumeEffect(Unit) {
        asking?.let { if (!PhoneCopy.allowed(ctx, it)) { uiLog("no access given: copy ${it.name}=false"); PhoneCopy.set(ctx, it, false) } } // refused, or Android did not even ask: else it could never be switched off
        asking = null
        if (Copy.entries.any { it != Copy.Notices && PhoneCopy.on(prefs, it) }) { PhoneCopy.watch(ctx); PhoneCopy.soon(ctx) } // back from Android's screen with the access it lacked
        tick++
        check = null // what was true before leaving is not known to still be
        GrabadorService.instance?.refresh()
        Both.look("screen")
        diagState(ctx, "screen resumed")
        onPauseOrDispose { if ((ctx as? Activity)?.isChangingConfigurations != true) playback.pause() } // leaving the app or turning the screen off stops the sound; a rotation does not
    }

    // --- the recordings ---
    val saved = GrabadorService.saved
    val today = remember(tick) { LocalDate.now() }
    val ledger = remember { Ledger(ctx.getSharedPreferences("ledger", Context.MODE_PRIVATE)) }
    val keys = remember(tick) { prefs.geminiKeys.map { KeyRow(mask(it), geminiStatus(ledger, it)) } }
    val keyless = keys.all { it.status == KeyStatus.Refused } // none at all, or none that works
    // a burst of changes (every receipt a sync pass writes bumps tick) reloads the list once: a new key cancels the load still waiting
    val items by produceState<List<Item>?>(null, tick, saved) {
        val url = prefs.backup?.url.orEmpty()
        if (value != null) delay(300) else value = withContext(Dispatchers.IO) { loadItems(ctx, uploads, url, keyless, FIRST) }
        value = withContext(Dispatchers.IO) { loadItems(ctx, uploads, url, keyless) }
    }
    val found by produceState<List<Found>?>(null, query, items) {
        val all = items
        value = if (query.isBlank() || all == null) null else { delay(200); find(ctx, query, all).also { uiLog("search", "characters" to query.length, "recordings" to it.size, "hits" to it.sumOf { f -> f.count }) } } // once the typing pauses, not at every letter
    }

    // --- the dock ---
    // one read per action, and a read every 200 ms only while the sound runs and the app is on screen; only the dock reads it (a State, not a value), so the screens around it do not redraw 5 times a second
    val player = produceState(PlayerUi(), playback.current, playback.version) {
        value = playback.ui()
        if (playback.current != null) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { value = playback.ui(); if (!value.playing) break; delay(200) } }
    }
    val playing by remember { derivedStateOf { player.value.playing } }
    val live = GrabadorService.live // the service owns the state, so opening the app mid-call shows it at once
    val pulse = produceState(Pulse(), live?.id) {
        if (live != null) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val sv = GrabadorService.instance
                value = Pulse(SystemClock.elapsedRealtime() - live.startedAt, sv?.level ?: 0f, sv?.silenced == true, sv?.onEarpiece == true, sv?.interrupted == true)
                delay(100)
            }
        }
    }
    LaunchedEffect(live != null) { if (live != null) playback.pause() } // the dock is the recording's now, and the sound would get into it
    val stop: (String) -> Unit = { uiLog("stop pressed $it"); GrabadorService.instance?.userStop(it) }
    fun who(l: Live) = l.number?.let { n -> items?.firstOrNull { it.person == numberKey(n) }?.let { it.who ?: it.caller } ?: formatNumber(n) }
    // the recording written while it is made ([LiveText]), until its row is in the list
    val said = GrabadorService.said
    val making = (live ?: GrabadorService.saving)?.takeIf { it.id == said?.first }
    val recording = live?.let { l -> Now.Rec(l, who(l), said?.takeIf { it.first == l.id }?.let { latest(it.second, 30) }) }
    /** The dock of the lists: [quiet] when a notice on the screen has the button that matters. */
    val dock: @Composable (Boolean) -> Unit = { quiet ->
        val heard = playback.current?.takeIf { playing }
        Dock(
            recording ?: if (heard != null) Now.Play(items?.firstOrNull { it.name == heard }?.durationMs ?: 0) else Now.Idle(GrabadorService.saving != null, quiet), pulse, { player.value },
            DockActions(
                record = { uiLog("record pressed service=${GrabadorService.instance != null}"); GrabadorService.instance?.userStart() ?: say(R.string.need_accessibility) },
                stop, { uiLog("play/pause"); playback.toggle() }, { uiLog("seek", "ms" to it); playback.seek(it) }, { uiLog("rewind"); playback.skip(-REWIND_MS) },
            ),
        )
    }

    // --- the server ---
    var checking by remember { mutableStateOf(false) }
    fun isOnline() = ctx.getSystemService(ConnectivityManager::class.java).activeNetwork != null // what WorkManager's CONNECTED asks for
    val server = remember(tick, items) {
        val copies = items.orEmpty().filter { it.uri != null }.flatMap { listOfNotNull(it.up to it.since, it.textUp?.let { u -> u to it.textSince }) }
        serverState(prefs.backup != null, isOnline(), uploads.last(prefs.backup?.url.orEmpty()), copies)
    }
    fun applyServer(target: BackupConfig?) {
        if (target == prefs.backup) return
        uiLog("sync server ${if (target != null) "set host=${target.url.removePrefix("https://")}" else "removed"}")
        prefs.configureBackup(target)
        uploads.forgetFailures() // failures and conflicts belong to the server that said them
        check = null
        for (work in listOf("sync", Sync.DICTATIONS)) WorkManager.getInstance(ctx).cancelUniqueWork(work)
        tick++
        if (target != null) Sync.kick(ctx)
    }
    /** Asks the server; a connection saves it, and the answer is what the screens show. */
    suspend fun test(target: BackupConfig): ServerResult {
        val r = withContext(Dispatchers.IO) { Setup.check(target.url, target.token) }
        if (r == ServerResult.Ok) { applyServer(target); check = r }
        return if (r == ServerResult.Offline && isOnline()) ServerResult.Unreachable else r
    }
    var pasted by remember { mutableStateOf<SharedConfig?>(null) } // a configuration read from the clipboard, waiting for the person's answer; never saved across a restart
    val paste: () -> Unit = {
        val text = ctx.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
        val cfg = ConfigLink.fromText(text)
        uiLog("paste configuration found=${cfg != null}")
        if (cfg != null) pasted = cfg else say(R.string.paste_none)
    }

    // --- the one thing that needs the person ---
    val settled by produceState(GrabadorService.connected) { delay(3_000); value = true } // Android starts the service a moment after the app: not a fault yet
    val fix = callsFix(Perm.Accessibility in perms, GrabadorService.connected || !settled, Perm.Mic in perms, Perm.Phone in perms)
    val free = remember(tick, saved) { runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(Long.MAX_VALUE) }
    val both by Both.changes.collectAsStateWithLifecycle()
    val side = remember(tick, both) { oneSide(Both.facts()) }.takeIf { live == null } // nothing can be done about it in the middle of a call
    val issue = issue(fix, keys.size, server, free < LOW_SPACE, remember(tick) { prefs.languagesChosen }, keyless, side)
    val solve: (Issue) -> Unit = {
        uiLog("fix $it $fix")
        when (it) {
            Issue.Calls -> when (fix) { Fix.Mic -> askPerm(Perm.Mic); Fix.Phone -> askPerm(Perm.Phone); else -> askPerm(Perm.Accessibility) }
            Issue.LowSpace -> ctx.open(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))
            Issue.SideWifi -> ctx.openBoth(BothStep.Wifi)
            Issue.SideStart -> Both.look("notice", byHand = true)
            Issue.SideStep -> screens.go(HOME, ADVANCED)
            else -> panel = panelOf(it)
        }
    }

    AnimatedContent(screens.top, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(200)) }, label = "screen") { screen ->
        val back = { screens.go(screen) }
        val open: (Item) -> Unit = { screens.go(screen, DETAIL + it.name) }
        val detail: @Composable (Item) -> Unit = { r ->
            Recording(r, playback, player, { Dock(recording ?: Now.Play(r.durationMs), pulse, it, if (recording != null) DockActions(stop = stop) else this) }, recording == null, prefs, today, host, r.person?.let { { screens.go(screen, PERSON + it) } }, back) { tick++ }
        }
        places.SaveableStateProvider(screen) {
            when (screen.substringBefore(':') + if (':' in screen) ":" else "") {
                DETAIL -> {
                    val r = items?.firstOrNull { it.name == screen.removePrefix(DETAIL) }
                    if (r?.uri != null) detail(r)
                    else { Page {}; if (items != null) LaunchedEffect(Unit) { back() } } // it is gone
                }
                LIVE -> {
                    val id = screen.removePrefix(LIVE)
                    val r = items?.firstOrNull { it.uri != null && idOf(it.name) == id }
                    val now = making?.takeIf { it.id == id }
                    if (r != null) detail(r) // hung up and saved: the recording's own screen
                    else if (said?.first == id && (now != null || LiveText.file(ctx, id).isFile)) // between the save and the list's reload there is only its file
                        LiveScreen(now?.let { who(it) ?: stringResource(kindRes(it.kind)) } ?: stringResource(R.string.saving), now?.kind.orEmpty(), said.second, { dock(false) }, back)
                    else { Page {}; if (items != null) LaunchedEffect(Unit) { back() } } // nothing was recorded, or the app began again
                }
                PERSON -> {
                    val calls = items.orEmpty().filter { it.person == screen.removePrefix(PERSON) }
                    if (calls.isNotEmpty()) PersonScreen(title(calls.first()), calls, today, { dock(false) }, back, open)
                    else { Page {}; if (items != null) LaunchedEffect(Unit) { back() } } // the last one is gone
                }
                SETUP -> SetupScreen(perms, keys.size, SetupActions(
                    back, {
                        when (it) {
                            Step.Calls -> askPerm(Perm.Accessibility)
                            Step.Mic -> askPerm(Perm.Mic)
                            Step.Phone -> ask.launch(listOfNotNull(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG, Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= 33 }).toTypedArray()) // one press, all that Android asks about the calls
                            Step.Text -> paste()
                        }
                    }, ctx::appSettings, { panel = Panel.Key },
                ))
                SETTINGS -> SettingsScreen(
                    prefs.auto, prefs.bubble, prefs.languages, prefs.ownName.isNotEmpty(), perms,
                    SettingsActions(
                        back, { uiLog("setting auto=$it"); prefs.auto = it; tick++ }, { panel = it }, { screens.go(screen, ADVANCED) },
                        askPerm, { uiLog("autostart"); ctx.autostart() }, ctx::appSettings,
                        { uiLog("setting live text=$it"); prefs.liveText = it; tick++ }, { screens.go(screen, SETUP) },
                        {
                            uiLog("share log")
                            scope.launch { withContext(Dispatchers.IO) { runCatching { FileProvider.getUriForFile(ctx, "${ctx.packageName}.logs", AppLog.combined(ctx)) }.onFailure { diag("log share failed", it) }.getOrNull() }?.let { ctx.share("text/plain", stream = it) } }
                        },
                    ),
                    liveText = remember(tick) { prefs.liveText.takeIf { LiveText.there(ctx) } }, mode = remember(tick) { prefs.mode },
                    copiesAllowed = remember(tick) { Copy.entries.none { PhoneCopy.on(prefs, it) && !PhoneCopy.allowed(ctx, it) } },
                    version = remember { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty() },
                )
                ADVANCED -> AdvancedScreen(
                    bothView(tick), keys, prefs.backup?.let { b -> ServerView(b.url, verdict(check, server), checking, items.orEmpty().mapNotNull { it.upAt }.maxOrNull()) },
                    AdvancedActions(
                        back,
                        bothActions { if (it == BothStep.Perms) askPerm(if (Perm.Accessibility in perms) Perm.Notifications else Perm.Accessibility) else { Both.look("step"); ctx.openBoth(it) } },
                        { i -> uiLog("key removed ${keys.getOrNull(i)?.label}"); prefs.geminiKeys = prefs.geminiKeys.filterIndexed { j, _ -> j != i }; tick++ },
                        { applyServer(null) },
                        { k ->
                            val lacks = prefs.copies(k) && !PhoneCopy.allowed(ctx, k) // the row says so: the tap asks for the access and the copy stays on
                            val on = lacks || !prefs.copies(k)
                            uiLog(if (lacks) "ask access for copy ${k.name}" else "setting copy ${k.name}=$on")
                            if (!lacks) PhoneCopy.set(ctx, k, on)
                            asking = k.takeIf { lacks }
                            if (on && !PhoneCopy.allowed(ctx, k)) when (k) {
                                Copy.Notices -> ctx.noticeAccess()
                                Copy.Sms -> ask.launch(arrayOf(Manifest.permission.READ_SMS))
                                Copy.Calls -> askPerm(Perm.CallLog)
                                else -> ctx.fileAccess()
                            }
                            tick++
                        },
                        paste,
                    ) { panel = it },
                    remember(tick) { Copy.entries.associateWith { when { !prefs.copies(it) -> CopyView.Off; PhoneCopy.allowed(ctx, it) -> CopyView.On; else -> CopyView.NoAccess } } },
                )
                else -> {
                    val ongoing = making?.takeIf { l -> items.orEmpty().none { it.uri != null && idOf(it.name) == l.id } }
                        ?.let { Ongoing(it.id, who(it), it.kind, latest(said!!.second, 90), saving = live?.id != it.id || it.stopping) }
                    HomeScreen(
                        items, query, found, issue, today, prefs.ownName, { dock(issue != null && query.isBlank()) }, { query = it }, { screens.go(screen, SETTINGS) }, solve, open,
                        { r, m ->
                            uiLog("hit ${tag(r.name)}", "ms" to m.ms)
                            if (live == null) r.uri?.let { playback.jump(r.name, it, m.ms ?: 0) }
                            open(r)
                        },
                        ongoing, { ongoing?.let { screens.go(screen, LIVE + it.id) } },
                    )
                }
            }
        }
    }

    // --- over any screen, each one because the person asked for it ---
    val close: () -> Unit = { panel = null; tick++ }
    when (panel) {
        null -> {}
        Panel.Languages -> LanguagesDialog(prefs.languages, close) { uiLog("languages $it"); prefs.languages = it }
        Panel.Name -> NameDialog(prefs.ownName, close) { uiLog("own name set=${it.isNotBlank()}"); prefs.ownName = it }
        Panel.Bubble -> BubbleDialog(prefs.bubble, close) { uiLog("setting bubble=$it"); prefs.bubble = it; GrabadorService.instance?.refresh() }
        Panel.Mode -> ModeDialog(prefs.mode, close) {
            uiLog("setting mode=$it")
            prefs.mode = it
            // Android keeps it and draws the app again; AUTO is as the phone is
            ctx.getSystemService(UiModeManager::class.java).setApplicationNightMode(when (it) { "light" -> UiModeManager.MODE_NIGHT_NO; "dark" -> UiModeManager.MODE_NIGHT_YES; else -> UiModeManager.MODE_NIGHT_AUTO })
        }
        Panel.Key -> KeyDialog(close) { addKey(prefs, it); Tx.kick(ctx) }
        Panel.Server -> ServerDialog(prefs.backup?.url, { address, password, done -> scope.launch { done(typedConfig(address, password, prefs.backup)?.let { test(it) } ?: ServerResult.Invalid) } }, close)
        Panel.ShareConfig -> ShareConfigDialog(prefs.backup != null, close) {
            val shared = SharedConfig(prefs.backup, prefs.geminiKeys)
            uiLog("share configuration $shared")
            ctx.share("text/plain", text = ctx.getString(R.string.cfg_share_text, ConfigLink.encode(shared)))
        }
        Panel.Activity -> ActivityDialog(if (prefs.backup == null) emptyList() else uncopied(items.orEmpty()), Feed.events.collectAsStateWithLifecycle().value, close)
    }
    val fromLink = remember(link) { link?.let { ConfigLink.decode(it.encodedFragment) } }
    LaunchedEffect(link) { if (link != null && fromLink == null) { clearLink(); host.showSnackbar(ctx.getString(R.string.cfg_import_bad)) } }
    (fromLink ?: pasted)?.let { c ->
        ImportDialog(c, prefs.backup, items.orEmpty().count { it.uri != null }, { clearLink(); pasted = null }) {
            val ok = c.forCurrent(prefs.backup)
            uiLog("configuration saved $ok")
            ok.server?.let(::applyServer)
            prefs.merge(SharedConfig(null, ok.gemini)) // the server went through applyServer, which also starts the sync
            tick++
            Tx.kick(ctx)
            say(R.string.cfg_saved)
            ok.server?.let { sv -> scope.launch { checking = true; check = test(sv); checking = false } } // the link is saved as it was confirmed, then the connection is checked and Avanzado says the result
        }
    }
    val docked = screens.top !in listOf(SETUP, SETTINGS, ADVANCED)
    Box(Modifier.fillMaxSize()) { SnackbarHost(host, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (docked) Size.dock else 0.dp)) }
}

// the answer of «Comprobar» outlives its screen, not the process
private val bothChecking = mutableStateOf(false)
private val bothChecked = mutableStateOf<Checked?>(null)

@Composable
private fun bothView(tick: Int): BothView {
    val changes by Both.changes.collectAsStateWithLifecycle()
    val f = remember(tick, changes, bothChecking.value) { Both.facts() }
    return BothView(bothState(f), if (f.on) bothStep(f) else null, Both.stays, f.on && !f.granted && f.wireless, Build.MANUFACTURER.equals("xiaomi", ignoreCase = true), bothChecking.value, bothChecked.value, f.old && Build.VERSION.SDK_INT >= 34, f.net, f.proven, Both.stuck, Both.home.takeIf { f.on && f.granted })
}

private fun bothActions(open: (BothStep) -> Unit) = BothActions(
    set = { uiLog("both sides=$it"); bothChecked.value = null; if (it) Both.begin() else Both.off() },
    open = { uiLog("both sides step $it"); open(it) },
    retry = { uiLog("both sides retry"); Both.look("button", byHand = true) },
    autostartDone = { uiLog("both sides autostart done"); Both.autostartDone() },
    home = { uiLog("wireless debugging at home=$it"); Both.home = it },
    check = { uiLog("both sides check"); bothChecking.value = true; Both.check { a, copy -> bothChecked.value = checked(a, copy); bothChecking.value = false } },
)

/** The detail of [r] with its text, its sound and what can be done with it. [dock] draws the dock from the player's state; [canPlay] is false while something is being recorded. */
@Composable
private fun Recording(
    r: Item, playback: Playback, player: State<PlayerUi>, dock: @Composable DockActions.(() -> PlayerUi) -> Unit, canPlay: Boolean, prefs: Prefs, today: LocalDate, host: SnackbarHostState, person: (() -> Unit)?, back: () -> Unit, reload: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    fun say(text: Int) { scope.launch { host.showSnackbar(ctx.getString(text)) } }
    val uri = r.uri!!
    val script by produceState<Script?>(null, r.name, r.tx, r.textSince, r.draft, GrabadorService.saved) { // [saved]: the live text gets its last words after the row is here
        value = withContext(Dispatchers.IO) {
            val text = Tx.text(ctx, r.name)?.let(::tidy) // older texts have spaced stamps and tags
            val key = idOf(r.name) ?: r.name
            Script(text, if (text == null) Drafts.text(ctx, key) ?: LiveText.text(ctx, key) else null)
        }
    }
    val heard = playback.current == r.name
    val left = remember(r.name, playback.version) { playback.left(r.name) }
    val listen: (Long) -> Unit = { uiLog("play from ${it / 1000} s ${tag(r.name)}"); playback.jump(r.name, uri, it) }
    val press: () -> Unit = { uiLog("play/pause ${tag(r.name)}"); playback.toggle(r.name, uri) }
    val actions = if (heard) DockActions(toggle = press, seek = { uiLog("seek", "ms" to it); playback.seek(it) }, rewind = { uiLog("rewind"); playback.skip(-REWIND_MS) })
        else DockActions(toggle = press, seek = listen, rewind = { listen(maxOf(0, left - REWIND_MS)) }) // not loaded yet: the dock loads it and plays from where it was pointed
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        uiLog("delete consent result=${res.resultCode}")
        if (res.resultCode == Activity.RESULT_OK) scope.launch { withContext(Dispatchers.IO) { Library.forget(ctx, r.name) }; back(); reload() } else say(R.string.delete_failed)
    }
    val name = title(r)
    DetailScreen(
        r, script, prefs.ownName, prefs.backup != null, today, if (heard) ({ player.value }) else ({ null }), { actions.dock { if (heard) player.value else PlayerUi(positionMs = left) } },
        DetailActions(
            back = back, listen = listen.takeIf { canPlay }, person = person,
            saveContact = { uiLog("save contact ${tag(r.name)}"); ctx.open(newContact(r.caller, r.number.orEmpty())) },
            copy = {
                uiLog("copy text ${tag(r.name)}")
                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(r.name, script?.text))
                say(R.string.copied)
            },
            shareAudio = { uiLog("share audio ${tag(r.name)}"); ctx.share("audio/mp4", stream = uri) },
            shareText = { uiLog("share text ${tag(r.name)}"); ctx.share("text/plain", text = script?.text) },
            shareAgreed = { uiLog("share agreed ${tag(r.name)}"); ctx.share("text/plain", text = agreedText(name, r.at.toLocalDate(), r.points)) },
            redo = { uiLog("redo transcription ${tag(r.name)}"); Tx.redo(ctx, r.name); say(R.string.redo_started) },
            delete = { noCopy ->
                uiLog("delete ${tag(r.name)} noCopy=$noCopy")
                if (heard) playback.release(save = false) // a position written now would outlive the recording
                scope.launch {
                    val (gone, another) = withContext(Dispatchers.IO) { Library.delete(ctx, uri, r.name, noCopy).let { it to (!it && Library.deletable(ctx, r.name, noCopy)) } }
                    if (gone) { back(); reload() }
                    else if (another) consent.launch(IntentSenderRequest.Builder(Library.deleteRequest(ctx, uri)).build()) // another install's row
                    else say(R.string.delete_failed)
                }
            },
        ),
    )
}

/**
 * True when one of the answers is a "no" Android will not ask about again: refused now, refused once [before] too (a first "no" is never final, and from Android 11 dismissing the dialog is a "no" that also
 * leaves the system's "show an explanation" off), and [rationale] still off.
 */
internal fun blocked(answers: Map<String, Boolean>, before: (String) -> Boolean, rationale: (String) -> Boolean) = answers.any { !it.value && before(it.key) && !rationale(it.key) }

/** Stores a pasted Gemini key ([classifyKey]); anything else is ignored (the dialog does not let it through). */
internal fun addKey(prefs: Prefs, text: String) {
    when (val k = classifyKey(text)) {
        null -> uiLog("key refused: not a Gemini key")
        else -> { prefs.geminiKeys = (prefs.geminiKeys + k).distinct(); uiLog("key added Gemini ${mask(k)}") }
    }
}

/** Rows whose text is read before the list first shows; the rest follow at once, with no row changing its height. */
private const val FIRST = 60

/** What a row needs from a text of [modified]: its first words, what was agreed (null = not known yet, so it is asked again) and who was at the other end. Kept while the process lives: a list of a thousand reads them once. */
private class Told(val modified: Long, val words: String?, val points: List<Point>?, val caller: Caller?)
private val told = java.util.concurrent.ConcurrentHashMap<String, Told>()

private fun tell(c: Context, name: String, text: File): Told {
    val at = text.lastModified()
    val old = told[name]?.takeIf { it.modified == at }
    if (old?.points != null) return old
    val words = if (old != null) old.words else text.bufferedReader().use { f -> CharArray(1000).let { b -> f.read(b).takeIf { it > 0 }?.let { n -> previewOf(String(b, 0, n)) } } }
    return Told(at, words, Agreed.read(c, name), Agreed.other(c, name)).also { told[name] = it }
}

/** What [query] finds in [items]. Once cancelled (another letter was typed) it stops at the next recording. */
internal suspend fun find(ctx: Context, query: String, items: List<Item>): List<Found> = withContext(Dispatchers.IO) {
    val byName = items.filter { it.uri != null }.associateBy { it.name }
    Search.get(ctx).search(query).mapNotNull { name ->
        ensureActive()
        val r = byName[name] ?: return@mapNotNull null
        val said = turns(tidy(Tx.text(ctx, name).orEmpty()))
        Found(r, moments(said, query).ifEmpty { listOf(Moment(null, null, said.joinToString(" ") { it.text }.take(110))) }) // no line has the words: they are in the number
    }
}

/** The list, read off the main thread: published recordings with what is known of them, plus attempts that recorded nothing and recordings still to be saved. [keyless]: there is no key that works. Texts past the first [read] are left for the next call. */
internal fun loadItems(ctx: Context, uploads: Uploads, url: String, keyless: Boolean, read: Int = Int.MAX_VALUE): List<Item> {
    val marks = Marks(ctx)
    val (bt, ear, recovered, interrupted) = listOf(Marks.BT, Marks.EARPIECE, Marks.RECOVERED, Marks.INTERRUPTED).map { marks[it] }
    val silentAll = marks[SILENT_ALL]
    val silentPart = marks[SILENT_PART]
    val states = TxStates(ctx)
    val facts = Facts(ctx)
    val infos = TxInfos(ctx)
    val names = Library.contactNames(ctx)
    val recs = Library.list(ctx, 100_000).mapIndexed { i, r ->
        val p = parseName(r.name, r.added)
        val key = idOf(r.name) ?: r.name.take(19) // marks: id since 0.6, date and time before
        val text = Tx.file(ctx, r.name).takeIf { it.isFile }
        val t = if (text != null && i < read) tell(ctx, r.name, text) else null
        Item(
            r.uri, p.at, p.kind, p.number, r.durationMs, upState(uploads[r.key], url), r.name,
            tx = when { Tx.running == r.key -> TxState.Running; t != null -> TxState.Done; text == null && keyless -> TxState.Key; else -> TxState.Waiting },
            textUp = text?.let { upState(uploads[Uploads.TEXT + r.key], url) }, words = t?.words, points = t?.points.orEmpty(), who = p.number?.let { names[numberKey(it)] },
            silent = if (key in silentAll) SILENT_ALL else if (key in silentPart) SILENT_PART else null, bluetooth = key in bt, earpiece = key in ear, interrupted = key in interrupted, recovered = key in recovered,
            oldText = infos[r.key]?.whisper == true, redo = text != null && states[r.key] == "redo", redoFailed = text != null && states[r.key] == null && states[Tx.WHY + r.key] != null, since = r.added * 1000, textSince = text?.lastModified() ?: 0, draft = text == null && (Drafts.file(ctx, r.key).isFile || LiveText.file(ctx, r.key).isFile),
            sizeBytes = r.size, source = facts[r.key]?.source, upAt = confirmedAt(uploads[r.key], url),
        )
    }
    val failed = marks[Marks.FAILED].mapNotNull { f ->
        val (ms, kind) = f.split('|').takeIf { it.size in 2..3 } ?: return@mapNotNull null
        val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms.toLongOrNull() ?: return@mapNotNull null), ZoneId.systemDefault())
        Item(null, at, kind, null, 0, Up.Pending, failWhy = f.split('|').getOrNull(2))
    }
    val saved = recs.map { idOf(it.name) ?: it.name }.toSet() // one of these may keep its raw file: only its delete was lost
    val unsaved = Library.unsaved(ctx).filter { (f, name) -> f.length() > 0 && (idOf(name) ?: name) !in saved }.map { (_, name) ->
        parseName(name, 0).let { Item(null, it.at, it.kind, null, 0, Up.Pending, name, failWhy = "unsaved") } // no number: it is not one of the calls with a person until it can be opened
    }
    return named(recs + failed + unsaved) { told[it]?.caller?.label }.sortedByDescending { it.at }
}

/** What a backup receipt says about a recording for the server at [url]; without a server (empty [url]) nothing, whatever an earlier server left behind. */
internal fun upState(st: String?, url: String): Up = when {
    st == null || url.isEmpty() -> Up.Pending
    confirmed(st, url) != null -> Up.Done
    st.startsWith("conflict:") -> Up.Conflict
    st.startsWith("err:") -> Up.Failed(st.removePrefix("err:"))
    else -> Up.Pending // a receipt from another receiver or from before 0.6: uploaded again to this one
}
