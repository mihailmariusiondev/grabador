package app.grabador

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

/** The other person of an internet call: mixed in without touching what the microphone gave, once and not twice on the loudspeaker, and whatever the process does. */
class FarSideTest {
    private val token = "ab12cd34".repeat(8)
    private var sound = LinkedBlockingQueue<ByteArray>()
    private lateinit var side: FarSide
    @Volatile private var die = false

    private fun pcm(v: Int, ms: Int) = ByteArray(ms * 32).also { for (i in it.indices step 2) { it[i] = v.toByte(); it[i + 1] = (v shr 8).toByte() } }
    private fun ByteArray.samples() = (indices step 2).map { (this[it + 1].toInt() shl 8) or (this[it].toInt() and 0xff) }

    private fun far(): FarSide {
        val s = ServerSocket(0, 8, InetAddress.getByName(LOOPBACK))
        val sound = LinkedBlockingQueue<ByteArray>().also { sound = it } // of its own: the process of an earlier call may still be reading
        Thread { runCatching { CallServer(token, { object : Capture {
            @Volatile var stopped = false
            override fun read(b: ByteArray): Int { while (!stopped) { if (die) { die = false; return -6 }; sound.poll(2, TimeUnit.MILLISECONDS)?.let { it.copyInto(b); return it.size } }; return 0 }
            override fun stop() { stopped = true }
            override fun close() {}
        } }, { true }, {}).serve(s) } }.apply { isDaemon = true; start() }
        return FarSide(200) { opened.incrementAndGet(); CallLink.open(s.localPort, token, CallWire.FAR).first }.also { side = it }
    }
    private val opened = AtomicInteger()
    private fun until(what: () -> Boolean) { val end = System.nanoTime() + 30_000_000_000; while (!what()) { assertTrue("too slow", System.nanoTime() < end); Thread.sleep(5) } }
    /** Samples waiting to be mixed. */
    private fun waiting() = FarSide::class.java.getDeclaredField("size").apply { isAccessible = true }.getInt(side)
    /** The process gives [ms] of sound, and all of it has arrived. */
    private fun play(v: Int, ms: Int) { val all = waiting() + ms * 16; repeat(ms / 20) { sound.add(pcm(v, 20)) }; until { waiting() == all } }

    @Test fun withoutACallNothingIsAskedNorChanged() {
        val f = far()
        val mic = pcm(300, 128)
        Thread.sleep(100)
        f.mix(mic, mic.size, speaker = true)
        assertArrayEquals(pcm(300, 128), mic); assertEquals(0, opened.get())
        f.close()
    }

    @Test fun theOtherSideIsAddedAndComesWithoutHoles() {
        val f = far(); f.want(true); until { f.linked }
        play(1_000, 240)
        val all = (0 until 10).flatMap { play(1_000, if (it % 2 == 0) 100 else 160); pcm(300, 128).also { b -> f.mix(b, b.size, speaker = false) }.samples() } // it comes unevenly
        assertEquals(setOf(1_300), all.toSet()); assertTrue(f.heard)
        val loud = pcm(32_000, 20); f.mix(loud, loud.size, false); assertEquals(setOf(32_767), loud.samples().toSet()) // no wrap-around
        f.close()
    }

    /** On the loudspeaker the microphone hears them too: it goes down while they talk, their voice stays whole, and it is back a moment after. In a headset nothing goes down. */
    @Test fun onTheLoudspeakerTheirVoiceDoesNotComeTwice() {
        for (speaker in listOf(true, false)) {
            val f = far(); f.want(true); until { f.linked }
            play(4_000, 400)
            val talking = pcm(2_000, 128).also { f.mix(it, it.size, speaker) }.samples()
            assertEquals(if (speaker) 4_500 else 6_000, talking.last())
            assertTrue(talking.zipWithNext().all { (a, b) -> abs(a - b) <= 25 }) // no click
            repeat(6) { play(0, 140); pcm(2_000, 128).also { f.mix(it, it.size, speaker) } }
            play(0, 140); assertEquals(setOf(2_000), pcm(2_000, 128).also { f.mix(it, it.size, speaker) }.samples().toSet())
            f.close()
        }
    }

    /** For the text written while it is said: the two sides come apart, and what is recorded is the same as without asking for them. */
    @Test fun theSidesComeApartWithoutChangingWhatIsRecorded() {
        val mixed = listOf(false, true).map { apart ->
            val f = far(); f.want(true); until { f.linked }
            play(4_000, 400)
            val mine = pcm(0, 128); val other = pcm(0, 128)
            val b = pcm(2_000, 128).also { assertTrue(f.mix(it, it.size, true, mine.takeIf { apart }, other.takeIf { apart })) }
            if (apart) assertEquals(b.samples(), mine.samples().zip(other.samples()) { x, y -> x + y })
            if (apart) assertEquals(setOf(4_000), other.samples().toSet())
            f.close()
            b.samples()
        }
        assertEquals(mixed[0], mixed[1])
        val f = far(); val alone = pcm(300, 128)
        assertFalse(f.mix(alone, alone.size, true, pcm(0, 128), pcm(0, 128))); f.close() // no call: there is one stream
    }

    @Test fun anAppThatKeepsItsSoundAddsNothing() {
        val f = far(); f.want(true); until { f.linked }
        play(0, 600)
        assertEquals(setOf(300), pcm(300, 128).also { f.mix(it, it.size, true) }.samples().toSet())
        assertFalse(f.heard); f.close()
    }

    @Test fun aProcessThatDiesIsLookedForAgainAndTheCallOverLetsGo() {
        val f = far(); f.want(true); until { f.linked }
        die = true; until { !f.linked }
        assertArrayEquals(pcm(300, 128), pcm(300, 128).also { f.mix(it, it.size, true) })
        until { f.linked }; assertEquals(2, opened.get())
        f.want(false); sound.add(pcm(0, 20)); until { !f.linked }
        f.want(true); until { f.linked } // the next call of the same recording
        f.close()
    }

    @Test fun anAppHeldBackDoesNotLagForEver() {
        val f = far(); f.want(true); until { f.linked }
        play(1_000, 1_800) // all at once
        pcm(0, 128).also { f.mix(it, it.size, false) }
        var left = 0; while (true) { val b = pcm(0, 20).also { f.mix(it, it.size, false) }; if (b.samples().all { it == 0 }) break; left += 20 }
        assertTrue("$left ms behind", left <= 100); f.close()
    }

    /** What Android gives (48 kHz, stereo) as the recording needs it: speech whole, and what does not fit gone instead of folded back into it. */
    @Test fun downTo16kHz() {
        fun level(hz: Int): Double {
            val d = To16k(); val out = ByteArray(640); val all = mutableListOf<Int>()
            for (k in 0 until 50) {
                val block = ShortArray(1_920) { i -> (10_000 * sin(2 * PI * hz * (k * 960 + i / 2) / 48_000)).toInt().toShort() }
                assertEquals(640, d.put(block, block.size, out)); all += out.samples()
            }
            return sqrt(all.drop(320).map { it.toDouble() * it }.average()) / (10_000 / sqrt(2.0))
        }
        for (hz in listOf(200, 1_000, 3_400, 6_500)) assertEquals("$hz Hz", 1.0, level(hz), 0.05)
        for (hz in listOf(9_000, 12_000, 15_000)) assertTrue("$hz Hz: ${level(hz)}", level(hz) < 0.01)
    }
}
