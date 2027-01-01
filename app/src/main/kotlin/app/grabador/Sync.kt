package app.grabador

import android.app.*
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.work.*
import app.grabador.ui.ServerResult
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/**
 * Backup receipts per recording key (id; whole name before 0.6): absent = pending, "ok:<sha256> <url>" = that receiver
 * confirmed that hash, "conflict:<sha256>" = it refused these bytes (our hash) because it holds other ones under this name (never retried), "err:<reason>".
 * Audio under the key itself (as in 0.6.0, so an update uploads nothing again), the text under [TEXT] + key.
 * [LAST] = "<ok|token|offline|error> <url>", the result of the last pass, for the server line.
 */
class Uploads(c: Context) : Store {
    val sp = c.getSharedPreferences("uploads", Context.MODE_PRIVATE)
    override operator fun get(key: String): String? = sp.getString(key, null)
    override operator fun set(key: String, v: String) = sp.edit().putString(key, v).apply()
    fun forget(key: String) = sp.edit().remove(key).remove(TEXT + key).apply()

    /** A different server (or none) starts without the failures and conflicts the old one caused: they carry no address, so none can be told apart. Confirmed receipts name their server and stay. */
    fun forgetFailures() = sp.edit().apply { sp.all.filterValues { it is String && (it.startsWith("err:") || it.startsWith("conflict:")) }.keys.forEach(::remove) }.apply()

    /** The receipts that start with [prefix] and are not in [keys] go: of log files and dictations that are gone from the phone, for there are new ones every day. */
    fun keepOnly(prefix: String, keys: Set<String>) { sp.all.keys.filter { it.startsWith(prefix) && it !in keys }.takeIf { it.isNotEmpty() }?.let { old -> sp.edit().apply { old.forEach(::remove) }.apply() } }

    /** Result of the last pass against [url], null if none yet. */
    fun last(url: String): String? = get(LAST)?.split(' ', limit = 2)?.takeIf { it.getOrNull(1) == url }?.get(0)

    companion object {
        const val LAST = "~last"
        const val TEXT = "t:"
        const val LOG = "~log:"
    }
}

object Sync {
    internal val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /**
     * Queue one backup pass (passes run one after another; a new one never cancels the one uploading) and keep the
     * 15-minute watch (the shortest period WorkManager allows: PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS,
     * https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work).
     * At most one pass runs and one waits: a waiting pass (also one backing off after a failed try) lists everything when it starts, so another one adds nothing and,
     * appended again and again during an outage, would only grow the chain.
     */
    fun kick(c: Context, work: String = "sync") {
        val wm = WorkManager.getInstance(c)
        if (Prefs(c).backup != null) {
            val states = wm.getWorkInfosForUniqueWork(work)
            states.addListener({ // shortcut: two kicks at the same instant can both queue one; the next kick sees them and adds none
                if (needsPass(states.get().map { it.state })) wm.enqueueUniqueWork(work, ExistingWorkPolicy.APPEND_OR_REPLACE, request(work))
            }, Runnable::run)
        }
        wm.enqueueUniquePeriodicWork("watch", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<WatchWorker>(15, TimeUnit.MINUTES).build())
    }

    /** The work, and tag, of a pass that sends the dictations alone: a take changes nothing else, and there are hundreds a day. */
    const val DICTATIONS = "dictations"

    internal fun request(tag: String = "sync") = OneTimeWorkRequestBuilder<SyncWorker>().addTag(tag).setConstraints(net).setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS).build() // doubled, a fault of hours left a gap of two hours after its end

    /** A new pass is queued unless one is already waiting: ENQUEUED (also where a pass that asked for a retry sits) or BLOCKED (queued behind the one running). */
    internal fun needsPass(states: List<WorkInfo.State>) = states.none { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED }
}

/**
 * Copies every recording, every text and every dictation ([Dictations]) the receiver has not confirmed ([runPass]): `PUT <url>/audio/<name>.m4a` and
 * `PUT <url>/texto/<name>.txt`, whole or in parts, with `X-Sha256` and `X-Device`. The receiver never replaces a stored file
 * (200 same bytes, 409 other bytes), so a repeat is harmless; the one exception is a text: the phone's text is the current one (it transcribes, the server never does for it), so it is always sent with `X-Replace: 1` and
 * becomes the newest version while any other text the server holds under that name (a transcription command of an older setup, an earlier version) is kept in its texto/old. The sync never deletes anything on the phone. A server only receives: it never transcribes for the phone, and a failing sync never holds a text back.
 * A pass tagged [Sync.DICTATIONS] has the dictations alone: nothing of the phone's copy, no recording, no log.
 * After the pass the app's log files and its sister apps' go too (`PUT <url>/log/<name>`, the server's copy is replaced by the phone's); how that ends does not change how the pass ended.
 */
