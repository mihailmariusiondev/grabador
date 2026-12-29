package app.grabador

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// The part of the backup that needs no Android: how one file and one pass reach the receiver (server/receiver.py).
// Unit-tested against a model of the receiver with injected faults (TransferTest) and against the real receiver.py (ReceiverTest).

/** One part is 8 MiB: a slow phone link finishes it inside the tunnel's timeouts, and an interruption costs at most one part. */
const val PART_BYTES = 8L shl 20
/** Above this a file goes in parts; below it one PUT, the path every phone has used since 0.6. Cloudflare Free caps a body at 100 MB. */
const val CHUNK_FROM = 16L shl 20

/** [body] is the answer text; for HEAD the stored sha256 (header X-Sha256). [have] = parts the receiver already holds (header X-Have on a 404). */
class Reply(val code: Int, val body: String, val have: Set<Int> = emptySet())

/** [open] streams the file; the request body is bytes [skip, skip + len). No [open] = no body. */
class Req(val method: String, val path: String, val headers: Map<String, String>, val open: (() -> InputStream)? = null, val skip: Long = 0, val len: Long = 0)

/** One HTTP exchange; IOException = no answer (the receiver may or may not have stored the body). */
fun interface Wire { fun send(r: Req): Reply }

/** sha256 of the whole file and of each [partBytes] slice, with the size, from one read. */
class Digest(val sha: String, val size: Long, val parts: List<String>)

fun digest(open: () -> InputStream, partBytes: Long = PART_BYTES): Digest {
    val all = MessageDigest.getInstance("SHA-256")
    val parts = ArrayList<String>()
    var part = MessageDigest.getInstance("SHA-256")
    var inPart = 0L
    var size = 0L
    fun hex(m: MessageDigest) = m.digest().joinToString("") { "%02x".format(it) }
    open().use { i ->
        val buf = ByteArray(1 shl 16)
        while (true) {
            var off = 0
            val k = i.read(buf)
            if (k < 0) break
            while (off < k) {
                val n = minOf((k - off).toLong(), partBytes - inPart).toInt()
                all.update(buf, off, n); part.update(buf, off, n)
                off += n; inPart += n; size += n
                if (inPart == partBytes) { parts += hex(part); part = MessageDigest.getInstance("SHA-256"); inPart = 0 }
            }
        }
    }
    if (inPart > 0) parts += hex(part)
    return Digest(hex(all), size, parts)
}

/**
 * Sends one file; (code, body) as [classify] reads it. First HEAD: a file the receiver already holds with these bytes answers 200 with our own hash and is
 * done without sending anything (a lost receipt, a reinstall, an answer that never arrived); other bytes under the name answer 409. Up to [chunkFrom] bytes then
 * one PUT. Above: send the parts HEAD did not list and always the last one (it triggers the assembly if every part was already there). The
 * answer to the part that completes the set carries the whole sha256, which is the only thing that counts as done.
 * [replace] (a re-transcribed text, always one PUT: texts are at most 1 MiB) sends `X-Replace: 1`: where HEAD says the receiver holds other bytes, the PUT makes them the
 * newest version and the receiver keeps the old ones in its own folder (see receiver.py); where it holds none, a plain upload.
 * [ask] = false: no HEAD, the PUT alone (receiver.py answers it 200 or 409 just the same): for a small file that is new almost every time.
 */
fun upload(
    wire: Wire, path: String, device: String?, d: Digest, open: () -> InputStream, partBytes: Long = PART_BYTES, chunkFrom: Long = CHUNK_FROM, replace: Boolean = false, ask: Boolean = true,
): Pair<Int, String> {
    val base = buildMap { put("X-Sha256", d.sha); device?.let { put("X-Device", it) }; if (replace) put("X-Replace", "1") }
    if (!ask) return wire.send(Req("PUT", path, base, open, 0, d.size)).let { it.code to it.body }
    val head = wire.send(Req("HEAD", path, base))
    if (replace && head.code == 409) return wire.send(Req("PUT", path, base, open, 0, d.size)).let { it.code to it.body } // other text stored: it moves aside (the receiver never deletes it)
    if (head.code != 404) return head.code to head.body
    if (d.size <= chunkFrom) return wire.send(Req("PUT", path, base, open, 0, d.size)).let { it.code to it.body }
    return parts(wire, path, base, d, open, partBytes, head)
}

