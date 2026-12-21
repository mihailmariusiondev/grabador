package app.grabador

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.work.*
import java.io.File
import java.nio.ByteBuffer
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow

// Transcription always happens on the phone, with the person's own keys, through Gemini only (Gemini.kt): one model writes a whole recording, and Whisper never runs.
// A server, when there is one, only receives the audio, the text and the log: it never transcribes for the phone and the phone never waits for it.

/** A Gemini API key. */
data class GKey(val token: String)

/** One encoded AAC access unit and its presentation time. */
class Frame(val data: ByteArray, val us: Long)

/** ADTS bytes of one request and the audio seconds they hold. */
class Chunk(val bytes: ByteArray, val seconds: Double)

/** Gemini requests a day the automatic re-transcription of old texts may use: new calls come first, and each model gives only about 20 a day, so this can never use up what they need. */
const val RETX_DAILY = 10

internal val ADTS_RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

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
    /** The message for the log: "line repeated: <words of the call>" keeps only its first two words. */
    val loggable: String get() = message.orEmpty().replace(Regex("line repeated:.*"), "line repeated")
    /** What the pass reports once no model is left: the day's limit when the model is out until [retryMs], else busy. */
    fun final() = TxFail(if (retryMs != null) QUOTA else BUSY, message.orEmpty(), retryMs, bad)
    /** Why, as a short code the screen turns into words ([reasonOf]); never the message itself, which may hold words of the call. */
    val reason: String get() = reasonOf(kind, message.orEmpty())
    companion object {
        const val OFFLINE = "offline"  // kept for the state an older version stored: no route to the provider, retried when the network is back
        const val QUOTA = "quota"      // every Gemini key is at its daily limit or refused: retried when Gemini is back
        const val KEY = "key"          // no key at all
        const val ERROR = "error"      // anything else (5xx, 429 busy, bad answer): retried with backoff
        const val BUSY = "busy"        // Gemini failed (503, network, invalid answer) through every wait of the pass: the pass ends, WorkManager retries with backoff
        const val MODEL = "model"      // this model cannot finish the recording (out for the day, bad answer, busy for [MODEL_BUSY_PASSES] passes): [Tx.overModels] restarts the WHOLE recording on the next model
    }
}

/**
 * The plain reason behind a failed pass, from its [kind] and the message Gemini.kt builds: busy (5xx), limit (429), cooling (every key resting), timeout (no answer in 5 min), network (the connection broke),
 * repeated (an answer stuck on one line), rejected (an answer that failed the other checks), ruled_out (every model gave up on this recording today), quota, key, error.
 * Only this code is stored ([Tx.WHY]): the screen never sees, and the prefs never hold, a message that could carry words of the call.
 */
fun reasonOf(kind: String, message: String): String = when {
    kind == TxFail.KEY -> "key"
    kind == TxFail.QUOTA -> "quota"
    "line repeated" in message -> "repeated"
    Regex("HTTP 5\\d\\d").containsMatchIn(message) -> "busy"
    "HTTP 429" in message -> "limit"
    "cooling" in message -> "cooling"
    "ruled out" in message -> "ruled_out"
    "SocketTimeoutException" in message -> "timeout"
    "Exception" in message -> "network"
    listOf("nothing said", "finishReason", "stops at", "no stamps", "past the end", "empty").any { it in message } -> "rejected"
    else -> "error"
}

/**
 * What the phone remembers about the Gemini keys: cooldowns per (key, model), refusals, pacing and the day's share of re-transcription. Kept on disk so a restart respects it.
 */
