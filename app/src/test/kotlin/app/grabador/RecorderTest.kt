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
    private val mic = Recorder.newMic
    /** The phone refuses the microphone while [no], as when another capture holds the audio driver. */
    private fun refuse(no: () -> Boolean) { Recorder.newMic = { hz, n -> if (no()) throw UnsupportedOperationException("Cannot create AudioRecord") else mic(hz, n) } }
    private val micOpen = AtomicInteger()

    @Before fun mic() {
        ShadowMediaCodec.addEncoder("audio/mp4a-latm", ShadowMediaCodec.CodecConfig(16384, 16384) { i, o -> o.put(i) })
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        ShadowAudioRecord.setSourceProvider { object : ShadowAudioRecord.AudioRecordSource {
            override fun readInByteArray(b: ByteArray, off: Int, size: Int, blocking: Boolean): Int { micOpen.incrementAndGet(); Thread.sleep(1); b.fill(1, off, off + size); return size }
        } }
    }
    @After fun clear() { ShadowAudioRecord.clearSource(); ShadowMediaCodec.clearCodecs(); Recorder.newMic = mic }

    private inner class Process(private val blocks: Int, private val sample: Int, private val refuse: Boolean = false, private val there: () -> Boolean = { true }) : CallAudio {
        val opened = AtomicInteger()
        /** The driver is this capture's: a phone needs a moment to take it back. */
        @Volatile var held = false
        @Volatile var last = 0
        private val port: Int
        init {
            val s = ServerSocket(0, 16, InetAddress.getByName(LOOPBACK)); port = s.localPort
            Thread { runCatching { CallServer(token, { what -> last = what; if (refuse) error("refused") else object : Capture {
                var n = 0; @Volatile var stopped = false
                init { held = true }
                override fun read(b: ByteArray): Int { if (stopped) return 0; if (n++ >= blocks) return -6; Thread.sleep(1); for (i in b.indices step 2) { b[i] = sample.toByte(); b[i + 1] = (sample shr 8).toByte() }; return b.size }
                override fun stop() { stopped = true }
                override fun close() { Thread.sleep(300); held = false }
            } }, { true }, {}).serve(s) } }.apply { isDaemon = true; start() }
        }
        override fun alive() = there() && CallLink.say(port, token, CallWire.PING) != null
        override fun far(): CallLink? = if (!there()) null else CallLink.open(port, token, CallWire.FAR).also { if (it.first != null) opened.incrementAndGet() }.first
        override fun open(): CallLink? = if (!there()) null else CallLink.open(port, token).also { if (it.first != null) opened.incrementAndGet() }.first
    }

    /** Records until [enough], stops, and gives the file's samples without the ADTS headers, as runs of (value, count). */
    private fun record(both: CallAudio?, inCall: Boolean = true, net: Boolean = false, enough: (Recorder) -> Boolean): Pair<Recorder, List<Pair<Int, Int>>> {
        val f = File(Library.pendingDir(c), newId() + ".aac")
        val r = Recorder(c, f, c.getSystemService(AudioManager::class.java), null, inCall, both)
        r.netCall = net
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
        assertEquals(Route.ANSWERED_MS * 16, runs[0].second.toLong()); assertEquals(Route.TRY_MS * 16, runs[2].second.toLong())
        assertEquals(2, p.opened.get()); assertEquals(SOURCE_MIC, r.route.source)
    }

    /** The microphone is not opened until the phone has the call's capture back, and a refusal is not the end of the recording. */
    @Test fun theMicrophoneWaitsForTheDriverAndIsTriedAgain() {
        val p = Process(Int.MAX_VALUE, 0)
        var early = 0
        refuse { p.held.also { if (it) early++ } }
        val (r, runs) = record(p) { it.route.micMs > 500 }
        assertEquals(listOf(0, 257), runs.map { it.first }); assertFalse(r.broken); assertEquals(0, early)

        var refusals = 0
        refuse { refusals++ < 4 }
        val (b, again) = record(Process(50, 10_000)) { it.route.micMs > 500 }
        assertEquals(listOf(10_000, 257), again.map { it.first }); assertFalse(b.broken)
    }

    /** Started two minutes into the call (home, the Wi-Fi came back): the rest of the call has both sides. */
    @Test fun aProcessThatComesLateIsUsed() {
        var there = false
        val p = Process(Int.MAX_VALUE, 10_000, there = { there })
        val (r, runs) = record(p) { if (it.route.micMs > 120_000) there = true; it.route.callMs > 500 }
        assertEquals(listOf(257, 10_000), runs.map { it.first }); assertEquals(1, p.opened.get())
        assertTrue(r.route.micMs <= 120_000 + 2 * Route.RETRY_MS)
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

    private val mixed = 257 + 10_000

    /** The microphone is opened once and never let go; the other person comes on top of it. */
    @Test fun anInternetCallIsTheMicrophoneAndTheOtherPerson() {
        var opened = 0
        refuse { opened++; false }
        val p = Process(Int.MAX_VALUE, 10_000)
        val (r, runs) = record(p, inCall = false, net = true) { it.twoSided && it.peakMax == mixed && it.route.micMs > 3_000 } // mixed, not only heard: this microphone runs far faster than the copy, which first saves up its spare
        assertEquals('F'.code, p.last); assertEquals(1, opened)
        assertTrue(runs.toString(), runs.map { it.first }.toSet().all { it == 257 || it == mixed } && runs.any { it.first == mixed })
        assertEquals(SOURCE_NET, r.source); assertTrue(r.otherHeard); assertFalse(r.broken || r.cut)
    }

    /** Whatever happens to the copy, not a sample of the microphone is lost: refused, dead in the middle, or an app that keeps its sound to itself. */
    @Test fun aFailingCopyCostsTheMicrophoneNothing() {
        for (p in listOf(Process(1, 1, refuse = true), Process(50, 10_000), Process(Int.MAX_VALUE, 0), Process(1, 1, there = { false }))) {
            var opened = 0
            refuse { opened++; false }
            val (r, runs) = record(p, inCall = false, net = true) { it.route.micMs > 4_000 }
            assertEquals(1, opened); assertFalse(r.broken || r.cut)
            assertTrue(runs.toString(), runs.map { it.first }.toSet().all { it == 257 || it == mixed })
            assertEquals(r.route.micMs, runs.sumOf { it.second } * 1000L / CallWire.RATE)
            if (r.otherHeard) assertTrue(p.opened.get() >= 1) else { assertEquals(SOURCE_MIC, r.source); assertFalse(r.twoSided) }
        }
    }

    /** It is tried every 2 s for as long as the call lasts: the log says it until it counts as gone, not at every try. */
    @Test fun aMicrophoneRefusedForLongIsNotLoggedAtEveryTry() {
        fun said() = org.robolectric.shadows.ShadowLog.getLogs().count { "Hz refused" in it.msg }
        var no = false
        refuse { no }
        var at = 0L; var then = -1
        record(Process(50, 10_000)) { r ->
            no = true
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(50))
            if (r.interrupted && then < 0) { Thread.sleep(100); then = said(); at = System.nanoTime() }
            (then >= 0 && System.nanoTime() - at > 4_500_000_000).also { if (it) { no = false; println("COST refused-microphone lines: $then when it counted as gone, ${said()} 4.5 s later") } }
        }.also { assertTrue(it.first.cut) }
        assertTrue("$then", then in 1..8)
        assertEquals(then, said())
    }

    /** A phone that keeps refusing the microphone: said while it lasts and kept with the recording. */
    @Test fun aRefusedMicrophoneShowsAsInterrupted() {
        var no = false
        refuse { no }
        val p = Process(50, 10_000)
        var seen = false
        val (r, runs) = record(p) { r ->
            if (!seen) no = true
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(50))
            if (r.interrupted) { seen = true; no = false }
            seen && !r.interrupted && r.route.micMs > 300
        }
        assertEquals(listOf(10_000, 257), runs.map { it.first }); assertTrue(r.cut); assertFalse(r.interrupted)
    }

    /** The live bar says both sides once they have been heard, not when the call's audio opens. */
    @Test fun aCallSourceStillSilentIsNotBothSides() {
        val p = Process(Int.MAX_VALUE, 0)
        var seen = false
        val (r, _) = record(p) { if (it.onCall && it.route.callMs in 200..1_500) { seen = true; assertFalse(it.twoSided) }; it.route.callMs > 1_500 }
        assertTrue(seen); assertFalse(r.otherHeard)
        record(Process(Int.MAX_VALUE, 10_000)) { it.twoSided }
    }

    /** At the emergency rate the copy could not be mixed: it is not asked for, and the recording is not said to have it. */
    @Test fun atTheOtherRateTheCopyIsNotUsed() {
        Recorder.newMic = { hz, n -> if (hz == CallWire.RATE) throw UnsupportedOperationException("16 kHz") else mic(hz, n) }
        val p = Process(Int.MAX_VALUE, 10_000)
        val (r, runs) = record(p, inCall = false, net = true) { it.route.micMs > 2_000 }
        assertEquals(listOf(257), runs.map { it.first }); assertEquals(0, p.opened.get()); assertFalse(r.otherHeard); assertEquals(SOURCE_MIC, r.source)
    }

    /** A process that hangs when the phone rings: the microphone is on within the short check, not after the long one. */
    @Test fun aHungProcessDelaysTheStartHalfASecond() {
        ServerSocket(0, 16, InetAddress.getByName(LOOPBACK)).use { s ->
            c.getSharedPreferences("both", 0).edit().putBoolean("on", true).putString("token", token).putInt("port", s.localPort).commit()
            val t = System.nanoTime()
            val r = Recorder(c, File(Library.pendingDir(c), newId() + ".aac"), c.getSystemService(AudioManager::class.java), null, true, Both)
            val took = (System.nanoTime() - t) / 1_000_000
            r.stop(); r.join(); assertTrue("$took ms", took < 1_000)
            c.getSharedPreferences("both", 0).edit().clear().commit()
        }
    }
}
