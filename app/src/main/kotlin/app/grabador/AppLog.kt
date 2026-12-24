package app.grabador

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import androidx.work.ListenableWorker
import androidx.work.Worker
import java.io.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The app's own log, readable without a cable: `filesDir/logs/grabador.log`, one timestamped line per event, rotated at [MAX] bytes into grabador.1.log .. grabador.[KEEP].log
 * (about 4 MB in all). Never keys, tokens, call texts or phone numbers: callers mask what they know ([mask]) and [scrub] masks what looks like a secret in any line.
 * Written through [diag]; before [init] (plain JVM tests) a line only goes to logcat. Lines are appended by one background thread, so a call from the screen never waits for the disk;
 * [flush] (also done by [files]) waits for what was queued.
 */
object AppLog {
    const val NAME = "grabador.log"
    private const val MAX = 1_000_000L
    private const val KEEP = 3
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    @Volatile private var dir: File? = null
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "grabador-log").apply { isDaemon = true } }

    /** Waits (at most 5 s) until every line queued so far is on disk: before the files are read or the process is about to die. */
    fun flush(seconds: Long = 5) { runCatching { io.submit {}.get(seconds, java.util.concurrent.TimeUnit.SECONDS) } }

    fun init(c: Context) { dir = File(c.filesDir, "logs") }

    /** The log files of [c], oldest first: what the server mirrors and what Compartir registro joins. */
    fun files(c: Context): List<File> { flush(60); val d = File(c.filesDir, "logs"); return ((KEEP downTo 1).map { File(d, "grabador.$it.log") } + File(d, NAME)).filter { it.isFile } }

    /** All of it as one file for the share sheet (the FileProvider shares `logs/`), oldest line first. */
    fun combined(c: Context): File = File(File(c.filesDir, "logs").apply { mkdirs() }, "grabador-registro.txt").also { out ->
        out.outputStream().use { o -> files(c).forEach { f -> f.inputStream().use { it.copyTo(o) } } }
    }

    private val GEMINI = Regex("AIza[0-9A-Za-z_-]{20,60}|AQ\\.[0-9A-Za-z_.-]{20,80}")
    private val BEARER = Regex("(?i)bearer\\s+[A-Za-z0-9._~+/=-]{8,}")
    private val ACCOUNT = Regex("accounts/[0-9a-fA-F]{32}")
    private val LINK = Regex("grabador://config#[A-Za-z0-9_-]+")
    private val LONG_DIGITS = Regex("\\+?\\d{7,}")

    /** Masks keys, bearer tokens, Cloudflare account ids and configuration links; [digits] also removes runs of 7+ digits (a phone number inside an exception's message). */
    fun scrub(s: String, digits: Boolean = false): String {
        val t = LINK.replace(ACCOUNT.replace(BEARER.replace(GEMINI.replace(s) { mask(it.value) }, "Bearer …"), "accounts/…"), "grabador://config#…")
        return if (digits) LONG_DIGITS.replace(t, "#") else t
    }

    /** [t] with its causes, at most 40 lines, as text safe to write down. */
    fun trace(t: Throwable): String = scrub(StringWriter().also { t.printStackTrace(PrintWriter(it)) }.toString().lines().take(40).joinToString("\n"), digits = true)

    /** One line: [t] and each cause with class and message (an SSL failure says CertPathValidatorException only in its cause). */
    fun why(t: Throwable): String = scrub(generateSequence(t) { it.cause }.take(5).joinToString(" <- ") { it.javaClass.name + (it.message?.let { m -> ": $m" } ?: "") }, digits = true)

    fun write(line: String, now: Long = System.currentTimeMillis()) { if (dir != null) io.execute { append(line, now) } }

    @Synchronized private fun append(line: String, now: Long) {
        val d = dir ?: return
        runCatching {
            d.mkdirs()
            val f = File(d, NAME)
            if (f.length() > MAX) {
                File(d, "grabador.$KEEP.log").delete()
                for (i in KEEP - 1 downTo 1) File(d, "grabador.$i.log").renameTo(File(d, "grabador.${i + 1}.log"))
                f.renameTo(File(d, "grabador.1.log"))
            }
            val ts = STAMP.format(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()))
            File(d, NAME).appendText(scrub(line).lines().joinToString("") { "$ts $it\n" })
        }
    }
}

/** One line of the app's log, also in logcat (`adb logcat -s Grabador`). Never tokens, keys, texts or phone numbers. runCatching: plain JVM unit tests have no Log. */
fun diag(msg: String) {
    runCatching { android.util.Log.i("Grabador", msg) }
    AppLog.write(msg)
}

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
    if (force || state != lastState) { lastState = state; diag("state ($why) $state") }
}

/** [body] of a worker with a line when it starts and one with how it ended; an exception is written down with its stack and thrown again. */
internal inline fun Worker.traced(name: String, body: () -> ListenableWorker.Result): ListenableWorker.Result {
    diag("worker $name start attempt=$runAttemptCount")
    return try { body().also { diag("worker $name end $it") } } catch (t: Throwable) { diag("worker $name crashed", t); throw t }
}

/** Why Android ended the app's processes since the last look (low memory, a system cleaner, a crash), oldest first: a killed process cannot write it itself. */
internal fun logExits(c: Context) {
    val prefs = Prefs(c)
    val new = c.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 0).filter { it.timestamp > prefs.lastExit }.sortedBy { it.timestamp }
    new.forEach { diag("process ended at ${Instant.ofEpochMilli(it.timestamp)} reason=${it.reason} importance=${it.importance} description=${it.description?.let { d -> AppLog.scrub(d, digits = true) }}") }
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
        diag("app start v=$version sdk=${android.os.Build.VERSION.SDK_INT} model=${android.os.Build.MODEL}")
        diagState(this, "start", force = true)
        runCatching { logExits(this) }.onFailure { diag("reading the process ends failed", it) }
        Repair.resume(this)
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
    const val MODEL_NEXT = "model_next"
    const val SYNC = "sync"

    class Event(val at: Long, val what: String, val arg: String)

    val events = kotlinx.coroutines.flow.MutableStateFlow<List<Event>>(emptyList())

    fun add(what: String, arg: String = "", now: Long = System.currentTimeMillis()) {
        synchronized(this) { events.value = (listOf(Event(now, what, arg)) + events.value).take(SIZE) }
    }
}
