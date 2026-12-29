package app.grabador

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.Worker
import java.io.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONArray
import org.json.JSONObject

/**
 * The app's own log, readable without a cable: `filesDir/logs/grabador.log` holds today, one timestamped line per event, `<time> <text> {json}`, where the JSON is the whole object behind it. Each earlier
 * day is `grabador-<day>.log`, cut into `-2`, `-3`… at [PART] bytes; [DAYS] days are kept, [CAP] bytes in all. Never keys, tokens, call texts, names of people or phone numbers: callers mask what they know
 * ([mask]), [scrub] masks what looks like a secret in any line, and [clean] leaves out of an object what its name says is private.
 * Written through [diag]; before [init] (plain JVM tests) a line only goes to logcat. One background thread builds the objects and appends the lines, so a call from the screen or from a recording never waits
 * for the disk or for Android; [flush] (also done by [files]) waits for what was queued.
 */
object AppLog {
    const val NAME = "grabador.log"
    private const val SHARED = "grabador-registro.txt"
    /** The file that grows is sent whole every half hour, a full one once more and never again: small ones cost the data plan less (the receiver takes 8 MiB a file). */
    internal const val PART = 256_000L
    internal const val CAP = 60_000_000L
    internal const val DAYS = 30L
    /** Characters of one text of an object. */
    internal const val LONG = 2_000
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    private val DATED = Regex("grabador-(\\d{4}-\\d\\d-\\d\\d)(?:-(\\d+))?\\.log")
    private val OLD = Regex("grabador\\.([1-3])\\.log") // before 2.0.2, by size and not by day
    private val LINE = Regex("(?m)^(\\d{4}-\\d\\d-\\d\\d) \\d\\d:\\d\\d:")
    @Volatile private var dir: File? = null
    private var day: String? = null // of the last line of [NAME]; null = written by an earlier process: [lastDay]
    /** The tests put theirs here. */
    @Volatile internal var clock: () -> Long = System::currentTimeMillis
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "grabador-log").apply { isDaemon = true } }

    /** Waits (at most 5 s) until every line queued so far is on disk: before the files are read or the process is about to die. */
    fun flush(seconds: Long = 5) { runCatching { io.submit {}.get(seconds, java.util.concurrent.TimeUnit.SECONDS) } }

    @Synchronized fun init(c: Context) { dir = File(c.filesDir, "logs"); day = null }

    /** The log files of [c], oldest first: what the server mirrors and what Compartir registro joins. */
    fun files(c: Context): List<File> { flush(60); return all(File(c.filesDir, "logs")) }

    private fun all(d: File) = older(d).map { it.file } + listOf(File(d, NAME)).filter { it.isFile }

    /** All of it as one file for the share sheet (the FileProvider shares `logs/`), oldest line first. It goes away with the next [sweep]. */
    fun combined(c: Context): File {
        flush(60)
        return synchronized(this) { // no file changes its name meanwhile; the lines of now wait in their queue
            val d = File(c.filesDir, "logs").apply { mkdirs() }
            File(d, SHARED).also { out -> out.outputStream().use { o -> all(d).forEach { f -> f.inputStream().use { it.copyTo(o) } } } }
        }
    }

    private val GEMINI = Regex("AIza[0-9A-Za-z_-]{20,60}|AQ\\.[0-9A-Za-z_.-]{20,80}")
    private val BEARER = Regex("(?i)bearer\\s+[A-Za-z0-9._~+/=-]{8,}")
    private val ACCOUNT = Regex("accounts/[0-9a-fA-F]{32}")
    private val LINK = Regex("grabador://config#[A-Za-z0-9_-]+")
    /** Seven digits or more, also with spaces, hyphens, dots or brackets between them; first what only looks like that and stays: a date with its time, the id of a job or of a recording, a hash, an address. */
    private val LONG_DIGITS = Regex(
        "((?<![0-9A-Za-z])(?:\\d{4}-\\d\\d-\\d\\d(?:[T _]\\d\\d[:-]\\d\\d(?:[:-]\\d\\d(?:\\.\\d{1,9})?)?Z?)?|[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}|(?=[0-9]*[a-f])[0-9a-f]{12}|[0-9a-f]{64}" +
            "|\\d{1,3}(?:\\.\\d{1,3}){3}(?!\\.?\\d))(?![0-9A-Za-z]))|\\+?\\(?\\d(?:[ ()-]{0,2}\\d|\\.\\d){6,}",
    )
    /** Names whose value never goes in, whatever it is, but for a yes or no. */
    private val PRIVATE = Regex("(?:[a-z]+[_-])*(?:tokens?|passwords?|secrets?|authorization|api[_-]?key|text|texts|content|prompt|words|snippet|points|agreed|transcript|query|title|names?|who|caller|contact|person|other|numbers?|phones?|phone[_-]?number|link)")
    private val CAMEL = Regex("([a-z])([A-Z])")
    private fun private(name: String) = PRIVATE.matches(CAMEL.replace(name, "$1_$2").lowercase())

    /** Masks keys, bearer tokens, Cloudflare account ids and configuration links; [digits] also removes phone numbers ([LONG_DIGITS]: one inside an exception's message). */
    fun scrub(s: String, digits: Boolean = false): String {
        val t = LINK.replace(ACCOUNT.replace(BEARER.replace(GEMINI.replace(s) { mask(it.value) }, "Bearer …"), "accounts/…"), "grabador://config#…")
        return if (digits) LONG_DIGITS.replace(t) { if (it.groups[1] != null) it.value else "#" } else t
    }

    private fun text(s: String) = scrub(s.take(5 * LONG), digits = true).let { if (it.length > LONG || s.length > 5 * LONG) "${it.take(LONG)}… (cut, ${s.length} characters)" else it }

    /** [v], called [name] in its object, as the log may hold it: maps and lists to any depth, numbers and yes/no as they are, anything else as its text without secrets, cut at [LONG]. */
    internal fun clean(v: Any?, name: String = ""): Any = when {
        v == null || v === JSONObject.NULL -> JSONObject.NULL
        v is Boolean -> v
        private(name) -> "(not logged)"
        v is Number -> if (v.toDouble().isFinite()) v else v.toString()
        v is Map<*, *> -> JSONObject().also { o -> for ((k, x) in v) o.put(text(k.toString()), clean(x, k.toString())) }
        v is JSONObject -> clean(v.keys().asSequence().associateWith(v::opt))
        v is JSONArray -> clean((0 until v.length()).map(v::opt))
        v is Iterable<*> -> JSONArray().also { a -> v.forEach { a.put(clean(it)) } }
        else -> text(v.toString())
    }

    /** [t] with its causes, at most 40 lines, as text safe to write down. */
    fun trace(t: Throwable): String = scrub(StringWriter().also { t.printStackTrace(PrintWriter(it)) }.toString().lines().take(40).joinToString("\n"), digits = true)

    /** One line: [t] and each cause with class and message (an SSL failure says CertPathValidatorException only in its cause). */
    fun why(t: Throwable): String = scrub(generateSequence(t) { it.cause }.take(5).joinToString(" <- ") { it.javaClass.name + (it.message?.let { m -> ": $m" } ?: "") }, digits = true)

    /** [data] is called on the log's own thread, a moment later: what changes has to be read before. One that fails costs the object, never the line. */
    fun write(line: String, data: (() -> Map<String, Any?>)? = null) {
        if (dir == null) return
        synchronized(io) { // the lines go in the order of their times
            val now = clock()
            io.execute { append(scrub(line) + if (data == null) "" else " " + runCatching { clean(data()).toString() }.getOrElse { clean(mapOf("not_built" to why(it))) }, now) }
        }
    }

    private fun dayOf(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

    private class Older(val file: File, val day: String, val part: Int)

    /** The files of before today's, oldest first. The ones of an earlier version hold several days and go by their last. */
    private fun older(d: File): List<Older> = d.listFiles().orEmpty().mapNotNull { f ->
        DATED.matchEntire(f.name)?.let { Older(f, it.groupValues[1], it.groupValues[2].toIntOrNull() ?: 1) }
            ?: OLD.matchEntire(f.name)?.let { Older(f, dayOf(f.lastModified()).toString(), -it.groupValues[1].toInt()) }
    }.sortedWith(compareBy({ it.day }, { it.part }))

    /** The day of the last line of [f]. */
    private fun lastDay(f: File): String = runCatching {
        RandomAccessFile(f, "r").use { r ->
            r.seek(maxOf(0, r.length() - 65_536))
            LINE.findAll(String(ByteArray((r.length() - r.filePointer).toInt()).also(r::readFully))).last().groupValues[1]
        }
    }.getOrElse { dayOf(f.lastModified()).toString() }

    @Synchronized private fun append(line: String, now: Long) {
        val d = dir ?: return
        runCatching {
            d.mkdirs()
            val f = File(d, NAME)
            val ts = STAMP.format(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()))
            val bytes = line.lines().joinToString("") { "$ts $it\n" }.toByteArray()
            val today = dayOf(now).toString()
            if (f.length() > 0) {
                val was = day ?: lastDay(f)
                if (was != today || f.length() + bytes.size > PART) { // another day, also an earlier one: a clock set back closes the file too, and no name is ever taken twice
                    val n = maxOf(0, older(d).filter { it.day == was }.maxOfOrNull { it.part } ?: 0) + 1
                    f.renameTo(File(d, "grabador-$was${if (n > 1) "-$n" else ""}.log"))
                    sweep(d, now)
                }
            }
            f.appendBytes(bytes)
            day = today
        }
    }

    /** Deletes what is over [DAYS] days old, and the oldest while all of it could pass [CAP]. shortcut: ages go by the phone's clock, one set months ahead for a moment empties the log; a second clock would be needed. */
    private fun sweep(d: File, now: Long) {
        File(d, SHARED).delete()
        val first = dayOf(now).minusDays(DAYS).toString()
        var room = CAP - PART
        for (o in older(d).asReversed()) { room -= o.file.length(); if (o.day < first || room < 0) o.file.delete() }
    }
}

/** One line of the app's log, also in logcat (`adb logcat -s Grabador`). Never tokens, keys, texts or phone numbers. runCatching: plain JVM unit tests have no Log. */
fun diag(msg: String) {
    runCatching { android.util.Log.i("Grabador", msg) }
    AppLog.write(msg)
}

/** [msg] with the whole object behind it as JSON ([AppLog.clean] keeps the private things out); [data] is built later, on the log's thread ([AppLog.write]). Logcat gets [msg] alone. */
fun diag(msg: String, data: () -> Map<String, Any?>) {
    runCatching { android.util.Log.i("Grabador", msg) }
    AppLog.write(msg, data)
}

/** What [f] gives, or why it did not: one thing Android refuses to tell must not cost the rest of an object. */
internal inline fun tried(f: () -> Any?): Any? = runCatching { f() }.getOrElse { "failed: ${AppLog.why(it)}" }

/** A caught exception, with its stack trace: [msg] says what was being done. */
fun diag(msg: String, t: Throwable) {
    val text = "E $msg: ${AppLog.trace(t)}"
    runCatching { android.util.Log.e("Grabador", text) }
    AppLog.write(text)
}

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
