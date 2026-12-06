package app.grabador

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// Transcription on the phone (mode "Solo en este móvil", the person's own keys): Gemini first (Gemini.kt), Cloudflare Workers AI (model @cf/openai/whisper-large-v3-turbo) as the last resort for a piece.
// With a server the phone does not transcribe: it fetches the text the server made ([Tx.serverTexts]).
// Docs: https://developers.cloudflare.com/workers-ai/models/whisper-large-v3-turbo/ (input: `audio` = base64 string, output
// `text`), pricing 46.63 neurons per audio minute and a free 10,000 neurons per day: https://developers.cloudflare.com/workers-ai/platform/pricing/
// Error 3036 (HTTP 429) = the daily free allocation is used up: https://developers.cloudflare.com/workers-ai/platform/errors/

/** One Workers AI account and its token (Workers AI permission only). */
data class CfKey(val account: String, val token: String)

/** One encoded AAC access unit and its presentation time. */
class Frame(val data: ByteArray, val us: Long)

/** ADTS bytes of one request and the audio seconds they hold. */
class Chunk(val bytes: ByteArray, val seconds: Double)

/**
 * A Whisper request is a whole Gemini piece (up to 10 min): the docs give no per-request size or duration limit (measured 02/12/2026: a 10-min piece, 6.6 MB of base64,
 * was answered in 80 s with the whole text, 466 neurons), so there is no chunking and no stitching.
 */
const val PARALLEL = 4
const val NEURONS_PER_SECOND = 46.63 / 60
const val CF_API = "https://api.cloudflare.com/client/v4"
private const val MODEL = "@cf/openai/whisper-large-v3-turbo"
/** Neurons per account per UTC day the app may use: the free allocation of Workers AI (pricing page). Nothing is ever paid. */
const val CF_BUDGET = 10_000.0
/** Gemini requests a day the re-transcription of old texts may use: the lite models allow 500 a day per project, the rest is left for new calls. */
const val RETX_DAILY = 300
private const val FREE_EXHAUSTED = 3036

private val ADTS_RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

/** 7-byte ADTS header (ISO 14496-3) for a [payload]-byte AAC frame; [objectType] 2 = AAC-LC. */
fun adtsHeader(payload: Int, sampleRate: Int, channels: Int, objectType: Int = 2): ByteArray {
    val n = payload + 7
    val sfi = ADTS_RATES.indexOf(sampleRate).also { require(it >= 0) { "sample rate $sampleRate" } }
    return byteArrayOf(
        0xFF.toByte(), 0xF1.toByte(), (((objectType - 1) shl 6) or (sfi shl 2) or (channels shr 2)).toByte(),
        (((channels and 3) shl 6) or (n shr 11)).toByte(), (n shr 3 and 0xFF).toByte(), ((n and 7) shl 5 or 0x1F).toByte(), 0xFC.toByte(),
    )
}

/** All [frames] (not empty) as one ADTS stream, the audio exactly as recorded. */
fun adtsChunk(frames: List<Frame>, sampleRate: Int, channels: Int, objectType: Int = 2): Chunk {
    val frameUs = 1024L * 1_000_000 / sampleRate
    val out = java.io.ByteArrayOutputStream()
    for (f in frames) { out.write(adtsHeader(f.data.size, sampleRate, channels, objectType)); out.write(f.data) }
    return Chunk(out.toByteArray(), (frames.last().us + frameUs - frames.first().us) / 1e6)
}

/** Why a transcription did not happen; the recording stays pending and is retried. */
class TxFail(val kind: String, msg: String, /** earlier retry than the next UTC day: Gemini is back at that moment */ val retryMs: Long? = null,
             /** BUSY because Gemini's answers fail the checks, not because it is unreachable: asking again today would give the same */ val bad: Boolean = false) : Exception(msg) {
    companion object {
        const val OFFLINE = "offline"  // no route to Cloudflare: retried when the network is back
        const val QUOTA = "quota"      // every key used its daily budget, got 3036 or was refused (Workers AI), or Gemini is out for the day: retried after 00:00 UTC or when Gemini is back
        const val KEY = "key"          // no key at all
        const val ERROR = "error"      // anything else (5xx, 429 busy, bad answer): retried with backoff
        const val BUSY = "busy"        // Gemini failed (503, network, invalid answer) through every wait of the pass: the pass ends, WorkManager retries with backoff
    }
}