class Ledger(private val sp: SharedPreferences,
             /** Gemini's daily limit resets at midnight Pacific: its day is that one. */
             private val pacific: () -> String = { LocalDate.now(java.time.ZoneId.of("America/Los_Angeles")).toString() }) {
    /** Epoch ms until which a Gemini key waits on one model after a 429 (0 = free); limits count per key AND per model, so another model is not affected. Kept on disk so a restart respects it. */
    @Synchronized fun coolUntil(k: GKey, model: String) = sp.getLong("cool:${k.token.hashCode()}:$model", 0)
    @Synchronized fun cool(k: GKey, model: String, untilMs: Long) { sp.edit().putLong("cool:${k.token.hashCode()}:$model", untilMs).apply() }
    /** The key answered a request once: "funciona" in Settings. Kept for good, a later refusal or cooldown outranks it. */
    @Synchronized fun worked(k: GKey) = sp.getBoolean("ok:${k.token.hashCode()}", false)
    @Synchronized fun markWorked(k: GKey) { if (!worked(k)) sp.edit().putBoolean("ok:${k.token.hashCode()}", true).apply() }
    /** Epoch ms until which a Gemini key is refused (401/403/invalid) for every model, 0 = not. */
    @Synchronized fun refusedUntil(k: GKey) = sp.getLong("refused:${k.token.hashCode()}", 0)
    @Synchronized fun refuse(k: GKey, untilMs: Long) { sp.edit().putLong("refused:${k.token.hashCode()}", untilMs).apply() }
    /** Epoch ms at which the caller may send its next request to [k] on [model] and reserves the one [gapMs] after it: one clock per (key, model) for every call and re-transcription, kept on disk. */
    @Synchronized fun nextSlot(k: GKey, model: String) = sp.getLong("next:${k.token.hashCode()}:$model", 0)
    @Synchronized fun slot(k: GKey, model: String, gapMs: Long): Long {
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

/** Gemini's text of the pieces of one recording that are already done, so a later pass never asks for them again; also the passes a model ended busy. */
interface PieceStore {
    operator fun get(key: String): String?
    operator fun set(key: String, text: String)
}

class MemPieces : PieceStore {
    private val m = java.util.concurrent.ConcurrentHashMap<String, String>()
    override fun get(key: String) = m[key]
    override fun set(key: String, text: String) { m[key] = text }
}

/** [PieceStore] in a folder of the app: one `<key>.txt` per entry (temp file + rename). */
class FilePieces(private val dir: File) : PieceStore {
    override fun get(key: String) = File(dir, "$key.txt").takeIf { it.isFile }?.readText()
    override fun set(key: String, text: String) {
        dir.mkdirs()
        val tmp = File(dir, "$key.part")
        tmp.writeText(text)
        check(tmp.renameTo(File(dir, "$key.txt"))) { "rename failed" }
    }
}

/** Passes in a row that ended with a model busy (503, network) before the model counts as unable to finish: WorkManager's backoff makes six of them about an hour. */
const val MODEL_BUSY_PASSES = 6
/** How long a model that could not finish a recording stays ruled out for it: Gemini's bad hours pass, and the recording must not wait for good. */
const val GONE_MS = 24L * 3600 * 1000
/** Lines of the piece before that the next piece of a long recording is told, and the most speaker names. */
private const val CONTEXT_LINES = 8
private val SPEAKER = Regex("(?m)^\\s*([\\p{L}][\\p{L}\\p{N} .'-]{0,30}):")

/** What a piece after the first is told: the last lines of the piece before (no stamps), and the speaker names its lines start with ("Ana: hola"). */
internal fun contextOf(text: String): String {
    val lines = withoutStamps(text).lines().map { it.trim() }.filter { it.isNotEmpty() }
    val speakers = lines.mapNotNull { SPEAKER.find(it)?.groupValues?.get(1) }.distinct().take(8)
    return (if (speakers.isEmpty()) "" else "Speakers so far: ${speakers.joinToString(", ")}\n") + lines.takeLast(CONTEXT_LINES).joinToString("\n")
}

/** The recording through Gemini: [gemini] null = no key. */
class Transcriber(private val gemini: Gemini? = null) {
    /** Engines ("<provider>:<model>") that wrote the recording last passed to [transcribeRecording]. */
    val used: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * A whole recording on [model] alone (default: the first of Gemini's), in order: one request up to [wholeUs], else pieces of [maxUs], each told how the one before ended.
     * A piece already in [store] is not asked again. A piece Gemini cannot give is never sent anywhere else:
     * the pass ends with [TxFail.BUSY] (retried later on the same model, the pieces done are kept), or with [TxFail.MODEL] when this model cannot finish: out for the day,
     * answers that fail the checks, or busy for [MODEL_BUSY_PASSES] passes in a row (then the store remembers it as `gone_<model>` for [GONE_MS]: later passes skip that model); [Tx.overModels] then restarts the WHOLE recording on the next model, so one text never mixes models.
     * Without a Gemini key it is [TxFail.KEY]. An empty piece is Gemini's answer, unless the old text had words ([keepOld]) and the piece is over 90 s: that is a failed answer ([TxFail.bad]), the old text stays.
     * A [silent] recording is not sent anywhere: its text is empty. shortcut: only a whole recording is judged (its peak, see [soundless]); a silent stretch inside a long call goes to Gemini and only the prompt guards it.
     */
    fun transcribeRecording(
        frames: Sequence<Frame>, rate: Int, channels: Int, objectType: Int, store: PieceStore = MemPieces(), model: String? = null, keepOld: Boolean = false, silent: Boolean = false,
        maxUs: Long = PIECE_US, wholeUs: Long = WHOLE_US, run: TxRun? = null, /** the contact name of the other party, for the speaker labels */ other: String? = null,
    ): String {
        used.clear()
        if (silent) { used += "silence:"; run?.silent = true; return "" } // [silent]: the recording has no sound at all, and models invent speech for that (Gemini: «Las matemáticas son muy difíciles.»): no request
        val g = gemini ?: throw TxFail(TxFail.KEY, "no Gemini key")
        val m = model ?: g.models.first()
        val busyKey = "busy_$m"
        val goneAt = store["gone_$m"]?.toLongOrNull() ?: 0L
        if (System.currentTimeMillis() - goneAt < GONE_MS) throw TxFail(TxFail.MODEL, "Gemini $m was ruled out for this recording", bad = true) // it said it cannot finish: no request goes to it until the marker expires
        if (goneAt > 0) { store["gone_$m"] = "0"; store[busyKey] = "0" } // expired: a clean try
        run?.tried?.add(m)
        val parts = ArrayList<String>()
        var before = ""
        for ((i, p) in framePieces(frames, rate, maxUs, wholeUs).withIndex()) {
            run?.piece = i
            val key = "${m}_${Math.round(p.startS)}_${Math.round(p.seconds)}"
            fun say(t: String) = diag("tx piece ${Math.round(p.startS)}s/${Math.round(p.seconds)}s $t")
            fun lost(): Nothing = throw TxFail(TxFail.BUSY, "Gemini: nothing said in ${p.seconds.toInt()} s", bad = true)
            val text = store[key]?.also { used += "gemini:$m" } ?: // a piece kept from an earlier pass: this model wrote it
                when (val r = g.transcribe(adtsChunk(p.frames, rate, channels, objectType).bytes, p.seconds, listOf(m), before, run, other)) {
                    is Gem.Text -> {
                        say("gemini ok $m"); used += "gemini:$m"; store[busyKey] = "0"
                        shiftStamps(tidy(r.text.trim()), p.startS).also { if (it.isBlank() && keepOld && p.seconds > 90) lost(); store[key] = it }
                    }
                    is Gem.Empty -> { say("gemini empty"); if (keepOld && p.seconds > 90) lost(); used += "gemini:$m"; store[key] = ""; "" } // STOP with nothing: the answer, silence or not
                    is Gem.Out -> { say("gemini out until=${r.untilMs}"); throw if (r.untilMs > 0) TxFail(TxFail.MODEL, "Gemini $m out", r.untilMs - System.currentTimeMillis()) else TxFail(TxFail.KEY, "Gemini out") }
                    is Gem.Later -> { // the reason without its tail: "line repeated: <text>" carries words of the call
                        val n = (store[busyKey]?.toIntOrNull() ?: 0) + 1
                        store[busyKey] = n.toString()
                        val gone = r.bad || n >= MODEL_BUSY_PASSES
                        say("gemini later (${r.why.substringBefore(':')}), ${if (gone) "next model" else "retry later"}")
                        if (gone) store["gone_$m"] = System.currentTimeMillis().toString()
                        throw TxFail(if (gone) TxFail.MODEL else TxFail.BUSY, "Gemini $m: ${r.why}", bad = r.bad)
                    }
                }
            parts += text
            before = contextOf(text)
        }
        run?.model = m
        return parts.filter { it.isNotBlank() }.joinToString("\n")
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

/**
 * The recording being transcribed now, as the screen shows it: [kind] new | redo, the [model] asked (null before the first request), [piece] (0-based) of [pieces],
 * the key [keyIndex] of [keyCount] the request went with, and [sentAt] (epoch ms) while a request is out, 0 while waiting for a turn.
 */
data class TxProgress(val key: String, val kind: String, val model: String?, val piece: Int, val pieces: Int, val keyIndex: Int, val keyCount: Int, val sentAt: Long)

/** Glue: which recordings still need a text, where texts live (filesDir/texto/<name>.txt), when to try again. */
object Tx {
    /** What is being transcribed right now, for the screen and the notification; null between recordings. A StateFlow, written from the worker's thread: the screen collects it. */
    val progress = MutableStateFlow<TxProgress?>(null)
    /** Recording key being transcribed now. */
    val running: String? get() = progress.value?.key
    /** Told of every [progress] change by the running worker (its notification); null when no worker listens. */
    @Volatile var listener: ((TxProgress?) -> Unit)? = null
    /** The record of the recording being transcribed now: the pass hands it to the transcriber so the requests land in it. */
    @Volatile private var current: TxRun? = null
    /** A new recording wants a pass: the re-transcription of old texts yields at its next recording boundary. */
    @Volatile private var urgent = false
    /** Texts replaced by a re-transcription are kept here: filesDir/texto/old/<name>.<epoch ms>.txt (Search and the backup only read the .txt files directly in texto). */
    private const val OLD = "old"
    private const val REDO = "redo"
    /** TxStates key prefix: "<prefix><recording key>" = the Pacific day on which Gemini's answers for it failed the checks. */
    const val BAD = "bad:"
    /** TxStates key prefix: "<prefix><recording key>" = "<[reasonOf] code>|<epoch ms>" of its last failed try; a code only, never a message. */
    const val WHY = "why:"
    private const val WORK = "tx"

    /** [r] as the screen sees it now; also tells the [listener]. */
    private fun publish(r: TxRun?) {
        val p = r?.let { TxProgress(it.rec.key, it.kind, it.asking ?: it.tried.lastOrNull(), it.piece, maxOf(it.total, it.pieces), it.keyIndex, it.keyCount, it.sentAt) }
        progress.value = p
        listener?.invoke(p)
    }

    private fun start(r: TxRun): TxRun { r.onChange = { publish(r) }; current = r; publish(r); return r }

    fun dir(c: Context) = File(c.filesDir, "texto").apply { mkdirs() }
    fun file(c: Context, name: String) = File(dir(c), "$name.txt")
    fun text(c: Context, name: String): String? = file(c, name).takeIf { it.isFile }?.readText()
    /** Gemini pieces already done for recording [key] (see [PieceStore]). */
    fun pieces(c: Context, key: String) = File(c.filesDir, "gpieces/$key")

    /**
     * A pass right now (a recording was saved, «Reintentar»), through the one queued worker, so there is never a second pass nor a thread per tap, and WorkManager's next-try time stays true:
     * a pass already running picks the new recording up when it ends ([TxWorker] queues one more when [urgent] is set); otherwise the queued one (maybe waiting out a backoff) is replaced by one that runs now.
     * shortcut: a call that lands just as the running pass ends is picked up by the 15-minute watch at the latest.
     */
    fun now(c: Context) {
        val app = c.applicationContext
        urgent = true
        val infos = WorkManager.getInstance(app).getWorkInfosForUniqueWork(WORK)
        infos.addListener({
            val running = runCatching { infos.get() }.getOrDefault(emptyList()).any { it.state == WorkInfo.State.RUNNING }
            if (running) diag("tx pass running: the new work waits for its end") else enqueue(app, 0, ExistingWorkPolicy.REPLACE, expedited = true)
        }, Runnable::run)
    }

    /** Queue a pass when the network is up; [delayMs] for the daily limit (next UTC day). */
    fun kick(c: Context, delayMs: Long = 0) = enqueue(c, delayMs, if (delayMs > 0) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, expedited = false)

    private fun enqueue(c: Context, delayMs: Long, policy: ExistingWorkPolicy, expedited: Boolean) {
        diag("tx queued delayMs=$delayMs policy=$policy")
        WorkManager.getInstance(c).enqueueUniqueWork(WORK, policy,
            OneTimeWorkRequestBuilder<TxWorker>().setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .apply { if (expedited) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS).build())
    }

    /** A new recording arrived while a pass ran: the pass that ends queues the next one. */
    internal fun pendingUrgent() = urgent

    /** The «Volver a transcribir» action: [name] is queued for Gemini whatever made its text, outside the daily limit of the automatic ones. */
    fun redo(c: Context, name: String) {
        TxStates(c)[idOf(name) ?: name] = REDO
        diag("retx ${tag(idOf(name) ?: name)} queued by hand")
        now(c)
    }

    /**
     * Every published recording without a text, newest first, one at a time in this process. Writes the text (temp file +
     * rename), indexes it and queues its backup. Then, with a Gemini key, every recording whose text Gemini did not make (all of them before 1.9.0; [byGemini]) or that was
     * sent to [redo], newest first, on the same models, in the same order and one model per recording as new calls (never Whisper), at most [RETX_DAILY] requests a day, yielding to a new recording at each boundary;
     * the Gemini text replaces the old one ([replace]). Returns the failure that stopped the pass, null when nothing is left (or the day's share of re-transcription is used).
     * Never touches the audio: it is only read.
     */
    @Synchronized fun runAll(c: Context, stopped: () -> Boolean = { false }): TxFail? {
        urgent = false
        val prefs = Prefs(c)
        val states = TxStates(c)
        val recs = Library.list(c, 100_000)
        val ledger = Ledger(c.getSharedPreferences("ledger", Context.MODE_PRIVATE))
        val keys = prefs.geminiKeys
        val gemini = keys.takeIf { it.isNotEmpty() }?.let { Gemini(it, ledger, prefs.languages, ownName = prefs.ownName) }
        val names = Library.contactNames(c) // the call log's own cache of contact names: READ_CALL_LOG, which recording asks for anyway, not the contacts permission
        fun other(r: Library.Rec) = app.grabador.ui.parseName(r.name, r.added).number?.let { names[numberKey(it)] }
        val engine = Transcriber(gemini)
        val models = gemini?.models ?: GEMINI_MODELS
        diag("tx pass: recordings=${recs.size} withText=${recs.count { file(c, it.name).isFile }} geminiKeys=${keys.size}")
        val failed = transcribePending(c, recs, states, stopped) { r ->
            overModels(models) { m -> Library.frames(c, r.uri) { rate, ch, obj, frames -> engine.transcribeRecording(frames, rate, ch, obj, FilePieces(pieces(c, r.key)), m, silent = soundless(c, r), run = current, other = other(r)) } } to info(engine)
        }
        if (failed != null && !noModelLeft(failed)) return failed // Gemini itself is down or out: the same answer would come for the next recording
        if (gemini == null) return failed
        return redoAll(c, recs, states, ledger, stopped, { gemini.requests.get() }) { r ->
            val keepOld = text(c, r.name).orEmpty().isNotBlank()
            val text = overModels(models) { m -> Library.frames(c, r.uri) { rate, ch, obj, frames -> engine.transcribeRecording(frames, rate, ch, obj, FilePieces(pieces(c, r.key)), m, keepOld = keepOld, silent = soundless(c, r), run = current, other = other(r)) } }
            text to info(engine)
        } ?: failed // a recording left without a usable model still asks for a later pass
    }

    /** Every model of one recording was ruled out (bad answers, or busy for too long): this recording waits, the others in the pass go on. */
    private fun noModelLeft(e: TxFail) = e.kind == TxFail.BUSY && e.bad

    /**
     * Every published recording without a text, newest first, one at a time: [work] gives its text and who made it. Returns the failure that stopped the pass, or the first
     * [noModelLeft] one (the pass went on without that recording), null when all went through. Separate from [runAll] so the loop is testable without MediaStore.
     */
    internal fun transcribePending(c: Context, recs: List<Library.Rec>, states: TxStates, stopped: () -> Boolean = { false }, work: (Library.Rec) -> Pair<String, TxInfo>): TxFail? {
        var skipped: TxFail? = null
        for (r in recs) {
            if (stopped()) return null // WorkManager stopped the worker (its 10-minute limit, constraints): what is done is kept, the next run goes on
            if (file(c, r.name).isFile || r.key in Library.busy) continue
            val tx = start(TxRun(r, "new", if (states[r.key] == REDO) "manual" else "auto"))
            try {
                val (text, info) = work(r)
                TxInfos(c)[r.key] = info
                save(c, r.name, text)
                diag("tx ${tag(r.key)} text saved (transcribed)")
                tx.end(c, text)
                Feed.add(Feed.TX_OK, tx.model ?: "")
                pieces(c, r.key).deleteRecursively()
                states[r.key] = null
                states[WHY + r.key] = null
            } catch (e: TxFail) {
                diag("tx ${tag(r.key)} failed ${e.kind}: ${e.loggable}")
                tx.end(c, null, e)
                states[WHY + r.key] = "${e.reason}|${System.currentTimeMillis()}"
                states[r.key] = e.kind
                Feed.add(Feed.TX_FAIL, e.reason)
                if (noModelLeft(e)) { skipped = skipped ?: e; continue }
                if (e.kind != TxFail.ERROR) return e
            } catch (e: Exception) {
                diag("tx ${tag(r.key)} error", e)
                tx.end(c, null, e)
                states[WHY + r.key] = "error|${System.currentTimeMillis()}"
                states[r.key] = TxFail.ERROR // unreadable file: kept, shown, retried on the next pass
            } finally {
                current = null
                publish(null)
                GrabadorService.bump()
            }
        }
        return skipped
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
            val before = requests()
            val tx = start(TxRun(r, "redo", if (byHand) "manual" else "auto"))
            try {
                val (text, info) = work(r)
                replace(c, r.name, text, kick)
                infos[r.key] = info // after the text: a failed write must not leave the old text marked as Gemini's
                diag("retx ${tag(r.key)} text replaced")
                tx.end(c, text)
                pieces(c, r.key).deleteRecursively()
                states[r.key] = null
                states[BAD + r.key] = null
                states[WHY + r.key] = null
            } catch (e: TxFail) {
                diag("retx ${tag(r.key)} failed ${e.kind}${if (e.bad) " bad answer" else ""}: ${e.loggable}")
                tx.end(c, null, e)
                // a by-hand redo keeps its REDO mark on busy or offline (that mark is what asks again on the next pass); the code says why it waits
                states[WHY + r.key] = "${e.reason}|${System.currentTimeMillis()}"
                if (e.bad) { states[BAD + r.key] = today; states[r.key] = null; continue } // not Gemini's fault of the moment: skip it for the day, the rest go on
                return if (e.kind == TxFail.QUOTA || e.kind == TxFail.KEY) null else e // Gemini out for the day or no key: nothing to retry before tomorrow; busy or offline: a later pass
            } catch (e: Exception) {
                diag("retx ${tag(r.key)} error", e)
                tx.end(c, null, e)
                continue // unreadable file: it keeps the text it has
            } finally {
                ledger.addRetx(requests() - before)
                current = null
                publish(null)
                GrabadorService.bump()
            }
        }
        return null
    }

    /** [work] on each of [models] in order, the whole recording each time; a [TxFail.MODEL] (this model cannot finish) moves to the next model, any other failure ends the pass. When none is left, the last one's [TxFail.final]. */
    internal fun overModels(models: List<String>, work: (String) -> String): String {
        var last: TxFail? = null
        for (m in models) try { return work(m) } catch (e: TxFail) {
            if (e.kind != TxFail.MODEL) throw e
            diag("tx model $m cannot finish (${e.loggable}): the whole recording starts again on the next one")
            Feed.add(Feed.MODEL_NEXT, m)
            last = e
        }
        throw (last ?: TxFail(TxFail.KEY, "no model")).let { if (it.kind == TxFail.MODEL) it.final() else it }
    }

    /** The loudest sample recorded for [r] never rose above the noise floor ([silence] says SILENT_ALL); an unknown peak (-1: made before 1.5.0) is not silence. */
    internal fun soundless(c: Context, r: Library.Rec) = Facts(c)[r.key]?.peak?.takeIf { it >= 0 }?.let { silence(r.durationMs, 0, it) == SILENT_ALL } == true

    private fun info(w: Transcriber) = TxInfo(w.used.sorted(), null, System.currentTimeMillis())

    fun save(c: Context, name: String, text: String, kick: Boolean = true) {
        val f = file(c, name)
        val tmp = File(f.path + ".part")
        tmp.writeText(text)
        check(tmp.renameTo(f)) { "rename failed" }
        Search.put(c, name, text)
        if (kick) Sync.kick(c)
    }

    /**
     * [save] for a recording that has a text: the old one is copied to texto/old first; the sync finds the new bytes differ from what its receipt confirmed
     * and sends them with `X-Replace`, and the receiver keeps the old version under its own name.
     */
    fun replace(c: Context, name: String, text: String, kick: Boolean = true) {
        val f = file(c, name)
        if (f.isFile) f.copyTo(File(File(dir(c), OLD).apply { mkdirs() }, "$name.${System.currentTimeMillis()}.txt"))
        save(c, name, text, kick)
    }
}

/**
 * The transcription pass. While a recording is being worked on it runs as a foreground worker with a quiet notification ([TxNotice]): the person sees it outside the app, and a pass of many minutes
 * (requests take up to 5) is not stopped at WorkManager's 10-minute limit (https://developer.android.com/develop/background-work/background-tasks/persistent/how-to/long-running).
 * A pass with nothing to do never shows it. If Android refuses the foreground start the pass goes on as before.
 */
class TxWorker(private val c: Context, p: WorkerParameters) : Worker(c, p) {
    @Volatile private var refused = false

    override fun doWork(): Result = traced("tx") {
        Tx.listener = { p -> if (p != null && !refused && !isStopped) foreground(p) }
        val fail = try { Tx.runAll(c, ::isStopped) } finally { Tx.listener = null }
        TxNotice.waiting(c, fail)
        if (Tx.pendingUrgent() && !isStopped) Tx.kick(c, 1) // a recording saved during this pass: the next pass starts as this one ends
        when (fail?.kind) {
            null -> Result.success()
            TxFail.QUOTA -> { Tx.kick(c, fail!!.retryMs ?: untilNextUtcDay()); Result.success() }
            TxFail.KEY -> Result.success() // new keys, typed or from a configuration link, queue a pass
            else -> Result.retry()
        }
    }

    private fun foreground(p: TxProgress) {
        runCatching { setForegroundAsync(TxNotice.info(c, p)).get() }.onFailure { refused = true; diag("tx foreground refused, the pass goes on without it", it) }
    }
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
