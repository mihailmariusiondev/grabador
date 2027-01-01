package app.grabador

import android.content.Context
import java.io.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONArray
import org.json.JSONObject

// The same file in every app of this log (only the package line differs). Each app declares beside it: [LOG] (name of its files and logcat tag), [logDir],
// [LOG_PRIVATE] (names whose value never goes in) and [LOG_DIGITS] (whether long numbers are masked).

/**
 * The app's own log: `<LOG>.log` in [logDir] holds today, one timestamped line per event, `<time> <text> {json}`, where the JSON is the whole object behind it. Each earlier
 * day is `<LOG>-<day>.log`, cut into `-2`, `-3`… at [PART] bytes; [DAYS] days are kept, [CAP] bytes in all. Callers mask what they know ([mask]), [scrub] masks what looks like a secret in any line,
 * and [clean] leaves out of an object what [LOG_PRIVATE] names.
 * Written through [diag]; before [init] (plain JVM tests) a line only goes to logcat. One background thread builds the objects and appends the lines, so a call from the screen or from a recording never waits
 * for the disk or for Android; [flush] (also done by [files]) waits for what was queued.
 */
object AppLog {
    const val NAME = "$LOG.log"
    private const val SHARED = "$LOG-registro.txt"
    /** The file that grows is sent whole every half hour, a full one once more and never again: small ones cost the data plan less (the receiver takes 8 MiB a file). */
    internal const val PART = 256_000L
    internal const val CAP = 60_000_000L
    internal const val DAYS = 30L
    /** Characters of one text of an object. */
    internal const val LONG = 16_000
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    private val DATED = Regex("$LOG-(\\d{4}-\\d\\d-\\d\\d)(?:-(\\d+))?\\.log")
    private val OLD = Regex("$LOG\\.([1-3])\\.log") // before 2.0.2, by size and not by day
    private val LINE = Regex("(?m)^(\\d{4}-\\d\\d-\\d\\d) \\d\\d:\\d\\d:")
    @Volatile private var dir: File? = null
    private var day: String? = null // of the last line of [NAME]; null = written by an earlier process: [lastDay]
    /** The tests put theirs here. */
    @Volatile internal var clock: () -> Long = System::currentTimeMillis
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "$LOG-log").apply { isDaemon = true } }

    /** Waits (at most 5 s) until every line queued so far is on disk: before the files are read or the process is about to die. */
    fun flush(seconds: Long = 5) { runCatching { io.submit {}.get(seconds, java.util.concurrent.TimeUnit.SECONDS) } }

    @Synchronized fun init(c: Context) { dir = logDir(c); day = null }

    /** The log files of [c], oldest first: what the server mirrors and what Compartir registro joins. */
    fun files(c: Context): List<File> { flush(60); return all(logDir(c)) }

    private fun all(d: File) = older(d).map { it.file } + listOf(File(d, NAME)).filter { it.isFile }

    /** All of it as one file for a share sheet (a FileProvider of [logDir]), oldest line first. It goes away with the next [sweep]. */
    fun combined(c: Context): File {
        flush(60)
        return synchronized(this) { // no file changes its name meanwhile; the lines of now wait in their queue
            val d = logDir(c).apply { mkdirs() }
            File(d, SHARED).also { out -> out.outputStream().use { o -> all(d).forEach { f -> f.inputStream().use { it.copyTo(o) } } } }
        }
    }

    private val GEMINI = Regex("AIza[0-9A-Za-z_-]{20,60}|AQ\\.[0-9A-Za-z_.-]{20,80}")
    private val BEARER = Regex("(?i)bearer\\s+[A-Za-z0-9._~+/=-]{8,}")
    private val ACCOUNT = Regex("accounts/[0-9a-fA-F]{32}")
    private val LINK = Regex("grabador://config#[A-Za-z0-9_-]+")
    private val CAMEL = Regex("([a-z])([A-Z])")
    /** Seven digits or more, also with spaces, hyphens, dots, slashes, underscores or brackets between them; first what only looks like that and stays: a date with its time, the id of a job or of a recording, a hash, an address. */
    private val LONG_DIGITS = Regex(
        "((?<![0-9A-Za-z])(?:\\d{4}-\\d\\d-\\d\\d(?:[T _]\\d\\d[:-]\\d\\d(?:[:-]\\d\\d(?:\\.\\d{1,9})?)?Z?)?|[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}|(?=[0-9]*[a-f])[0-9a-f]{12}|[0-9a-f]{64}" +
            "|(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)(?:\\.(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)){3}(?!\\.?\\d))(?![0-9A-Za-z]))|\\+?\\(?\\d(?:[ \\u00a0()_/-]{0,2}(?!(?<=_)[0-9a-f]{12}(?![0-9A-Za-z]))\\d|\\.\\d){6,}",
    )
    /** Masks keys, bearer tokens, Cloudflare account ids and configuration links; [digits] also removes phone numbers ([LONG_DIGITS]: one inside an exception's message). */
    fun scrub(s: String, digits: Boolean = false): String {
        val t = LINK.replace(ACCOUNT.replace(BEARER.replace(GEMINI.replace(s) { mask(it.value) }, "Bearer …"), "accounts/…"), "grabador://config#…")
        return if (digits) LONG_DIGITS.replace(t) { if (it.groups[1] != null) it.value else "#" } else t
    }

    private fun private(name: String) = LOG_PRIVATE.matches(CAMEL.replace(name, "$1_$2").lowercase())

    private fun text(s: String) = scrub(s.take(5 * LONG), LOG_DIGITS).let { if (it.length > LONG || s.length > 5 * LONG) "${it.take(LONG)}… (cut, ${s.length} characters)" else it }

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
    fun trace(t: Throwable): String = scrub(StringWriter().also { t.printStackTrace(PrintWriter(it)) }.toString().lines().take(40).joinToString("\n"), LOG_DIGITS)

    /** One line: [t] and each cause with class and message (an SSL failure says CertPathValidatorException only in its cause). */
    fun why(t: Throwable): String = scrub(generateSequence(t) { it.cause }.take(5).joinToString(" <- ") { it.javaClass.name + (it.message?.let { m -> ": $m" } ?: "") }, LOG_DIGITS)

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
                    f.renameTo(File(d, "$LOG-$was${if (n > 1) "-$n" else ""}.log"))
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

/** A key as the log and the screens may show it. */
fun mask(key: String) = if (key.length > 8) key.take(4) + "…" + key.takeLast(4) else "…"

private val TAG = LOG.replaceFirstChar(Char::uppercase)

/** One line of the app's log, also in logcat (`adb logcat -s <Tag>`). runCatching: plain JVM unit tests have no Log. */
fun diag(msg: String) {
    runCatching { android.util.Log.i(TAG, msg) }
    AppLog.write(msg)
}

/** [msg] with the whole object behind it as JSON ([AppLog.clean] keeps the private things out); [data] is built later, on the log's thread ([AppLog.write]). Logcat gets [msg] alone. */
fun diag(msg: String, data: () -> Map<String, Any?>) {
    runCatching { android.util.Log.i(TAG, msg) }
    AppLog.write(msg, data)
}

/** A caught exception, with its stack trace: [msg] says what was being done. */
fun diag(msg: String, t: Throwable) {
    val text = "E $msg: ${AppLog.trace(t)}"
    runCatching { android.util.Log.e(TAG, text) }
    AppLog.write(text)
}