/**
 * Daily neuron use per account (UTC day, like Cloudflare's allocation and the transcribe CLI ledger), accounts blocked
 * today by 3036 and tokens Cloudflare refused. It only saves requests the free share would refuse: 3036 is the authority.
 */
class Ledger(private val sp: SharedPreferences,
             /** Gemini's daily quota resets at midnight Pacific: its day is that one. (Before [today]: callers pass a trailing lambda for the UTC day.) */
             private val pacific: () -> String = { LocalDate.now(java.time.ZoneId.of("America/Los_Angeles")).toString() },
             private val today: () -> String = { LocalDate.now(ZoneOffset.UTC).toString() }) {
    @Synchronized fun used(account: String) = sp.getFloat("n:$account:${today()}", 0f).toDouble()
    @Synchronized fun add(account: String, n: Double) { sp.edit().putFloat("n:$account:${today()}", (used(account) + n).toFloat()).apply() }
    @Synchronized fun blocked(account: String) = sp.getString("blocked:$account", null) == today()
    @Synchronized fun block(account: String) { sp.edit().putString("blocked:$account", today()).apply() }
    /** A Workers AI token refused today (UTC day, retried tomorrow: a 403 can be temporary). The old permanent `bad:` flags are never read. */
    @Synchronized fun bad(k: CfKey) = sp.getString("off:${k.token.hashCode()}:${k.account}", null) == today()
    @Synchronized fun markBad(k: CfKey) { sp.edit().putString("off:${k.token.hashCode()}:${k.account}", today()).apply() }
    /** Epoch ms until which a Gemini key waits on one model after a 429 (0 = free); the free tier counts per key AND per model, so another model is not affected. Kept on disk so a restart respects it. */
    @Synchronized fun coolUntil(k: CfKey, model: String) = sp.getLong("cool:${k.token.hashCode()}:$model", 0)
    @Synchronized fun cool(k: CfKey, model: String, untilMs: Long) { sp.edit().putLong("cool:${k.token.hashCode()}:$model", untilMs).apply() }
    /** The key answered a request once: "funciona" in Settings. Kept for good, a later refusal or cooldown outranks it. */
    @Synchronized fun worked(k: CfKey) = sp.getBoolean("ok:${k.token.hashCode()}", false)
    @Synchronized fun markWorked(k: CfKey) { if (!worked(k)) sp.edit().putBoolean("ok:${k.token.hashCode()}", true).apply() }
    /** Epoch ms until which a Gemini key is refused (401/403/invalid) for every model, 0 = not. */
    @Synchronized fun refusedUntil(k: CfKey) = sp.getLong("refused:${k.token.hashCode()}", 0)
    @Synchronized fun refuse(k: CfKey, untilMs: Long) { sp.edit().putLong("refused:${k.token.hashCode()}", untilMs).apply() }
    /** Epoch ms at which the caller may send its next request to [k] on [model] and reserves the one [gapMs] after it: one clock per (key, model) for every call and re-transcription, kept on disk. */
    @Synchronized fun nextSlot(k: CfKey, model: String) = sp.getLong("next:${k.token.hashCode()}:$model", 0)
    @Synchronized fun slot(k: CfKey, model: String, gapMs: Long): Long {
        val t = maxOf(System.currentTimeMillis(), nextSlot(k, model))
        sp.edit().putLong("next:${k.token.hashCode()}:$model", t + gapMs).apply()
        return t
    }
    /** Gemini requests spent today (Pacific day) on re-transcribing old texts, against [RETX_DAILY]. */
    @Synchronized fun retx() = sp.getInt("retx:${pacific()}", 0)
    /** Today by Gemini's clock (Pacific). */
    @Synchronized fun pacificDay() = pacific()
    @Synchronized fun addRetx(n: Int) { sp.edit().putInt("retx:${pacific()}", retx() + n).apply() }
}

/** Gemini's text of the pieces of one recording that are already done, so a later pass never asks for them again, and when the recording first asked. */
interface PieceStore {
    operator fun get(key: String): String?
    operator fun set(key: String, text: String)
    /** Epoch ms of the first try of this recording (set when first read). */
    val firstAt: Long
}

