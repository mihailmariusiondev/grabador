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

/** `X-Device`: the model with only [A-Za-z0-9._-] left, then the install id: a name a person can read on the server, unique per phone. */
fun deviceName(model: String?, id: String): String {
    val m = model.orEmpty().replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-', '.', '_').take(40).ifEmpty { "phone" }
    return "$m-$id"
}

/** Who transcribes: the phone with the person's own keys, or the server the recordings go to (also while the person has chosen a server and not connected it yet). */
enum class Mode { Phone, Server }

fun transcriber(storage: String?, hasServer: Boolean) = if (hasServer || storage == STORAGE_SERVER) Mode.Server else Mode.Phone

object Setup {
    /** What a server's `GET /config` says: `{"transcribes": true|false}`; null when it is not that (no keys are ever served). */
    fun parseConfig(body: String): Boolean? = runCatching { JSONObject(body).getBoolean("transcribes") }.getOrNull()

    /** The answer to "Probar conexión": [Ok] holds whether the server turns the audio it stores into texts. */
    sealed interface Check {
        class Ok(val transcribes: Boolean) : Check
        data object Offline : Check
        data object Denied : Check
        data object NotReceiver : Check
    }

    /** An authenticated GET <url>/config: 200 with `{"transcribes": ...}` = a receiver, 401 = wrong password, anything else (a 503, other JSON, a page) = not a receiver, no answer = offline. */
    fun check(url: String, token: String): Check {
        val c = try { request("$url/config", token, 20_000) } catch (e: Exception) { diag("config failed ${e.javaClass.simpleName}"); return Check.Offline }
        return try {
            when (c.responseCode) {
                200 -> parseConfig(c.inputStream.bufferedReader().use { it.readText() })?.let { Check.Ok(it) } ?: Check.NotReceiver
                401 -> Check.Denied
                else -> Check.NotReceiver
            }.also { diag("config: ${it.javaClass.simpleName} ${(it as? Check.Ok)?.let { k -> "transcribes=${k.transcribes}" }.orEmpty()}") }
        } catch (e: Exception) { diag("config failed ${e.javaClass.simpleName}"); Check.Offline } finally { c.disconnect() }
    }

    /**
     * The transcript the receiver still holds for a recording ([name] without extension), for a phone that was reinstalled and lost its texts: GET
     * /texto/<name>.txt, proving it holds the audio with [audioSha]. Null = the receiver answered 404: it has no text for this phone and audio. Anything else
     * that is not a text matching its hash (unreachable, 401, 429, 5xx, a damaged body) throws IOException, so the caller waits instead of paying for a new transcription.
     * [waitS] > 0 = `X-Wait`: the receiver holds the request up to that long while it is still transcribing this audio, so the read timeout is that plus the usual 20 s.
     */
    fun fetchText(url: String, token: String, device: String, name: String, audioSha: String, waitS: Int = 0): String? {
        val c = request("$url/texto/$name.txt", token, 20_000 + waitS * 1000)
        try {
            if (waitS > 0) c.setRequestProperty("X-Wait", waitS.toString())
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

    /** Asks the saved server whether it transcribes and remembers the answer; true when it answered. */
    fun refresh(prefs: Prefs): Boolean {
        val target = prefs.backup ?: return false
        val ok = check(target.url, target.token) as? Check.Ok ?: return false
        return prefs.rememberTranscribes(target, ok.transcribes)
    }
}
