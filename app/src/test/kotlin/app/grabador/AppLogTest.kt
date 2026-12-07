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
        val names = dir.list()!!.sorted()
        assertEquals(listOf("grabador.1.log", "grabador.2.log", "grabador.3.log", "grabador.log"), names)
        assertTrue(AppLog.files(c).sumOf { it.length() } < 4_300_000)
        assertEquals(listOf("grabador.3.log", "grabador.2.log", "grabador.1.log", "grabador.log"), AppLog.files(c).map { it.name }) // oldest first
        diag("last line")
        assertTrue(AppLog.combined(c).readText().trim().endsWith("last line")) // what the share sheet gets ends with the newest
    }

    @Test fun theLogFilesGoToTheServerAsReplacingJobsAndTheCurrentOneIsNotSentMoreThanEveryHalfHour() {
        val url = "https://s.example"; val t0 = 1_000_000_000L
        diag("one")
        val up = MapStore(); val sent = mutableListOf<ByteArray>()
        val wire = Wire { r -> if (r.method == "HEAD") Reply(if (sent.isEmpty()) 404 else 409, "") else { sent += r.open!!().use { it.readNBytes(r.len.toInt()) }; Reply(200, sha(sent.last())) } }
        val first = logJobs(c, up, url, t0)
        assertEquals(listOf("log/grabador.log"), first.map { it.path })
        assertTrue(first.all { it.replace && it.mutable })
        assertEquals("ok", runPass(first, up, url, wire, "dev", now = { t0 })!!.last)
        assertEquals(1, sent.size)
        diag("two") // the pass itself wrote lines too: the file is never unchanged
        assertTrue(logJobs(c, up, url, t0 + LOG_EVERY_MS - 1).isEmpty()) // too soon
        val later = logJobs(c, up, url, t0 + LOG_EVERY_MS)
        assertEquals("ok", runPass(later, up, url, wire, "dev", now = { t0 + LOG_EVERY_MS })!!.last)
        assertEquals(2, sent.size); assertTrue(String(sent.last()).contains("two"))
        assertEquals("ok", runPass(later, up, url, Wire { r -> if (r.method == "PUT") error("same bytes are not sent again") else Reply(200, sha(sent.last())) }, "dev")!!.last)
        up["~log:grabador.log"] = "err:HTTP 500" // a failed upload is retried at the next pass, not after half an hour
        assertEquals(1, logJobs(c, up, url, t0 + 1).size)
    }

    private fun sha(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
