package app.grabador

import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.media.AudioManager
import android.net.*
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.*
import android.provider.Settings
import app.grabador.ui.Issue
import app.grabador.ui.oneSide
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

// «Grabar los dos lados»: the setup, the start and the end of the call audio process ([CallAudioProcess]). Pure decisions first, tested in BothSidesTest.

/** What is true about it right now. [refused]: the phone would not give the app its permission; [askedHere]: this Wi-Fi is not allowed for wireless debugging (Android asks), [resting]: it may only not have been ready, and is tried once more ([Asked]); [usbData]: a USB mode that stops adbd at every screen lock; [old]: the process is from before the app was updated: phone calls go on, the rest waits for a Wi-Fi; [net]: it can copy internet calls; [proven]: the last phone call judged did give its sound; [lost]: it has worked on this phone and is known to be gone now. */
data class BothFacts(
    val on: Boolean = false, val perms: Boolean = true, val wifi: Boolean = true, val developer: Boolean = false, val usb: Boolean = false, val wireless: Boolean = false,
    val paired: Boolean = false, val granted: Boolean = false, val refused: Boolean = false, val askedHere: Boolean = false, val resting: Boolean = false, val usbData: Boolean = false,
    val autostart: Boolean = true, val alive: Boolean = false, val starting: Boolean = false, val deaf: Boolean = false, val old: Boolean = false, val net: Boolean = false, val proven: Boolean = false, val lost: Boolean = false,
) {
    fun all() = mapOf(
        "on" to on, "perms" to perms, "wifi" to wifi, "developer" to developer, "usb" to usb, "wireless" to wireless, "paired" to paired, "granted" to granted, "refused" to refused, "asked_here" to askedHere, "resting" to resting, "usb_data" to usbData,
        "autostart" to autostart, "alive" to alive, "starting" to starting, "deaf" to deaf, "old" to old, "net" to net, "proven" to proven, "lost" to lost,
    )
}

/**
 * Wireless debugging that would not stay on: Android puts the switch back both when it has to ask about this Wi-Fi and when the Wi-Fi is not ready (a phone just started), and an app cannot
 * tell which. So one failure rests [REST_MS] and is tried again; the second one on the same connection means the question.
 */
class Asked<N : Any>(private val now: () -> Long) {
    private var net: N? = null
    private var times = 0
    private var at = 0L
    @Synchronized fun failed(n: N?, sure: Boolean = false) { if (n != net) times = 0; net = n; times = if (sure) 2 else times + 1; at = now() }
    @Synchronized fun here(n: N?) = n != null && n == net && times >= 2
    @Synchronized fun resting(n: N?) = n != null && n == net && times == 1 && now() - at < REST_MS
    @Synchronized fun clear() { net = null; times = 0 }
    companion object { const val REST_MS = 30_000L }
}

/** The debugging switches still on once it is switched off, for the warning about banking apps: they were on before, or the app was not allowed to turn them off (a setup left half done). */
enum class Stays { Usb, Wireless, Both }

fun stays(on: Boolean, used: Boolean, usb: Boolean, wireless: Boolean): Stays? = if (on || !used) null else if (usb && wireless) Stays.Both else if (usb) Stays.Usb else if (wireless) Stays.Wireless else null

/** The setup, in order; each one is checked, only [Autostart] is the person's word (no app can read it). */
enum class BothStep { Perms, Wifi, Developer, Usb, Wireless, Code, Security, Network, UsbMode, Autostart }

/** The step that is missing, null = none. Once paired the app switches the debugging settings itself, so they stop being steps. */
fun bothStep(f: BothFacts): BothStep? = when {
    !f.perms -> BothStep.Perms
    !f.paired -> when {
        !f.wifi -> BothStep.Wifi
        !f.developer && !f.usb && !f.wireless -> BothStep.Developer
        !f.usb -> BothStep.Usb
        !f.wireless -> BothStep.Wireless
        else -> BothStep.Code
    }
    !f.granted && f.refused -> if (f.wifi && !f.wireless) BothStep.Wireless else BothStep.Security // without its permission the app cannot switch it on
    !f.wifi && !f.alive -> BothStep.Wifi
    f.askedHere -> BothStep.Network
    f.usbData -> BothStep.UsbMode
    !f.autostart -> BothStep.Autostart
    else -> null
}

/** What the screens say. [Ready]: the next call has both sides. [Deaf]: the process runs but this phone gave it only silence, or refused, in several calls. */
enum class BothState { Off, Setup, Starting, Ready, Deaf, NeedsWifi, Down }

fun bothState(f: BothFacts): BothState = when {
    !f.on -> BothState.Off
    f.alive -> if (f.deaf) BothState.Deaf else BothState.Ready
    f.starting -> BothState.Starting
    !f.paired -> BothState.Setup
    !f.wifi -> BothState.NeedsWifi
    bothStep(f).let { it != null && it != BothStep.Autostart && it != BothStep.UsbMode } -> BothState.Setup
    else -> BothState.Down
}