class MemPieces(override val firstAt: Long = System.currentTimeMillis()) : PieceStore {
    private val m = java.util.concurrent.ConcurrentHashMap<String, String>()
    override fun get(key: String) = m[key]
    override fun set(key: String, text: String) { m[key] = text }
}

/** [PieceStore] in a folder of the app: one `<key>.txt` per piece (temp file + rename), and `first` with the epoch ms of the first try. */
class FilePieces(private val dir: File, private val now: () -> Long = System::currentTimeMillis) : PieceStore {
    override fun get(key: String) = File(dir, "$key.txt").takeIf { it.isFile }?.readText()
    override fun set(key: String, text: String) {
        dir.mkdirs()
        val tmp = File(dir, "$key.part")
        tmp.writeText(text)
        check(tmp.renameTo(File(dir, "$key.txt"))) { "rename failed" }
    }
    override val firstAt: Long get() = synchronized(this) {
        val f = File(dir, "first")
        f.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull() ?: now().also { dir.mkdirs(); f.writeText(it.toString()) }
    }
}

/** A Gemini piece unanswered for this long (since the recording first asked) goes through Whisper rather than leave the person with no text. */
const val GIVE_UP_MS = 24L * 3600 * 1000

/**
 * Gemini first, piece by piece ([PARALLEL] at a time); the last resort for a piece is Workers AI, the whole piece as one request, rotating keys while the free share
 * ([budget] neurons a day) lasts. A key that answered 3036 is skipped until the next UTC day, a refused key (401/403) too (a 403 can be temporary). Text or a [TxFail].
 */
class Whisper(private val keys: List<CfKey>, private val ledger: Ledger, private val budget: Double, private val api: String = CF_API, private val gemini: Gemini? = null) {
    /** Engines ("<provider>:<model>") and languages the providers reported for the recording last passed to [transcribeRecording] (only those that wrote words). */
    val used: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    val langs: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** One Workers AI request for [c]; only the tests call it (the app goes through [transcribeRecording]). */
    internal fun transcribe(c: Chunk): String {
        used.clear(); langs.clear()
        return cfChunk(c)
    }

