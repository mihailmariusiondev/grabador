package app.grabador

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Collections
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The ADTS stream of a piece and the Workers AI client against a local fake of the API (never the network). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TranscribeTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private var server: ServerSocket? = null
    private val seen = Collections.synchronizedList(mutableListOf<String>()) // "<path> <auth>"
    private var retryAfter = "30" // header on every 429 of the fake

    @After fun stop() { server?.close() }

    /** A fake Workers AI over a plain socket (one request per connection): [answer] gets the Cloudflare account id, returns (status, body). */
    private fun fake(answer: (String) -> Pair<Int, String>): String {
        val s = ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())
        server = s
        Thread {
            while (!s.isClosed) {
                val sock = runCatching { s.accept() }.getOrNull() ?: break
                sock.use {
                    val inp = java.io.DataInputStream(it.getInputStream().buffered())
                    val head = generateSequence { inp.readLineCompat() }.takeWhile { l -> l.isNotEmpty() }.toList()
                    val path = head[0].split(' ')[1]
                    val auth = head.firstOrNull { h -> h.startsWith("Authorization:", true) }?.substringAfter(':')?.trim()
                    val len = head.first { h -> h.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt()
                    val body = ByteArray(len).also { b -> inp.readFully(b) }
                    seen += "$path $auth"
                    check(JSONObject(body.decodeToString()).getString("audio").isNotEmpty())
                    val who = path.split('/')[4]
                    val (code, text) = answer(who)
                    val bytes = text.toByteArray()
                    val wait = if (code == 429) "Retry-After: $retryAfter\r\n" else ""
                    it.getOutputStream().write("HTTP/1.1 $code X\r\n${wait}Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray() + bytes)
                }
            }
        }.apply { isDaemon = true }.start()
        return "http://127.0.0.1:${s.localPort}/client/v4"
    }

    private fun java.io.DataInputStream.readLineCompat(): String? {
        val sb = StringBuilder()
        while (true) {
            val b = read(); if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
    }

    private fun ok(text: String, neurons: Double = 10.0) = 200 to """{"success":true,"errors":[],"result":{"text":"$text","usage":{"neurons":$neurons}}}"""
    private fun cfError(http: Int, code: Int) = http to """{"success":false,"errors":[{"code":$code,"message":"x"}]}"""
    private fun ledger(today: String = "2026-12-01") = Ledger(c.getSharedPreferences("l${System.nanoTime()}", Context.MODE_PRIVATE)) { today }
    private val k1 = CfKey("acc1", "tok1")
    private val k2 = CfKey("acc2", "tok2")
    private fun chunk() = Chunk(adtsHeader(93, 44100, 1) + ByteArray(93) { it.toByte() }, 60.0)

    // --- a piece is one ADTS stream: every frame, as recorded ---

    @Test fun aPieceIsOneAdtsStreamWithEveryFrameInOrder() {
        val rate = 44100
        val frameUs = 1024L * 1_000_000 / rate
        val frames = (0 until 400).map { i -> Frame(ByteArray(180) { (i % 251).toByte() }, i * frameUs) }
        val c = adtsChunk(frames, rate, 1)
        assertEquals(400 * 187, c.bytes.size)
        assertEquals(400 * frameUs / 1e6, c.seconds, 1e-6)
        val f = File.createTempFile("chunk", ".aac")
        f.writeBytes(c.bytes); assertEquals(c.bytes.size.toLong(), adtsEnd(f)) // whole ADTS frames only
        val (r, ch, back) = adtsFrames(f)
        assertEquals(rate, r); assertEquals(1, ch)
        assertTrue(back.toList().zip(frames).all { (a, b) -> a.data.contentEquals(b.data) }) // the payloads untouched, in order
    }

    @Test fun adtsHeaderMatchesWhatRecorderWrote() {
        // 0.6.0's Recorder header for a 200-byte frame, AAC-LC 44.1 kHz mono: FF F1 50 40 19 FF FC
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, 0x40, 0x19, 0xFF.toByte(), 0xFC.toByte()), adtsHeader(200, 44100, 1))
    }

    // --- the client ---

    @Test fun onlyTheWorkersAiEndpointSeesTheKey() {
        val api = fake { ok("hola") }
        assertEquals("hola", Whisper(listOf(k1), ledger(), 10_000.0, api).transcribe(chunk()))
        assertEquals(listOf("/client/v4/accounts/acc1/ai/run/@cf/openai/whisper-large-v3-turbo Bearer tok1"), seen.toList())
    }

    @Test fun quotaRotatesToTheNextKeyThenWaits() {
        val l = ledger()
        val api = fake { acc -> if (acc == "acc1") cfError(429, 3036) else ok("sigue") }
        assertEquals("sigue", Whisper(listOf(k1, k2), l, 10_000.0, api).transcribe(chunk()))
        assertTrue(l.blocked("acc1"))
        assertEquals(10.0, l.used("acc2"), 0.01) // corrected to the answer's usage
        val all = fake { cfError(429, 3036) }
        expect(TxFail.QUOTA) { Whisper(listOf(k1, k2), ledger(), 10_000.0, all).transcribe(chunk()) }
        val tomorrow = Ledger(c.getSharedPreferences("same", Context.MODE_PRIVATE)) { "2026-12-01" }.also { it.block("acc1") }
        assertFalse(Ledger(c.getSharedPreferences("same", Context.MODE_PRIVATE)) { "2026-12-02" }.blocked("acc1")) // next UTC day
        assertTrue(tomorrow.blocked("acc1"))
    }

    @Test fun anAnswerWithoutTextIsAFailureNotASilentBlock() {
        val api = fake { 200 to """{"success":true,"errors":[],"result":{"usage":{"neurons":10}}}""" }
        expect(TxFail.ERROR) { Whisper(listOf(k1), ledger(), 10_000.0, api).transcribe(chunk()) }
        val empty = fake { ok("") } // real silence: a text field that is empty
        val w = Whisper(listOf(k1), ledger(), 10_000.0, empty)
        assertEquals("", w.transcribe(chunk()))
        assertTrue(w.used.isEmpty()) // Whisper wrote nothing: the text is not flagged as Whisper's
    }

    @Test fun localBudgetIsAKillSwitch() {
        val l = ledger().also { it.add("acc1", 9_990.0) }
        val api = fake { ok("x") }
        expect(TxFail.QUOTA) { Whisper(listOf(k1), l, 10_000.0, api).transcribe(chunk()) } // 60 s = 46.6 neurons > 10 left
        assertTrue(seen.isEmpty()) // refused before any upload
    }

    @Test fun refusedKeyIsSkippedForTheDayNotForGood() {
        val l = ledger()
        val api = fake { acc -> if (acc == "acc1") cfError(401, 10000) else ok("bien") }
        assertEquals("bien", Whisper(listOf(k1, k2), l, 10_000.0, api).transcribe(chunk()))
        assertTrue(l.bad(k1))
        expect(TxFail.QUOTA) { Whisper(listOf(k1), l, 10_000.0, api).transcribe(chunk()) } // retried after 00:00 UTC
        expect(TxFail.KEY) { Whisper(emptyList(), l, 10_000.0, api).transcribe(chunk()) }
    }

    @Test fun aRefusalExpiresAtTheNextUtcDayAndOldPermanentFlagsAreIgnored() {
        val sp = c.getSharedPreferences("l${System.nanoTime()}", Context.MODE_PRIVATE)
        sp.edit().putBoolean("bad:${k2.token.hashCode()}:${k2.account}", true).apply() // what the old version stored: dead forever
        val today = Ledger(sp) { "2026-12-01" }
        assertFalse(today.bad(k2))
        today.markBad(k1)
        assertTrue(today.bad(k1))
        assertFalse(Ledger(sp) { "2026-12-02" }.bad(k1)) // the next UTC day: tried again
    }

    @Test fun noNetworkAndServerErrorsStayPending() {
        val api = fake { ok("x") }.also { server!!.close() } // nothing listens: connection refused
        val l = ledger()
        expect(TxFail.OFFLINE) { Whisper(listOf(k1), l, 10_000.0, api).transcribe(chunk()) }
        assertEquals(0.0, l.used("acc1"), 0.01) // the reservation is given back
        expect(TxFail.ERROR) { Whisper(listOf(k1), ledger(), 10_000.0, fake { 500 to "oops" }).transcribe(chunk()) }
        expect(TxFail.ERROR) { Whisper(listOf(k1), ledger(), 10_000.0, fake { cfError(429, 3040) }).transcribe(chunk()) } // busy, not quota
    }

    @Test fun firstFailureStopsTheUploads() {
        val api = fake { 500 to "" }
        val pieces = (0 until 50).asSequence().map { Frame(ByteArray(93), it * PIECE_US) } // 50 pieces: one frame each, 10 min apart
        expect(TxFail.ERROR) { Whisper(listOf(k1), ledger(), 10_000.0, api).transcribeRecording(pieces, 44100, 1, 2) } // no Gemini key: every piece goes to Workers AI
        assertTrue("${seen.size} requests", seen.size <= PARALLEL + 1) // only what was in flight, not all 50
    }

    /** Fault injection: whatever the transcription or the backup answers, the audio bytes stay as they were and nothing is deleted. */
    @Test fun noAudioLostUnderFaults() {
        val dir = Files.createTempDirectory("rec").toFile()
        val audio = File(dir, "2026-12-01_10-00-00_manual_0a1b2c3d4e5f.aac")
        audio.writeBytes((0 until 3000).flatMap { i -> (adtsHeader(150, 44100, 1) + ByteArray(150) { i.toByte() }).toList() }.toByteArray())
        val before = sha(audio)
        val faults = listOf<(String) -> Pair<Int, String>>(
            { cfError(429, 3036) }, { cfError(401, 10000) }, { 500 to "" }, { 200 to "{not json" }, { 413 to "" }, { cfError(429, 3040) },
        )
        for (f in faults) {
            runCatching {
                val (rate, ch, frames) = adtsFrames(audio)
                Whisper(listOf(k1), ledger(), 10_000.0, fake(f)).transcribeRecording(frames, rate, ch, 2)
            }
            server?.close()
        }
        val (rate, ch, frames) = adtsFrames(audio)
        runCatching { Whisper(listOf(k1), ledger(), 10_000.0, "http://127.0.0.1:9/x").transcribeRecording(frames, rate, ch, 2) } // offline
        assertEquals(before, sha(audio))
        assertEquals(listOf(audio.name), dir.list()!!.toList())
    }

    /** The only deletes in the app touch unpublished MediaStore rows or raw files already saved, plus Library.delete(), which only the detail screen's confirmed Borrar calls. */
    @Test fun noCodePathDeletesAPublishedRecording() {
        val src = File("src/main/kotlin/app/grabador")
        val deletes = src.walk().filter { it.extension == "kt" }.flatMap { f -> f.readLines().filter { "contentResolver.delete" in it || "cr.delete" in it }.map { "${f.name}: ${it.trim()}" } }.toList()
        assertEquals(deletes.joinToString("\n"), 4, deletes.size)
        assertTrue(deletes.all { it.startsWith("Library.kt") }) // save(): stale pending row, failed pending row; recoverOrphans(): pending rows; delete(): the user's choice
        assertEquals(1, src.walk().filter { it.extension == "kt" }.sumOf { f -> f.readLines().count { "Library.delete(" in it } })
        assertFalse(src.resolve("Sync.kt").readText().contains("delete(")) // no retention any more
    }

    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    private fun expect(kind: String, block: () -> Unit) {
        try { block(); fail("expected $kind") } catch (e: TxFail) { assertEquals(e.message, kind, e.kind) }
    }
}

private fun adtsFrames(f: File): Triple<Int, Int, Sequence<Frame>> {
    val b = f.readBytes()
    val rates = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    val rate = rates[(b[2].toInt() shr 2) and 0xF]
    val ch = ((b[2].toInt() and 1) shl 2) or ((b[3].toInt() and 0xFF) shr 6)
    val frames = sequence {
        var pos = 0; var i = 0L
        while (pos + 7 <= b.size) {
            val len = ((b[pos + 3].toInt() and 3) shl 11) or ((b[pos + 4].toInt() and 0xFF) shl 3) or ((b[pos + 5].toInt() and 0xE0) shr 5)
            val head = if (b[pos + 1].toInt() and 1 == 1) 7 else 9
            yield(Frame(b.copyOfRange(pos + head, pos + len), i * 1024 * 1_000_000 / rate))
            pos += len; i++
        }
    }
    return Triple(rate, ch, frames)
}