private fun parts(wire: Wire, path: String, base: Map<String, String>, d: Digest, open: () -> InputStream, partBytes: Long, head: Reply): Pair<Int, String> {
    val n = d.parts.size
    var last = head
    for (i in 0 until n) {
        if (i in head.have && i != n - 1) continue
        val len = minOf(partBytes, d.size - i * partBytes)
        last = wire.send(Req("PUT", path, base + mapOf("X-Part" to "$i", "X-Parts" to "$n", "X-Part-Sha256" to d.parts[i]), open, i * partBytes, len))
        if (last.code != 200 || (last.body != d.parts[i] && last.body != d.sha)) return last.code to last.body
        if (last.body == d.sha) return 200 to d.sha
    }
    return last.code to last.body // every part stored but never assembled: classify() reads it as "retry"
}

/** Receipts of a pass: key -> state, as [Uploads] keeps them. */
interface Store {
    operator fun get(key: String): String?
    operator fun set(key: String, v: String)
}

/**
 * A file to back up: [receipt] key, receiver [path], where its bytes come from. [replace] = the phone's file is the current one (every text, and a log): where the receiver holds other bytes under the name
 * it is sent as a replacement (the receiver keeps what it held), also over a "conflict:" an earlier pass left, which this clears. Audio never replaces: other bytes stay a conflict.
 */
class Job(val receipt: String, val path: String, val replace: Boolean = false, val open: () -> InputStream) {
    /** Texts and logs may change under their name (the phone rewrites them): their receipt vouches for the bytes it confirmed only. Audio never changes. */
    val mutable get() = !path.startsWith("audio/")
}

/** How a pass ended: [last] for the server line (ok | token | offline | error), [retry] = ask WorkManager for another one. */
class PassEnd(val last: String, val retry: Boolean)

/**
 * One backup pass over [jobs]: whatever the receiver has not confirmed is sent, each file on its own. A receipt is written only for a
 * 200 whose body is our own sha256. 401 stops the pass; 409 is kept as a conflict. null = [stopped] (nothing recorded).
 */
fun runPass(
    jobs: List<Job>, up: Store, url: String, wire: Wire, device: String?, stopped: () -> Boolean = { false }, now: () -> Long = System::currentTimeMillis,
    partBytes: Long = PART_BYTES, chunkFrom: Long = CHUNK_FROM,
): PassEnd? {
    var failed = false
    var offline = false
    var traced = false // the stack of the first failure is enough: a pass over 100 files that all fail the same way must not write 100 stacks
    for (j in jobs) {
        if (stopped()) return null
        val state = up[j.receipt]
        if (state?.startsWith("conflict:") == true && !j.replace) continue
        val have = confirmed(state, url)
        if (have != null && !j.mutable) continue // audio never changes under its name; a text may (the phone rewrites it): hashed below
        fun record(v: String) { up[j.receipt] = v }
        try {
            val d = digest(j.open, partBytes)
            if (have == d.sha) continue
            val (code, body) = upload(wire, j.path, device, d, j.open, partBytes, chunkFrom, j.replace)
            diag("upload ${tag(j.receipt)} HTTP $code replace=${j.replace}") { mapOf("kind" to kindOf(j.path), "code" to code, "answer" to body, "replace" to j.replace, "bytes" to d.size, "sha256" to d.sha, "pieces" to d.parts.size, "before" to state?.substringBefore(' ')) }
            when (classify(code, body, d.sha)) {
                Outcome.Ok -> record(receipt(d.sha, url, now()))
                Outcome.Token -> return PassEnd("token", false) // retrying cannot fix a wrong token
                Outcome.Conflict -> record("conflict:${d.sha}") // the receiver never says what it holds: we record the bytes that were refused
                Outcome.Permanent -> record("err:HTTP $code $body".take(84))
                Outcome.Retry -> { record("err:HTTP $code $body".take(84)); failed = true }
            }
        } catch (e: IOException) {
            if (stopped()) return null
            if (traced) diag("upload ${tag(j.receipt)} failed ${AppLog.why(e)}") else diag("upload ${tag(j.receipt)} failed", e)
            traced = true
            record("err:" + (e.message ?: e.javaClass.simpleName).take(80))
            failed = true
            offline = offline || e is java.net.SocketException || e is java.net.SocketTimeoutException || e is java.net.UnknownHostException
        }
    }
    return PassEnd(if (offline) "offline" else if (failed) "error" else "ok", failed)
}

