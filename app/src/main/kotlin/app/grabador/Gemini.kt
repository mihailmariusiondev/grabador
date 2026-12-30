package app.grabador

import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.ZoneId
import java.util.Base64
import org.json.JSONObject

// The only engine: Gemini `generateContent`, the audio sent exactly as recorded (the same AAC frames in an M4A, no gain, filter, resample or trim), whole up to an hour, else cut in 30-minute pieces.
// Docs: audio input and supported MIME types (audio/aac) https://ai.google.dev/gemini-api/docs/audio.md.txt, request and response shape
// (contents[].parts[].inlineData{mimeType,data}, generationConfig, candidates[].finishReason) https://ai.google.dev/api/generate-content.md.txt,
// retry on 429/503 with backoff and jitter https://ai.google.dev/gemini-api/docs/troubleshooting.md.txt, daily limits reset at
// midnight Pacific https://ai.google.dev/gemini-api/docs/rate-limits.md.txt. Inline requests may be 20 MB at most: 10 min of recorded AAC is ~1.8 MB (16 kHz, 24 kbps).
// Measured 02/12/2026 (an older model, temperature 0): a quiet speakerphone call that both Whisper engines turned into
// "subscribe to the channel" came out as the exact dialogue; whole 74-min files get fabricated after ~15 min on that model. Measured 07/12/2026 on the models below:
// a 32-min call whole gave the same text as in pieces, so up to an hour the whole audio is one request and longer audio goes in 30-min pieces on the SAME model.

const val GEMINI_API = "https://generativelanguage.googleapis.com/v1beta"
/**
 * The models in the agreed order (decided 29/12/2026; measured 07-29/12/2026: 3.6 answers in 25 s, 3.8 in 157 s). One model at a time writes a recording; a model that
 * does not finish it (busy, out for the day, a bad answer) hands it to the next, which goes on from the pieces written. Limits count per key AND per model; the day resets at midnight Pacific.
 */
val GEMINI_MODELS = listOf("gemini-4-hydrogen", "gemini-3.6-flash", "gemini-3.8-flash")
/** Gap between two requests of one (key, model): each of the models above allows about 5 requests a minute (https://ai.google.dev/gemini-api/docs/rate-limits.md.txt). */
const val GEMINI_GAP_MS = 12_000L
/** Up to this the whole recording is one request; longer ones are cut in pieces of [PIECE_US]. */
const val WHOLE_US = 3_600_000_000L
/** Piece length of a recording over an hour. */
const val PIECE_US = 1_800_000_000L
private const val MIN_PIECE_S = 30.0
/** Cooldown of the key after a 429 that says nothing better, in seconds. */
private const val GEMINI_COOL_S = 60.0

/** Consecutive frames of one piece and where the piece starts in the recording (seconds of audio before it). */
class Piece(val frames: List<Frame>, val startS: Double, val seconds: Double)

/** One piece when the recording is at most [wholeUs] long, else consecutive pieces of at most [maxUs]; no overlap, every frame in exactly one. At most [wholeUs] of frames are held to find out. */
fun framePieces(frames: Sequence<Frame>, sampleRate: Int, maxUs: Long = PIECE_US, wholeUs: Long = WHOLE_US): Sequence<Piece> = sequence {
    val frameUs = 1024L * 1_000_000 / sampleRate
    val it = frames.iterator()
    val head = ArrayList<Frame>()
    var over = false
    while (!over && it.hasNext()) { head.add(it.next()); over = head.last().us + frameUs - head.first().us > wholeUs }
    if (head.isEmpty()) return@sequence
    if (!over) { yield(Piece(head, 0.0, (head.last().us + frameUs - head.first().us) / 1e6)); return@sequence }
    yieldAll(cutPieces(head.asSequence() + it.asSequence(), frameUs, maxUs))
}