class SyncWorker(private val c: Context, p: WorkerParameters) : Worker(c, p) {
    @Volatile private var conn: HttpURLConnection? = null

    override fun onStopped() { conn?.disconnect() }

    override fun doWork(): Result = traced("sync") {
        val prefs = Prefs(c)
        val target = prefs.backup ?: return@traced Result.success().also { Alert.counted(c, Alert.Stuck.COPY, failed = false) }
        val url = target.url
        val up = Uploads(c)
        val wire = HttpWire(url, target.token) { conn = it }
        val stop = { isStopped || prefs.backup != target }
        val only = Sync.DICTATIONS in tags
        val copied = only || PhoneCopy.pass(c) { isStopped } // false: the server did not answer although Android says there is a network, so this pass asks for a retry
        val recs = if (only) emptyList() else Library.list(c, 100_000)
        val jobs = Dictations.jobs(c, up) + recs.flatMap { r ->
            val text = Tx.file(c, r.name)
            listOfNotNull(
                Job(r.key, "audio/${r.name}.m4a") { c.contentResolver.openInputStream(r.uri) ?: throw java.io.IOException("cannot open") },
                if (text.isFile) textJob(r, text) else null,
            )
        }
        diag("sync pass start host=${url.removePrefix("https://")} recordings=${recs.size}")
        val ran = runPass(jobs, up, url, wire, prefs.device, stopped = stop)
        Drafts.kick(c, recs, up, url) // whatever else failed, an audio that is there may have its provisional text
        val end = ran ?: return@traced Result.retry()
        diag("sync pass jobs=${jobs.size} end=${end.last} retry=${end.retry}")
        // the server line speaks for everything: a pass of dictations alone does not write it, and one that fails hands over to a whole pass, which does and is then the one that retries
        if (!only) up[Uploads.LAST] = "${end.last} $url" else if (end.last != "ok") Sync.kick(c)
        Feed.add(Feed.SYNC, end.last)
        if (!only && (end.last == "ok" || end.last == "error")) sendLogs(c, up, url, wire, prefs.device, stop)
        val retry = end.retry && !only || !copied
        if (!only) Alert.counted(c, Alert.Stuck.COPY, failed = retry)
        if (retry) Result.retry() else Result.success()
    }
}

/** The phone's text of [r]: always a replacement (the phone transcribes, so its text is the current one), also over a `conflict:` receipt; whatever else the receiver held goes to its texto/old. */
internal fun textJob(r: Library.Rec, file: java.io.File) = Job(Uploads.TEXT + r.key, "texto/${r.name}.txt", replace = true) { file.inputStream() }

/** The log files are offered at most this often: every pass writes lines to the current one, so it is never "unchanged", a megabyte on every 15-minute pass would cost the person's data plan, and a receiver without `/log` would be asked on every pass. */
internal const val LOG_EVERY_MS = 30 * 60_000L
private const val LOG_AT = "~logat"

/**
 * Copies the log files (today's as a copy in memory: the file goes on growing while it is hashed and sent) to the receiver at [url], each replacing the receiver's copy of the same name, unless [ups] says they were offered to this
 * receiver less than [every] ago, whatever the answer was, no connection apart (an unchanged older file is skipped by the pass's hash check; a receiver that answers 400 is asked again only after the interval, so an update of it is picked up).
 * How it ends never changes how the backup pass ended.
 */
internal fun sendLogs(c: Context, ups: Store, url: String, wire: Wire, device: String?, stopped: () -> Boolean, now: () -> Long = System::currentTimeMillis, every: Long = LOG_EVERY_MS) = synchronized(LOG_AT) { // the beat and a pass can meet
    val last = ups[LOG_AT]?.split(' ', limit = 2)?.takeIf { it.getOrNull(1) == url }?.get(0)?.toLongOrNull()
    if (last != null && now() - last in 0 until every) return // a clock set back must not silence it until the old time comes again
    val files = AppLog.files(c)
    val sisters = Sisters.jobs(c)
    (ups as? Uploads)?.keepOnly(Uploads.LOG, (files.map { Uploads.LOG + it.name } + sisters.map { it.receipt }).toSet())
    val jobs = files.mapNotNull { f ->
        val now = if (f.name == AppLog.NAME) runCatching { f.readBytes() }.getOrNull() ?: return@mapNotNull null else null // a file that gets another name at this very moment is simply not sent this time
        Job(Uploads.LOG + f.name, "log/${f.name}", replace = true) { now?.inputStream() ?: f.inputStream() }
    } + sisters
    val end = runPass(jobs, ups, url, wire, device, stopped = stopped, now = now)
    if (end != null && end.last != "offline") ups[LOG_AT] = "${now()} $url"
}

/**
 * Every 15 minutes: queues a backup pass (when a server is set) and a transcription pass for leftovers, and posts the one "calls are not being
 * recorded" notification when the accessibility service, after having run, is switched off or not running.
 */
class WatchWorker(private val c: Context, p: WorkerParameters) : Worker(c, p) {
    override fun doWork(): Result = traced("watch") { Watch.run(c); Result.success() }
}

/** What [WatchWorker] and [Beat] do; one at a time. */
internal object Watch {
    @Synchronized fun run(c: Context) {
        runCatching { Library.recoverOrphans(c) }.onFailure { diag("recovery in the watch failed", it) } // a raw file a full disk could not save is retried here, not only when the service restarts
        Sync.kick(c)
        Tx.kick(c)
        Both.kick("watch")
        var running = GrabadorService.instance != null
        if (!running && (accessibilityOn(c) || Prefs(c).repairing)) { // a cold process: Android binds it a moment later
            running = serviceWithin(10_000) || (Repair.run(c) && serviceWithin(10_000))
        }
        diagState(c, "watch")
        PhoneCopy.watch(c)
        runCatching { Notices.check(c) }.onFailure { diag("notices check failed", it) }
        Alert.check(c, accessibilityOn(c), running)
    }
}

/**
 * The sign of life: every 30 minutes the [Watch], then the log to the receiver, from an alarm. WorkManager alone does not keep its 15 minutes on every phone: with the screen off some
 * delay it for hours (Doze runs no jobs), and only an "allow while idle" alarm fires then (https://developer.android.com/training/monitoring-device-state/doze-standby).
 * The log goes out here and not through [SyncWorker], which would wait for the same delayed jobs. An app out of battery saving has network in Doze and may set exact alarms without a permission;
 * any other gets the inexact kind, and maybe no network until the phone wakes. A phone that is off or without coverage sends nothing: the receiver's side has to notice the silence.
 */
internal object Beat {
    private const val HOLD_MS = 180_000L
    private const val BROADCAST_MS = 50_000L // Android ends the app when a background receiver takes 60 s; a slower upload goes on under the wake lock, while the call service keeps the process awake

