package app.grabador

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The ADTS stream of a piece, and that no fault touches the audio. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TranscribeTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private fun ledger() = Ledger(c.getSharedPreferences("l${System.nanoTime()}", Context.MODE_PRIVATE))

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

    @Test fun withoutAGeminiKeyARecordingIsNotSentAnywhere() {
        val pieces = (0 until 50).asSequence().map { Frame(ByteArray(93), it * PIECE_US) }
        expect(TxFail.KEY) { Transcriber(null).transcribeRecording(pieces, 44100, 1, 2) } // no Whisper to turn to
    }

    /** Fault injection: whatever the transcription or the backup answers, the audio bytes stay as they were and nothing is deleted. */
    @Test fun noAudioLostUnderFaults() {
        val dir = Files.createTempDirectory("rec").toFile()
        val audio = File(dir, "2026-12-01_10-00-00_manual_0a1b2c3d4e5f.aac")
        audio.writeBytes((0 until 3000).flatMap { i -> (adtsHeader(150, 44100, 1) + ByteArray(150) { i.toByte() }).toList() }.toByteArray())
        val before = sha(audio)
        val (rate, ch, frames) = adtsFrames(audio)
        runCatching { Transcriber(Gemini(listOf("AIza" + "a".repeat(35)), ledger(), listOf("es"), api = "http://127.0.0.1:9/x", waitsMs = emptyList(), coolWaitMs = 0L)).transcribeRecording(frames, rate, ch, 2) } // nothing listens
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
