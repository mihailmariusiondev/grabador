package app.grabador

import android.content.Context
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.json.JSONArray
import org.json.JSONObject

/**
 * What one transcription of one recording did, for debugging: [end] writes ONE `txrun {json}` line to the app's log (so the server mirrors it) with the model, the key (masked),
 * the time, the result and the tokens of every request. The schema is shared with the transcribe CLI. It only observes: it never decides anything, and it never holds the text, only its length, nor the phone number of the name.
 * Used from one thread at a time (the transcription pass).
 */
class TxRun(val rec: Library.Rec, val kind: String, private val trigger: String) {
    private val t0 = System.currentTimeMillis()
    /** Called on every change the screen shows (piece, model, a request sent or answered): [Tx.progress] follows it. */
    @Volatile var onChange: () -> Unit = {}
    /** Pieces this recording should take ([expectedPieces]), for a determinate progress bar. */
    val total = expectedPieces(rec.durationMs)
    /** The model and key (1-based of [keyCount]) of the request out now, and since when (epoch ms; 0 = no request out: waiting for a turn or between steps). */
    @Volatile var asking: String? = null
        private set
    @Volatile var keyIndex = 0
        private set
    @Volatile var keyCount = 0
        private set
    @Volatile var sentAt = 0L
        private set
    private val attempts = JSONArray()
    /** Models this recording was asked on, in order; the last one wrote the text when it ended well. */
    val tried = LinkedHashSet<String>()
    @Volatile var silent = false
    /** The model that gave the final text; null until one did. */
    @Volatile var model: String? = null
    var pieces = 0
        private set
    /** The piece the next requests belong to (0-based). */
    var piece = 0
        set(v) { field = v; pieces = maxOf(pieces, v + 1); onChange() }

    /** A request to [model] with key [index] of [count] goes out now. */
    fun sending(model: String, index: Int, count: Int) { asking = model; keyIndex = index; keyCount = count; sentAt = System.currentTimeMillis(); onChange() }

    /** One request (or one wait: [result] "cooling"); tokens come from the answer's `usageMetadata` when [body] has it. */
    fun attempt(model: String, key: String?, ms: Long, result: String, http: Int? = null, body: String = "") {
        sentAt = 0; onChange()
        val u = runCatching { JSONObject(body).getJSONObject("usageMetadata") }.getOrNull()
        fun n(k: String): Any = u?.takeIf { it.has(k) }?.getInt(k) ?: JSONObject.NULL
        attempts.put(JSONObject().put("model", model).put("key", key ?: JSONObject.NULL).put("piece", piece).put("ms", ms).put("result", result).put("http", http ?: JSONObject.NULL)
            .put("tokens_in", n("promptTokenCount")).put("tokens_out", n("candidatesTokenCount")).put("tokens_thinking", n("thoughtsTokenCount")))
    }

    /** The record: [text] = what was saved (null when it failed with [err]). */
    fun json(c: Context, text: String?, err: Throwable?): JSONObject {
        val outcome = when { err != null -> "error"; silent -> "silent"; text.isNullOrBlank() -> "empty"; else -> "ok" }
        val sha = runCatching { digest({ c.contentResolver.openInputStream(rec.uri)!! }).sha }.getOrNull() // one read of the audio, a few MB at most
        val lang = Prefs(c).languages.joinToString(",")
        val version = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull()
        fun nul(v: Any?): Any = v ?: JSONObject.NULL
        return JSONObject().put("ts", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()).put("tool", "grabador").put("version", nul(version)).put("audio", AppLog.scrub(rec.name, digits = true)).put("sha256", nul(sha))
            .put("audio_s", rec.durationMs / 1000.0).put("bytes", rec.size).put("lang_hint", lang).put("family", nul(if (silent) null else "gemini")).put("model", nul(if (outcome == "ok" || outcome == "empty") model else null))
            .put("outcome", outcome).put("error", nul(err?.let { if (it is TxFail) "${it.kind}: ${it.loggable}" else AppLog.why(it) })).put("total_ms", System.currentTimeMillis() - t0)
            .put("chars", text?.length ?: 0).put("pieces", pieces).put("attempts", attempts).put("models_tried", JSONArray(tried.toList())).put("kind", kind).put("trigger", trigger)
            .put("stop_by", nul(Facts(c)[rec.key]?.stopBy?.ifEmpty { null }))
    }

    /** Never throws: a record that cannot be made must not cost a transcription. */
    fun end(c: Context, text: String?, err: Throwable? = null) { runCatching { diag("txrun ${json(c, text, err)}") } }
}

/** Requests a recording of [durationMs] takes on one model: one up to [WHOLE_US], else [PIECE_US] pieces with a last one under 30 s joined to the one before (as [framePieces] cuts). */
fun expectedPieces(durationMs: Long): Int {
    val us = durationMs * 1000
    if (us <= WHOLE_US) return 1
    val full = (us / PIECE_US).toInt()
    val rest = us % PIECE_US
    return if (rest >= 30_000_000L) full + 1 else full
}