    /**
     * A whole recording in pieces of 10 min, [PARALLEL] at a time, joined by newlines. A piece already in [store] is not asked again. A piece Gemini cannot give is NOT
     * sent to Whisper (it invents phrases on quiet audio): with [fallback] it ends the pass with [TxFail.BUSY] (retried later, the pieces done are kept) until [giveUpMs]
     * after the recording's first try, or at once when Gemini is out for the day or every key is refused or on its daily quota; only then the piece goes to Workers AI, with a stamp of its own
     * (Workers AI gives no times). Without a Gemini key every piece does. Without [fallback] (re-doing a text that exists) Whisper is never used and an empty piece is
     * Gemini's answer, unless the old text had words ([keepOld]) and the piece is over 90 s: that is a failed answer ([TxFail.bad]), the old text stays.
     * A [silent] recording is not sent anywhere: its text is empty. shortcut: only a whole recording is judged (its peak, see [soundless]); a silent stretch inside a long call goes to Gemini and only the prompt guards it.
     * shortcut: a piece that fell back has one stamp per 10 min, not per 30 s; add Workers AI segments if it matters.
     */
    fun transcribeRecording(
        frames: Sequence<Frame>, rate: Int, channels: Int, objectType: Int, store: PieceStore = MemPieces(), fallback: Boolean = true, giveUpMs: Long = GIVE_UP_MS, keepOld: Boolean = false, silent: Boolean = false,
    ): String {
        used.clear(); langs.clear()
        if (silent) { used += "silence:"; return "" } // [silent]: the recording has no sound at all, and models invent speech for that (Gemini: «Las matemáticas son muy difíciles.»): no request
        val first = store.firstAt
        return parallel(framePieces(frames, rate), PARALLEL) { p ->
            val key = "${Math.round(p.startS)}_${Math.round(p.seconds)}"
            store[key]?.let { used += "gemini:" + store["$key.model"].orEmpty(); return@parallel it } // a piece kept from an earlier pass: Gemini wrote it (the model is "" for a piece kept before 1.12)
            fun keep(text: String, model: String) { store["$key.model"] = model; store[key] = text }
            val whole = adtsChunk(p.frames, rate, channels, objectType)
            fun chain() = cfChunk(whole).replace(Regex("\\s+"), " ").trim().let { if (it.isEmpty()) it else stamp(Math.round(p.startS).toInt()) + " " + it }
            fun say(m: String) = diag("tx piece ${Math.round(p.startS)}s/${Math.round(p.seconds)}s $m")
            fun lost(): Nothing = throw TxFail(TxFail.BUSY, "Gemini: nothing said in ${p.seconds.toInt()} s", bad = true)
            fun nothing(model: String): String = if (fallback) chain() else if (keepOld && p.seconds > 90) lost() else { used += "gemini:$model"; keep("", model); "" }
            if (gemini == null) return@parallel chain()
            when (val g = gemini.transcribe(whole.bytes, p.seconds)) {
                is Gem.Text -> {
                    say("gemini ok ${g.model}"); used += "gemini:${g.model}"
                    shiftStamps(tidy(g.text.trim()), p.startS).also { if (it.isBlank() && !fallback && keepOld && p.seconds > 90) lost(); keep(it, g.model) }
                }
                is Gem.Empty -> { say("gemini empty, ${if (fallback) "whisper" else "kept empty"}"); nothing(g.model) }
                is Gem.Out -> { say("gemini out until=${g.untilMs}, ${if (fallback) "whisper" else "stop"}"); if (fallback && (keys.isNotEmpty() || g.untilMs == 0L)) chain() else throw TxFail(if (g.untilMs > 0) TxFail.QUOTA else TxFail.KEY, "Gemini out", g.untilMs.takeIf { it > 0 }?.minus(System.currentTimeMillis())) }
                is Gem.Later -> { // the reason without its tail: "line repeated: <text>" carries words of the call
                    val whisper = fallback && System.currentTimeMillis() - first >= giveUpMs
                    say("gemini later (${g.why.substringBefore(':')}), ${if (whisper) "whisper" else "retry later"}")
                    if (whisper) chain() else throw TxFail(TxFail.BUSY, "Gemini: ${g.why}", bad = g.bad)
                }
            }
        }.filter { it.isNotBlank() }.joinToString("\n")
    }

