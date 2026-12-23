package app.grabador

import android.Manifest
import android.app.Activity
import android.content.*
import android.content.pm.PackageManager
import android.net.*
import android.os.*
import android.provider.Settings
import androidx.activity.*
import androidx.activity.compose.*
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.grabador.ui.*
import java.time.*
import kotlinx.coroutines.*

class MainActivity : ComponentActivity() {
    private val playback by viewModels<Playback>() // outlives a rotation: the sound keeps going
    /** A grabador://config link waiting for the person's answer; singleTop delivers a second one to [onNewIntent]. */
    private var link by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        diag("ui opened restored=${savedInstanceState != null}")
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
        configLink(i)?.let { link = it; diag("ui configuration link opened") }
        if (i?.data != null) setIntent(Intent(i).setData(null))
    }
}

/** The grabador://config link an intent carries, none for anything else or for an activity relaunched from the recents list (its old intent still holds the link). */
internal fun configLink(i: Intent?): Uri? = i?.takeIf { it.action == Intent.ACTION_VIEW && (it.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0 }
    ?.data?.takeIf { it.scheme == "grabador" && it.host == "config" }

private fun Context.granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED


private fun Context.appSettings() = startActivity(
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
)

/** The system's one-tap "let Grabador run in the background" dialog (REQUEST_IGNORE_BATTERY_OPTIMIZATIONS); the app's settings page if the ROM has no such dialog. */
private fun Context.batteryExemption() = try {
    startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
} catch (_: Exception) { appSettings() }

/** Xiaomi/HyperOS autostart list; falls back to the app's own settings page on other ROMs. */
private fun Context.autostart() = try {
    startActivity(Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")))
} catch (_: Exception) { appSettings() }

/** The system screen of a step of «Grabar los dos lados»; the plain Settings when the phone has no such screen. */
private fun Context.openBoth(s: BothStep) {
    fun go(i: Intent) = runCatching { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    // the extra scrolls Android's own list to a switch and does nothing on a list that does not know it (as Shizuku does)
    fun developer(key: String) = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).putExtra(":settings:fragment_args_key", key)
    val opened = when (s) {
        BothStep.Wifi -> go(Intent(Settings.ACTION_WIFI_SETTINGS))
        BothStep.Developer -> go(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
        BothStep.Usb, BothStep.Security -> go(developer("enable_adb"))
        BothStep.Wireless, BothStep.Code, BothStep.Network -> go(developer("toggle_adb_wireless"))
        BothStep.UsbMode -> go(developer("default_usb_configuration"))
        BothStep.Autostart -> { autostart(); true }
        BothStep.Perms -> true // asked by the screen
    }
    if (!opened) go(Intent(Settings.ACTION_SETTINGS))
}

/** The share sheet for a [stream] (a content URI, read access granted to the app chosen) or a [text]. */
private fun Context.share(mime: String, stream: Uri? = null, text: String? = null) = try {
    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).apply { stream?.let { putExtra(Intent.EXTRA_STREAM, it) }; text?.let { putExtra(Intent.EXTRA_TEXT, it) } }, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
} catch (_: Exception) {}

@Composable
private fun App(link: Uri?, playback: Playback, clearLink: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    var tick by remember { mutableIntStateOf(0) } // bumped on resume and after each change, re-reads everything
    var settings by rememberSaveable { mutableStateOf(false) }
    var setupOpen by rememberSaveable { mutableStateOf(false) } // the guide, opened on purpose (Ajustes, the banner)
    var skipped by rememberSaveable { mutableStateOf(false) } // the guide was closed this time: it asks again only on the next launch
    var check by remember { mutableStateOf<ServerResult?>(null) } // the latest server check, until the server or the app state changes
    var checking by remember { mutableStateOf(false) }
    var pasted by remember { mutableStateOf<SharedConfig?>(null) } // a configuration read from the clipboard, waiting for the person's answer; never saved across a restart
    var detail by rememberSaveable { mutableStateOf<String?>(null) } // name of the recording on screen
    var query by rememberSaveable { mutableStateOf("") }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    // one read per action, and a read every 200 ms only while the sound runs and the app is on screen; only the player bars read it (a State, not a value), so the screens around them do not redraw 5 times a second
    val player = produceState(PlayerUi(), playback.current, playback.version) {
        value = playback.ui()
        if (playback.current != null) lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { while (true) { value = playback.ui(); if (!value.playing) break; delay(200) } }
    }
    val playing by remember { derivedStateOf { player.value.playing } }
    val playerActions = PlayerActions(
        toggle = { playback.current?.let { diag("ui play/pause ${tag(it)}"); playback.toggle() } },
        seek = { diag("ui seek ${it / 1000} s"); playback.seek(it) },
        skip = { diag("ui skip ${it / 1000} s"); playback.skip(it) },
        speed = { diag("ui speed"); playback.cycleSpeed() },
    )
    var auto by remember { mutableStateOf(prefs.auto) }
    var ownName by remember { mutableStateOf(prefs.ownName) }
    var bubble by remember { mutableStateOf(prefs.bubble) }
    val uploads = remember { Uploads(ctx) }
    val host = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var deleting by remember { mutableStateOf<String?>(null) } // recording whose system delete dialog is open
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val name = deleting.also { deleting = null }
        diag("ui delete consent result=${res.resultCode}")
        if (name != null && res.resultCode == android.app.Activity.RESULT_OK) scope.launch { withContext(Dispatchers.IO) { Library.forget(ctx, name) }; detail = null; tick++ } // files and the search index: never on the main thread
        else scope.launch { host.showSnackbar(ctx.getString(R.string.delete_failed)) }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        diag("ui permission answer ${res.entries.joinToString { "${it.key.substringAfterLast('.')}=${it.value}" }}")
        tick++; GrabadorService.instance?.refresh(); diagState(ctx, "permission answer")
        val before = prefs.refused
        if (blocked(res, { it in before }) { (ctx as? Activity)?.shouldShowRequestPermissionRationale(it) == true }) ctx.appSettings() // Android will not ask again: the button leads to the app's settings instead of doing nothing
        prefs.refused = before + res.filterValues { !it }.keys - res.filterValues { it }.keys
    }

    DisposableEffect(Unit) { // workers write backup and transcription states from the background: redraw when they change
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> tick++ }
        val tx = TxStates(ctx).sp
        uploads.sp.registerOnSharedPreferenceChangeListener(l)
        tx.registerOnSharedPreferenceChangeListener(l)
        onDispose { uploads.sp.unregisterOnSharedPreferenceChangeListener(l); tx.unregisterOnSharedPreferenceChangeListener(l) }
    }

    DisposableEffect(Unit) { // network up or down changes what the server line and the rows say
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { tick++ }
            override fun onLost(network: Network) { tick++ }
        }
        cm.registerDefaultNetworkCallback(cb)
        onDispose { cm.unregisterNetworkCallback(cb) }
    }

    LifecycleResumeEffect(Unit) {
        tick++
        check = null // what was true before leaving is not known to still be
        GrabadorService.instance?.refresh()
        Both.look("screen")
        diagState(ctx, "screen resumed")
        onPauseOrDispose { if ((ctx as? Activity)?.isChangingConfigurations != true) playback.pause() } // leaving the app or turning the screen off stops the sound; a rotation does not
    }

    BackHandler(settings) { settings = false }
    BackHandler(detail != null) { detail = null }

    val live = GrabadorService.live // the service owns the state, so opening the app mid-call shows it at once
    val saved = GrabadorService.saved
    val pulse = produceState(Pulse(), live) {
        if (live != null) lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                val sv = GrabadorService.instance
                value = Pulse(SystemClock.elapsedRealtime() - live.startedAt, sv?.level ?: 0f, sv?.silenced == true, sv?.onEarpiece == true, sv?.twoSided, sv?.interrupted == true)
                delay(100)
            }
        }
    }

    val previews = remember { java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String?>>() }
    // a burst of changes (every receipt a sync pass writes bumps tick) reloads the list once: a new key cancels the load still waiting
    val items by produceState(emptyList<Item>(), tick, saved) {
        if (value.isNotEmpty()) delay(300)
        value = withContext(Dispatchers.IO) { loadItems(ctx, uploads, prefs.backup?.url.orEmpty(), previews) }
    }
    val progress by Tx.progress.collectAsStateWithLifecycle()
    val wm = remember { androidx.work.WorkManager.getInstance(ctx) }
    val txWork by remember { wm.getWorkInfosForUniqueWorkFlow("tx") }.collectAsStateWithLifecycle(emptyList())
    val syncWork by remember { wm.getWorkInfosForUniqueWorkFlow("sync") }.collectAsStateWithLifecycle(emptyList())
    val pending = items.count { it.uri != null && it.tx != TxState.Done }
    // what changes by itself (a pause ending, a countdown): read every second while a request is out, else every 10 s, only while something waits and the app is on screen
    val clock = produceState(System.currentTimeMillis(), progress != null, pending > 0 || settings) {
        if (progress != null || pending > 0 || settings) lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) { value = System.currentTimeMillis(); delay(if (progress != null) 1000 else 10_000) }
        }
    }
    fun isOnline() = ctx.getSystemService(ConnectivityManager::class.java).activeNetwork != null // what WorkManager's CONNECTED asks for
    val online = remember(tick) { isOnline() }
    val accessibility = remember(tick) { accessibilityOn(ctx) }
    val free = remember(tick, saved) { runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(Long.MAX_VALUE) }
    val results by produceState<List<Item>?>(null, query, items) {
        value = if (query.isBlank()) null else withContext(Dispatchers.IO) {
            val byName = items.filter { it.uri != null }.associateBy { it.name }
            Search.get(ctx).search(query).mapNotNull { h -> byName[h.name]?.copy(snippet = h.snippet) }
        }
    }
    val shown = detail?.let { n -> items.firstOrNull { it.name == n } }
    val last = remember(tick) { uploads.last(prefs.backup?.url.orEmpty()) }
    val mic = remember(tick) { ctx.granted(Manifest.permission.RECORD_AUDIO) }
    val phone = remember(tick) { ctx.granted(Manifest.permission.READ_PHONE_STATE) }
    val perms = remember(tick) {
        Perms(
            accessibility, mic, phone, ctx.granted(Manifest.permission.READ_CALL_LOG), ctx.granted(AUDIO_READ), ctx.granted(Manifest.permission.POST_NOTIFICATIONS),
            ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName),
        )
    }
    val backup = remember(tick) { prefs.backup }
    val keyCount = remember(tick) { prefs.geminiKeys.size }
    val server = serverState(backup != null, online, last, items.filter { it.uri != null }.flatMap { listOfNotNull(it.up to it.since, it.textUp?.let { u -> u to it.textSince }) })
    val serverView = backup?.let { ServerView(it.url, verdict(check, server), checking, items.mapNotNull { i -> i.upAt }.maxOrNull()) }
    val showSetup = setupOpen || (needsSetup(perms, keyCount) && !skipped && live == null) // never over a recording: Parar lives on the main screen
    BackHandler(showSetup) { setupOpen = false; skipped = true }

    fun applyServer(target: BackupConfig?) {
        if (target == prefs.backup) return
        diag("ui sync server ${if (target != null) "set host=${target.url.removePrefix("https://")}" else "removed"}")
        prefs.configureBackup(target)
        uploads.forgetFailures() // "No se pudo subir" and conflicts belong to the server that said them
        check = null
        androidx.work.WorkManager.getInstance(ctx).cancelUniqueWork("sync")
        tick++
        if (target != null) Sync.kick(ctx)
    }
    /** Asks the server; a connection saves it, and the answer is what the card shows. */
    suspend fun test(target: BackupConfig): ServerResult = when (withContext(Dispatchers.IO) { Setup.check(target.url, target.token) }) {
        Setup.Check.Ok -> { applyServer(target); check = ServerResult.Ok; ServerResult.Ok }
        Setup.Check.Offline -> if (isOnline()) ServerResult.Unreachable else ServerResult.Offline
        Setup.Check.Denied -> ServerResult.Denied
        Setup.Check.NotReceiver -> ServerResult.NotReceiver
    }
    val testServer: (String, String, (ServerResult) -> Unit) -> Unit = { address, password, done ->
        scope.launch { done(typedConfig(address, password, prefs.backup)?.let { test(it) } ?: ServerResult.Invalid) }
    }
    val paste: () -> Unit = {
        val text = ctx.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
        val cfg = ConfigLink.fromText(text)
        diag("ui paste configuration found=${cfg != null}")
        if (cfg != null) pasted = cfg else scope.launch { host.showSnackbar(ctx.getString(R.string.paste_none)) }
    }
    val askPerm: (Perm) -> Unit = {
        diag("ui ask permission $it")
        when (it) {
            Perm.Accessibility -> ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Perm.Mic -> ask.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            Perm.Phone -> ask.launch(arrayOf(Manifest.permission.READ_PHONE_STATE))
            Perm.CallLog -> ask.launch(arrayOf(Manifest.permission.READ_CALL_LOG))
            Perm.Storage -> ask.launch(arrayOf(AUDIO_READ))
            Perm.Notifications -> ask.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            Perm.Battery -> ctx.batteryExemption()
        }
    }
    val bothChanges by Both.changes.collectAsStateWithLifecycle()
    var bothChecking by remember { mutableStateOf(false) }
    var bothChecked by remember { mutableStateOf<Checked?>(null) }
    val both = remember(tick, bothChanges, bothChecking) {
        val f = Both.facts()
        BothView(bothState(f), if (f.on) bothStep(f) else null, Both.stays, f.on && !f.granted && f.wireless, Build.MANUFACTURER.equals("xiaomi", ignoreCase = true), bothChecking, bothChecked, f.old && Build.VERSION.SDK_INT >= 34, f.net, f.proven, Both.stuck)
    }
    val bothActions = BothActions(
        set = { diag("ui both sides=$it"); bothChecked = null; if (it) Both.begin() else Both.off() },
        open = {
            diag("ui both sides step $it")
            if (it == BothStep.Perms) askPerm(if (perms.accessibility) Perm.Notifications else Perm.Accessibility) else { Both.look("step"); ctx.openBoth(it) }
        },
        retry = { diag("ui both sides retry"); Both.look("button", byHand = true) },
        autostartDone = { diag("ui both sides autostart done"); Both.autostartDone() },
        check = { diag("ui both sides check"); bothChecking = true; Both.check { a, copy -> bothChecked = checked(a, copy); bothChecking = false } },
    )
    val ledger = remember { Ledger(ctx.getSharedPreferences("ledger", Context.MODE_PRIVATE)) }
    val keyTick by remember { derivedStateOf { clock.value / 10_000 } } // the ledger changes from workers without a prefs listener: re-read with the clock
    val pauses = remember(tick, keyTick) { modelPauses(ledger, prefs.geminiKeys) }
    val txView = TxView(progress, nextRun(txWork), pauses, online, clock)
    val retryTx: () -> Unit = {
        val back = geminiBackAt(pauses)
        val msg = when {
            progress != null -> ctx.getString(R.string.retry_running)
            !online -> ctx.getString(R.string.retry_offline)
            back != null -> ctx.getString(R.string.retry_paused, hhmm(back))
            else -> ctx.getString(R.string.retry_now)
        }
        diag("ui retry transcription running=${progress != null} online=$online paused=${back != null}")
        Tx.now(ctx)
        scope.launch { host.showSnackbar(msg) }
    }
    val engines = remember(tick) { Engines(prefs.geminiKeys.size) }
    val languages = remember(tick) { prefs.languages }
    val languagesChosen = remember(tick) { prefs.languagesChosen }
    val keys = remember(tick, keyTick) {
        prefs.geminiKeys.map { KeyRow(mask(it), "Gemini", geminiStatus(ledger, it)) }
    }
    val fromLink = remember(link) { link?.let { ConfigLink.decode(it.encodedFragment) } }
    val incoming = fromLink ?: pasted
    LaunchedEffect(link) { if (link != null && fromLink == null) { clearLink(); host.showSnackbar(ctx.getString(R.string.cfg_import_bad)) } }

    Box {
        if (shown != null) {
            val text by produceState<String?>(null, shown.name, tick, saved) { value = withContext(Dispatchers.IO) { Tx.text(ctx, shown.name)?.let(::tidy) } } // older texts have spaced stamps and tags
            DetailScreen(
                shown, text, place(shown.number), { if (playback.current == shown.name) player.value else PlayerUi(speed = playback.speed) },
                DetailActions(
                    back = { detail = null },
                    player = if (playback.current == shown.name) playerActions else PlayerActions( // not loaded yet: the bar loads it and plays from where it was pointed
                        toggle = { diag("ui play ${tag(shown.name)}"); playback.toggle(shown.name, shown.uri!!) },
                        seek = { diag("ui seek ${it / 1000} s ${tag(shown.name)}"); playback.jump(shown.name, shown.uri!!, it) },
                        skip = { diag("ui skip ${it / 1000} s ${tag(shown.name)}"); playback.jump(shown.name, shown.uri!!, skipTo(0, it, shown.durationMs)) },
                        speed = { diag("ui speed"); playback.cycleSpeed() },
                    ),
                    jump = { diag("ui jump to ${it / 1000} s ${tag(shown.name)}"); playback.jump(shown.name, shown.uri!!, it) },
                    copy = {
                        diag("ui copy text ${tag(shown.name)}")
                        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(shown.name, text))
                        scope.launch { host.showSnackbar(ctx.getString(R.string.copied)) }
                    },
                    shareAudio = { diag("ui share audio ${tag(shown.name)}"); ctx.share("audio/mp4", stream = shown.uri) },
                    shareText = { diag("ui share text ${tag(shown.name)}"); ctx.share("text/plain", text = text) },
                    retry = retryTx,
                    redo = { diag("ui redo transcription ${tag(shown.name)}"); Tx.redo(ctx, shown.name); scope.launch { host.showSnackbar(ctx.getString(R.string.redo_started)) } },
                    delete = {
                        diag("ui delete ${tag(shown.name)}")
                        if (playback.current == shown.name) playback.release(save = false) // a position written now would outlive the recording
                        scope.launch {
                            val (gone, another) = withContext(Dispatchers.IO) { Library.delete(ctx, shown.uri!!, shown.name).let { it to (!it && Library.deletable(ctx, shown.name)) } }
                            if (gone) { detail = null; tick++ }
                            else if (another) { deleting = shown.name; consent.launch(IntentSenderRequest.Builder(Library.deleteRequest(ctx, shown.uri!!)).build()) } // another install's row
                            else host.showSnackbar(ctx.getString(R.string.delete_failed))
                        }
                    },
                ),
                backup = prefs.backup != null,
                tx = txView,
            )
        } else if (showSetup) SetupScreen(
            SetupState(perms, languages, keys.size, languagesChosen, both),
            SetupActions(
                close = { diag("ui guide closed"); setupOpen = false; skipped = true },
                perm = askPerm,
                appSettings = { diag("ui app settings"); ctx.appSettings() },
                setLanguages = { diag("ui languages $it"); prefs.languages = it; tick++ },
                addKey = { addKey(prefs, it); tick++; Tx.kick(ctx) },
                paste = paste,
                both = bothActions,
            ),
        ) else if (settings) SettingsScreen(
            SettingsState(
                perms, auto = auto, bubble = bubble, languages = languages,
                server = serverView,
                keys = keys,
                pending = remember(items) { pendingLines(items) },
                pauses = pauses,
                sync = syncState(syncWork),
                feed = Feed.events.collectAsStateWithLifecycle().value,
                ownName = ownName,
                both = both,
            ),
            SettingsActions(
                both = bothActions,
                back = { settings = false },
                openSetup = { diag("ui open guide"); setupOpen = true },
                perm = askPerm,
                autostart = { diag("ui autostart"); ctx.autostart() },
                appSettings = { diag("ui app settings"); ctx.appSettings() },
                setAuto = { diag("ui setting auto=$it"); auto = it; prefs.auto = it; tick++ },
                setBubble = { diag("ui setting bubble=$it"); bubble = it; prefs.bubble = it; GrabadorService.instance?.refresh() },
                setLanguages = { diag("ui languages $it"); prefs.languages = it; tick++ },
                setOwnName = { diag("ui own name set=${it.isNotBlank()}"); prefs.ownName = it; ownName = prefs.ownName },
                paste = paste, testServer = testServer,
                removeServer = { applyServer(null) },
                addKey = { addKey(prefs, it); tick++; Tx.kick(ctx) },
                removeKey = { i ->
                    diag("ui key removed ${keys.getOrNull(i)?.let { it.provider + " " + it.label }}")
                    prefs.geminiKeys = prefs.geminiKeys.filterIndexed { j, _ -> j != i }
                    tick++
                },
                shareConfig = {
                    val shared = SharedConfig(prefs.backup, prefs.geminiKeys)
                    diag("ui share configuration $shared")
                    ctx.share("text/plain", text = ctx.getString(R.string.cfg_share_text, ConfigLink.encode(shared)))
                },
                shareLog = {
                    diag("ui share log")
                    scope.launch {
                        val uri = withContext(Dispatchers.IO) { runCatching { FileProvider.getUriForFile(ctx, "${ctx.packageName}.logs", AppLog.combined(ctx)) }.onFailure { diag("log share failed", it) }.getOrNull() }
                        uri?.let { ctx.share("text/plain", stream = it) }
                    }
                },
            ),
        ) else HomeScreen(
            HomeState(
                live, pulse, GrabadorService.error,
                callsFix(accessibility, GrabadorService.connected, mic, phone, auto),
                server, engines, online, items, query, results, free, languages, languagesChosen,
                playback.current?.let { Playing(it, playing) { player.value } },
                tx = txView, saving = GrabadorService.saving, lastCopy = serverView?.lastCopy, both = both,
            ),
            HomeActions(
                start = {
                    diag("ui record pressed service=${GrabadorService.instance != null}")
                    GrabadorService.instance?.userStart()
                        ?: scope.launch { host.showSnackbar(ctx.getString(R.string.need_accessibility)) }
                },
                stop = { diag("ui stop pressed $it"); GrabadorService.instance?.userStop(it) },
                settings = { diag("ui open settings"); settings = true },
                setLanguages = { diag("ui languages $it"); prefs.languages = it; tick++ },
                fix = {
                    diag("ui fix $it")
                    when (it) {
                        Fix.Accessibility, Fix.Service -> ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        Fix.Mic -> ask.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                        Fix.Phone -> ask.launch(arrayOf(Manifest.permission.READ_PHONE_STATE))
                        Fix.Auto -> { auto = true; prefs.auto = true; tick++ }
                    }
                },
                play = { r -> diag("ui play ${tag(r.name)}"); r.uri?.let { playback.toggle(r.name, it) } },
                player = playerActions,
                closePlayer = { diag("ui player closed"); playback.release() },
                share = { diag("ui share audio ${tag(it.name)}"); ctx.share("audio/mp4", stream = it.uri) },
                retry = { diag("ui retry upload"); Sync.kick(ctx) },
                retryTx = retryTx,
                open = { diag("ui open ${tag(it.name)}"); detail = it.name },
                search = { query = it },
                both = { diag("ui open settings from both sides"); settings = true },
            ),
        )
        incoming?.let { c ->
            ImportDialog(c, prefs.backup, items.count { it.uri != null }, { clearLink(); pasted = null }) {
                val ok = c.forCurrent(prefs.backup)
                diag("ui configuration saved $ok")
                ok.server?.let(::applyServer)
                prefs.merge(SharedConfig(null, ok.gemini)) // the server went through applyServer, which also starts the sync
                tick++
                Tx.kick(ctx)
                scope.launch { host.showSnackbar(ctx.getString(R.string.cfg_saved)) }
                ok.server?.let { sv -> scope.launch { checking = true; check = test(sv); checking = false } } // the link is saved as it was confirmed, then the connection is checked and the cards say the result
            }
        }
        SnackbarHost(host, Modifier.align(Alignment.BottomCenter).systemBarsPadding())
    }
}

