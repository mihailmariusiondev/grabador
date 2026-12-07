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
 * version while the old one is kept on the server. The sync never deletes anything on the phone. A server only receives: it never transcribes for the phone, and a failing sync never holds a text back.
 * After the pass the app's log files go too (`PUT <url>/log/<name>`, the server's copy is replaced by the phone's); how that ends does not change how the pass ended.
 */
class SyncWorker(private val c: Context, p: WorkerParameters) : Worker(c, p) {
    @Volatile private var conn: HttpURLConnection? = null

    override fun onStopped() { conn?.disconnect() }

    override fun doWork(): Result = traced("sync") {
        val prefs = Prefs(c)
        val target = prefs.backup ?: return@traced Result.success()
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
        val wire = HttpWire(url, target.token) { conn = it }
        val stop = { isStopped || prefs.backup != target }
        diag("sync pass start host=${url.removePrefix("https://")} recordings=${recs.size}")
        val end = runPass(jobs, up, url, wire, prefs.device, stopped = stop, languages = languagesHeader(prefs.languages)) ?: return@traced Result.retry()
        diag("sync pass jobs=${jobs.size} end=${end.last} retry=${end.retry}")
        up[Uploads.LAST] = "${end.last} $url"
        if (end.last == "ok" || end.last == "error") runPass(logJobs(c, up, url), up, url, wire, prefs.device, stopped = stop)
        if (end.retry) Result.retry() else Result.success()
    }
}

/** The current log is copied at most this often: every pass writes lines to it, so it is never "unchanged", and a megabyte on every 15-minute pass would cost the person's data plan. */
internal const val LOG_EVERY_MS = 30 * 60_000L

/**
 * The log files as they are now (a copy in memory: the file goes on growing while it is hashed and sent), each one replacing the server's copy of the same name; the current one only when
 * [LOG_EVERY_MS] have passed since [ups] last confirmed it. The older ones are the same bytes until the next rotation, so the pass's hash check skips them.
 */
internal fun logJobs(c: Context, ups: Store, url: String, now: Long = System.currentTimeMillis()) = AppLog.files(c)
    .filter { f -> f.name != AppLog.NAME || confirmedAt(ups["~log:${f.name}"], url)?.let { now - it >= LOG_EVERY_MS } != false }
    .mapNotNull { f -> runCatching { f.readBytes() }.getOrNull()?.let { b -> Job("~log:${f.name}", "log/${f.name}", replace = true) { b.inputStream() } } } // a file rotated away at this very moment is simply not sent this time

/**
 * Every 15 minutes: queues a backup pass (when a server is set) and a transcription pass for leftovers, and posts the one "calls are not being
 * recorded" notification when the accessibility service, after having run, is switched off or not running.
 */
class WatchWorker(private val c: Context, p: WorkerParameters) : Worker(c, p) {
    override fun doWork(): Result = traced("watch") {
        runCatching { Library.recoverOrphans(c) }.onFailure { diag("recovery in the watch failed", it) } // a raw file a full disk could not save is retried here, not only when the service restarts
        Sync.kick(c)
        Tx.kick(c)
        var running = GrabadorService.instance != null
        if (!running && accessibilityOn(c)) { Thread.sleep(15_000); running = GrabadorService.instance != null } // a cold process: Android binds it a moment later
        diagState(c, "watch")
        Alert.check(c, accessibilityOn(c), running)
        Result.success()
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
        val broken = accessibilityAlert(prefs.everConnected, enabled, running)
        if (broken) diag("calls are not being recorded: accessibility enabled=$enabled running=$running alerted=${prefs.alerted}")
        if (broken && !prefs.alerted && post(c)) { prefs.alerted = true; diag("alert notification posted") }
    }

    fun clear(c: Context) {
        c.getSystemService(NotificationManager::class.java).cancel(ID)
        Prefs(c).alerted = false
    }
}