/** Cuts [frames] into consecutive pieces of at most [maxUs]; a last piece under [MIN_PIECE_S] joins the one before (a request for 20 s of tail is not worth a request, and can run to [maxUs] + that). */
private fun cutPieces(frames: Sequence<Frame>, frameUs: Long, maxUs: Long): Sequence<Piece> = sequence {
    var held = ArrayList<Frame>()
    var start = 0.0
    var prev: Piece? = null
    fun piece() = Piece(held, start, (held.last().us + frameUs - held.first().us) / 1e6).also { start += it.seconds }
    for (f in frames) {
        if (held.isNotEmpty() && f.us + frameUs - held.first().us > maxUs) { prev?.let { yield(it) }; prev = piece(); held = ArrayList() }
        held.add(f)
    }
    if (held.isNotEmpty()) {
        val last = piece()
        val p = prev
        if (p == null) yield(last)
        else if (last.seconds < MIN_PIECE_S) yield(Piece(p.frames + last.frames, p.startS, p.seconds + last.seconds))
        else { yield(p); yield(last) }
    }
}

/** `[mm:ss]` or `[h:mm:ss]`, also spaced as Gemini sometimes writes it (`[ 00:00 ]`); seconds are 00-59 so a garbled `[19:17:76]` is not a stamp. */
internal val STAMP = Regex("\\[\\s*(?:(\\d{1,2}):)?(\\d{1,3}):([0-5]\\d)\\s*\\]")

/** Non-speech tags the model writes: any bracketed ALL-CAPS tag ([MUSIC], [NOISE]), or [ ] < > ( ) around a listed word in any case ([Music], [beep], <noise>, (pitido), (risas)). Words in brackets that are not listed stay: they may be speech. */
private val NON_SPEECH = Regex("\\[[A-Z][A-Z _-]*\\]|(?iu:[\\[<(]\\s*(?:music|musica|música|noise|silence|laughter|laughs|applause|inaudible|crosstalk|beep|beeps|beeping|pitido|pitidos|ruido|risas|silencio|ininteligible|zgomot|muzică|muzica|râsete|bip|țiuit|tiuit)\\s*[\\]>)])")

internal fun MatchResult.seconds() = (groupValues[1].toIntOrNull() ?: 0) * 3600 + groupValues[2].toInt() * 60 + groupValues[3].toInt()

fun stamp(seconds: Int) = "[%02d:%02d]".format(seconds / 60, seconds % 60) // minutes are not capped: a 74-minute call has [74:12]

/** Every stamp of [text] moved [offsetS] later, so the pieces of one call read on one clock. */
fun shiftStamps(text: String, offsetS: Double) = STAMP.replace(text) { stamp(it.seconds() + Math.round(offsetS).toInt()) }

/** The text as the search index sees it: no stamps (their digits would be words and sit in every snippet). */
fun withoutStamps(text: String) = STAMP.replace(text, "")

/** What was said, for the list preview and search snippets: no stamps, no non-speech tags. */
fun spoken(text: String) = withoutStamps(NON_SPEECH.replace(text, ""))

private val SPACES = Regex("[ \\t]{2,}")

/** The text as it is stored and shown: stamps as [mm:ss], no non-speech tags, no line left with nothing but stamps. Words are never touched. */
fun tidy(text: String) = shiftStamps(NON_SPEECH.replace(text, ""), 0.0).lines().map { it.replace(SPACES, " ").trim() }.filter { withoutStamps(it).isNotBlank() }.joinToString("\n")

/** A stamp without brackets at the start of a line (`00:05 Hola`), as gemini-3.6-flash writes them (07/12/2026): read as `[00:05]`, else a good answer fails «no stamps». */
private val BARE_STAMP = Regex("(?m)^[ \\t]*((?:\\d{1,2}:)?\\d{1,3}:[0-5]\\d)(?=[ \\t]|$)")

/** The model's text and its finishReason; a blocked or malformed answer is ("", null). */
class GeminiReply(val text: String, val finish: String?)

