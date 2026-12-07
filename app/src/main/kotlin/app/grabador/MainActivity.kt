package app.grabador

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.SharedPreferences
import android.media.MediaPlayer
import android.os.Environment
import android.os.StatFs
import app.grabador.ui.DetailActions
import app.grabador.ui.DetailScreen
import app.grabador.ui.PlayerActions
import app.grabador.ui.PlayerUi
import app.grabador.ui.Playing
import app.grabador.ui.skipTo
import app.grabador.ui.TxState
import app.grabador.ui.previewOf
import app.grabador.ui.txState
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.grabador.ui.AppTheme
import app.grabador.ui.Fix
import app.grabador.ui.HomeActions
import app.grabador.ui.HomeScreen
import app.grabador.ui.HomeState
import app.grabador.ui.Item
import app.grabador.ui.Engines
import app.grabador.ui.ImportDialog
import app.grabador.ui.KeyRow
import app.grabador.ui.Perm
import app.grabador.ui.Perms
import app.grabador.ui.ServerResult
import app.grabador.ui.ServerView
import app.grabador.ui.SetupActions
import app.grabador.ui.SetupScreen
import app.grabador.ui.SetupState
import app.grabador.ui.SettingsActions
import app.grabador.ui.SettingsScreen
import app.grabador.ui.SettingsState
import app.grabador.ui.Up
import app.grabador.ui.callsFix
import app.grabador.ui.needsSetup
import app.grabador.ui.parseName
import app.grabador.ui.pendingLines
import app.grabador.ui.serverState
import app.grabador.ui.verdict
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    /** A grabador://config link waiting for the person's answer; singleTop delivers a second one to [onNewIntent]. */
    private var link by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        diag("ui opened restored=${savedInstanceState != null}")
        enableEdgeToEdge()
        if (savedInstanceState == null) take(intent) // a recreated activity (rotation) must not ask again
        setContent { AppTheme(isSystemInDarkTheme()) { App(link) { link = null } } }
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