/** A request to [url] with the bearer [token]: redirects are not followed (they would carry the token elsewhere), 15 s to connect, [readMs] to read. */
fun request(url: String, token: String, readMs: Int) = (URL(url).openConnection() as HttpURLConnection).apply {
    instanceFollowRedirects = false
    connectTimeout = 15_000
    readTimeout = readMs
    setRequestProperty("Authorization", "Bearer $token")
}

/** What a request line of the log says about [path]: its folder (audio, texto, log), never the name, which holds a phone number. */
private fun kindOf(path: String) = path.substringBefore('/')

/** The real [Wire]: HttpURLConnection, no redirects, connect/read timeouts plus a deadline for the whole exchange. [live] gets the open connection so a stopped worker can cut it. */
class HttpWire(private val url: String, private val token: String, private val live: (HttpURLConnection?) -> Unit = {}) : Wire {
    private companion object { val deadlines = Executors.newSingleThreadScheduledExecutor() }

    override fun send(r: Req): Reply {
        val t0 = System.currentTimeMillis()
        val host = url.removePrefix("https://")
        val what = "${r.method} ${kindOf(r.path)} host=$host bytes=${r.len}"
        fun all(ms: Long, vararg more: Pair<String, Any?>) = mapOf(
            "method" to r.method, "kind" to kindOf(r.path), "file" to (if (kindOf(r.path) == "log") r.path else idOf(r.path.substringBeforeLast('.'))), "host" to host, "from" to r.skip, "bytes" to r.len, "headers" to r.headers, "ms" to ms, *more, // the password is not one of [Req.headers]
        )
        try {
            return exchange(r).also { val ms = System.currentTimeMillis() - t0; diag("http $what -> ${it.code} ms=$ms") { all(ms, "code" to it.code, "answer" to it.body, "have" to it.have) } }
        } catch (e: IOException) {
            val ms = System.currentTimeMillis() - t0
            diag("http $what failed ms=$ms ${AppLog.why(e)}") { all(ms, "error" to AppLog.why(e)) }
            throw e
        }
    }

    private fun exchange(r: Req): Reply {
        val k = request(url + "/" + r.path, token, 60_000)
        live(k)
        val kill = deadlines.schedule({ k.disconnect() }, 120 + r.len / 32_768, TimeUnit.SECONDS)
        try {
            k.requestMethod = r.method
            r.headers.forEach { (h, v) -> k.setRequestProperty(h, v) }
            r.open?.let { open ->
                k.doOutput = true
                k.setFixedLengthStreamingMode(r.len)
                open().use { i ->
                    var skip = r.skip
                    while (skip > 0) { val s = i.skip(skip); if (s <= 0) { if (i.read() < 0) throw IOException("file shorter than its size"); skip-- } else skip -= s }
                    k.outputStream.use { o ->
                        val buf = ByteArray(1 shl 16)
                        var left = r.len
                        while (left > 0) {
                            val n = i.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n < 0) throw IOException("file shorter than its size")
                            o.write(buf, 0, n); left -= n
                        }
                    }
                }
            }
            val code = k.responseCode
            val text = if (r.method == "HEAD") k.getHeaderField("X-Sha256").orEmpty()
            else (if (code < 400) k.inputStream else k.errorStream)?.bufferedReader()?.use { b -> CharArray(128).let { String(it, 0, maxOf(0, b.read(it))) } }.orEmpty()
            val have = k.getHeaderField("X-Have")?.split(',')?.mapNotNull { it.toIntOrNull() }?.toSet().orEmpty()
            return Reply(code, text.trim(), have)
        } finally {
            kill.cancel(false)
            k.disconnect()
            live(null)
        }
    }
}