/**
 * True when one of the answers is a "no" Android will not ask about again: refused now, refused once [before] too (a first "no" is never final, and from Android 11 dismissing the dialog is a "no" that also
 * leaves the system's "show an explanation" off), and [rationale] still off.
 */
internal fun blocked(answers: Map<String, Boolean>, before: (String) -> Boolean, rationale: (String) -> Boolean) = answers.any { !it.value && before(it.key) && !rationale(it.key) }

/** Stores a pasted Gemini key ([classifyKey]); anything else is ignored (the dialog does not let it through). */
internal fun addKey(prefs: Prefs, text: String) {
    when (val k = classifyKey(text)) {
        null -> diag("ui key refused: not a Gemini key")
        else -> { prefs.geminiKeys = (prefs.geminiKeys + k).distinct(); diag("ui key added Gemini ${mask(k)}") }
    }
}

// shortcut: only the 300 newest rows read their text for the preview (a few KB each time the list reloads); older rows show none, raise it if the list grows past that
private const val PREVIEWS = 300

/** The list, read off the main thread: published recordings with marks, backup and transcription state, plus attempts that recorded nothing. */
private fun loadItems(ctx: Context, uploads: Uploads, url: String, previews: MutableMap<String, Pair<Long, String?>>): List<Item> {
    val marks = Marks(ctx)
    val bt = marks[Marks.BT]
    val ear = marks[Marks.EARPIECE]
    val recovered = marks[Marks.RECOVERED]
    val interrupted = marks[Marks.INTERRUPTED]
    val silentAll = marks[SILENT_ALL]
    val silentPart = marks[SILENT_PART]
    val tx = TxStates(ctx)
    val facts = Facts(ctx)
    val txInfos = TxInfos(ctx)
    val names = Library.contactNames(ctx)
    fun up(st: String?) = upState(st, url)
    val all = Library.list(ctx, 100_000)
    // the transcription queue, as the pass walks it: newest first, those without a text that are not being recorded
    val queue = all.filter { it.key !in Library.busy && !Tx.file(ctx, it.name).isFile }.withIndex().associate { (i, r) -> r.key to i + 1 }
    val recs = all.mapIndexed { i, r ->
        val p = parseName(r.name, r.added)
        val key = idOf(r.name) ?: r.name.take(19) // marks: id since 0.6, date and time before
        val text = Tx.file(ctx, r.name)
        val state = tx[r.key]
        val modified = if (text.isFile) text.lastModified() else 0L
        val silent = if (key in silentAll) SILENT_ALL else if (key in silentPart) SILENT_PART else null
        Item(
            r.uri, p.at, p.kind, p.number, r.durationMs, up(uploads[r.key]), key in bt, key in recovered, silent, key in interrupted,
            name = r.name, tx = if (text.isFile) TxState.Done else txState(state, Tx.running == r.key), earpiece = key in ear,
            textUp = if (text.isFile) up(uploads[Uploads.TEXT + r.key]) else null,
            since = r.added * 1000, textSince = if (text.isFile) text.lastModified() else 0,
            // read again only when the text file changed since the last load
            preview = if (i < PREVIEWS && text.isFile) previews[r.name]?.takeIf { it.first == modified }?.second
                ?: text.bufferedReader().use { f -> CharArray(1000).let { b -> f.read(b).takeIf { it > 0 }?.let { n -> previewOf(String(b, 0, n)) } } }.also { previews[r.name] = modified to it } else null,
            sizeBytes = r.size, fact = facts[r.key], txInfo = txInfos[r.key],
            upAt = confirmedAt(uploads[r.key], url), upSha = confirmed(uploads[r.key], url), who = p.number?.let { names[numberKey(it)] },
            wait = if (!text.isFile || state == "redo") txWait(state, tx[Tx.WHY + r.key], Tx.pieces(ctx, r.key)) else null,
            place = queue[r.key] ?: 0, queue = queue.size, key = r.key,
        )
    }
    val failed = marks[Marks.FAILED].mapNotNull { f ->
        val (ms, kind) = f.split('|').takeIf { it.size in 2..3 } ?: return@mapNotNull null
        val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms.toLongOrNull() ?: return@mapNotNull null), ZoneId.systemDefault())
        Item(null, at, kind, null, 0, Up.Pending, failWhy = f.split('|').getOrNull(2))
    }
    return (recs + failed).sortedByDescending { it.at }
}

