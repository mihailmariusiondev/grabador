package app.grabador

import org.json.JSONObject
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

object Setup {
    /** What a server's `GET /config` says: `{"transcribes": true|false}`; only whether the body is that (a receiver) matters to the phone, which never lets a server transcribe. */
    fun isReceiver(body: String): Boolean = runCatching { JSONObject(body).getBoolean("transcribes") }.isSuccess

    /** The answer to "Probar conexión". */
    sealed interface Check {
        data object Ok : Check
        data object Offline : Check
        data object Denied : Check
        data object NotReceiver : Check
    }

    /** An authenticated GET <url>/config: 200 with `{"transcribes": ...}` = a receiver, 401 = wrong password, anything else (a 503, other JSON, a page) = not a receiver, no answer = offline. */
    fun check(url: String, token: String): Check {
        val host = url.removePrefix("https://")
        val t0 = System.currentTimeMillis()
        val c = try { request("$url/config", token, 20_000) } catch (e: Exception) { diag("config check host=$host failed", e); return Check.Offline }
        return try {
            val code = c.responseCode
            when (code) {
                200 -> if (isReceiver(c.inputStream.bufferedReader().use { it.readText() })) Check.Ok else Check.NotReceiver
                401 -> Check.Denied
                else -> Check.NotReceiver
            }.also { diag("config check host=$host HTTP $code ${it.javaClass.simpleName} ms=${System.currentTimeMillis() - t0}") }
        } catch (e: Exception) { diag("config check host=$host failed", e); Check.Offline } finally { c.disconnect() }
    }
}