    /** Half an hour after the last log sent, at least a minute from now: a process that starts again and again does not put it off. */
    fun wait(last: Long?, now: Long) = ((last ?: now) + LOG_EVERY_MS - now).coerceIn(60_000, LOG_EVERY_MS)

    fun schedule(c: Context, inMs: Long = wait(Uploads(c)[LOG_AT]?.substringBefore(' ')?.toLongOrNull(), System.currentTimeMillis())) {
        val at = SystemClock.elapsedRealtime() + inMs // not the wall clock: setting it back would put the alarm off
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(c, 0, Intent(c, BeatReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
        } catch (e: SecurityException) { // still under battery saving, and no permission for exact alarms
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
        }
    }

    fun run(c: Context) {
        diag("beat") { mapOf("device" to device(c), "accessibility_service" to accessibilityOn(c), "service" to tried { GrabadorService.instance?.all() }, "both" to tried { Both.all() }, "notices" to tried { mapOf("on" to Notices.on(Prefs(c)), "access" to Notices.allowed(c), "listening" to (NoticeService.instance != null)) }, "log_sent" to Uploads(c)[LOG_AT]?.substringBefore(' ')?.toLongOrNull()) }
        runCatching { Watch.run(c) }.onFailure { diag("beat: the watch failed", it) }
        val prefs = Prefs(c)
        val target = prefs.backup ?: return
        runCatching { PhoneCopy.state(c) }.onFailure { diag("the state of the copy could not be told", it) }
        PhoneCopy.pass(c)
        sendLogs(c, Uploads(c), target.url, HttpWire(target.url, target.token), prefs.device, { prefs.backup != target }, every = LOG_EVERY_MS / 2) // not a second copy right after a pass sent one
    }

    fun fired(c: Context, r: BroadcastReceiver.PendingResult) {
        val lock = c.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "grabador:beat").apply { acquire(HOLD_MS) }
        val work = Thread {
            runCatching { run(c) }.onFailure { diag("beat failed", it) } // also an Error: it must not end the process that may be recording
            if (lock.isHeld) lock.release()
        }.apply { start() }
        Thread { work.join(BROADCAST_MS); r.finish() }.start()
    }
}

class BeatReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext
        Beat.schedule(app, LOG_EVERY_MS) // first, so that nothing below can break the chain
        Beat.fired(app, goAsync())
    }
}

