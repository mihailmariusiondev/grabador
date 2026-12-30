package app.grabador

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.Worker
import java.io.File
import java.time.Instant

// This app's own part of the log ([AppLog] is the part shared between apps): what it declares for it, and what only it writes. Never keys, tokens, call texts, names of people or phone numbers.

internal const val LOG = "grabador"
internal fun logDir(c: Context) = File(c.filesDir, "logs")
/** Long numbers are masked: here they are phone numbers. */
internal const val LOG_DIGITS = true
/** Names whose value never goes in, whatever it is, but for a yes or no. */
internal val LOG_PRIVATE = Regex("(?:[a-z]+[_-])*(?:tokens?|passwords?|secrets?|authorization|api[_-]?key|text|texts|content|prompt|words|snippet|points|agreed|transcript|query|title|names?|who|caller|contact|person|other|numbers?|phones?|phone[_-]?number|link)")

/** What [f] gives, or why it did not: one thing Android refuses to tell must not cost the rest of an object. */
internal inline fun tried(f: () -> Any?): Any? = runCatching { f() }.getOrElse { "failed: ${AppLog.why(it)}" }

private var lastState = ""

/** The permissions, accessibility and the main settings, written when they differ from the last time (or [force]): what was true when something went wrong. */
fun diagState(c: Context, why: String, force: Boolean = false) {
    fun granted(p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    val prefs = Prefs(c)
    val state = "mic=${granted(android.Manifest.permission.RECORD_AUDIO)} phone=${granted(android.Manifest.permission.READ_PHONE_STATE)} calllog=${granted(android.Manifest.permission.READ_CALL_LOG)} " +
        "audio=${granted(AUDIO_READ)} notif=${granted(android.Manifest.permission.POST_NOTIFICATIONS)} accessibility=${accessibilityOn(c)} service=${GrabadorService.instance != null} " +
        "battery=${c.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)} auto=${prefs.auto} bubble=${prefs.bubble} " +
        "both=${bothState(Both.facts())} geminiKeys=${prefs.geminiKeys.size} server=${prefs.backup?.url?.removePrefix("https://") ?: "none"}"
    if (force || state != lastState) { lastState = state; diag("state ($why) $state") { everything(c) } }
}

/** [body] of a worker with a line when it starts and one with how it ended; an exception is written down with its stack and thrown again. */
internal inline fun Worker.traced(name: String, body: () -> ListenableWorker.Result): ListenableWorker.Result {
    val t0 = android.os.SystemClock.elapsedRealtime()
    about().let { diag("worker $name start attempt=$runAttemptCount") { it + ("work" to tried { asked() }) } }
    return try {
        body().also { r -> val a = about() + mapOf("ms" to android.os.SystemClock.elapsedRealtime() - t0, "result" to r); diag("worker $name end $r") { a } }
    } catch (t: Throwable) { diag("worker $name crashed", t); throw t }
}

internal fun Worker.about(): Map<String, Any?> = mapOf("id" to id, "attempt" to runAttemptCount, "tags" to tags, "stopped" to isStopped, "stop_reason" to stopReason)

/** What WorkManager was asked for with this run. */
internal fun Worker.asked(): Map<String, Any?> = WorkManager.getInstance(applicationContext).getWorkInfoById(id).get(1, java.util.concurrent.TimeUnit.SECONDS)!!.run {
    mapOf(
        "state" to state, "generation" to generation, "initial_delay_ms" to initialDelayMillis, "every_ms" to periodicityInfo?.repeatIntervalMillis, "next_at" to nextScheduleTimeMillis,
        "constraints" to constraints.run { mapOf("network" to requiredNetworkType, "charging" to requiresCharging(), "battery_not_low" to requiresBatteryNotLow(), "storage_not_low" to requiresStorageNotLow(), "device_idle" to requiresDeviceIdle()) },
    )
}

/** Why Android ended the app's processes since the last look (low memory, a system cleaner, a crash), oldest first: a killed process cannot write it itself. */
internal fun logExits(c: Context) {
    val prefs = Prefs(c)
    val new = c.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 0).filter { it.timestamp > prefs.lastExit }.sortedBy { it.timestamp }
    new.forEach { e -> diag("process ended at ${Instant.ofEpochMilli(e.timestamp)} reason=${e.reason} importance=${e.importance} description=${e.description?.let { d -> AppLog.scrub(d, digits = true) }}") { e.all() } }
    new.lastOrNull()?.let { prefs.lastExit = it.timestamp }
}

/** Opens the log before any component runs, and writes down a crash that kills the process. */
class GrabadorApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        Both.init(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> diag("uncaught in thread ${t.name}", e); AppLog.flush(); previous?.uncaughtException(t, e) }
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
        diag("app start v=$version sdk=${android.os.Build.VERSION.SDK_INT} model=${android.os.Build.MODEL}") { mapOf("device" to device(this)) }
        diagState(this, "start", force = true)
        runCatching { logExits(this) }.onFailure { diag("reading the process ends failed", it) }
        Repair.resume(this)
        runCatching { PhoneCopy.watch(this) }.onFailure { diag("the phone's changes cannot be listened to", it) }
        runCatching { Beat.schedule(this) }.onFailure { diag("the beat could not be set", it) }
    }
}

/**
 * The last [SIZE] things the app did, for Ajustes › Diagnóstico › Actividad: in memory only (gone when the process ends), each a [what] code and a safe [arg]
 * (a model name, a reason code, a sync result, a recording kind), never a text, a number or a name.
 */
object Feed {
    const val SIZE = 20
    const val SAVED = "saved"
    const val TX_OK = "tx_ok"
    const val TX_FAIL = "tx_fail"
    const val SYNC = "sync"

    class Event(val at: Long, val what: String, val arg: String)

    val events = kotlinx.coroutines.flow.MutableStateFlow<List<Event>>(emptyList())

    fun add(what: String, arg: String = "", now: Long = System.currentTimeMillis()) {
        synchronized(this) { events.value = (listOf(Event(now, what, arg)) + events.value).take(SIZE) }
    }
}