    /** [work] on every item, [width] at a time, results in order; after the first failure nothing more is sent. */
    private fun <T> parallel(items: Sequence<T>, width: Int, work: (T) -> String): List<String> {
        val pool = Executors.newFixedThreadPool(width)
        val gate = java.util.concurrent.Semaphore(width) // bounds the items held in memory on a long call
        val failed = java.util.concurrent.atomic.AtomicReference<Throwable>()
        try {
            // after the first failure nothing more is sent: the whole recording is retried later, extra uploads would only spend neurons
            val parts = items.takeWhile { failed.get() == null }.map { c ->
                gate.acquire()
                pool.submit<String> {
                    try { if (failed.get() == null) work(c) else "" } catch (t: Throwable) { failed.compareAndSet(null, t); throw t } finally { gate.release() }
                }
            }.toList()
            // every started item is waited for, even after a failure: its result may be a Gemini piece the next pass will not have to ask for again
            val done = parts.map { f -> runCatching { f.get() } }
            done.firstOrNull { it.isFailure }?.exceptionOrNull()?.let { e -> throw (e as? java.util.concurrent.ExecutionException)?.cause ?: e }
            return done.map { it.getOrThrow() }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun pick(estimate: Double): CfKey = synchronized(ledger) {
        if (keys.isEmpty()) throw TxFail(TxFail.KEY, "no usable Cloudflare key")
        if (keys.all(ledger::bad)) throw TxFail(TxFail.QUOTA, "every Cloudflare key refused today") // tried again after 00:00 UTC
        val ok = keys.filter { !ledger.bad(it) && !ledger.blocked(it.account) }
        val k = ok.firstOrNull { ledger.used(it.account) + estimate <= budget } ?: throw TxFail(TxFail.QUOTA, "free share used on every key")
        ledger.add(k.account, estimate) // reserved before the upload, corrected with the answer's usage
        k
    }

    private fun netFail(e: IOException) = TxFail(if (e is UnknownHostException || e is ConnectException || e is java.net.NoRouteToHostException) TxFail.OFFLINE else TxFail.ERROR, e.toString())

    private fun cfChunk(c: Chunk): String {
        val estimate = c.seconds * NEURONS_PER_SECOND
        while (true) {
            val k = pick(estimate)
            val (code, body) = try { post(k, c.bytes) } catch (e: IOException) {
                ledger.add(k.account, -estimate)
                throw netFail(e)
            }
            val o = runCatching { JSONObject(body) }.getOrNull()
            val errors = o?.optJSONArray("errors") ?: JSONArray()
            val codes = (0 until errors.length()).map { errors.optJSONObject(it)?.optInt("code") }
            if (code == 200 && o?.optBoolean("success") == true) {
                val r = o.getJSONObject("result")
                ledger.markWorked(k)
                r.optJSONObject("usage")?.optDouble("neurons")?.takeIf { it.isFinite() && it >= 0 }?.let { ledger.add(k.account, it - estimate) }
                if (!r.has("text")) throw TxFail(TxFail.ERROR, "answer without text") // silence is "text":"", a missing field is a broken answer
                val text = r.getString("text")
                if (text.isNotBlank()) { // an engine that wrote nothing is not credited with the text
                    used += "cloudflare:$MODEL"
                    r.optJSONObject("transcription_info")?.optString("language")?.takeIf { it.isNotEmpty() }?.let { langs += it }
                }
                return text
            }
            when {
                FREE_EXHAUSTED in codes -> { ledger.add(k.account, -estimate); ledger.block(k.account) } // next key
                code == 401 || code == 403 -> { ledger.add(k.account, -estimate); ledger.markBad(k) }     // next key
                else -> throw TxFail(TxFail.ERROR, "HTTP $code ${codes.filterNotNull()}")
            }
        }
    }

    /** POST /accounts/{id}/ai/run/{model} with {"audio": base64}; no redirects, bounded timeouts (a 10-min piece took 80 s to answer). */
    private fun post(k: CfKey, adts: ByteArray): Pair<Int, String> {
        val body = ("{\"audio\":\"" + Base64.getEncoder().encodeToString(adts) + "\"}").toByteArray()
        val conn = request("$api/accounts/${k.account}/ai/run/$MODEL", k.token, 300_000)
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(body.size)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val text = (if (code < 400) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return code to text
        } finally {
            conn.disconnect()
        }
    }
}

/** Transcription state of a recording (absent = done when its text exists, else waiting for its first try). */
class TxStates(c: Context) {
    val sp: SharedPreferences = c.getSharedPreferences("tx", Context.MODE_PRIVATE)
    operator fun get(key: String): String? = sp.getString(key, null)
    operator fun set(key: String, v: String?) = sp.edit().apply { if (v == null) remove(key) else putString(key, v) }.apply()
}

/** What the re-transcription does with one recording that has a text: [Skip] (Gemini made it), [Full] (the day's share of requests has no room for it: stop for today), [Go]. */
enum class Retx { Skip, Full, Go }

/** [info] = who made the text, [manual] = «Volver a transcribir» (always goes, outside the daily limit), [usedToday] = requests spent today, [pieces] = what this recording needs at most. */
fun retx(info: TxInfo?, manual: Boolean, usedToday: Int, pieces: Int, cap: Int = RETX_DAILY) = when {
    manual -> Retx.Go
    info.byGemini() -> Retx.Skip
    usedToday + pieces > cap -> Retx.Full
    else -> Retx.Go
}

/** Glue: which recordings still need a text, where texts live (filesDir/texto/<name>.txt), when to try again. */
object Tx {
    /** Recording key being transcribed now, for the screen. */
    @Volatile var running: String? = null
        private set
    /** A new recording wants a pass: the re-transcription of old texts yields at its next recording boundary. */
    @Volatile private var urgent = false
    /** Texts replaced by a re-transcription are kept here: filesDir/texto/old/<name>.<epoch ms>.txt (Search and the backup only read the .txt files directly in texto). */
    private const val OLD = "old"
    private const val REDO = "redo"
    /** TxStates key prefix: "<prefix><recording key>" = the Pacific day on which Gemini's answers for it failed the checks. */
    const val BAD = "bad:"

    fun dir(c: Context) = File(c.filesDir, "texto").apply { mkdirs() }
    fun file(c: Context, name: String) = File(dir(c), "$name.txt")
    fun text(c: Context, name: String): String? = file(c, name).takeIf { it.isFile }?.readText()
    /** Gemini pieces already done for recording [key] (see [PieceStore]). */
    fun pieces(c: Context, key: String) = File(c.filesDir, "gpieces/$key")

    /** Right now on a background thread (after a recording is saved), plus the queued worker as the safety net. */
    fun now(c: Context) {
        val app = c.applicationContext
        urgent = true
        Thread {
            val fail = runCatching { runAll(app) }.getOrElse { TxFail(TxFail.ERROR, it.toString()) }
            when (fail?.kind) {
                null, TxFail.KEY -> {}
                TxFail.QUOTA -> kick(app, fail!!.retryMs ?: untilNextUtcDay())
                else -> kick(app) // offline, busy or error: the worker waits for the network, then backs off
            }
        }.start()
    }

    /** Queue a pass when the network is up; [delayMs] for quota (next UTC day). */
    fun kick(c: Context, delayMs: Long = 0) {
        WorkManager.getInstance(c).enqueueUniqueWork("tx", if (delayMs > 0) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<TxWorker>().setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS).build())
    }

    /** The «Volver a transcribir» action: [name] is queued for Gemini whatever made its text, outside the daily limit of the automatic ones. */
    fun redo(c: Context, name: String) {
        TxStates(c)[idOf(name) ?: name] = REDO
        diag("retx ${tag(idOf(name) ?: name)} queued by hand")
        now(c)
    }

    /**
     * Every published recording without a text, newest first, one at a time in this process. Writes the text (temp file +
     * rename), indexes it and queues its backup. Then, with a Gemini key, every recording whose text Gemini did not make (all of them before 1.9.0; [byGemini]) or that was
     * sent to [redo], newest first, as the lite Gemini models only: never Whisper, never the models whose daily quota new calls need, at most [RETX_DAILY] requests a day, yielding to a new recording at each boundary;
     * the Gemini text replaces the old one ([replace]). Returns the failure that stopped the pass, null when nothing is left (or the day's share of re-transcription is used).
     * With a server it only asks the server for the texts it made ([serverTexts]). Never touches the audio: it is only read.
     */
    @Synchronized fun runAll(c: Context, stopped: () -> Boolean = { false }): TxFail? {
        urgent = false
        val prefs = Prefs(c)
        val states = TxStates(c)
        val recs = Library.list(c, 100_000)
        if (prefs.mode == Mode.Server) return prefs.backup?.let { serverTexts(c, it, prefs.device, recs, Uploads(c), states) }
        val ledger = Ledger(c.getSharedPreferences("ledger", Context.MODE_PRIVATE))
        val keys = prefs.geminiKeys
        val gemini = keys.takeIf { it.isNotEmpty() }?.let { Gemini(it, ledger, prefs.languages) }
        val lite = keys.takeIf { it.isNotEmpty() }?.let { Gemini(it, ledger, prefs.languages, GEMINI_LITE) }
        val whisper = Whisper(prefs.cfKeys, ledger, CF_BUDGET, gemini = gemini)
        diag("tx pass: recordings=${recs.size} withText=${recs.count { file(c, it.name).isFile }} geminiKeys=${keys.size}")
        for (r in recs) {
            if (file(c, r.name).isFile || r.key in Library.busy) continue
            running = r.key
            try {
                val text = Library.frames(c, r.uri) { rate, ch, obj, frames -> whisper.transcribeRecording(frames, rate, ch, obj, FilePieces(pieces(c, r.key)), silent = soundless(c, r)) }
                TxInfos(c)[r.key] = info(whisper)
                save(c, r.name, text)
                diag("tx ${tag(r.key)} text saved (transcribed)")
                pieces(c, r.key).deleteRecursively()
                states[r.key] = null
            } catch (e: TxFail) {
                diag("tx ${tag(r.key)} failed ${e.kind}")
                states[r.key] = e.kind
                if (e.kind != TxFail.ERROR) return e // the same answer would come for the next one
            } catch (e: Exception) {
                diag("tx ${tag(r.key)} error ${e.javaClass.simpleName}")
                states[r.key] = TxFail.ERROR // unreadable file: kept, shown, retried on the next pass
            } finally {
                running = null
                GrabadorService.bump()
            }
        }
        if (lite == null) return null
        val redoWhisper = Whisper(prefs.cfKeys, ledger, CF_BUDGET, gemini = lite)
        return redoAll(c, recs, states, ledger, stopped, { lite.requests.get() }) { r ->
            val keepOld = text(c, r.name).orEmpty().isNotBlank()
            val text = Library.frames(c, r.uri) { rate, ch, obj, frames -> redoWhisper.transcribeRecording(frames, rate, ch, obj, FilePieces(pieces(c, r.key)), fallback = false, keepOld = keepOld, silent = soundless(c, r)) }
            text to info(redoWhisper)
        }
    }

    /**
     * With a server the phone does not transcribe: each recording whose audio the server confirmed and that has no text asks for the text the server made (GET /texto, proving it holds
     * the audio with the sha256 of its backup receipt). 404 = the server is still working on it: it waits for the next pass (the 15-minute watch, or the backup pass that follows an upload) or for [SrvTextWorker], which holds the request open right after an upload ([SrvText]).
     * Unreachable or refused = [TxFail.OFFLINE]. [kick] off in tests (no WorkManager).
     */
    internal fun serverTexts(c: Context, target: BackupConfig, device: String, recs: List<Library.Rec>, ups: Store, states: TxStates, kick: Boolean = true,
                             fetch: (url: String, token: String, device: String, name: String, audioSha: String) -> String? = Setup::fetchText): TxFail? {
        var saved = false
        try {
            for (r in recs) {
                if (file(c, r.name).isFile || r.key in Library.busy) continue
                val sha = confirmed(ups[r.key], target.url) ?: continue // not uploaded yet: the backup pass asks again when it is
                val text = try { fetch(target.url, target.token, device, r.name, sha) } catch (e: IOException) {
                    diag("tx ${tag(r.key)} server text offline ${e.javaClass.simpleName}")
                    return TxFail(TxFail.OFFLINE, e.toString())
                } ?: continue
                TxInfos(c)[r.key] = TxInfo(listOf("server:"), null, System.currentTimeMillis())
                save(c, r.name, text, false)
                saved = true
                diag("tx ${tag(r.key)} text saved (from the server)")
                states[r.key] = null
                GrabadorService.bump()
            }
        } finally {
            if (saved && kick) Sync.kick(c) // one backup pass for all of them
        }
        return null
    }

    /** The automatic and by-hand re-transcription: [work] gives the new text and who made it, [requests] counts the Gemini requests sent so far. Separate from [runAll] so the loop is testable without MediaStore. */
    internal fun redoAll(c: Context, recs: List<Library.Rec>, states: TxStates, ledger: Ledger, stopped: () -> Boolean, requests: () -> Int, cap: Int = RETX_DAILY, kick: Boolean = true, work: (Library.Rec) -> Pair<String, TxInfo>): TxFail? {
        val infos = TxInfos(c)
        val today = ledger.pacificDay()
        for (r in recs) {
            if (stopped() || urgent) return null
            if (!file(c, r.name).isFile || r.key in Library.busy) continue
            val byHand = states[r.key] == REDO
            if (!byHand && states[BAD + r.key] == today) continue // its answers failed the checks today: the same request would burn quota again
            val est = maxOf(1, ((r.durationMs + PIECE_US / 1000 - 1) / (PIECE_US / 1000)).toInt())
            val decision = retx(infos[r.key], byHand, ledger.retx(), est, cap)
            if (decision != Retx.Skip) diag("retx ${tag(r.key)} $decision usedToday=${ledger.retx()} pieces=$est by-hand=$byHand") // Skip is every Gemini text, every pass: not worth a line
            when (decision) {
                Retx.Skip, Retx.Full -> continue // Full: no room today for this one, a by-hand one further down may still go
                Retx.Go -> {}
            }
            running = r.key
            val before = requests()
            try {
                val (text, info) = work(r)
                replace(c, r.name, text, kick)
                infos[r.key] = info // after the text: a failed write must not leave the old text marked as Gemini's
                diag("retx ${tag(r.key)} text replaced")
                pieces(c, r.key).deleteRecursively()
                states[r.key] = null
                states[BAD + r.key] = null
            } catch (e: TxFail) {
                diag("retx ${tag(r.key)} failed ${e.kind}${if (e.bad) " bad answer" else ""}")
                if (e.bad) { states[BAD + r.key] = today; states[r.key] = null; continue } // not Gemini's fault of the moment: skip it for the day, the rest go on
                return if (e.kind == TxFail.QUOTA || e.kind == TxFail.KEY) null else e // Gemini out for the day or no key: nothing to retry before tomorrow; busy or offline: a later pass
            } catch (e: Exception) {
                diag("retx ${tag(r.key)} error ${e.javaClass.simpleName}")
                continue // unreadable file: it keeps the text it has
            } finally {
                ledger.addRetx(requests() - before)
                running = null
                GrabadorService.bump()
            }
        }
        return null
    }

    /** The loudest sample recorded for [r] never rose above the noise floor ([silence] says SILENT_ALL); an unknown peak (-1: made before 1.5.0) is not silence. */
    internal fun soundless(c: Context, r: Library.Rec) = Facts(c)[r.key]?.peak?.takeIf { it >= 0 }?.let { silence(r.durationMs, 0, it) == SILENT_ALL } == true

    private fun info(w: Whisper) = TxInfo(w.used.sorted(), w.langs.singleOrNull() ?: w.langs.sorted().joinToString("/").ifEmpty { null }, System.currentTimeMillis())

    fun save(c: Context, name: String, text: String, kick: Boolean = true) {
        val f = file(c, name)
        val tmp = File(f.path + ".part")
        tmp.writeText(text)
        check(tmp.renameTo(f)) { "rename failed" }
        Search.put(c, name, text)
        if (kick) Sync.kick(c)
    }

    /** The phone itself rewrote this text: [replace] left a copy of the earlier version in texto/old. */
    fun rewritten(c: Context, name: String) = File(dir(c), OLD).list { _, n -> n.startsWith("$name.") }?.isNotEmpty() == true

    /**
     * [save] for a recording that has a text: the old one is copied to texto/old first ([rewritten]), so the sync, which finds the new bytes differ from what its receipt confirmed,
     * sends them with `X-Replace` and the receiver keeps the old version under its own name.
     */
    fun replace(c: Context, name: String, text: String, kick: Boolean = true) {
        val f = file(c, name)
        if (f.isFile) f.copyTo(File(File(dir(c), OLD).apply { mkdirs() }, "$name.${System.currentTimeMillis()}.txt"))
        save(c, name, text, kick)
    }
}

class TxWorker(private val c: Context, p: WorkerParameters) : Worker(c, p) {
    override fun doWork(): Result = Tx.runAll(c, ::isStopped).let { fail -> when (fail?.kind) {
        null -> Result.success()
        TxFail.QUOTA -> { Tx.kick(c, fail!!.retryMs ?: untilNextUtcDay()); Result.success() }
        TxFail.KEY -> Result.success() // new keys from the receiver's /config queue a pass
        else -> Result.retry()
    } }
}

fun untilNextUtcDay(now: Long = System.currentTimeMillis()): Long {
    val next = java.time.Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate().plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
    return next - now + 5 * 60_000
}

/** AAC track of [uri] as frames, with MediaExtractor (https://developer.android.com/reference/android/media/MediaExtractor). */
fun <T> Library.frames(c: Context, uri: Uri, use: (rate: Int, channels: Int, objectType: Int, Sequence<Frame>) -> T): T {
    val ex = MediaExtractor()
    try {
        ex.setDataSource(c, uri, null)
        val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC }
        val f = ex.getTrackFormat(track)
        ex.selectTrack(track)
        // AudioSpecificConfig: the first 5 bits are the object type (2 = LC); absent means LC, what Recorder writes
        val obj = f.getByteBuffer("csd-0")?.let { (it.get(0).toInt() and 0xFF) shr 3 } ?: 2
        val buf = ByteBuffer.allocate(1 shl 16)
        val frames = generateSequence {
            val n = ex.readSampleData(buf, 0)
            if (n < 0) null else Frame(ByteArray(n).also { buf.position(0); buf.get(it, 0, n) }, ex.sampleTime).also { ex.advance() }
        }
        return use(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), f.getInteger(MediaFormat.KEY_CHANNEL_COUNT), obj, frames)
    } finally {
        ex.release()
    }
}
