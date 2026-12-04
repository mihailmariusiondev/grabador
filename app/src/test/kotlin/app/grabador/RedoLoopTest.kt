package app.grabador

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The re-transcription loop of Tx over recordings that have a text (MediaStore replaced by a list, Gemini by a lambda). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RedoLoopTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val gem = TxInfo(listOf("gemini:gemini-3.5-flash-lite"), null, 0)
    private var day = "2026-12-02"
    private val ledger = Ledger(c.getSharedPreferences("l${System.nanoTime()}", Context.MODE_PRIVATE), pacific = { day }) { "2026-12-02" }
    private val states = TxStates(c)
    private val asked = mutableListOf<String>()

    private fun rec(n: Int, minutes: Int = 1): Library.Rec {
        val name = "2026-12-02_1$n-00-00_manual_${n}a1b2c3d4e5f"
        Tx.file(c, name).writeText("old $n")
        return Library.Rec(Uri.parse("content://x/$n"), name, n.toLong(), minutes * 60_000L)
    }
    private fun pass(recs: List<Library.Rec>, cap: Int = RETX_DAILY, work: (Library.Rec) -> String): TxFail? =
        Tx.redoAll(c, recs, states, ledger, { false }, { asked.size }, cap, false) { r -> asked += r.key; work(r) to gem }
    private val badAnswer = { throw TxFail(TxFail.BUSY, "Gemini: line repeated", bad = true) }

    @Test fun aFullDayDoesNotHideARecordingTheOwnerQueuedByHand() {
        val a = rec(3); val b = rec(2); val d = rec(1)
        states[d.key] = "redo"; TxInfos(c)[d.key] = gem // «Volver a transcribir» on an old Gemini text
        ledger.addRetx(4)
        assertNull(pass(listOf(a, b, d), cap = 5) { "new" }) // a and b need 1 piece each: 4 + 1 fits, then 5 + 1 does not
        assertEquals(listOf(a.key, d.key), asked) // b is over the day's share; the by-hand one still ran
        assertEquals("new", Tx.text(c, d.name)); assertNull(states[d.key])
    }

    @Test fun aRecordingWhoseAnswersAlwaysFailTheChecksIsSkippedForTheDayAndDoesNotBlockTheRest() {
        val a = rec(3); val b = rec(2)
        assertNull(pass(listOf(a, b)) { r -> if (r.key == a.key) badAnswer() else "fixed" })
        assertEquals(listOf(a.key, b.key), asked) // a failed, b (older) still got its turn
        assertEquals("fixed", Tx.text(c, b.name)); assertEquals("old 3", Tx.text(c, a.name)) // the failing one keeps its text
        asked.clear()
        assertNull(pass(listOf(a, b)) { "again" })
        assertTrue(asked.isEmpty()) // a is not asked again today (b has a Gemini text now)
        day = "2026-12-03"
        pass(listOf(a)) { "tomorrow" }
        assertEquals(listOf(a.key), asked) // a new Pacific day, another try
    }

    @Test fun byHandRequestOnAFailingRecordingRunsOnceAndIsNotQueuedAgain() {
        val a = rec(3)
        pass(listOf(a)) { badAnswer() }
        states[a.key] = "redo"; asked.clear()
        assertNull(pass(listOf(a)) { badAnswer() })
        assertEquals(listOf(a.key), asked)
        assertNull(states[a.key]) // not retried on every pass
    }

    @Test fun anUnreachableGeminiStillEndsThePassWithoutMarkingTheRecording() {
        val a = rec(3); val b = rec(2)
        val e = pass(listOf(a, b)) { throw TxFail(TxFail.BUSY, "Gemini: HTTP 503") }
        assertEquals(TxFail.BUSY, e!!.kind); assertEquals(listOf(a.key), asked) // the same wall would be in front of b
        asked.clear()
        pass(listOf(a)) { "ok" }; assertEquals(listOf(a.key), asked) // nothing was marked
    }
}
