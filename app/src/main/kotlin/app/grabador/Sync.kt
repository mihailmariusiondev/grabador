package app.grabador

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.net.HttpURLConnection
import java.util.concurrent.TimeUnit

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

    /** Result of the last pass against [url], null if none yet. */
    fun last(url: String): String? = get(LAST)?.split(' ', limit = 2)?.takeIf { it.getOrNull(1) == url }?.get(0)

    companion object {
        const val LAST = "~last"
        const val TEXT = "t:"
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
    fun kick(c: Context) {
        val wm = WorkManager.getInstance(c)
        if (Prefs(c).backup != null) {
            val states = wm.getWorkInfosForUniqueWork("sync")
            states.addListener({ // shortcut: two kicks at the same instant can both queue one; the next kick sees them and adds none
                if (needsPass(states.get().map { it.state })) wm.enqueueUniqueWork("sync", ExistingWorkPolicy.APPEND_OR_REPLACE,
                    OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(net).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
            }, Runnable::run)
        }
        wm.enqueueUniquePeriodicWork("watch", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<WatchWorker>(15, TimeUnit.MINUTES).build())
    }

    /** A new pass is queued unless one is already waiting: ENQUEUED (also where a pass that asked for a retry sits) or BLOCKED (queued behind the one running). */
    internal fun needsPass(states: List<WorkInfo.State>) = states.none { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED }
}

/**
 * Copies every recording and every text the receiver has not confirmed ([runPass]): `PUT <url>/audio/<name>.m4a` and
 * `PUT <url>/texto/<name>.txt`, whole or in parts, with `X-Sha256` and `X-Device`. The receiver never replaces a stored file
 * (200 same bytes, 409 other bytes), so a repeat is harmless; the one exception is a re-transcribed text (a copy of its earlier version is in texto/old; `X-Replace: 1`), which becomes the newest
 * version while the old one is kept on the server. The sync never deletes anything on the phone.
 */
class SyncWorker(private val c: Context, p: WorkerParameters) : Worker(c, p) {
    @Volatile private var conn: HttpURLConnection? = null

    override fun onStopped() { conn?.disconnect() }

    override fun doWork(): Result {
        val prefs = Prefs(c)
        val target = prefs.backup ?: return Result.success()
        val url = target.url
        val up = Uploads(c)
        val recs = Library.list(c, 100_000)
        val jobs = recs.flatMap { r ->
            val text = Tx.file(c, r.name)
            listOfNotNull(
                Job(r.key, "audio/${r.name}.m4a") { c.contentResolver.openInputStream(r.uri) ?: throw java.io.IOException("cannot open") },
                if (text.isFile) Job(Uploads.TEXT + r.key, "texto/${r.name}.txt", Tx.rewritten(c, r.name)) { text.inputStream() } else null,
            )
        }
        val end = runPass(jobs, up, url, HttpWire(url, target.token) { conn = it }, prefs.device,
            stopped = { isStopped || prefs.backup != target }, languages = languagesHeader(prefs.languages)) ?: return Result.retry()
        diag("sync pass jobs=${jobs.size} end=${end.last} retry=${end.retry}")
        up[Uploads.LAST] = "${end.last} $url"
        if (end.last == "ok" || end.last == "error") {
            Tx.kick(c) // what was just copied may already have its text on the server
            if (prefs.serverTx == true && SrvText.pending(recs, up, url, System.currentTimeMillis()) { Tx.file(c, it.name).isFile }.isNotEmpty()) SrvText.kick(c) // and if not yet, the server tells the phone the moment it has
        }
        return if (end.retry) Result.retry() else Result.success()
    }
}

/**
 * A server that transcribes finishes a call in seconds to minutes, and the 15-minute watch would show the text that much late. So after an upload to it the phone asks for the text
 * with `X-Wait` ([Setup.fetchText]): the receiver holds the request until the text exists. One worker at a time ("srvtext"), at most [WAIT_S] seconds a run (WorkManager stops a worker at 10 minutes);
 * while a recording uploaded less than [WINDOW_MS] ago still has no text it queues itself again. After that the 15-minute watch is the fallback.
 */
object SrvText {
    const val WAIT_S = 55 // under the 1 minute Android guarantees an expedited job and a Cloudflare proxy's 100 s
    const val WINDOW_MS = 20 * 60_000L
    private const val QUICK_MS = 30_000L // a 404 sooner than this was not a held wait: the server is not working on that audio
    private const val RETRY_MS = 60_000L

    /** Recordings the server confirmed less than [WINDOW_MS] before [now] that have no text, oldest upload first (the server's queue order) with the time of their receipt. */
    internal fun pending(recs: List<Library.Rec>, ups: Store, url: String, now: Long, hasText: (Library.Rec) -> Boolean) =
        recs.mapNotNull { r -> confirmedAt(ups[r.key], url)?.takeIf { now - it < WINDOW_MS && !hasText(r) && r.key !in Library.busy }?.let { r to it } }.sortedBy { it.second }

    /** The delay before the next run, null = stop. A recording still without text after a wait shorter than [QUICK_MS] is not being worked on: a minute's rest, no hot loop against a server that answers 404 at once. */
    internal fun next(anyPending: Boolean, stuck: Boolean, waitedMs: Long): Long? = when {
        !anyPending -> null
        stuck && waitedMs < QUICK_MS -> RETRY_MS
        else -> 0
    }

    /** Queues a run unless one is already waiting (the same rule as [Sync.kick]); the first one of an upload is expedited, a delayed one cannot be. */
    fun kick(c: Context, delayMs: Long = 0) {
        val wm = WorkManager.getInstance(c)
        val states = wm.getWorkInfosForUniqueWork("srvtext")
        states.addListener({
            if (Sync.needsPass(states.get().map { it.state })) wm.enqueueUniqueWork("srvtext", ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<SrvTextWorker>().setConstraints(Sync.net).apply {
                    if (delayMs > 0) setInitialDelay(delayMs, TimeUnit.MILLISECONDS) else setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                }.build())
        }, Runnable::run)
    }
}

/** Asks for the text of the oldest recent upload without one, holding up to [SrvText.WAIT_S] seconds; then [SrvText.next] decides about another run. */
class SrvTextWorker(private val c: Context, p: WorkerParameters) : Worker(c, p) {
    override fun doWork(): Result {
        val prefs = Prefs(c)
        val target = prefs.backup ?: return Result.success()
        if (prefs.serverTx != true) return Result.success()
        val ups = Uploads(c)
        fun pending() = SrvText.pending(Library.list(c, 100_000), ups, target.url, System.currentTimeMillis()) { Tx.file(c, it.name).isFile }
        val first = pending().firstOrNull()?.first ?: return Result.success()
        val t0 = System.currentTimeMillis()
        // the Tx lock: a watch pass asking for the same text at the same moment would write the same temp file
        // then the others without waiting: a stuck oldest one must not keep back texts the server already made
        val fail = synchronized(Tx) {
            Tx.serverTexts(c, target, prefs.device, listOf(first), ups, TxStates(c), fetch = { u, t, d, n, s -> Setup.fetchText(u, t, d, n, s, SrvText.WAIT_S) })
                ?: Tx.serverTexts(c, target, prefs.device, pending().map { it.first }, ups, TxStates(c))
        }
        if (fail != null) return Result.retry() // unreachable or refused: backed off by WorkManager until the window ends (pending() is empty then)
        val left = pending()
        SrvText.next(left.isNotEmpty(), left.any { it.first.key == first.key }, System.currentTimeMillis() - t0)?.let { SrvText.kick(c, it) }
        return Result.success()
    }
}

/**
 * Every 15 minutes: queues a backup pass and a transcription pass for leftovers, and posts the one "calls are not being
 * recorded" notification when the accessibility service, after having run, is switched off or not running.
 */
class WatchWorker(private val c: Context, p: WorkerParameters) : Worker(c, p) {
    override fun doWork(): Result {
        runCatching { Library.recoverOrphans(c) } // a raw file a full disk could not save is retried here, not only when the service restarts
        runCatching { Setup.refresh(Prefs(c)) } // does the server transcribe? it can change with its owner's setup
        Sync.kick(c)
        Tx.kick(c)
        var running = GrabadorService.instance != null
        if (!running && accessibilityOn(c)) { Thread.sleep(15_000); running = GrabadorService.instance != null } // a cold process: Android binds it a moment later
        Alert.check(c, accessibilityOn(c), running)
        return Result.success()
    }
}

fun accessibilityOn(c: Context) = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
    ?.split(':')?.any { it.startsWith("${c.packageName}/") } == true

/** The single alert besides the recording notification. */
object Alert {
    private const val CHANNEL = "alert"
    const val ID = 2

    fun post(c: Context): Boolean {
        // POST_NOTIFICATIONS exists from API 33: on Android 12 (minSdk is 31) the check always says denied and the alert would never come
        if (android.os.Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, c.getString(R.string.alert_channel), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(c, 1, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(ID, Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_rec)
            .setContentTitle(c.getString(R.string.alert_title)).setContentText(c.getString(R.string.alert_body))
            .setContentIntent(open).setAutoCancel(true).build())
        return true
    }

    /** Posts the alert once per breakage: again only after the service has run in between ([clear]). */
    fun check(c: Context, enabled: Boolean, running: Boolean) {
        val prefs = Prefs(c)
        if (accessibilityAlert(prefs.everConnected, enabled, running) && !prefs.alerted && post(c)) prefs.alerted = true
    }

    fun clear(c: Context) {
        c.getSystemService(NotificationManager::class.java).cancel(ID)
        Prefs(c).alerted = false
    }
}
