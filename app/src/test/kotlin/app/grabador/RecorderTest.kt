package app.grabador

import android.app.Application
import android.content.Context
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowMediaCodec

/**
 * One recording across its sources, on Robolectric's microphone and encoder (the encoder hands the samples through, so the file tells who gave them): the call's audio from a real
 * [CallServer] on loopback, value 10 000 in every sample, and the microphone, value 257.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h3200dp-port-xxhdpi")
class RecorderTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val token = "ab12cd34".repeat(8)
    private val micOpen = AtomicInteger()

    @Before fun mic() {
        ShadowMediaCodec.addEncoder("audio/mp4a-latm", ShadowMediaCodec.CodecConfig(16384, 16384) { i, o -> o.put(i) })
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        ShadowAudioRecord.setSourceProvider { object : ShadowAudioRecord.AudioRecordSource {
            override fun readInByteArray(b: ByteArray, off: Int, size: Int, blocking: Boolean): Int { micOpen.incrementAndGet(); Thread.sleep(1); b.fill(1, off, off + size); return size }
        } }
    }
    @After fun clear() { ShadowAudioRecord.clearSource(); ShadowMediaCodec.clearCodecs() }

    private inner class Process(private val blocks: Int, private val sample: Int, private val refuse: Boolean = false) : CallAudio {
        val opened = AtomicInteger()
        private val port: Int
        init {
            val s = ServerSocket(0, 16, InetAddress.getByName(LOOPBACK)); port = s.localPort
            Thread { runCatching { CallServer(token, { if (refuse) error("refused") else object : Capture {
                var n = 0; @Volatile var stopped = false
                override fun read(b: ByteArray): Int { if (stopped) return 0; if (n++ >= blocks) return -6; Thread.sleep(1); for (i in b.indices step 2) { b[i] = sample.toByte(); b[i + 1] = (sample shr 8).toByte() }; return b.size }
                override fun stop() { stopped = true }
            } }, {}).serve(s) } }.apply { isDaemon = true; start() }
        }
        override fun alive() = CallLink.say(port, token, CallWire.PING) != null
        override fun open(): CallLink? = CallLink.open(port, token).also { if (it.first != null) opened.incrementAndGet() }.first
    }

    /** Records until [enough], stops, and gives the file's samples without the ADTS headers, as runs of (value, count). */
    private fun record(both: CallAudio?, inCall: Boolean = true, enough: (Recorder) -> Boolean): Pair<Recorder, List<Pair<Int, Int>>> {
        val f = File(Library.pendingDir(c), newId() + ".aac")
        val r = Recorder(c, f, c.getSystemService(AudioManager::class.java), null, inCall, both)
        val end = System.nanoTime() + 20_000_000_000
        while (!enough(r)) { assertTrue("too slow: ${r.route.callMs} ${r.route.micMs}", System.nanoTime() < end); assertTrue(r.alive); Thread.sleep(5) }
        r.stop(); r.join()
        assertEquals(f.length(), adtsEnd(f)) // whole frames only
        val runs = mutableListOf<Pair<Int, Int>>()
        f.readBytes().let { b ->
            var p = 0
            while (p < b.size) {
                val len = ((b[p + 3].toInt() and 3) shl 11) or ((b[p + 4].toInt() and 0xff) shl 3) or ((b[p + 5].toInt() and 0xe0) shr 5)
                for (i in p + 7 until p + len - 1 step 2) { val v = (b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xff); if (runs.lastOrNull()?.first == v) runs[runs.size - 1] = v to runs.last().second + 1 else runs += v to 1 }
                p += len
            }
        }
        f.delete()
        return r to runs
    }

    @Test fun aCallIsRecordedFromTheCallAlone() {
        val (r, runs) = record(Process(Int.MAX_VALUE, 10_000)) { it.route.callMs > 2_000 }
        assertEquals(listOf(10_000), runs.map { it.first })
        assertEquals(0, micOpen.get()) // the microphone was never opened
        assertEquals(SOURCE_CALL, r.route.source); assertFalse(r.broken)
    }

    @Test fun theProcessDyingGoesOnWithTheMicrophoneInTheSameFile() {
        val p = Process(50, 10_000)
        val (r, runs) = record(p) { it.route.micMs > 1_000 }
        assertEquals(10_000 to 50 * CallWire.BLOCK / 2, runs[0]) // all it gave
        assertEquals(257, runs[1].first); assertEquals(2, runs.size)
        assertEquals("$SOURCE_CALL+$SOURCE_MIC", r.route.source); assertFalse(r.broken); assertFalse(r.twoSided)
    }

    @Test fun digitalSilenceGoesToTheMicrophoneAndIsTriedAgain() {
        val p = Process(Int.MAX_VALUE, 0)
        val (r, runs) = record(p) { it.route.micMs > Route.RETRY_MS + 1_000 }
        assertEquals(listOf(0, 257, 0, 257), runs.map { it.first })
        assertEquals(Route.FIRST_MS * 16, runs[0].second.toLong()); assertEquals(Route.TRY_MS * 16, runs[2].second.toLong())
        assertEquals(2, p.opened.get()); assertEquals(SOURCE_MIC, r.route.source)
    }

    @Test fun refusedOrAbsentItIsTheMicrophoneFromTheStart() {
        for (p in listOf(Process(1, 1, refuse = true), null)) {
            val (r, runs) = record(p) { it.route.micMs > Route.RETRY_MS + 1_000 }
            assertEquals(listOf(257), runs.map { it.first }); assertEquals(SOURCE_MIC, r.route.source); assertFalse(r.broken)
        }
    }

    @Test fun outsideACallTheProcessIsNotAsked() {
        val p = Process(Int.MAX_VALUE, 10_000)
        val (_, runs) = record(p, inCall = false) { it.route.micMs > Route.RETRY_MS + 1_000 }
        assertEquals(listOf(257), runs.map { it.first }); assertEquals(0, p.opened.get())
        var began = false; var ended = false
        val (_, call) = record(p, inCall = false) { r -> // a recording by hand, a call in the middle
            if (!began && r.route.micMs > 500) { began = true; r.inCall = true }
            if (began && !ended && r.route.callMs > 1_000) { ended = true; r.inCall = false }
            ended && !r.twoSided && r.route.micMs > 2_000
        }
        assertEquals(listOf(257, 10_000, 257), call.map { it.first })
    }
}