fun accessibilityOn(c: Context) = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
    ?.split(':')?.any { it.startsWith("${c.packageName}/") } == true

private fun serviceWithin(ms: Long): Boolean {
    val end = android.os.SystemClock.elapsedRealtime() + ms
    while (GrabadorService.instance == null && android.os.SystemClock.elapsedRealtime() < end) Thread.sleep(250)
    return GrabadorService.instance != null
}

/**
 * Switches the accessibility service off and on, what a person does by hand when Settings says it is not working: after its process died Android skips it
 * until it leaves the enabled list (AccessibilityManagerService.updateServicesLocked; AccessibilityUserState.removeDisabledServicesFromTemporaryStatesLocked on
 * Android 14+, updateCrashedServicesIfNeededLocked on 12 and 13, which frees a crashed service but not one stuck while binding).
 * Needs WRITE_SECURE_SETTINGS, which the setup of «Grabar los dos lados» gives the app (or adb from a computer, by hand); without it nothing happens. A service the person switched off is never switched on.
 */
object Repair {
    private const val LIST = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES

    /** True when the service runs already or was switched off and on again. */
    @Synchronized fun run(c: Context, pauseMs: Long = 2_000): Boolean {
        if (c.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) return false
        val prefs = Prefs(c)
        if (!accessibilityOn(c) && !prefs.repairing) return false
        return runCatching {
            if (GrabadorService.instance != null) return@runCatching true // connected meanwhile, maybe already recording
            prefs.repairing = true
            Settings.Secure.putString(c.contentResolver, LIST, others(c).joinToString(":"))
            Thread.sleep(pauseMs) // Android reads the setting through an observer: it has to see the list without the service
            Settings.Secure.putString(c.contentResolver, LIST, (others(c) + ComponentName(c, GrabadorService::class.java).flattenToString()).joinToString(":"))
            Settings.Secure.putInt(c.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            val on = accessibilityOn(c) // putString answers false, without an exception, when the settings provider fails
            prefs.repairing = !on
            diag("accessibility service switched off and on: enabled=$on") { mapOf("permissions" to tried { permissions(c) }, "written" to on) }
            on
        }.onFailure { diag("accessibility repair failed", it) }.getOrDefault(false)
    }

    /** At app start: finishes at once a repair killed between off and on. A service back in the list is left alone: this process may be starting to run it. */
    fun resume(c: Context) {
        val prefs = Prefs(c)
        if (!prefs.repairing) return
        if (accessibilityOn(c)) prefs.repairing = false else Thread { run(c) }.start()
    }

    private fun others(c: Context) = Settings.Secure.getString(c.contentResolver, LIST).orEmpty().split(':').filter { it.isNotEmpty() && !it.startsWith("${c.packageName}/") }
}

/** The alerts besides the recording notification: calls are not recorded, or ([Both]) only with the microphone. */
object Alert {
    private const val CHANNEL = "alert"
    const val ID = 2

    /** The two workers that retry without end, and the fewest failed runs in a row after which each says so. */
    enum class Stuck(val id: Int, val title: Int, val at: Int) { COPY(7, R.string.stuck_copy, 30), TEXT(8, R.string.stuck_text, 8) }

    /** A run of failures is said once it has lasted this long and has [Stuck.at] runs: a new request starts the backoff again, so many runs can take minutes. */
    private const val STUCK_MS = 3 * 3_600_000L

