package app.grabador

import org.json.JSONObject
import java.io.IOException
import java.net.URI

data class BackupConfig internal constructor(val url: String, val token: String) {
    override fun toString(): String = "BackupConfig(configured)"
}

private val TOKEN = Regex("[A-Za-z0-9._~+/=-]{8,512}")

/** Only an HTTPS origin and a plain bearer token can activate backup. */
fun backupConfig(address: String?, secret: String?): BackupConfig? {
    val uri = runCatching { URI(address?.trim().orEmpty()) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrEmpty() ||
        uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
        uri.path !in listOf("", "/") || uri.port == 0 || uri.port > 65535
    ) return null
    val token = secret?.trim()?.takeIf(TOKEN::matches) ?: return null
    return BackupConfig("https://" + uri.rawAuthority, token)
}

/** What the receiver hands out. */
class Keys(val cf: List<CfKey>, val gemini: List<String> = emptyList(), val retxDaily: Int? = null)

/** `{"cf": "<account>:<token>" (absent when the receiver has no Workers AI), "gemini": "<first key>", "gemini_keys": ["<key>", ..], "retx_daily": 150}` (both gemini fields and retx_daily optional; `gemini` alone, as 1.8 receivers send, is a list of one; a `groq` list from an older receiver is ignored); null when it is not that. */
fun parseKeys(body: String): Keys? = runCatching {
    val o = JSONObject(body)
    Keys(
        o.optString("cf").split(',').mapNotNull { p -> p.trim().split(':').takeIf { it.size == 2 && it.all(String::isNotEmpty) }?.let { CfKey(it[0], it[1]) } },
        (o.optJSONArray("gemini_keys")?.let { a -> (0 until a.length()).map { a.getString(it).trim() } } ?: listOf(o.optString("gemini").trim())).filter(String::isNotEmpty),
        o.optInt("retx_daily", 0).takeIf { it > 0 },
    )
}.getOrNull()

/** `X-Device`: the model with only [A-Za-z0-9._-] left, then the install id: a name a person can read on the server, unique per phone. */
fun deviceName(model: String?, id: String): String {
    val m = model.orEmpty().replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-', '.', '_').take(40).ifEmpty { "phone" }
    return "$m-$id"
}

object Setup {
    /** Stores [k] on the phone. An empty list never erases a working one (the receiver may serve only the engines it has, and a bad answer must cost nothing). */
    fun apply(prefs: Prefs, k: Keys) {
        if (k.cf.isNotEmpty()) prefs.cfKeys = k.cf
        if (k.gemini.isNotEmpty()) prefs.geminiKeys = k.gemini
        k.retxDaily?.let { prefs.retxDaily = it }
    }

    /** GET <url>/config with the shared token. Null on any failure (offline, 401, 503, not JSON): the next 15-minute watch tries again. */
    fun fetch(url: String, token: String): Keys? = runCatching {
        val c = request("$url/config", token, 20_000)
        try {
            if (c.responseCode == 200) parseKeys(c.inputStream.bufferedReader().use { it.readText() }) else { diag("config HTTP ${c.responseCode}"); null }
        } finally { c.disconnect() }
    }.onFailure { diag("config failed ${it.javaClass.simpleName}") }.getOrNull().also { diag(if (it == null) "config: no keys" else "config cf=${it.cf.size} gemini=${it.gemini.size} retx=${it.retxDaily}") }

    /**
     * The transcript the receiver still holds for a recording ([name] without extension), for a phone that was reinstalled and lost its texts: GET
     * /texto/<name>.txt, proving it holds the audio with [audioSha]. Null = the receiver answered 404: it has no text for this phone and audio. Anything else
     * that is not a text matching its hash (unreachable, 401, 429, 5xx, a damaged body) throws IOException, so the caller waits instead of paying for a new transcription.
     */
    fun fetchText(url: String, token: String, device: String, name: String, audioSha: String): String? {
        val c = request("$url/texto/$name.txt", token, 20_000)
        try {
            c.setRequestProperty("X-Audio-Sha256", audioSha)
            c.setRequestProperty("X-Device", device)
            if (c.responseCode == 404) return null
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val bytes = c.inputStream.use { it.readBytes() }
            val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            if (sha != c.getHeaderField("X-Sha256")) throw IOException("text does not match its hash")
            return bytes.toString(Charsets.UTF_8)
        } finally { c.disconnect() }
    }

    /** Fetches and stores; true when the server answered. */
    fun refresh(prefs: Prefs): Boolean {
        val target = prefs.backup ?: return false
        return prefs.refreshBackupKeys(target, fetch(target.url, target.token) ?: return false)
    }
}
