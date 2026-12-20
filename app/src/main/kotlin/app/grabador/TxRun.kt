package app.grabador

import android.content.Context
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.json.JSONArray
import org.json.JSONObject

/**
 * What one transcription of one recording did, for debugging: [end] writes ONE `txrun {json}` line to the app's log (so the server mirrors it) with the model, the key (masked),
 * the time, the result and the tokens of every request. The schema is shared with the transcribe CLI. It only observes: it never decides anything, and it never holds the text, only its length.
 * Used from one thread at a time (the transcription pass).
 */
class TxRun(private val rec: Library.Rec, private val kind: String, private val trigger: String) {
    private val t0 = System.currentTimeMillis()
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
        set(v) { field = v; pieces = maxOf(pieces, v + 1) }

    /** One request (or one wait: [result] "cooling"); tokens come from the answer's `usageMetadata` when [body] has it. */
    fun attempt(model: String, key: String?, ms: Long, result: String, http: Int? = null, body: String = "") {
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
        return JSONObject().put("ts", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()).put("tool", "grabador").put("version", nul(version)).put("audio", rec.name).put("sha256", nul(sha))
            .put("audio_s", rec.durationMs / 1000.0).put("bytes", rec.size).put("lang_hint", lang).put("family", nul(if (silent) null else "gemini")).put("model", nul(if (outcome == "ok" || outcome == "empty") model else null))
            .put("outcome", outcome).put("error", nul(err?.let { if (it is TxFail) "${it.kind}: ${it.loggable}" else AppLog.why(it) })).put("total_ms", System.currentTimeMillis() - t0)
            .put("chars", text?.length ?: 0).put("pieces", pieces).put("attempts", attempts).put("models_tried", JSONArray(tried.toList())).put("kind", kind).put("trigger", trigger)
            .put("stop_by", nul(Facts(c)[rec.key]?.stopBy?.ifEmpty { null }))
    }

    /** Never throws: a record that cannot be made must not cost a transcription. */
    fun end(c: Context, text: String?, err: Throwable? = null) { runCatching { diag("txrun ${json(c, text, err)}") } }
}
