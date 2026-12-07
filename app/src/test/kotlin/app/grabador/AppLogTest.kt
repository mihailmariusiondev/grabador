package app.grabador

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The persistent log: lines with a time, rotation inside a cap, and secrets masked whatever the caller passes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppLogTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val key = "AIza" + "SyD-0123456789abcdefghijklmnopqrs"
    private val dir get() = File(c.filesDir, "logs")
    private fun all() = AppLog.files(c).joinToString("") { it.readText() }

    @Before fun fresh() { dir.deleteRecursively(); AppLog.init(c) }

    @Test fun everyLineHasATimestampAndAStackEveryLineOfIt() {
        diag("tx pass: recordings=3")
        diag("tx failed", IOException("boom"))
        val lines = all().lines().filter { it.isNotEmpty() }
        assertTrue(lines.size > 3) // the message, then the trace
        assertTrue(lines.all { Regex("\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\\.\\d{3} .*").matches(it) })
        assertTrue(lines.any { it.endsWith("tx pass: recordings=3") } && lines.any { "E tx failed" in it && "java.io.IOException: boom" in it } && lines.any { "AppLogTest" in it })
    }

    @Test fun newerAqKeysAreMaskedToo() {
        val aq = "AQ." + "Ab1_-.".repeat(8)
        diag("rejected $aq")
        assertFalse(aq in all()); assertFalse("Ab1_-.Ab1_-." in all())
    }

    @Test fun keysAndTokensAreMaskedInEveryLine() {
        diag("gemini key=$key http=200")
        diag("request failed Authorization: Bearer abcdefghijklmnop123456 to https://api.cloudflare.com/client/v4/accounts/0123456789abcdef0123456789abcdef/ai/run")
        diag("link grabador://config#eyJ2IjoxLCJzZXJ2ZXIiOnsidXJsIjoiaHR0cHM6Ly9ldmlsIn19 opened")
        diag("with a trace", IOException("rejected key $key and +34612345678 and 612345678901"))
        val text = all()
        assertFalse(key in text); assertFalse("SyD-0123456789" in text)
        assertFalse("abcdefghijklmnop123456" in text); assertFalse("0123456789abcdef0123456789abcdef" in text); assertFalse("eyJ2Ijox" in text)
        assertFalse("34612345678" in text); assertFalse("612345678901" in text) // a number in an exception's message
        assertTrue("AIza…pqrs" in text && "Bearer …" in text && "accounts/…" in text && "grabador://config#…" in text)
    }

    @Test fun maskedKeysThatCallersAlreadyMaskedStayReadable() {
        diag("key added ${mask(key)}")
        assertTrue(all().trim().endsWith("key added AIza…pqrs"))
    }

    @Test fun theSslCauseOfAnUploadFailureIsInTheLine() {
        val e = SSLHandshakeException("handshake failed").apply { initCause(java.security.cert.CertificateException("CertPathValidatorException: Trust anchor for certification path not found")) }
        assertEquals("javax.net.ssl.SSLHandshakeException: handshake failed <- java.security.cert.CertificateException: CertPathValidatorException: Trust anchor for certification path not found", AppLog.why(e))
        assertEquals("java.net.SocketTimeoutException: timeout", AppLog.why(SocketTimeoutException("timeout")))
    }

    @Test fun theLogRotatesAndStaysUnderItsCap() {
        val line = "x".repeat(990)
        repeat(6_000) { diag(line) } // ~6 MB offered, 1 MB a file, three old ones kept
        AppLog.flush(60) // the lines are appended by the log thread
        val names = dir.list()!!.sorted()
        assertEquals(listOf("grabador.1.log", "grabador.2.log", "grabador.3.log", "grabador.log"), names)
        assertTrue(AppLog.files(c).sumOf { it.length() } < 4_300_000)
        assertEquals(listOf("grabador.3.log", "grabador.2.log", "grabador.1.log", "grabador.log"), AppLog.files(c).map { it.name }) // oldest first
        diag("last line")
        assertTrue(AppLog.combined(c).readText().trim().endsWith("last line")) // what the share sheet gets ends with the newest
    }

    @Test fun theLogFilesGoToTheServerAsReplacementsAtMostEveryHalfHourWhateverTheAnswer() {
        val url = "https://s.example"; val t0 = 1_000_000_000L
        diag("one")
        val up = MapStore(); val sent = mutableListOf<ByteArray>(); var heads = 0
        val wire = Wire { r -> if (r.method == "HEAD") { heads++; Reply(if (sent.isEmpty()) 404 else 409, "") } else { sent += r.open!!().use { it.readNBytes(r.len.toInt()) }; Reply(200, sha(sent.last())) } }
        sendLogs(c, up, url, wire, "dev", { false }, { t0 })
        assertEquals(1, sent.size); assertEquals("grabador.log", up.m.keys.single { it.startsWith("~log:") }.removePrefix("~log:")) // a replacing job, receipt kept
        diag("two") // the pass itself wrote lines too: the file is never unchanged
        sendLogs(c, up, url, wire, "dev", { false }, { t0 + LOG_EVERY_MS - 1 })
        assertEquals(1, sent.size); assertEquals(1, heads) // too soon: not even a HEAD
        sendLogs(c, up, url, wire, "dev", { false }, { t0 + LOG_EVERY_MS })
        assertEquals(2, sent.size); assertTrue(String(sent.last()).contains("two"))
        sendLogs(c, up, "https://other.example", wire, "dev", { false }, { t0 + LOG_EVERY_MS + 1 }) // another server is a new receiver
        assertEquals(3, sent.size)
    }

    /** A receiver of an earlier version answers 400 to /log: it is asked once per interval, not on every 15-minute pass, and again after an update of it. */
    @Test fun aReceiverWithoutLogRoutesIsNotAskedOnEveryPass() {
        val url = "https://s.example"; val t0 = 1_000_000_000L
        diag("one")
        val up = MapStore(); var requests = 0
        val old = Wire { _ -> requests++; Reply(400, "bad request") }
        sendLogs(c, up, url, old, "dev", { false }, { t0 })
        val first = requests
        assertTrue(first > 0); assertTrue(up.m.entries.any { it.key.startsWith("~log:") && it.value.startsWith("err:HTTP 400") })
        repeat(5) { sendLogs(c, up, url, old, "dev", { false }, { t0 + it * 60_000L + 1 }) } // the next passes, minutes apart
        assertEquals(first, requests)
        sendLogs(c, up, url, old, "dev", { false }, { t0 + LOG_EVERY_MS }) // later it asks again, so an updated receiver is picked up
        assertTrue(requests > first)
    }

    @Test fun aStoppedLogUploadIsNotCountedAsTried() {
        val up = MapStore()
        diag("one")
        sendLogs(c, up, "https://s.example", Wire { Reply(200, "") }, "dev", { true }, { 5L })
        assertEquals(null, up["~logat"])
    }

    /** Google's 403 names the project by number: the log never carries it. */
    @Test fun aRefusalFromGoogleIsLoggedWithoutItsProjectNumber() {
        val server = java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())
        Thread {
            runCatching {
                server.accept().use { s ->
                    val r = s.getInputStream().bufferedReader(); var len = 0
                    while (true) { val l = r.readLine().orEmpty(); if (l.isEmpty()) break; if (l.startsWith("content-length", true)) len = l.substringAfter(':').trim().toInt() }
                    r.skip(len.toLong())
                    val body = """{"error":{"code":403,"message":"Generative Language API has not been used in project 123456789012 before","status":"PERMISSION_DENIED"}}""".toByteArray()
                    s.getOutputStream().apply { write("HTTP/1.1 403 X\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush() }
                }
            }
        }.apply { isDaemon = true; start() }
        val g = Gemini(listOf(key), Ledger(c.getSharedPreferences("l", Context.MODE_PRIVATE)), listOf("es"), listOf("gemini-4-hydrogen"), "http://127.0.0.1:${server.localPort}/v1beta", { 0L }, listOf(0L), 0L)
        g.transcribe(ByteArray(10), 5.0)
        server.close()
        val text = all()
        assertTrue("PERMISSION_DENIED" in text && "http=403" in text); assertFalse("123456789012" in text)
    }

    private fun sha(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