/**
 * Whether to start the process now. A Wi-Fi Android asked about is not tried again by itself: each try would put the question on the screen. [canSwitch]: the app may turn
 * wireless debugging on, or it is on. A process that runs is left alone, but for one of an older version of the app, and for a person asking to look again at what only a
 * shell session can read: the permission the phone refused, the USB mode.
 */
fun startNow(f: BothFacts, canSwitch: Boolean, byHand: Boolean): Boolean = f.on && f.paired && f.wifi && canSwitch && (!f.alive || f.old || (byHand && (!f.granted || f.usbData))) && (byHand || (!f.askedHere && !f.resting))

/** The wait before the next try after [fails] failed ones in a row, null = the 15-minute check, a new Wi-Fi or opening the app do it. */
fun retryWait(fails: Int): Long? = longArrayOf(30_000, 120_000, 300_000).getOrNull(fails - 1)

/** What the shell session told, one `name=value` a line. */
fun said(lines: String, name: String): String? = lines.lines().firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.trim()

/** `dumpsys usb` names the functions the phone switches on when unlocked: any data one restarts adbd, and the process with it, at every lock and unlock of a phone with a PIN. */
fun usbData(line: String?): Boolean = line != null && Regex("MTP|PTP|RNDIS|MIDI|NCM", RegexOption.IGNORE_CASE).containsMatchIn(line)

/** Consecutive recordings in which the call source stayed silent, after one more ([deaf] = this one too; neither [heard] nor deaf = it says nothing). */
fun deafCalls(before: Int, heard: Boolean, deaf: Boolean) = if (heard) 0 else if (deaf) before + 1 else before
const val DEAF_CALLS = 3

internal object Both : CallAudio {
    private const val ADB = Settings.Global.ADB_ENABLED
    private const val DEVELOPER = Settings.Global.DEVELOPMENT_SETTINGS_ENABLED
    private const val WIRELESS = "adb_wifi_enabled" // Settings.Global.ADB_WIFI_ENABLED, hidden: the switch «Depuración inalámbrica»
    private const val PAIRING_TIME = "adb_allowed_connection_time" // hidden too: ms a pairing lasts, 7 days when unset, 0 = no end (AdbDebuggingManager.getAllowedConnectionTime)
    private const val LATE = "late" // the app asked for wireless debugging and has not turned it off yet: it is on, or Android has the question on the screen
    private const val PENDING = "pending" // the start of the phone (BOOT_COUNT) in which Android's question was left without an answer: it may still get one, where the switch would not show it ([held])
    private const val HOME = "grabador_adb_home" // «Depuración inalámbrica siempre en casa»; among Android's settings so that adb can switch it too: settings put global grabador_adb_home 1
    private const val HOMES = "homes" // the access points where wireless debugging was allowed; Android keeps its own list by the same, and asks on any other
    private const val PAIRING = "_adb-tls-pairing._tcp"
    private const val LOG = "/data/local/tmp/grabador_call.log"