private fun Context.send(i: Intent) = try {
    startActivity(i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
} catch (_: Exception) {}

@Composable
private fun App(link: Uri?, clearLink: () -> Unit) {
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
    val playback = remember { Playback(ctx) }
    DisposableEffect(Unit) { onDispose { playback.release() } }
    val player by produceState(PlayerUi(), playback.current, playback.version) { // one read per action, and a read every 200 ms only while the sound runs
        while (playback.current != null) { value = playback.ui(); if (!value.playing) break; delay(200) }
    }
    val playerActions = PlayerActions(
        toggle = { playback.current?.let { diag("ui play/pause ${tag(it)}"); playback.toggle() } },
        seek = { diag("ui seek ${it / 1000} s"); playback.seek(it) },
        skip = { diag("ui skip ${it / 1000} s"); playback.skip(it) },
    )
    var auto by remember { mutableStateOf(prefs.auto) }
    var bubble by remember { mutableStateOf(prefs.bubble) }
    val uploads = remember { Uploads(ctx) }
    val host = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var deleting by remember { mutableStateOf<String?>(null) } // recording whose system delete dialog is open
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val name = deleting.also { deleting = null }
        diag("ui delete consent result=${res.resultCode}")
        if (name != null && res.resultCode == android.app.Activity.RESULT_OK) { Library.forget(ctx, name); detail = null; tick++ }
        else scope.launch { host.showSnackbar(ctx.getString(R.string.delete_failed)) }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        diag("ui permission answer ${res.entries.joinToString { "${it.key.substringAfterLast('.')}=${it.value}" }}")
        tick++; GrabadorService.instance?.refresh(); diagState(ctx, "permission answer")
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
        diagState(ctx, "screen resumed")
        onPauseOrDispose { playback.pause() } // leaving the app or turning the screen off stops the sound
    }

    BackHandler(settings) { settings = false }
    BackHandler(detail != null) { detail = null }

    val live = GrabadorService.live // the service owns the state, so opening the app mid-call shows it at once
    val saved = GrabadorService.saved
    val pulse = produceState(0L to 0f, live) {
        while (live != null) {
            value = (SystemClock.elapsedRealtime() - live.startedAt) to (GrabadorService.instance?.level ?: 0f)
            delay(100)
        }
    }

    val items by produceState(emptyList<Item>(), tick, saved) { value = withContext(Dispatchers.IO) { loadItems(ctx, uploads, prefs.backup?.url.orEmpty()) } }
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
    val keyCount = remember(tick) { prefs.geminiKeys.size + prefs.cfKeys.size }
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
    val ledger = remember { Ledger(ctx.getSharedPreferences("ledger", Context.MODE_PRIVATE)) }
    val keyTick by produceState(0, settings) { var n = 0; while (settings) { delay(5000); value = ++n } } // the ledger changes from workers without a prefs listener: statuses re-read while Settings is open
    val engines = remember(tick) { Engines(prefs.geminiKeys.size, prefs.cfKeys.size) }
    val languages = remember(tick) { prefs.languages }
    val languagesChosen = remember(tick) { prefs.languagesChosen }
    val keys = remember(tick, keyTick) {
        prefs.geminiKeys.map { KeyRow(mask(it), "Gemini", geminiStatus(ledger, it)) } + prefs.cfKeys.map { KeyRow(mask(it.account), "Cloudflare", cloudflareStatus(ledger, it)) }
    }
    val fromLink = remember(link) { link?.let { ConfigLink.decode(it.encodedFragment) } }
    val incoming = fromLink ?: pasted
    LaunchedEffect(link) { if (link != null && fromLink == null) { clearLink(); host.showSnackbar(ctx.getString(R.string.cfg_import_bad)) } }

    Box {
        if (shown != null) {
            val text = remember(shown.name, tick, saved) { Tx.text(ctx, shown.name)?.let(::tidy) } // older texts have spaced stamps and tags
            DetailScreen(
                shown, text, place(shown.number), if (playback.current == shown.name) player else PlayerUi(),
                DetailActions(
                    back = { detail = null },
                    player = if (playback.current == shown.name) playerActions else PlayerActions( // not loaded yet: the bar loads it and plays from where it was pointed
                        toggle = { diag("ui play ${tag(shown.name)}"); playback.toggle(shown.name, shown.uri!!) },
                        seek = { diag("ui seek ${it / 1000} s ${tag(shown.name)}"); playback.jump(shown.name, shown.uri!!, it) },
                        skip = { diag("ui skip ${it / 1000} s ${tag(shown.name)}"); playback.jump(shown.name, shown.uri!!, skipTo(0, it, shown.durationMs)) },
                    ),
                    jump = { diag("ui jump to ${it / 1000} s ${tag(shown.name)}"); playback.jump(shown.name, shown.uri!!, it) },
                    copy = {
                        diag("ui copy text ${tag(shown.name)}")
                        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(shown.name, text))
                        scope.launch { host.showSnackbar(ctx.getString(R.string.copied)) }
                    },
                    shareAudio = { diag("ui share audio ${tag(shown.name)}"); ctx.send(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("audio/mp4").putExtra(Intent.EXTRA_STREAM, shown.uri), null)) },
                    shareText = { diag("ui share text ${tag(shown.name)}"); ctx.send(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) },
                    retry = { diag("ui retry transcription ${tag(shown.name)}"); Tx.now(ctx) },
                    redo = { diag("ui redo transcription ${tag(shown.name)}"); Tx.redo(ctx, shown.name); scope.launch { host.showSnackbar(ctx.getString(R.string.redo_started)) } },
                    delete = {
                        diag("ui delete ${tag(shown.name)}")
                        if (playback.current == shown.name) playback.release()
                        scope.launch {
                            if (withContext(Dispatchers.IO) { Library.delete(ctx, shown.uri!!, shown.name) }) { detail = null; tick++ }
                            else if (Library.deletable(ctx, shown.name)) { deleting = shown.name; consent.launch(IntentSenderRequest.Builder(Library.deleteRequest(ctx, shown.uri!!)).build()) } // another install's row
                            else host.showSnackbar(ctx.getString(R.string.delete_failed))
                        }
                    },
                ),
                backup = prefs.backup != null, engines = engines,
            )
        } else if (showSetup) SetupScreen(
            SetupState(perms, languages, keys.size, languagesChosen),
            SetupActions(
                close = { diag("ui guide closed"); setupOpen = false; skipped = true },
                perm = askPerm,
                appSettings = { diag("ui app settings"); ctx.appSettings() },
                setLanguages = { diag("ui languages $it"); prefs.languages = it; tick++ },
                addKey = { addKey(prefs, it); tick++; Tx.kick(ctx) },
                paste = paste,
            ),
        ) else if (settings) SettingsScreen(
            SettingsState(
                perms, auto = auto, bubble = bubble, languages = languages,
                server = serverView,
                keys = keys,
                pending = remember(items) { pendingLines(items) },
            ),
            SettingsActions(
                back = { settings = false },
                openSetup = { diag("ui open guide"); setupOpen = true },
                perm = askPerm,
                autostart = { diag("ui autostart"); ctx.autostart() },
                appSettings = { diag("ui app settings"); ctx.appSettings() },
                setAuto = { diag("ui setting auto=$it"); auto = it; prefs.auto = it; tick++ },
                setBubble = { diag("ui setting bubble=$it"); bubble = it; prefs.bubble = it; GrabadorService.instance?.refresh() },
                setLanguages = { diag("ui languages $it"); prefs.languages = it; tick++ },
                paste = paste, testServer = testServer,
                removeServer = { applyServer(null) },
                addKey = { addKey(prefs, it); tick++; Tx.kick(ctx) },
                removeKey = { i ->
                    diag("ui key removed ${keys.getOrNull(i)?.let { it.provider + " " + it.label }}")
                    if (i < prefs.geminiKeys.size) prefs.geminiKeys = prefs.geminiKeys.filterIndexed { j, _ -> j != i }
                    else prefs.cfKeys = prefs.cfKeys.filterIndexed { j, _ -> j != i - prefs.geminiKeys.size }
                    tick++
                },
                shareConfig = {
                    val shared = SharedConfig(prefs.backup, prefs.geminiKeys, prefs.cfKeys)
                    diag("ui share configuration $shared")
                    ctx.send(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ctx.getString(R.string.cfg_share_text, ConfigLink.encode(shared))), null))
                },
                shareLog = {
                    diag("ui share log")
                    scope.launch {
                        val uri = withContext(Dispatchers.IO) { runCatching { FileProvider.getUriForFile(ctx, "${ctx.packageName}.logs", AppLog.combined(ctx)) }.onFailure { diag("log share failed", it) }.getOrNull() }
                        uri?.let { ctx.send(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, it).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)) }
                    }
                },
            ),
        ) else HomeScreen(
            HomeState(
                live, pulse, GrabadorService.error,
                callsFix(accessibility, GrabadorService.connected, mic, phone, auto),
                server, engines, online, items, query, results, free, languages, languagesChosen,
                playback.current?.let { Playing(it, player) },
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
                share = { diag("ui share audio ${tag(it.name)}"); ctx.send(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("audio/mp4").putExtra(Intent.EXTRA_STREAM, it.uri), null)) },
                retry = { diag("ui retry upload"); Sync.kick(ctx) },
                retryTx = { diag("ui retry transcription"); Tx.now(ctx) },
                open = { diag("ui open ${tag(it.name)}"); detail = it.name },
                search = { query = it },
            ),
        )
        incoming?.let { c ->
            ImportDialog(c, prefs.backup, items.count { it.uri != null }, { clearLink(); pasted = null }) {
                val ok = c.forCurrent(prefs.backup)
                diag("ui configuration saved $ok")
                ok.server?.let(::applyServer)
                prefs.merge(SharedConfig(null, ok.gemini, ok.cf)) // the server went through applyServer, which also starts the sync
                tick++
                Tx.kick(ctx)
                scope.launch { host.showSnackbar(ctx.getString(R.string.cfg_saved)) }
                ok.server?.let { sv -> scope.launch { checking = true; check = test(sv); checking = false } } // the link is saved as it was confirmed, then the connection is checked and the cards say the result
            }
        }
        SnackbarHost(host, Modifier.align(Alignment.BottomCenter).systemBarsPadding())
    }
}

