package app.grabador

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Thousands of random event sequences against [Brain], with a model of what GrabadorService does with each [Act]
 * (a start waits for Android's foreground answer, then the recorder is live, a stop closes the file, a close publishes it).
 * After every step: never two recordings at once, the brain says "recording" exactly when the model holds a recorder,
 * a stop only ever names the current recording, a call that ended never leaves its recording running. At the end of every
 * sequence everything is closed: each recording that reached the microphone is saved or visibly failed, exactly once.
 * A failure prints the seed and the event trace, so it replays with [replay].
 */
class PropertyTest {
    private enum class Phase { STARTING, LIVE, CLOSING }

    private class Sim(val seed: Long) {
        val rng = Random(seed)
        var n = 0
        val brain = Brain { "r${n++}" }
        val phase = mutableMapOf<String, Phase>() // recordings that hold the microphone or wait for it
        val cancelled = mutableSetOf<String>() // stop arrived before the microphone opened
        val reached = mutableSetOf<String>() // recorders that really opened
        val saved = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val everStarted = mutableListOf<String>()
        var call = 0
        val trace = StringBuilder()

        fun log(s: String) { trace.append(s).append(' ') }
        fun fail(why: String): Nothing = throw AssertionError("$why\nseed=$seed\ntrace=$trace")

        fun handle(a: Act) {
            when (a) {
                is Act.Start -> {
                    if (phase.isNotEmpty()) fail("second recording ${a.id} while ${phase.keys} still hold the microphone")
                    if (a.id in everStarted) fail("id ${a.id} started twice")
                    everStarted += a.id
                    phase[a.id] = Phase.STARTING
                    if (brain.id != a.id || brain.auto != a.auto) fail("Start disagrees with the brain's state")
                }
                is Act.Stop -> {
                    val p = phase[a.id] ?: fail("Stop for ${a.id}, which holds nothing")
                    if (brain.id != a.id) fail("Stop for ${a.id} but the brain's current is ${brain.id}")
                    when (p) {
                        Phase.STARTING -> cancelled += a.id
                        Phase.LIVE -> phase[a.id] = Phase.CLOSING
                        Phase.CLOSING -> fail("second Stop for ${a.id}")
                    }
                }
                Act.None -> {}
            }
        }

        fun check() {
            if (phase.size > 1) fail("two recordings at once: ${phase.keys}")
            if ((brain.id == null) != phase.isEmpty()) fail("brain.id=${brain.id} but the model holds ${phase.keys}") // "Grabando" without a recorder, or a recorder nobody shows
            brain.id?.let { if (it !in phase) fail("brain shows $it, model does not hold it") }
            if (call == 0 && brain.auto && brain.id != null && !brain.stopping) fail("the call ended and ${brain.id} was not told to stop")
            val p = phase[brain.id ?: return]
            if (brain.stopping && p == Phase.LIVE) fail("brain is stopping ${brain.id} but no Stop was emitted")
        }

        /** The service's side: Android answers the foreground request, the recorder dies, the writer finishes. */
        fun service(): Boolean {
            val id = phase.keys.firstOrNull() ?: return false
            when (phase[id]!!) {
                Phase.STARTING -> {
                    val ok = rng.nextInt(10) > 0
                    log("fgs:${if (ok) "ok" else "refused"}")
                    when {
                        id in cancelled -> { cancelled -= id; phase.remove(id); handle(brain.closed(id)) } // abandon()
                        ok -> { phase[id] = Phase.LIVE; reached += id }
                        else -> { phase.remove(id); failed += id; handle(brain.startFailed(id)) }
                    }
                }
                Phase.LIVE -> if (rng.nextInt(4) == 0) { log("died"); handle(brain.died(id)) } else return false
                Phase.CLOSING -> {
                    log("closed")
                    phase.remove(id)
                    (if (rng.nextInt(8) == 0) failed else saved) += id // a save that failed keeps the raw file: shown as an error until recovery saves it
                    handle(brain.closed(id))
                }
            }
            return true
        }

        fun event() {
            when (rng.nextInt(10)) {
                0, 1, 2 -> { val s = rng.nextInt(3); call = s; val auto = rng.nextInt(5) > 0; log("call$s${if (auto) "" else "!"}"); handle(brain.onCall(s, auto)) }
                3 -> { log("userStart"); handle(brain.userStart()) }
                4 -> { val id = pick(); log("userStop($id)"); handle(brain.userStop(id)) }
                5 -> { val s = rng.nextInt(3); log("number$s"); brain.onNumber(s, if (rng.nextBoolean()) "+34600000000" else null) }
                else -> service()
            }
            check()
        }

        private fun pick() = when (rng.nextInt(3)) { 0 -> brain.id ?: "none"; 1 -> "r${rng.nextInt(maxOf(n, 1))}"; else -> "stale" }

        /** Hang up, stop what is left, let every pending answer arrive. */
        fun drain() {
            call = 0; log("drain"); handle(brain.onCall(0, true)); check()
            repeat(30) {
                val id = brain.id ?: return@repeat
                when (phase[id]) {
                    Phase.LIVE -> { handle(brain.userStop(id)); check() }
                    else -> { service(); check() }
                }
            }
            if (brain.id != null || phase.isNotEmpty()) fail("did not settle: brain=${brain.id} model=${phase}")
            val done = saved + failed
            if (done.size != done.toSet().size) fail("an outcome twice: $done")
            if (done.toSet() != reached.toSet() + failed.toSet()) fail("reached=$reached saved=$saved failed=$failed")
            for (id in reached) if (id !in saved && id !in failed) fail("$id opened its microphone and ended neither saved nor failed")
        }
    }

    private fun run(seed: Long) = Sim(seed).apply { repeat(10 + Random(seed).nextInt(70)) { event() }; drain() }

    @Test fun thousandsOfRandomSequences() {
        var recordings = 0
        for (seed in 1L..8000L) recordings += run(seed).reached.size
        assertTrue("the generator should reach the interesting states, only $recordings recordings", recordings > 8000)
    }

    /** Replays one seed from a failure message: set -Dseed=N ... or call from a scratch test. */
    @Test fun replayOneSeedIsDeterministic() {
        assertEquals(run(42).trace.toString(), run(42).trace.toString())
    }

    @Test fun silenceAndPeakMarks() {
        assertNull(silence(10_000, 0, 5000)) // normal speech
        assertEquals(SILENT_ALL, silence(10_000, 0, 0)) // Android did not say so, the samples were all zero
        assertEquals(SILENT_ALL, silence(10_000, 0, QUIET_PEAK))
        assertNull(silence(10_000, 0, QUIET_PEAK + 1))
        assertNull(silence(2_000, 0, 0)) // too short to judge
        assertEquals(SILENT_PART, silence(10_000, 3_000, 4000))
    }
}
