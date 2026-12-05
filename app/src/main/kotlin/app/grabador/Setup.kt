package app.grabador

import org.json.JSONObject
import java.io.IOException
import java.net.URI

data class BackupConfig internal constructor(val url: String, val token: String) {
    override fun toString(): String = "BackupConfig(configured)"
}

private val TOKEN = Regex("[A-Za-z0-9._~+/=-]{8,512}")

/** `https://<host>[:port]` of a typed address, null when it is not a plain HTTPS origin. */
fun httpsOrigin(address: String?): String? {
    val uri = runCatching { URI(address?.trim().orEmpty()) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrEmpty() ||
        uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
        uri.path !in listOf("", "/") || uri.port == 0 || uri.port > 65535
    ) return null
    return "https://" + uri.rawAuthority
}

/** Only an HTTPS origin and a plain bearer token can activate backup. */
fun backupConfig(address: String?, secret: String?): BackupConfig? {
    val origin = httpsOrigin(address) ?: return null
    val token = secret?.trim()?.takeIf(TOKEN::matches) ?: return null
    return BackupConfig(origin, token)
}

/** Two addresses of the same origin (host case ignored). */
fun sameOrigin(a: String?, b: String?) = httpsOrigin(a)?.equals(httpsOrigin(b), ignoreCase = true) == true

/** What "Probar conexión" tests: the typed password, or the saved one only when the address is still the saved server's origin: the token never goes to another host. */
fun typedConfig(address: String, password: String, saved: BackupConfig?): BackupConfig? =
    backupConfig(address, password.ifBlank { saved?.takeIf { sameOrigin(address, it.url) }?.token })

/** What the receiver hands out. */
class Keys(val cf: List<CfKey>, val gemini: List<String> = emptyList(), val retxDaily: Int? = null)

/** `{"cf": "<account>:<token>" (absent when the receiver has no Workers AI), "gemini_keys": ["<key>", ..], "retx_daily": 150}` (the last two optional); null when it is not that. */
fun parseKeys(body: String): Keys? = runCatching {
    val o = JSONObject(body)
    Keys(
        o.optString("cf").split(',').mapNotNull { p -> p.trim().split(':').takeIf { it.size == 2 && it.all(String::isNotEmpty) }?.let { CfKey(it[0], it[1]) } },
        o.optJSONArray("gemini_keys")?.let { a -> (0 until a.length()).map { a.getString(it).trim() } }.orEmpty().filter(String::isNotEmpty),
        o.optInt("retx_daily", 0).takeIf { it > 0 },
    )
}.getOrNull()

/** `X-Device`: the model with only [A-Za-z0-9._-] left, then the install id: a name a person can read on the server, unique per phone. */
fun deviceName(model: String?, id: String): String {
    val m = model.orEmpty().replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-', '.', '_').take(40).ifEmpty { "phone" }
    return "$m-$id"
}

object Setup {
    /** Stores [k] as the server's keys; the manual ones are never touched. An empty list never erases a working one (the receiver may serve only the engines it has, and a bad answer must cost nothing). */
    fun apply(prefs: Prefs, k: Keys) {
        if (k.cf.isNotEmpty()) prefs.serverCf = k.cf
        if (k.gemini.isNotEmpty()) prefs.serverGemini = k.gemini
        k.retxDaily?.let { prefs.retxDaily = it }
    }

    /** GET <url>/config with the shared token. Null on any failure (offline, 401, 503, not JSON): the next 15-minute watch tries again. */
    fun fetch(url: String, token: String): Keys? = (check(url, token) as? Check.Ok)?.keys

    /** The answer to "Probar conexión": [Ok] holds what the receiver handed out (nothing when it serves no engine: a backup-only receiver is a receiver). */
    sealed interface Check {
        class Ok(val keys: Keys?) : Check
        data object Offline : Check
        data object Denied : Check
        data object NotReceiver : Check
    }

    /** An authenticated GET <url>/config: 200 with JSON or 503 with the body "config unavailable" (a receiver with no engine) = a receiver, 401 = wrong password, anything else = not a receiver, no answer = offline. */
    fun check(url: String, token: String): Check {
        val c = try { request("$url/config", token, 20_000) } catch (e: Exception) { diag("config failed ${e.javaClass.simpleName}"); return Check.Offline }
        return try {
            when (c.responseCode) {
                200 -> parseKeys(c.inputStream.bufferedReader().use { it.readText() })?.let { Check.Ok(it) } ?: Check.NotReceiver
                503 -> if ((c.errorStream?.bufferedReader()?.use { it.readText() }).orEmpty().trim() == "config unavailable") Check.Ok(null) else Check.NotReceiver
                401 -> Check.Denied
                else -> Check.NotReceiver
            }.also { diag("config: ${it.javaClass.simpleName} ${(it as? Check.Ok)?.keys?.let { k -> "cf=${k.cf.size} gemini=${k.gemini.size} retx=${k.retxDaily}" }.orEmpty()}") }
        } catch (e: Exception) { diag("config failed ${e.javaClass.simpleName}"); Check.Offline } finally { c.disconnect() }
    }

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