/** Stores a pasted key under its provider, recognised from the format ([classifyKey]); anything else is ignored (the dialog does not let it through). */
internal fun addKey(prefs: Prefs, text: String) {
    when (val k = classifyKey(text)) {
        is Pasted.Gemini -> { prefs.geminiKeys = (prefs.geminiKeys + k.key).distinct(); diag("ui key added Gemini ${mask(k.key)}") }
        is Pasted.Cloudflare -> { prefs.cfKeys = (prefs.cfKeys + k.key).distinct(); diag("ui key added Cloudflare ${mask(k.key.account)}") }
        null -> diag("ui key refused: not a Gemini or Cloudflare key")
    }
}

// shortcut: only the 300 newest rows read their text for the preview (a few KB each time the list reloads); older rows show none, raise it if the list grows past that
private const val PREVIEWS = 300

/** The list, read off the main thread: published recordings with marks, backup and transcription state, plus attempts that recorded nothing. */
private fun loadItems(ctx: Context, uploads: Uploads, url: String): List<Item> {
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
    fun up(st: String?) = upState(st, url)
    val recs = Library.list(ctx, 100_000).mapIndexed { i, r ->
        val p = parseName(r.name, r.added)
        val key = idOf(r.name) ?: r.name.take(19) // marks: id since 0.6, date and time before
        val text = Tx.file(ctx, r.name)
        val silent = if (key in silentAll) SILENT_ALL else if (key in silentPart) SILENT_PART else null
        Item(
            r.uri, p.at, p.kind, p.number, r.durationMs, up(uploads[r.key]), key in bt, key in recovered, silent, key in interrupted,
            name = r.name, tx = if (text.isFile) TxState.Done else txState(tx[r.key], Tx.running == r.key), earpiece = key in ear,
            textUp = if (text.isFile) up(uploads[Uploads.TEXT + r.key]) else null,
            since = r.added * 1000, textSince = if (text.isFile) text.lastModified() else 0,
            preview = if (i < PREVIEWS && text.isFile) text.bufferedReader().use { f -> CharArray(1000).let { b -> f.read(b).takeIf { it > 0 }?.let { n -> previewOf(String(b, 0, n)) } } } else null,
            sizeBytes = r.size, fact = facts[r.key], txInfo = txInfos[r.key],
            upAt = confirmedAt(uploads[r.key], url), upSha = confirmed(uploads[r.key], url),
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

/**
 * The app's one player: a platform MediaPlayer for the recording [current] (by name), created on first Play, released when another recording is played, the bar is closed or the app goes away
 * (https://developer.android.com/reference/android/media/MediaPlayer: "You must call release() once you have finished"). [version] changes on every action so the screen re-reads [ui].
 */
private class Playback(private val ctx: Context) {
    private var mp: MediaPlayer? = null
    var current by mutableStateOf<String?>(null)
        private set
    var version by mutableIntStateOf(0)
        private set

    /** Where the player is; a player in the Error state throws, and the screen polls this on the main thread. */
    fun ui() = runCatching { mp?.let { PlayerUi(it.isPlaying, it.currentPosition.toLong(), it.duration.toLong()) } }.getOrNull() ?: PlayerUi()

    /** Play or pause the loaded recording. */
    fun toggle() { mp?.let { if (it.isPlaying) it.pause() else it.start() }; version++ }

    /** Play or pause [name]; another recording replaces the one loaded. */
    fun toggle(name: String, uri: Uri) { if (load(name, uri)) toggle() }

    /** Play [name] from [ms] (a tap on a stamp of its text). */
    fun jump(name: String, uri: Uri, ms: Long) {
        if (!load(name, uri)) return
        mp?.let { it.seekTo(ms.toInt()); if (!it.isPlaying) it.start() }
        version++
    }

    fun seek(ms: Long) { mp?.seekTo(ms.toInt()); version++ }

    fun skip(deltaMs: Long) { mp?.let { it.seekTo(skipTo(it.currentPosition.toLong(), deltaMs, it.duration.toLong()).toInt()) }; version++ }

    fun pause() { mp?.takeIf { it.isPlaying }?.pause(); version++ }

    fun release() { mp?.release(); mp = null; current = null; version++ }

    /** [name] is the loaded recording (loading it when it is not); false when Android could not open it. */
    private fun load(name: String, uri: Uri): Boolean {
        if (current == name && mp != null) return true
        release()
        val p = runCatching { MediaPlayer.create(ctx, uri) }.onFailure { diag("player cannot open ${tag(name)}", it) }.getOrNull() ?: return false.also { diag("player cannot open ${tag(name)}") }
        p.setOnCompletionListener { version++ }
        p.setOnErrorListener { _, what, extra -> diag("player error $what/$extra ${tag(name)}"); release(); true }
        mp = p; current = name
        return true
    }
}
