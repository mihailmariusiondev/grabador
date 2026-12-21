package app.grabador

import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

// The transcription keys the person manages in Settings, and the link that moves them (with the server) to another phone.

// Loose on purpose: a typo is caught, a new key length is not refused. Gemini keys start with AIza (~39 characters) or, the newer kind, AQ. (~53).
private val GEMINI_KEY = Regex("AIza[0-9A-Za-z_-]{20,60}|AQ\\.[0-9A-Za-z_.-]{20,80}")

fun validGemini(key: String) = GEMINI_KEY.matches(key)

/** A key as the person pastes it: Gemini `AIza…` or `AQ.…`; null when it is not one (a Cloudflare account, which older versions took, is refused now). */
fun classifyKey(text: String): String? = text.trim().takeIf(::validGemini)

/** `AIza…x3Fq`: enough to tell two keys apart, never enough to use one. */
fun mask(key: String) = if (key.length > 8) key.take(4) + "…" + key.takeLast(4) else "…"

/** What the ledger knows about one key, for its row in Settings. */
sealed interface KeyStatus {
    data object Untested : KeyStatus
    data object Works : KeyStatus
    /** Rate-limited (or waiting after a 429) until this epoch ms. */
    class Cooling(val untilMs: Long) : KeyStatus
    /** Refused by the provider (401/403/invalid): tried again after the next provider day. */
    data object Refused : KeyStatus
}

/** A key is "cooling" only while every model is: it still works while one of them has room. Refused outranks everything. */
fun geminiStatus(l: Ledger, key: String, now: Long = System.currentTimeMillis(), models: List<String> = GEMINI_MODELS): KeyStatus {
    val k = GKey(key)
    val back = models.minOf { l.coolUntil(k, it) }
    return when {
        l.refusedUntil(k) > now -> KeyStatus.Refused
        back > now -> KeyStatus.Cooling(back)
        l.worked(k) -> KeyStatus.Works
        else -> KeyStatus.Untested
    }
}

/**
 * When each of [models] can be asked again by some key, null = now: a model rests per key after a 429 or a 503 storm ([Ledger.coolUntil]) and a refused key rests for every model.
 * This is what the Modelos block, the detail and the status line say; a key row's own status is [geminiStatus].
 */
fun modelPauses(l: Ledger, keys: List<String>, now: Long = System.currentTimeMillis(), models: List<String> = GEMINI_MODELS): List<Pair<String, Long?>> =
    models.map { m -> m to keys.map(::GKey).minOfOrNull { k -> maxOf(l.coolUntil(k, m), l.refusedUntil(k)) }?.takeIf { it > now } }

/** When Gemini as a whole can be asked again: null while some model has a free key (or there is no key at all). */
fun geminiBackAt(pauses: List<Pair<String, Long?>>): Long? = pauses.takeIf { p -> p.isNotEmpty() && p.all { it.second != null } }?.minOf { it.second!! }

/** What a configuration link carries. [toString] hides the secrets: this object may end up in a log line. */
class SharedConfig(val server: BackupConfig?, val gemini: List<String>) {
    override fun toString() = "SharedConfig(server=${server != null}, gemini=${gemini.size})"
}

/** The server of a link is refused while a server with another origin is configured: it would redirect the recordings, so the person must remove the current one first. */
fun SharedConfig.conflicts(current: BackupConfig?) = server != null && current != null && !server.url.equals(current.url, ignoreCase = true)

/** The part of a link that may be applied now: without its server when [conflicts]. */
fun SharedConfig.forCurrent(current: BackupConfig?) = if (conflicts(current)) SharedConfig(null, gemini) else this

/** Anything in the link that would change the phone. */
fun SharedConfig.changes(current: BackupConfig?) = gemini.isNotEmpty() || (server != null && server != current)

/** `grabador://config#<base64url of {"v":1,"server":{"url","token"},"gemini":[..]}>` (links made by older versions also carry a `cf` array, ignored): the secrets sit in the fragment, which no server ever receives. */
object ConfigLink {
    private const val VERSION = 1
    private const val MAX_CHARS = 16_000

    fun encode(c: SharedConfig): String {
        val o = JSONObject().put("v", VERSION)
        c.server?.let { o.put("server", JSONObject().put("url", it.url).put("token", it.token)) }
        o.put("gemini", JSONArray(c.gemini))
        return "grabador://config#" + Base64.getUrlEncoder().withoutPadding().encodeToString(o.toString().toByteArray())
    }

    private val IN_TEXT = Regex("grabador://config#[A-Za-z0-9_-]+")

    /** The link inside a pasted text (a chat message has words around it and may end in a newline); null when there is none or it is not valid. Same checks as [decode]. */
    fun fromText(text: String?): SharedConfig? = text?.let { IN_TEXT.find(it) }?.let { decode(it.value) }

    /** The link's fragment (or the whole link); null for anything that is not a complete, valid version-1 configuration: nothing is half applied. */
    fun decode(link: String?): SharedConfig? = runCatching {
        val data = link!!.substringAfter('#')
        if (data.length > MAX_CHARS) return null
        val o = JSONObject(String(Base64.getUrlDecoder().decode(data)))
        if (o.getInt("v") != VERSION) return null
        val server = o.optJSONObject("server")?.let { backupConfig(it.getString("url"), it.getString("token")) ?: return null }
        val gemini = o.optJSONArray("gemini").strings().map { it.trim() }
        if (!gemini.all(::validGemini)) return null
        if (server == null && gemini.isEmpty()) return null // a link with only the old `cf` accounts carries nothing now
        SharedConfig(server, gemini.distinct())
    }.getOrNull()

    private fun JSONArray?.strings() = (0 until (this?.length() ?: 0)).map { this!!.getString(it) }
}