fun parseGemini(body: String): GeminiReply = runCatching {
    val c = JSONObject(body).getJSONArray("candidates").getJSONObject(0)
    val parts = c.optJSONObject("content")?.optJSONArray("parts")
    val text = (0 until (parts?.length() ?: 0)).map { parts!!.getJSONObject(it) }.filter { !it.optBoolean("thought") }.joinToString("") { it.optString("text") }
    GeminiReply(if (STAMP.containsMatchIn(text)) text else BARE_STAMP.replace(text, "[$1]"), c.optString("finishReason").ifEmpty { null })
}.getOrDefault(GeminiReply("", null))

private val PREAMBLE = Regex("(?i)^\\s*(?:the following|here(?:'s| is)|below is|aquí (?:tienes|está)|a continuación|iată|mai jos)[ ,].*\\btranscri")

/**
 * [text] without what the model says about its own work before the first line («The following transcript has been compiled…», 29/12/2026): only a line that has no stamp, comes
 * before the first one that has, and announces the transcript goes. Speech that only names one stays, and so does a text without stamps.
 */
fun withoutPreamble(text: String): String {
    val lines = text.lines()
    val first = lines.indexOfFirst { STAMP.containsMatchIn(it) }
    return if (first <= 0) text else (lines.take(first).filterNot { PREAMBLE.containsMatchIn(it) } + lines.drop(first)).joinToString("\n")
}

/**
 * Why [text] cannot be trusted as the transcript of [seconds] of audio, null when it can: it did not finish by itself (STOP), it is empty, its last
 * stamp stops more than 2 minutes before the end while the audio after it is not [quietAfter] (the model gave up early; a quiet tail is a call that ended) or runs a minute past it, or it is stuck in a
 * loop: a line of more than four words four times in a row, or at least four times and over 30 % of all lines. (Three times is a hold message or a menu said by a real call.)
 */
fun geminiProblem(text: String, finish: String?, seconds: Double, quietAfter: (Double) -> Boolean = { true }): String? {
    if (finish != "STOP") return "finishReason $finish"
    if (text.isBlank()) return "empty"
    val last = STAMP.findAll(text).maxOfOrNull { it.seconds() }
    if (last != null && seconds - last > EARLY_STOP_S && !quietAfter(last.toDouble())) return "stops at $last s of ${seconds.toInt()} s with sound after it"
    if (seconds > 90 && last == null) return "no stamps in ${seconds.toInt()} s"
    if (last != null && last > seconds + 60) return "stamp $last s past the end of ${seconds.toInt()} s"
    val all = text.lines().map { STAMP.replace(it, "").lowercase().filter { ch -> ch.isLetterOrDigit() || ch == ' ' }.trim() }.filter { it.isNotEmpty() }
    val long = all.filter { it.split(' ').size > 4 }
    val loop = long.windowed(4).firstOrNull { w -> w.all { it == w[0] } }?.get(0)
        ?: long.groupingBy { it }.eachCount().filterValues { it >= 4 && it * 10 > all.size * 3 }.keys.firstOrNull()
    return loop?.let { "line repeated: ${it.take(40)}" }
}

/** Uncovered audio after the last stamp that is allowed when it has sound: the stamps come every 30 s, so more than this is the model giving up. */
private const val EARLY_STOP_S = 120

/**
 * Whether the ADTS audio [aac] is quiet from second [fromS] on: its frames average under 40 % of the bytes of the whole piece's. shortcut: AAC spends few bytes on silence, so frame sizes
 * stand in for a decoded loudness; a noisy tail reads as sound (the piece fails over to the next model), upgrade to MediaCodec PCM if that ever rejects a real call.
 */
internal fun tailQuiet(aac: ByteArray, fromS: Double): Boolean {
    if (aac.size < 7) return true // not even one ADTS header: nothing to hear
    val sizes = adtsSizes(aac)
    val rate = ADTS_RATES.getOrElse((aac[2].toInt() shr 2) and 0xF) { 16000 }
    val from = (fromS * rate / 1024).toInt().coerceIn(0, sizes.size)
    return from >= sizes.size || sizes.drop(from).average() < 0.4 * sizes.average()
}

