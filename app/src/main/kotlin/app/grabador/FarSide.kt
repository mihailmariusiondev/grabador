package app.grabador

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The other person of an internet call (WhatsApp, Messenger…): the copy of the call's sound that the call audio process reads while it goes on playing in the ear, mixed into what the
 * microphone gives. The microphone stays exactly as it is without this, and leads: when the copy is not there, is refused, stops or is silent, there is nothing to add and the recording
 * goes on as it was. A thread of its own finds the process and reads it, so the microphone never waits. No Android here, the tests run it.
 */
internal class FarSide(private val retryMs: Long = 5_000, private val open: () -> CallLink?) {
    companion object {
        const val RATE = CallWire.RATE
        /** Sound kept waiting so that a late block leaves no hole, and the most kept: two clocks drift apart, and an app held back for a while gets all at once. */
        const val SPARE = RATE / 10
        const val MOST = RATE / 2
        /** The other voice is «talking» from about -35 dBFS, and for this long after: the room gives it back to the microphone a moment later. */
        const val TALKING = 600
        const val HOLD_MS = 300L
        /** What the microphone keeps while they talk through the speaker: -12 dB, so their voice coming back does not double the text and a word of one's own is still heard. */
        const val DUCKED = 0.25f
    }

    private val lock = Object()
    private var wanted = false
    private var closed = false
    private var thread: Thread? = null
    private val ring = ShortArray(RATE * 2)
    private var head = 0
    private var size = 0
    private var ready = false
    private var hold = 0L
    private var gain = 1f

    /** The copy is being read now. */
    @Volatile var linked = false
        private set
    /** It gave something louder than digital silence at least once: an app may keep its sound from being copied, and then it never does. */
    @Volatile var heard = false
        private set
    /** Milliseconds recorded with the copy at hand. */
    var ms = 0L
        private set

    fun all() = mapOf("wanted" to wanted, "linked" to linked, "heard" to heard, "ms" to ms)

    /** An internet call is on ([on]) or over. */
    fun want(on: Boolean) = synchronized(lock) {
        if (closed || wanted == on) return@synchronized
        wanted = on
        if (on && thread == null) thread = Thread(::run, "grabador-far").apply { isDaemon = true; start() }
        lock.notifyAll()
    }

    fun close() = synchronized(lock) { closed = true; wanted = false; lock.notifyAll() }

    private fun run() {
        val b = ByteArray(4096)
        while (true) {
            synchronized(lock) { while (!wanted && !closed) lock.wait(); if (closed) return }
            val link = open()
            if (link != null) {
                linked = true
                while (synchronized(lock) { wanted }) { val n = link.read(b); if (n <= 0) break; put(b, n) }
                linked = false
                synchronized(lock) { size = 0; ready = false }
                diag("internet call: the other side's sound ended: ${if (synchronized(lock) { wanted }) link.why else "call over"} heard=$heard") { all() }
                link.end(1_000)
            }
            synchronized(lock) { if (wanted) lock.wait(retryMs) }
        }
    }

    private fun put(b: ByteArray, n: Int) = synchronized(lock) {
        for (i in 0 until n - 1 step 2) {
            val v = ((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xff)).toShort()
            if (size == ring.size) { head = (head + 1) % ring.size; size-- }
            ring[(head + size++) % ring.size] = v
            if (abs(v.toInt()) > QUIET_PEAK) heard = true
        }
    }

    /**
     * Adds the other side to [n] bytes of the microphone. [speaker]: the call is on the loudspeaker, where the microphone hears the other person too.
     * True when there is a copy to add, and then [mine] and [other], when asked for, get the two sides apart ([LiveText]).
     */
    fun mix(pcm: ByteArray, n: Int, speaker: Boolean, mine: ByteArray? = null, other: ByteArray? = null): Boolean = synchronized(lock) {
        if (!linked) { hold = 0; gain = 1f; return@synchronized false }
        val want = n / 2
        ms += want * 1000L / RATE
        if (size > MOST + want) { val drop = size - want - SPARE; head = (head + drop) % ring.size; size -= drop }
        if (!ready && size >= want + SPARE) ready = true
        var loudest = 0
        if (ready) for (i in 0 until size) loudest = maxOf(loudest, abs(ring[(head + i) % ring.size].toInt())) // with what still waits: the microphone goes down a little before their voice comes
        hold = if (loudest > TALKING) HOLD_MS else maxOf(0, hold - want * 1000L / RATE)
        val target = if (speaker && hold > 0) DUCKED else 1f
        for (i in 0 until want) {
            gain += (target - gain).coerceIn(-0.01f, 0.01f) // 5 ms from one to the other: no click
            val far = if (ready && size > 0) { val v = ring[head]; head = (head + 1) % ring.size; size--; v.toInt() } else 0
            val own = (((pcm[2 * i + 1].toInt() shl 8) or (pcm[2 * i].toInt() and 0xff)) * gain).toInt()
            val v = own.plus(far).coerceIn(-32768, 32767)
            pcm[2 * i] = v.toByte(); pcm[2 * i + 1] = (v shr 8).toByte()
            if (mine != null) { mine[2 * i] = own.toByte(); mine[2 * i + 1] = (own shr 8).toByte() }
            if (other != null) { other[2 * i] = far.toByte(); other[2 * i + 1] = (far shr 8).toByte() }
        }
        if (size == 0) ready = false // ran dry: wait for some spare again instead of cutting every block short
        true
    }
}

/** 48 kHz stereo, as Android mixes, to the 16 kHz mono of a recording: the two channels averaged, what a 16 kHz file cannot hold (over 8 kHz) filtered out, one sample in three kept. */
internal class To16k {
    private companion object {
        const val TAPS = 96
        /** A sinc cut at 7.5 kHz under a Hamming window, adding up to one. */
        val FILTER = FloatArray(TAPS) { i ->
            val x = i - (TAPS - 1) / 2.0
            val cut = 7_500.0 / 48_000
            (sin(2 * PI * cut * x) / (PI * x) * (0.54 - 0.46 * cos(2 * PI * i / (TAPS - 1)))).toFloat()
        }.let { f -> val sum = f.sum(); FloatArray(TAPS) { f[it] / sum } }
    }

    private val past = FloatArray(TAPS)
    private var at = 0
    private var phase = 0

    /** [n] samples of [stereo] (two a frame) into [out] as 16-bit little-endian; the bytes written. */
    fun put(stereo: ShortArray, n: Int, out: ByteArray): Int {
        var w = 0
        for (f in 0 until n - 1 step 2) {
            past[at] = (stereo[f] + stereo[f + 1]) / 2f
            at = (at + 1) % TAPS
            if (++phase < 3) continue
            phase = 0
            var v = 0f
            for (i in 0 until TAPS) v += FILTER[i] * past[(at + i) % TAPS]
            val s = v.toInt().coerceIn(-32768, 32767)
            out[w++] = s.toByte(); out[w++] = (s shr 8).toByte()
        }
        return w
    }
}