    /** Counts the failed runs of [s] in a row, across replaced requests too, and says it once when they have gone on too long; a run that ends well takes it back. Nothing stops the retries. Shown only where [Prefs.stuckNotices] is on. */
    @Synchronized fun counted(c: Context, s: Stuck, failed: Boolean, now: Long = System.currentTimeMillis()) {
        val runs = c.getSharedPreferences("alert", Context.MODE_PRIVATE)
        val before = runs.getInt(s.name, 0)
        val since = "${s.name}.since"
        val said = "${s.name}.said"
        if (!failed) {
            if (before == 0) return
            runs.edit().remove(s.name).remove(since).remove(said).apply()
            c.getSystemService(NotificationManager::class.java).cancel(s.id)
            return
        }
        val n = before + 1
        val began = if (before == 0) now else runs.getLong(since, now)
        val say = n >= s.at && now - began >= STUCK_MS && !runs.getBoolean(said, false)
        val edit = runs.edit().putInt(s.name, n).putLong(since, began)
        if (say) edit.putBoolean(said, true)
        edit.apply()
        if (!say) return
        diag("$s keeps failing, runs=$n hours=${(now - began) / 3_600_000}")
        if (Prefs(c).stuckNotices) post(c, s.id, s.title, opens = Intent(c, MainActivity::class.java), text = c.getString(R.string.stuck_body, n))
    }

    fun post(c: Context, id: Int = ID, title: Int = R.string.alert_title, body: Int = R.string.alert_body, opens: Intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), text: String = c.getString(body)): Boolean {
        // POST_NOTIFICATIONS exists from API 33: on Android 12 (minSdk is 31) the check always says denied and the alert would never come
        if (android.os.Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) { diag("alert not posted: notifications are not allowed") { mapOf("id" to id, "alert" to c.getString(title)) }; return false }
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, c.getString(R.string.alert_channel), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(c, 1, opens, PendingIntent.FLAG_IMMUTABLE)
        nm.notify(id, Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_rec)
            .setContentTitle(c.getString(title)).setContentText(text)
            .setContentIntent(open).setAutoCancel(true).build())
        return true
    }

    /** Posts the alert once per breakage: again only after the service has run in between ([clear]). */
    fun check(c: Context, enabled: Boolean, running: Boolean) {
        val prefs = Prefs(c)
        val broken = accessibilityAlert(prefs.everConnected, enabled, running)
        if (broken) diag("calls are not being recorded: accessibility enabled=$enabled running=$running alerted=${prefs.alerted}") { everything(c) }
        if (broken && !prefs.alerted && post(c)) { prefs.alerted = true; diag("alert notification posted") { mapOf("id" to ID, "alert" to c.getString(R.string.alert_title)) } }
    }

    fun clear(c: Context) {
        c.getSystemService(NotificationManager::class.java).cancel(ID)
        if (Prefs(c).alerted) diag("alert over: calls are recorded again")
        Prefs(c).alerted = false
    }
}

/**
 * The quiet notifications of the transcription (channel "tx", low importance: no sound, no heads-up): one while a text is being made (the foreground notice of [TxWorker]), and one when texts
 * wait for a key, which only the person can give; what only takes time is not told. Posted once and removed when a pass ends without it.
 */
object TxNotice {
    private const val CHANNEL = "tx"
    private const val PROGRESS = 3
    private const val WAITING = 4
    private const val SHOWN = "~notice" // TxStates key: the cause the waiting notice shows now