/** What one piece got from Gemini. */
sealed interface Gem {
    class Text(val text: String, val model: String) : Gem
    /** STOP with nothing: silence, or a miss; the caller decides. */
    class Empty(val model: String) : Gem
    /** Busy, network error, short cooldown or an invalid answer, after every wait of this pass: ask again later, never use another engine for it yet. */
    class Later(val why: String, /** the answers fail [geminiProblem] (not busy, not offline): asking again today gives the same */ val bad: Boolean = false) : Gem
    /** Not before [untilMs]: every key has reached its daily limit (on every model) or was refused (401/403/invalid), until midnight Pacific; [untilMs] 0 = no key at all. */
    class Out(val untilMs: Long) : Gem
}

private const val B64_STEP = 48 * 1024

/** What is written here goes to [o] as one base64 text, 48 KiB (a multiple of 3, so the pieces join) at a time; [end] writes the rest and leaves [o] open. */
private class Base64Out(private val o: OutputStream) : OutputStream() {
    private val buf = ByteArray(B64_STEP)
    private var n = 0
    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
    override fun write(b: ByteArray, off: Int, len: Int) {
        var at = off
        while (at < off + len) {
            val k = minOf(off + len - at, buf.size - n)
            b.copyInto(buf, n, at, at + k)
            n += k; at += k
            if (n == buf.size) end()
        }
    }
    fun end() {
        if (n > 0) o.write(Base64.getEncoder().encode(buf.copyOf(n)))
        n = 0
    }
}
/** Keys asked on one model after it answered 5xx, in one turn, before it counts as busy for every key. */
private const val MAX_5XX_KEYS = 2
/** How long a model that answered 5xx to [MAX_5XX_KEYS] keys is left alone by every piece and call: on 07/12/2026 Google's 503 storms lasted hours, and each 503 took up to 96 s to arrive. */
private const val BUSY_REST_MS = 5 * 60_000L
/** A cooldown longer than this is a daily limit, not a minute's: [Gem.Out]. shortcut: a retryDelay over 30 min would read as daily, Gemini has none that long. */
private const val DAILY_FROM_MS = 30 * 60_000L
/** Gemini's next day (daily reset at midnight Pacific) plus 5 minutes of margin. */
fun nextPacificMidnightMs(now: Long): Long {
    val la = ZoneId.of("America/Los_Angeles")
    return java.time.Instant.ofEpochMilli(now).atZone(la).toLocalDate().plusDays(1).atStartOfDay(la).toInstant().toEpochMilli() + 5 * 60_000
}
/** How long the answer to a recording is waited for when no other model is free, or for one over [QUICK_S]. */
private const val HEAR_LAST_MS = 300_000
/** A recording that ends after this second is not hurried to the next model: writing its text alone can take the three minutes, on any of them (measured: 220 s for 37 min of audio). */
const val QUICK_S = 1_200.0
/** A short cooldown longer than this (default) is not waited out inside a pass (a Worker may run 10 min at most): [Gem.Later]. */
private const val MAX_COOL_WAIT_MS = 3 * 60_000L

/**
 * The Gemini keys over the [models] chain; [transcribe] gives the result of one piece ([Gem]), [askText] of a question about a text. Each request goes to the first model with a usable key, and among its keys to the one whose next slot comes first;
 * what a key knows lives in [ledger] (pacing per (key, model) [gapMs], cooldowns, refusals). A 429 cools that (key, model) (retryDelay, or midnight Pacific for a daily limit) and the turn goes on with another key or model at once;
 * 404 leaves a model for the day; 401/403/invalid refuses the key for every model until tomorrow. A 5xx goes to the next key at once, and after [MAX_5XX_KEYS] keys the model counts as busy for all of them (each try uploads the audio again).
 * A recording that gets no answer in time ([hearMs] while another model is free, else [HEAR_LAST_MS]) leaves its only model at once. When nothing usable is left, or on 408, other 4xx (one that refuses this very recording rules the model out for it), a network error or an answer failing its check ([geminiProblem]), the turn ends and is tried again after each of [waitsMs] (plus jitter), then [Gem.Later]; no wait while another model is free, nor one that every key would still rest after. Waits stay short, WorkManager's backoff does the long waiting.
 * Optional additional keys are used in order when one is rate-limited (limits: https://ai.google.dev/gemini-api/docs/rate-limits.md.txt).
 */