/** What a backup receipt says about a recording for the server at [url]; without a server (empty [url]) nothing, whatever an earlier server left behind. */
internal fun upState(st: String?, url: String): Up = when {
    st == null || url.isEmpty() -> Up.Pending
    confirmed(st, url) != null -> Up.Done
    st.startsWith("conflict:") -> Up.Conflict
    st.startsWith("err:") -> Up.Failed(st.removePrefix("err:"))
    else -> Up.Pending // a receipt from another receiver or from before 0.6: uploaded again to this one
}

/** When the queued transcription pass will run, from WorkManager: only for a pass waiting with a real time (ENQUEUED: a backoff, the day's limit), null for none, a running one, or one waiting only for the network. */
internal fun nextRun(infos: List<androidx.work.WorkInfo>, now: Long = System.currentTimeMillis()): Long? =
    infos.firstOrNull { it.state == androidx.work.WorkInfo.State.ENQUEUED }?.nextScheduleTimeMillis?.takeIf { it in (now + 1) until Long.MAX_VALUE }

/** The backup worker as the server card says it: copying now, or the try it is on and when the next one runs (after a failed pass); null = nothing to say. */
internal fun syncState(infos: List<androidx.work.WorkInfo>, now: Long = System.currentTimeMillis()): SyncNow? = when {
    infos.any { it.state == androidx.work.WorkInfo.State.RUNNING } -> SyncNow(true)
    else -> infos.firstOrNull { it.state == androidx.work.WorkInfo.State.ENQUEUED && it.runAttemptCount > 0 }?.let { w -> SyncNow(false, w.runAttemptCount + 1, w.nextScheduleTimeMillis.takeIf { it in (now + 1) until Long.MAX_VALUE }) }
}