    private fun channel(c: Context): NotificationManager = c.getSystemService(NotificationManager::class.java).apply {
        createNotificationChannel(NotificationChannel(CHANNEL, c.getString(R.string.tx_channel), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
    }

    private fun open(c: Context) = PendingIntent.getActivity(c, 2, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    /** «Preparando el texto» (or «Texto provisional listo · Gemini lo mejora» when the server's is here), with a bar and «trozo 3 de 6» when the recording goes in parts, and «reintentando» on another try. */
    fun info(c: Context, p: TxProgress): ForegroundInfo {
        channel(c)
        val draft = Drafts.file(c, p.key).isFile
        val part = if (p.pieces > 1) c.getString(R.string.tx_part, minOf(p.piece + 1, p.pieces), p.pieces) else null
        val retry = if (p.retry) c.getString(R.string.tx_retry) else null
        val says = if (draft) listOfNotNull(c.getString(R.string.draft_improving), part?.lowercase(), retry).joinToString(", ")
            else listOfNotNull(part, retry).joinToString(" · ").replaceFirstChar(Char::uppercase).ifEmpty { null }
        val n = Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_rec).setContentTitle(c.getString(if (draft) R.string.draft_ready else R.string.preparing))
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open(c)).setProgress(p.pieces, p.piece, p.pieces <= 1).setContentText(says).build()
        return ForegroundInfo(PROGRESS, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    /** After a pass: no key gets one notice; any other end removes it. */
    fun waiting(c: Context, fail: TxFail?) {
        val states = TxStates(c)
        val cause = fail?.kind?.takeIf { it == TxFail.KEY }
        if (cause == states[SHOWN]) return
        val nm = channel(c)
        states[SHOWN] = cause
        if (cause == null) { nm.cancel(WAITING); diag("tx waiting notice removed"); return }
        if (android.os.Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        nm.notify(WAITING, Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_rec)
            .setContentTitle(c.getString(R.string.issue_no_keys)).setContentText(c.getString(R.string.tx_key_help)).setContentIntent(open(c)).setAutoCancel(true).build())
        diag("tx waiting notice $cause")
    }
}

/** "09:05" for an epoch ms, in the phone's zone. */
fun hhmm(ms: Long): String = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(HHMM)
private val HHMM = java.time.format.DateTimeFormatter.ofPattern("HH:mm")

data class BackupConfig internal constructor(val url: String, val token: String) {
    override fun toString(): String = "BackupConfig(configured)"
}

private val TOKEN = Regex("[A-Za-z0-9._~+/=-]{8,512}")

/** `https://<host>[:port]` of a typed address, null when it is not a plain HTTPS origin. */
fun httpsOrigin(address: String?): String? {
    val uri = runCatching { URI(address?.trim().orEmpty()) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrEmpty() ||
        uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
        uri.path !in listOf("", "/") || uri.port == 0 || uri.port > 65535
    ) return null
    return "https://" + uri.rawAuthority
}

/** Only an HTTPS origin and a plain bearer token can activate backup. */
fun backupConfig(address: String?, secret: String?): BackupConfig? {
    val origin = httpsOrigin(address) ?: return null
    val token = secret?.trim()?.takeIf(TOKEN::matches) ?: return null
    return BackupConfig(origin, token)
}

/** Two addresses of the same origin (host case ignored). */
fun sameOrigin(a: String?, b: String?) = httpsOrigin(a)?.equals(httpsOrigin(b), ignoreCase = true) == true

/** What "Probar conexión" tests: the typed password, or the saved one only when the address is still the saved server's origin: the token never goes to another host. */
fun typedConfig(address: String, password: String, saved: BackupConfig?): BackupConfig? =
    backupConfig(address, password.ifBlank { saved?.takeIf { sameOrigin(address, it.url) }?.token })

/** `X-Device`: the model with only [A-Za-z0-9._-] left, then the install id: a name a person can read on the server, unique per phone. */
fun deviceName(model: String?, id: String): String {
    val m = model.orEmpty().replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-', '.', '_').take(40).ifEmpty { "phone" }
    return "$m-$id"
}

object Setup {
    /** What a server's `GET /config` says: `{"transcribes": true|false}`; only whether the body is that (a receiver) matters to the phone, which never lets a server transcribe. */
    fun isReceiver(body: String): Boolean = runCatching { JSONObject(body).getBoolean("transcribes") }.isSuccess

    /** An authenticated GET <url>/config: 200 with `{"transcribes": ...}` = a receiver, 401 = wrong password, anything else (a 503, other JSON, a page) = not a receiver, no answer = offline. */
    fun check(url: String, token: String): ServerResult {
        val host = url.removePrefix("https://")
        val t0 = System.currentTimeMillis()
        val c = try { request("$url/config", token, 20_000) } catch (e: Exception) { diag("config check host=$host failed", e); return ServerResult.Offline }
        return try {
            val code = c.responseCode
            when (code) {
                200 -> if (isReceiver(c.inputStream.bufferedReader().use { it.readText() })) ServerResult.Ok else ServerResult.NotReceiver
                401 -> ServerResult.Denied
                else -> ServerResult.NotReceiver
            }.also { diag("config check host=$host HTTP $code $it ms=${System.currentTimeMillis() - t0}") }
        } catch (e: Exception) { diag("config check host=$host failed", e); ServerResult.Offline } finally { c.disconnect() }
    }
}