    private lateinit var app: Context
    private val sp get() = app.getSharedPreferences("both", Context.MODE_PRIVATE) // Android keeps one instance
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "grabador-both").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    /** Bumped at every change the screens show. */
    val changes = MutableStateFlow(0)
    @Volatile private var up = false
    @Volatile private var old = false
    @Volatile private var net = false
    @Volatile private var starting = false
    private val asked = Asked<Network>(SystemClock::elapsedRealtime)
    @Volatile private var fails = 0
    @Volatile private var gone = 0L // since when the process is known not to be there (elapsedRealtime), 0 = it is, or nobody has looked yet
    private var search: NsdManager.DiscoveryListener? = null
    @Volatile private var asking = false // the notification with the code field is out

    fun init(c: Context) {
        app = c.applicationContext
        val late = object : ContentObserver(main) { override fun onChange(self: Boolean) = lateYes() }
        runCatching { app.contentResolver.registerContentObserver(Settings.Global.getUriFor(WIRELESS), false, late) }.onFailure { diag("both: no watch on wireless debugging", it) }
        if (pending) kick("app start")
        lateYes() // answered while the app was not running, or the app ended in the middle of a start
    }

    /**
     * Android's question about the Wi-Fi can be answered long after the app stopped waiting, and the answer turns wireless debugging on. It was the app that caused it ([LATE]), so the app
     * uses it when it still needs it and turns it off again, also when the feature was switched off meanwhile. A question left unanswered
     * can cost the person one switch-on of their own: rather that than debugging left open. Where the switch does not move ([held]) every look tries the server instead ([lateServer]).
     */
    private fun lateYes() {
        if (!flag(LATE) || !setting(WIRELESS)) return
        io.execute {
            if (!flag(LATE) || !setting(WIRELESS)) return@execute // a start of the app's own, over by now
            note("wireless debugging is on since the app asked for it")
            asked.clear()
            if (flag("on")) start("allowed", byHand = false)
            if (flag(LATE) && setting(WIRELESS)) set(WIRELESS, 0) // a start that leaves it on for good ([home]) has taken the note away
            atHome()
            changed()
        }
    }

    private fun flag(k: String) = sp.getBoolean(k, false)
    private fun put(k: String, v: Boolean) { sp.edit().putBoolean(k, v).apply(); changed() }
    private fun changed() = changes.update { it + 1 }
    private fun setting(k: String) = runCatching { Settings.Global.getInt(app.contentResolver, k, 0) > 0 }.getOrDefault(false)
    /**
     * From Android 17 the switch may stay on where the Wi-Fi is not allowed, with the question on the screen and no server, and a late yes starts the server without touching the switch
     * (AdbDebuggingManager, MSG_ADBDWIFI_ENABLE and MSG_ADBWIFI_ALLOW with allowAdbWifiReconnect). So there the switch says nothing and only the server's answer is a yes.
     */
    private val held get() = Build.VERSION.SDK_INT >= 37
    private fun canWrite() = app.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
    private val xiaomi get() = Build.MANUFACTURER.equals("xiaomi", ignoreCase = true)

    /** False when Android refuses; one the app itself turns on is noted, to be turned off with the switch. */
    private fun set(k: String, v: Int): Boolean = runCatching {
        if (v == 1 && !setting(k)) own(k)
        if (k == WIRELESS && v == 0 && setting(k)) sp.edit().remove(LATE).apply() // off again after having been on: nothing of ours is pending
        Settings.Global.putInt(app.contentResolver, k, v)
    }.onFailure { note("$k=$v refused: ${AppLog.why(it)}") }.getOrDefault(false)

    private fun own(k: String) = sp.edit().putStringSet("own", sp.getStringSet("own", emptySet())!! + k).apply()

    @Suppress("DEPRECATION") // a VPN hides the Wi-Fi from activeNetwork, and any joined Wi-Fi will do, with internet or not
    private fun wifi(): Network? = app.getSystemService(ConnectivityManager::class.java).run { allNetworks.firstOrNull { n -> getNetworkCapabilities(n)?.run { hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !hasTransport(NetworkCapabilities.TRANSPORT_VPN) } == true } }

    fun facts(): BothFacts {
        val w = wifi()
        val yes = setting(WIRELESS) && !held // on = the question was answered with a yes
        return BothFacts(
            flag("on"), accessibilityOn(app) && (Build.VERSION.SDK_INT < 33 || app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED),
            w != null, setting(DEVELOPER), setting(ADB), setting(WIRELESS), flag("paired"), canWrite() || flag("granted"), flag("refused"),
            asked.here(w) && !yes, asked.resting(w) && !yes,
            flag("usb_data"), !xiaomi || flag("autostart"), up, starting, deaf, old, net, flag("proven"), gone != 0L && (flag("ran") || flag("proven")), // «ran» is new in 2.0.1
        )
    }

    val on get() = flag("on")

    /** Everything known about it, for the log: [facts], what they lead to and what is on disk; of what is stored as text only what is named here. */
    fun all(): Map<String, Any?> = facts().let { f ->
        mapOf("state" to bothState(f), "step" to bothStep(f), "facts" to f.all(), "saved" to sp.all.filterValues { it is Boolean || it is Number }, "own" to sp.getStringSet("own", null), "home" to home, "homes" to homes.size, "boot" to boots(), "fails" to fails, "gone_since" to gone, "asking" to asking, "pending" to pending)
    }

    private fun note(msg: String) = diag("both: $msg") { all() }

    /** Switched off, but the process did not end: it hangs, and only a restart of the phone ends it. */
    val stuck get() = !flag("on") && sp.getInt("stuck", -1) == boots()
    private fun boots() = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0)

    val stays get() = stays(flag("on"), flag("used"), setting(ADB), setting(WIRELESS))

    // --- wireless debugging at home ---

    var home: Boolean
        get() = setting(HOME)
        set(v) { set(HOME, if (v) 1 else 0); changed(); kick("home switch") }

    private val homes get() = sp.getStringSet(HOMES, emptySet())!!
    /** The access point as the process tells it; null = no process, one of before 2.5.3, or no Wi-Fi. */
    private fun here() = CallLink.say(sp.getInt("port", 0), sp.getString("token", null).orEmpty(), CallWire.WIFI)?.line?.ifEmpty { null }
    private fun learn(id: String) { if (id !in homes) { sp.edit().putStringSet(HOMES, homes + id).apply(); note("a Wi-Fi where wireless debugging is allowed") } }

    /**
     * With the switch on: where wireless debugging was allowed it is put on again. No other Wi-Fi is touched: there Android would put its question on the screen.
     * shortcut: a Wi-Fi allowed for once only is learned too: the next time there Android asks, and it is forgotten.
     */
    private fun atHome() {
        if (!home || !canWrite() || wifi() == null || GrabadorService.live != null) return
        val id = here() ?: return
        if (setting(WIRELESS)) {
            if (held || id in homes) return // [held]: on says nothing there, only a start learns it
            Thread.sleep(2_000) // on a Wi-Fi it does not know Android switches it off at once: only one that stays counts
            if (setting(WIRELESS) && here() == id) learn(id)
        } else if (id in homes) {
            set(WIRELESS, 1)
            if (held) return
            Thread.sleep(2_000)
            if (!setting(WIRELESS)) { sp.edit().putStringSet(HOMES, homes - id).apply(); note("Android asked on a Wi-Fi taken for allowed: forgotten") }
        }
    }

    // --- the recorder's side: any thread but the main one ---

    private fun ping(timeoutMs: Int = 2_000) = CallLink.say(sp.getInt("port", 0), sp.getString("token", null).orEmpty(), CallWire.PING, timeoutMs)

    private val deaf get() = sp.getInt("deaf", 0) >= DEAF_CALLS
    override fun alive() = !deaf && refresh(500) // asked while the microphone records: a process that hangs must not hold it up

    private fun refresh(timeoutMs: Int = 2_000): Boolean {
        val said = if (flag("on") && sp.getInt("port", 0) > 0) ping(timeoutMs) else null
        val now = Triple(said != null, said != null && said.version < CallWire.VERSION, said != null && CallWire.NET in said.line)
        if (now != Triple(up, old, net)) {
            up = now.first; old = now.second; net = now.third
            if (up) { sp.edit().putBoolean("ran", true).apply(); back() }
            note("call audio process ${if (up) "answers version=${said?.version} internet=$net" else "does not answer"}"); changed()
        }
        return up
    }

    /** Nothing is missing any more: the notice goes, and the next loss has its own. */
    private fun back() { gone = 0; sp.edit().remove("told").apply(); notices().cancel(LOST) }

    private val tellLater = Runnable { io.execute(::tell) }

    /** The notification that calls have only the microphone: once for each loss or restart, not before [GRACE_MS] (at home it comes back by itself in less), and never over a call. */
    private fun tell() {
        val what = oneSide(facts()) ?: return
        if (SystemClock.elapsedRealtime() - gone < GRACE_MS || main.hasCallbacks(again) || sp.getInt("told", -1) == boots()) return // or about to be tried once more
        if (!GrabadorService.connected || !Prefs(app).auto) return // no call is recorded at all: that has its own notice
        if (GrabadorService.live != null || app.getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL) return // the next look says it
        if (Alert.post(app, LOST, R.string.issue_side, when (what) { Issue.SideWifi -> R.string.side_wifi; Issue.SideStep -> R.string.side_step; else -> R.string.side_fix }, Intent(app, MainActivity::class.java))) { sp.edit().putInt("told", boots()).apply(); note("told that calls have one side") }
    }

    override fun far(): CallLink? {
        if (!flag("on") || !refresh(500) || !net) return null
        val (link, line) = CallLink.open(sp.getInt("port", 0), sp.getString("token", null).orEmpty(), CallWire.FAR)
        note("internet call ${line ?: "process not there"}")
        return link
    }

    override fun open(): CallLink? {
        if (!flag("on") || deaf) return null
        val (link, line) = CallLink.open(sp.getInt("port", 0), sp.getString("token", null).orEmpty())
        note("call audio ${line ?: "process not there"}")
        if (line != null && line != CallWire.OK && line != "busy") refused = true
        return link
    }

    @Volatile private var refused = false // the process was there and the phone did not let it open the call, in this recording

    /** A recording ended: what it says about this phone's calls. A refusal says as much as silence, and like it counts only in a call of some length. */
    fun judged(r: Route) {
        val before = sp.getInt("deaf", 0)
        val bad = r.deaf || (refused && !r.heard)
        refused = false
        val n = deafCalls(before, r.heard, bad && r.long)
        if (n != before || (r.heard || bad) && r.heard != flag("proven")) {
            sp.edit().putInt("deaf", n).putBoolean("proven", if (bad) false else r.heard || flag("proven")).apply()
            note("calls without their audio in a row=$n heard=${r.heard} refused_or_silent=$bad"); changed()
        }
    }

    /** Opens the call's audio for a moment: null = no process, [CallWire.OK], or what the phone said. */
    private fun tryOpen(): String? = CallLink.open(sp.getInt("port", 0), sp.getString("token", null).orEmpty()).let { (link, line) ->
        link?.run { val n = read(ByteArray(4096)); end(1_000); if (n > 0) CallWire.OK else "open but $why" } ?: line
    }

    /** Diagnóstico › Comprobar: can the process open the call's audio now, and the copy of an internet call? [done] gets its answers on the main thread; null = no process. Not during a call: two captures at once can cost the recording a side. */
    fun check(done: (String?, String?) -> Unit) = io.execute {
        sp.edit().remove("deaf").apply() // a person asking is a reason to try the calls again
        val answer = if (GrabadorService.live != null) "busy" else tryOpen()
        refresh()
        val copy = if (answer == null || answer == "busy") null else if (old && Build.VERSION.SDK_INT >= 34) "old" else if (!net) "not on this Android" else CallLink.open(sp.getInt("port", 0), sp.getString("token", null).orEmpty(), CallWire.FAR).let { (link, line) -> link?.end(1_000); line }
        note("check calls=$answer internet=$copy")
        changed()
        main.post { done(answer, copy) }
    }

    // --- setup ---

    /** The switch, on: remembers what was off, so that only that is turned off again, and waits for the pairing code. */
    fun begin() {
        note("switched on developer=${setting(DEVELOPER)} usb=${setting(ADB)} wireless=${setting(WIRELESS)}")
        for (k in listOf(DEVELOPER, ADB, WIRELESS)) if (!setting(k)) own(k)
        sp.edit().putBoolean("on", true).putBoolean("used", true).remove("deaf").remove("stuck").apply()
        asked.clear()
        look("switched on")
    }

    fun autostartDone() = put("autostart", true)

    /** The app is on screen or a step was pressed: what changed meanwhile is read again and the next thing done. [byHand] also asks Android again about this Wi-Fi. */
    fun look(why: String, byHand: Boolean = false) {
        if (flag("on") && !flag("paired")) listen() else kick(why, byHand)
        changed()
    }

    /** Waits for the phone's own pairing service (it exists only while the code is on screen) and then posts the notification that takes the code. */
    @Suppress("DEPRECATION") // resolveService: its replacement needs API 34
    @Synchronized private fun listen() {
        if (search != null) return
        val nsd = app.getSystemService(NsdManager::class.java) ?: return
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) { note("waiting for the pairing code screen") }
            override fun onStartDiscoveryFailed(type: String, code: Int) { note("cannot look for the code screen: $code"); forget(this) }
            override fun onDiscoveryStopped(type: String) {}
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceLost(s: NsdServiceInfo) { note("the code screen closed"); if (asking) { asking = false; notices().cancel(NOTICE) } }
            override fun onServiceFound(s: NsdServiceInfo) = nsd.resolveService(s, object : NsdManager.ResolveListener {
                override fun onResolveFailed(s: NsdServiceInfo, code: Int) { note("the code screen could not be read: $code") }
                override fun onServiceResolved(s: NsdServiceInfo) {
                    fun plain(a: InetAddress?) = a?.hostAddress?.substringBefore('%')
                    val own = runCatching { NetworkInterface.getNetworkInterfaces().asSequence().flatMap { it.inetAddresses.asSequence() }.any { plain(it) == plain(s.host) } }.getOrDefault(false) // another phone of this Wi-Fi may be pairing too
                    note("code screen found own=$own")
                    if (own && !flag("paired")) askCode(s.port)
                }
            })
        }
        search = l
        runCatching { nsd.discoverServices(PAIRING, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { diag("both: discovery failed", it); search = null }
    }

    @Synchronized private fun forget(l: NsdManager.DiscoveryListener?) { if (l == null || search === l) search = null }
    @Synchronized private fun stopListening() { search?.let { runCatching { app.getSystemService(NsdManager::class.java).stopServiceDiscovery(it) } }; forget(null) }

    private const val NOTICE = 5
    private const val LOST = 6
    private const val GRACE_MS = 120_000L
    private const val CHANNEL = "both"
    private fun notices() = app.getSystemService(NotificationManager::class.java)

    private fun notice(title: Int, body: Int, build: Notification.Builder.() -> Unit = {}) {
        notices().createNotificationChannel(NotificationChannel(CHANNEL, app.getString(R.string.both_title), NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null); setShowBadge(false) })
        val open = PendingIntent.getActivity(app, 3, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        runCatching {
            notices().notify(NOTICE, Notification.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_rec).setContentTitle(app.getString(title)).setContentText(app.getString(body))
                .setStyle(Notification.BigTextStyle().bigText(app.getString(body))).setContentIntent(open).setAutoCancel(true).apply(build).build())
        }.onFailure { diag("both: notification refused", it) }
    }

    private fun askCode(port: Int) = notice(R.string.both_code_title, R.string.both_code_body) {
        asking = true
        // mutable: the system writes the typed code into it; explicit, to a receiver no other app can call
        val reply = PendingIntent.getBroadcast(app, 0, Intent(app, CodeReceiver::class.java).putExtra(CodeReceiver.PORT, port), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        addAction(Notification.Action.Builder(null, app.getString(R.string.both_code_btn), reply).addRemoteInput(RemoteInput.Builder(CodeReceiver.CODE).setLabel(app.getString(R.string.both_code_hint)).build()).build())
    }

    /** The code typed in the notification. Never logged. */
    internal fun pair(port: Int, code: String) = io.execute {
        val digits = code.filter { it in '0'..'9' }
        asking = false
        notice(R.string.both_working, R.string.both_working_body)
        val r = runCatching { Adb.pair(port, digits, key()) }.onFailure { note("pairing failed: ${AppLog.why(it)}") }.getOrNull()
        note("pairing $r digits=${digits.length}")
        if (r != Adb.Paired.Ok) return@execute notice(if (r == null) R.string.both_code_failed else R.string.both_code_wrong, R.string.both_code_again) // the phone closes that code: a new one brings a new field
        sp.edit().putBoolean("paired", true).remove("refusals").apply()
        stopListening()
        start("paired", byHand = true)
        val f = facts()
        val opens = if (f.alive && GrabadorService.live == null) tryOpen() else null
        note("setup over step=${bothStep(f)} opens=$opens")
        if (!f.alive || bothStep(f) != null) notice(R.string.both_more, R.string.both_more_body)
        else if (opens != null && opens != CallWire.OK) notice(R.string.both_refused, R.string.both_refused_body)
        else notice(R.string.both_ready, R.string.both_ready_body)
    }

    private fun key(): AdbKey = sp.getString("key", null)?.let { AdbKey(Base64.getDecoder().decode(it)) } ?: AdbKey.create().also { sp.edit().putString("key", Base64.getEncoder().encodeToString(it.pkcs8)).commit() }

    // --- start ---

    private val again = Runnable { kick("retry") }

    /** Starts the process when it is not there and it can be. Called whenever that may have changed: the service connects (a boot), a Wi-Fi appears, the 15-minute check, the app opens. Switched off, it only closes what a late yes opened. */
    fun kick(why: String, byHand: Boolean = false) { if (flag("on")) io.execute { start(why, byHand); atHome(); tell() } else if (pending) io.execute { if (lateServer()) shut() } }

    private fun start(why: String, byHand: Boolean) {
        // one unanswered ping is no proof of death on a busy phone, and what follows ends whatever still runs
        for (i in 1..3) if (refresh() || i == 3 || sp.getInt("port", 0) == 0) break else Thread.sleep(600)
        val late = lateServer()
        if (late) asked.clear()
        val f = facts()
        if (f.alive) settle() else if (f.on && gone == 0L) { gone = SystemClock.elapsedRealtime(); changed(); main.postDelayed(tellLater, GRACE_MS) }
        if (!startNow(f, canWrite() || f.wireless, byHand)) {
            if (!f.alive) note("not started ($why) state=${bothState(f)} step=${bothStep(f)}")
            else if (byHand && (f.askedHere || late)) { starting = true; changed(); prove(); starting = false; changed() }
            else if (late) shut()
            return
        }
        if (GrabadorService.live != null && (f.alive || GrabadorService.instance?.usesProcess == true)) return // never under a recording that uses it
        main.removeCallbacks(again)
        starting = true; changed()
        val began = SystemClock.elapsedRealtime()
        val end = runCatching { launch(byHand) }.getOrElse { if (it is KeyRefused) "key_refused" else "failed: ${AppLog.why(it)}" }
        starting = false
        note("start ($why) $end in ${SystemClock.elapsedRealtime() - began} ms")
        if (end == "key_refused") { // twice in a row: one refusal can be adbd restarting, two mean the phone forgot the pairing
            val n = sp.getInt("refusals", 0) + 1
            sp.edit().putInt("refusals", n).putBoolean("paired", n < 2).apply()
        } else sp.edit().remove("refusals").apply()
        fails = if (refresh() && !old) 0 else fails + 1
        if (fails > 0 && facts().let { startNow(it.copy(resting = false), true, false) }) retryWait(fails)?.let { main.postDelayed(again, it) }
        changed()
    }

    /** On disk: the yes may come after the app was started again, on a new connection to the Wi-Fi or with the feature switched off. A restart of the phone ends the question. */
    private val pending get() = held && sp.getInt(PENDING, -1) == boots()
    private fun answered() = sp.edit().remove(PENDING).apply()
    private fun unanswered(net: Network?, sure: Boolean) { asked.failed(net, sure); if (held && canWrite()) sp.edit().putInt(PENDING, boots()).apply() }

    /** Whether a yes that came late started the server. Not during a recording: it goes through all the ports. Not without Wi-Fi: Android has stopped it. */
    private fun lateServer() = pending && wifi() != null && GrabadorService.live == null && knock()?.close() != null

    /** Ends the server of a late yes. With its switch off Android stops it only when the switch goes from on to off, and needs a moment to see each; one switched on by the person stays. */
    private fun shut() {
        if (!setting(WIRELESS)) {
            sp.edit().putBoolean(LATE, true).commit() // the app may be killed in between
            if (!set(WIRELESS, 1)) return
            Thread.sleep(1_000); set(WIRELESS, 0)
            note("closed the server of a late yes")
        }
        answered()
    }

    /** Wireless debugging on, one shell session, the process, wireless debugging off. What it returns is only for the log. */
    private fun launch(byHand: Boolean): String {
        var found = setting(WIRELESS) // on by the person's hand: at the end of the setup, off too
        var keep = false
        val net = wifi()
        try {
            var door = if (found) adbd() else null
            if (held && byHand && found && door == null && canWrite()) { set(WIRELESS, 0); Thread.sleep(1_000); found = false } // on, and not allowed here: only switching it on again asks
            if (!found) {
                set(ADB, 1) // first: it is what keeps adbd, and the process with it, when wireless debugging goes off
                door = wirelessOn(if (byHand) 25_000 else 3_000)
            }
            if (door == null) {
                if (setting(WIRELESS) && !held) return "no_port" // it is allowed here
                unanswered(net, sure = byHand); return "wireless_debugging_did_not_start switch=${setting(WIRELESS)}"
            }
            answered()
            Adb.shell(door, key()).use { sh ->
                if (!sh.proves(app.getExternalFilesDir(null))) return "not_the_shell"
                prepare(sh)
                val port = ServerSocket(0, 1, InetAddress.getByName(LOOPBACK)).use { it.localPort }
                val token = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
                                if (GrabadorService.live != null && refresh()) return "a recording began" // it may be using the process this would end
                // the brackets keep pkill from matching the shell that runs it; the token goes in the environment, which only the shell user can read; setsid: adbd ends the session's own processes with it
                sh.run("pkill -f 'app.grabador.[C]allAudioProcess'; ${CallAudioProcess.TOKEN}=$token CLASSPATH='${app.applicationInfo.sourceDir}' setsid nohup app_process / app.grabador.CallAudioProcess $port < /dev/null > $LOG 2>&1 &")
                sp.edit().putInt("port", port).putString("token", token).commit() // only now: until here the process of before was still the one to use
                val end = SystemClock.elapsedRealtime() + 8_000
                while (ping() == null) {
                    if (SystemClock.elapsedRealtime() > end) return "no_answer log=" + sh.run("tail -c 1500 $LOG")
                    Thread.sleep(250)
                }
                note("process log: " + sh.run("tail -c 600 $LOG"))
                settle()
                if (!canWrite()) { // refused: it stays on for the next try; given but not seen by this process yet: the shell does it once this session is closed
                    if (flag("granted")) sh.run("setsid sh -c 'sleep 3; settings put global $WIRELESS 0' < /dev/null > /dev/null 2>&1 &")
                    return "started without the permission granted=${flag("granted")}"
                }
                here()?.let(::learn) // wireless debugging got us here
            }
            if (!byHand && home) { keep = true; sp.edit().remove(LATE).apply(); return "started, wireless debugging stays on" } // by hand it is still put to the proof
            set(WIRELESS, 0)
            Thread.sleep(2_000)
            if (ping() == null) return "lost_when_wireless_debugging_went_off"
            return if (!byHand || prove()) "started" else "started, but this Wi-Fi is not always allowed"
        } finally { if (canWrite() && !keep && (!found || ping() != null)) set(WIRELESS, 0) } // after a failure in the setup it stays as the person left it
    }

    /**
     * The switch-on a reboot will need, tried while someone is there to answer: allowed for this Wi-Fi, and then once more without a question («permitir siempre»).
     * shortcut: where the switch does not say that Android asked ([held]) a server found within 8 s counts as «without a question»: room for two sweeps of the ports, as one start took 4.7 s. A second yes given in that time counts too.
     */
    private fun prove(): Boolean {
        val net = wifi()
        val ok = wirelessOn(25_000)?.close() != null && run {
            set(WIRELESS, 0)
            val end = SystemClock.elapsedRealtime() + 10_000
            do Thread.sleep(1_000) while (knock()?.close() != null && SystemClock.elapsedRealtime() < end) // the server of before is no answer
            wirelessOn(4_000, if (held) 6_500 else SERVER_MS)?.close() != null
        }
        set(WIRELESS, 0)
        if (ok) { asked.clear(); answered(); here()?.let(::learn) } else unanswered(net, sure = true)
        note("this Wi-Fi is always allowed=$ok")
        return ok
    }

    /** With the process running and the permission in hand: a pairing without an end. */
    private fun settle() {
        if (!canWrite()) return
        runCatching { // the 7 days a pairing lasts are not counted again when it is used over Wi-Fi: without this the app would have to be paired every week
            val old = Settings.Global.getString(app.contentResolver, PAIRING_TIME)
            if (old != "0") { sp.edit().putString("pairing_time", old.orEmpty()).apply(); Settings.Global.putString(app.contentResolver, PAIRING_TIME, "0"); note("the pairing has no end now") }
        }.onFailure { note("pairing time refused: ${AppLog.why(it)}") }
    }

    /**
     * Turns wireless debugging on: its server's answer, null = none. Where Android does not know the Wi-Fi it asks; it puts the setting back to 0 meanwhile, or leaves it on ([held]).
     * [waitMs]: for the person's yes; [serverMs]: for the server, since the switch is seen on (the first look is after 1.5 s): a yes at the last moment has it whole.
     */
    private fun wirelessOn(waitMs: Long, serverMs: Long = SERVER_MS): java.net.Socket? {
        sp.edit().putBoolean(LATE, true).apply { if (held) putInt(PENDING, boots()) }.commit() // before the switch: the app may be killed with the question on the screen
        if (!set(WIRELESS, 1)) return null
        val began = SystemClock.elapsedRealtime()
        var end = began + waitMs
        var on = false
        do {
            Thread.sleep(1_500)
            val now = setting(WIRELESS)
            if (now && !on) end = maxOf(end, SystemClock.elapsedRealtime() + serverMs)
            on = now
            if (on) knock()?.let { note("wireless debugging answers after ${SystemClock.elapsedRealtime() - began} ms"); return it }
        } while (SystemClock.elapsedRealtime() < end)
        return null
    }

    /** What only the shell can do, once: the app's permission for the debugging switches (also what [Repair] needs), and what explains a failure later. */
    private fun prepare(sh: AdbShell) {
        val s = sh.run(
            (if (canWrite()) "" else "echo grant=$(pm grant ${app.packageName} android.permission.WRITE_SECURE_SETTINGS 2>&1 | tr '\\n' ' '); ") +
                "echo granted=$(dumpsys package ${app.packageName} | grep -m1 -F 'WRITE_SECURE_SETTINGS: granted'); echo adb=$(settings put global $ADB 1 2>&1 | tr '\\n' ' '); " +
                "echo usb=$(dumpsys usb | grep -m1 -i -E 'screen_?unlocked_?functions'); echo autostart=$(cmd appops get ${app.packageName} 10008 2>&1 | tr '\\n' ' ')",
        )
        note("shell says " + s.replace('\n', ' '))
        val granted = canWrite() || said(s, "granted")?.contains("granted=true") == true
        val secure = app.getSystemService(KeyguardManager::class.java).isDeviceSecure
        sp.edit().putBoolean("granted", granted).putBoolean("refused", !granted).putBoolean("usb_data", secure && usbData(said(s, "usb"))).apply()
    }

    /** adbd's wireless port, if it answers now. Its number is in a system property (AdbDebuggingManager reads it there), which a phone may hide from apps: then it is looked for. The tests put their own phone here. */
    @Volatile internal var knock: () -> java.net.Socket? = {
        val known = getprop("service.adb.tls.port")?.toIntOrNull()?.takeIf { it in 1..65535 }
        (known?.let { Adb.hello(it, 500, 1_000) } ?: Adb.find())?.also { note("adbd found property=${known != null}") }
    }

    private const val SERVER_MS = 15_000L // it answers a few seconds after the switch

    private fun adbd(): java.net.Socket? {
        val end = SystemClock.elapsedRealtime() + SERVER_MS
        while (true) {
            knock()?.let { return it }
            if (SystemClock.elapsedRealtime() > end) return null
            Thread.sleep(500)
        }
    }

    private fun getprop(name: String) = runCatching { ProcessBuilder("getprop", name).start().inputStream.bufferedReader().readText().trim() }.getOrNull()

    // --- the switch, off ---

    /** Ends the process and turns off what the app turned on, nothing else. The pairing stays: switching it on again asks for no code while Android remembers it. */
    fun off() {
        note("switched off")
        sp.edit().putBoolean("on", false).apply()
        stopListening(); main.removeCallbacks(again); notices().cancel(NOTICE); back()
        changed()
        io.execute {
            val quit = CallLink.say(sp.getInt("port", 0), sp.getString("token", null).orEmpty(), CallWire.QUIT)
            up = false
            val own = sp.getStringSet("own", emptySet())!!
            if (canWrite()) {
                for (k in listOf(WIRELESS, ADB, DEVELOPER)) if (k in own) set(k, 0)
                sp.getString("pairing_time", null)?.let { old -> runCatching { if (Settings.Global.getString(app.contentResolver, PAIRING_TIME) == "0") Settings.Global.putString(app.contentResolver, PAIRING_TIME, old.ifEmpty { null }) } }
                sp.edit().remove("own").remove("pairing_time").apply()
            }
            if (quit == null && sp.getInt("port", 0) > 0) { // not there, or there and not answering: turning USB debugging off may have ended it by now
                Thread.sleep(2_000)
                if (CallLink.listens(sp.getInt("port", 0))) sp.edit().putInt("stuck", boots()).apply()
            }
            note("off stuck=$stuck process=${quit ?: "not there"} turned_off=$own allowed=${canWrite()} usb=${setting(ADB)}")
            changed()
        }
    }

    // --- Wi-Fi ---

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) { fails = 0; changed(); kick("wifi") }
        override fun onLost(n: Network) = changed()
    }

    fun watch() = runCatching { app.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), network) }
        .onFailure { diag("both: no Wi-Fi watch", it) }.let {}
    fun unwatch() { runCatching { app.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network) } }
}

/** The reply field of the pairing notification. */
class CodeReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val code = RemoteInput.getResultsFromIntent(i)?.getCharSequence(CODE)?.toString() ?: return
        Both.pair(i.getIntExtra(PORT, 0), code)
    }

    companion object { const val CODE = "code"; const val PORT = "port" }
}

/** The app was updated: Android ended it, and the process it left is of the older version. The service comes back by itself too, but not on every phone at once. */
class UpdatedReceiver : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED) Both.kick("updated") } }