class Gemini(keys: List<String>, private val ledger: Ledger, private val languages: List<String>, val models: List<String> = GEMINI_MODELS, private val api: String = GEMINI_API,
             private val gapMs: (String) -> Long = { GEMINI_GAP_MS }, private val waitsMs: List<Long> = listOf(30_000, 120_000), private val coolWaitMs: Long = MAX_COOL_WAIT_MS,
             /** How long the answer to a recording is waited for while another model is free */ private val hearMs: Int = 180_000,
             /** «Tu nombre»: who made the recordings, told to the model for the speaker labels (empty = not told). */ private val ownName: String = "") {

    private val ks = keys.map { GKey(it) }
    /** HTTP requests sent, for the daily count of [Agreed]. */
    val requests = java.util.concurrent.atomic.AtomicInteger()

    /** When the first (key, model) pair of [only] is usable again (a refused key counts for every model). */
    private fun backAt(only: List<String>) = ks.minOf { k -> only.minOf { m -> maxOf(ledger.coolUntil(k, m), ledger.refusedUntil(k)) } }

    /** A key can ask [model] now. */
    fun free(model: String) = ks.any { maxOf(ledger.coolUntil(it, model), ledger.refusedUntil(it)) <= System.currentTimeMillis() }

    /** One piece on the [only] models in order (a recording passes one model, so one recording never mixes models); [context] is how the piece before ended, for pieces after the first; [next]: another model is free to take the recording. */
    fun transcribe(aac: ByteArray, seconds: Double, only: List<String> = models, context: String = "", run: TxRun? = null, other: String? = null, next: Boolean = false): Gem {
        val head = "{\"contents\":[{\"parts\":[{\"inlineData\":{\"mimeType\":\"audio/mp4\",\"data\":\"".toByteArray()
        val tail = ("\"}},{\"text\":" + JSONObject.quote(geminiPrompt(languages, context, ownName, other)) + "}]}],\"generationConfig\":{\"temperature\":0,\"maxOutputTokens\":65536}}").toByteArray()
        val audio = M4a(aac)
        // the audio is turned into base64 as it goes out: an hour of it is not held a second time while the answer is waited for
        val body = { o: OutputStream ->
            o.write(head)
            Base64Out(o).also { audio.write(it); it.end() }
            o.write(tail)
        }
        return ask(only, head.size + (audio.size + 2) / 3 * 4 + tail.size, body, if (next) hearMs else HEAR_LAST_MS, run, mapOf("ask" to "transcription", "recording" to run?.rec?.key?.let(::tag), "piece" to run?.piece, "pieces" to run?.total, "seconds" to seconds, "audio_bytes" to aac.size), hurry = next) { geminiProblem(it.text, it.finish, seconds) { from -> tailQuiet(aac, from) } }
    }

    /** A request without audio, its whole JSON in [body]. [problem] = why an answer cannot be used, null when it can (never words of it: it is logged); [halt] = stop before the next request. */
    fun askText(body: ByteArray, halt: () -> Boolean, problem: (GeminiReply) -> String?): Gem = ask(models, body.size, { it.write(body) }, 60_000, null, mapOf("ask" to "agreed"), halt, problem = problem)

    private fun ask(only: List<String>, bytes: Int, body: (OutputStream) -> Unit, readMs: Int, run: TxRun?, about: Map<String, Any?>, halt: () -> Boolean = { false }, /** another model is free: one turn, no wait */ hurry: Boolean = false, problem: (GeminiReply) -> String?): Gem {
        var why = "no try"
        var bad = false // the last try got an answer that failed the checks
        if (ks.isEmpty()) return Gem.Out(0)
        val busy = mutableSetOf<Pair<GKey, String>>() // (key, model) pairs that answered 5xx in this turn: not asked again before the wait
        val fives = mutableMapOf<String, Int>() // 5xx answers per model in this turn
        for (w in listOf(0L) + if (hurry) emptyList() else waitsMs) {
            if (w > 0) {
                if (backAt(only) - System.currentTimeMillis() > w + coolWaitMs) break // every key still rests after it
                Thread.sleep(w + (Math.random() * w / 4).toLong())
            }
            busy.clear(); fives.clear()
            var limited = 0
            turn@ while (true) {
                if (halt()) return Gem.Later("stopped")
                val now = System.currentTimeMillis()
                // choosing and reserving the slot in one step: two passes (a new call and a re-transcription) must not pick the same key
                val pick = synchronized(ledger) {
                    only.firstNotNullOfOrNull { m ->
                        ks.filter { ledger.refusedUntil(it) <= now && ledger.coolUntil(it, m) <= now && (it to m) !in busy }.minByOrNull { ledger.nextSlot(it, m) }?.let { Triple(it, m, ledger.slot(it, m, gapMs(m))) }
                    }
                }
                if (pick == null) { // every key is cooling or refused on every model
                    if (busy.isNotEmpty()) break@turn // what was left said 5xx: the wait
                    val soon = backAt(only)
                    if (soon - now > DAILY_FROM_MS) return Gem.Out(soon)
                    if (hurry || soon - now > coolWaitMs) return Gem.Later("cooling ${(soon - now) / 1000} s").also { run?.attempt(only.first(), null, 0, "cooling") }
                    run?.attempt(only.first(), null, soon - now, "cooling")
                    Thread.sleep(soon - now); continue@turn
                }
                val (k, model, at) = pick
                val wait = at - System.currentTimeMillis()
                if (wait > 0) Thread.sleep(wait)
                requests.incrementAndGet()
                bad = false
                val t0 = System.currentTimeMillis()
                val line = "gemini model=$model key=${mask(k.token)} bytes=$bytes"
                fun all(ms: Long, vararg more: Pair<String, Any?>) = about + mapOf(
                    "model" to model, "key" to mask(k.token), "key_index" to ks.indexOf(k) + 1, "keys" to ks.size, "request" to requests.get(), "bytes" to bytes, "waited_ms" to maxOf(0, wait), "ms" to ms, "cool_until" to ledger.coolUntil(k, model), "refused_until" to ledger.refusedUntil(k), *more,
                )
                val (code, answer, header) = try { post(k, model, bytes, body, readMs) } catch (e: IOException) {
                    why = e.toString(); val ms = System.currentTimeMillis() - t0; diag("$line failed ms=$ms ${AppLog.why(e)}") { all(ms, "error" to AppLog.why(e)) }
                    run?.attempt(model, mask(k.token), System.currentTimeMillis() - t0, if (e is java.net.SocketTimeoutException) "timeout" else "lost")
                    if (e is java.net.SocketTimeoutException && only.size == 1 && about["ask"] == "transcription") return Gem.Later(why) // minutes are gone: the next model's turn, not twice more on this one
                    break@turn
                }
                val took = System.currentTimeMillis() - t0
                diag("$line http=$code ms=$took${if (code == 200) "" else " " + rejection(answer)}") { // the answer whole: finishReason, usageMetadata, promptFeedback, the error; its «content», what was said, the log leaves out
                    all(took, "code" to code, "retry_after_s" to header, "answer_chars" to answer.length, "answer" to (runCatching { JSONObject(answer) }.getOrNull() ?: if (code == 200) "not JSON" else answer))
                }
                fun note(result: String) = run?.attempt(model, mask(k.token), System.currentTimeMillis() - t0, result, code, if (code == 200) answer else "")
                if (code != 200) note("http_" + if (code == 429 || code == 503) code else if (code >= 500) "5xx" else code)
                when {
                    code == 200 -> {
                        ledger.markWorked(k)
                        val r = parseGemini(answer)
                        why = problem(r) ?: return Gem.Text(r.text, model).also { note("ok"); diag("$line answer chars=${r.text.length} finish=${r.finish}") }
                        note(if (why == "empty") "empty" else "rejected")
                        diag("$line answer rejected: ${why.substringBefore(':')} chars=${r.text.length} finish=${r.finish}") // the tail of a "line repeated" reason is words of the call
                        bad = true
                        if (why == "empty") return Gem.Empty(model) // STOP with nothing: silence or not, the caller decides
                        break@turn
                    }
                    code == 429 -> { cool(k, model, answer, header); why = "HTTP 429"; if (++limited >= ks.size * only.size) break@turn } // another key or model now; every pair limited once: next wait
                    code == 401 || code == 403 || (code == 400 && "API_KEY_INVALID" in answer) -> { ledger.refuse(k, nextPacificMidnightMs(System.currentTimeMillis())) } // not retried today: 403 can be a project or billing state
                    code == 404 -> { ledger.cool(k, model, nextPacificMidnightMs(System.currentTimeMillis())) } // no such model for this key: the next one, and again tomorrow
                    code >= 500 -> { // 503 "high demand": the next key is asked at once (it answered in 12 s in a real log), the model order unchanged; every pair tried once: next wait
                        busy += k to model; why = "HTTP $code"
                        // a 503 is the model's: after two keys it rests for every key and every pass, since each try uploads the audio again
                        if (fives.merge(model, 1, Int::plus)!! >= MAX_5XX_KEYS) ks.forEach { busy += it to model; ledger.cool(it, model, maxOf(ledger.coolUntil(it, model), System.currentTimeMillis() + BUSY_REST_MS)) }
                        if (++limited >= ks.size * only.size) break@turn
                    }
                    else -> { why = "HTTP $code"; bad = code == 413 || "INVALID_ARGUMENT" in answer; break@turn } // this recording is refused, not this phone (a country, a project): asking again would give the same
                }
            }
        }
        val soon = backAt(only)
        return if (soon - System.currentTimeMillis() > DAILY_FROM_MS) Gem.Out(soon) else Gem.Later(why, bad) // every pair on a daily 429 after the last try
    }

    /** Why Google said no, for the log: the error's status and message (never the audio or a text), cut short, with runs of digits removed (a 403 names the project number). */
    private fun rejection(body: String) = runCatching { JSONObject(body).getJSONObject("error") }.getOrNull()?.let { AppLog.scrub("${it.optString("status")} ${it.optString("message").take(160)}".trim(), digits = true) } ?: "no error object"

    private fun cool(k: GKey, model: String, body: String, retryAfter: Double?) {
        val delay = runCatching { JSONObject(body).getJSONObject("error").getJSONArray("details") }.getOrNull()
            ?.let { d -> (0 until d.length()).firstNotNullOfOrNull { d.getJSONObject(it).optString("retryDelay").removeSuffix("s").toDoubleOrNull() } }
        val now = System.currentTimeMillis()
        val until = if ("PerDay" in body) { // requests per day reset at midnight Pacific
            nextPacificMidnightMs(now)
        } else now + (((delay ?: retryAfter ?: GEMINI_COOL_S) * 1000).toLong() + 1000)
        ledger.cool(k, model, until)
        diag("gemini model=$model key=${mask(k.token)} cooling for ${(until - now) / 1000} s")
    }

    /** POST :generateContent with [body] ([bytes] long); the key goes in `x-goog-api-key`, never in the URL; no redirects, bounded timeouts. */
    private fun post(k: GKey, model: String, bytes: Int, body: (OutputStream) -> Unit, readMs: Int): Triple<Int, String, Double?> {
        val conn = (URL("$api/models/$model:generateContent").openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 15_000
            readTimeout = readMs
            setRequestProperty("x-goog-api-key", k.token)
        }
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(bytes)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use(body)
            val code = conn.responseCode
            val text = (if (code < 400) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return Triple(code, text, conn.getHeaderField("retry-after")?.toDoubleOrNull())
        } finally {
            conn.disconnect()
        }
    }
}
