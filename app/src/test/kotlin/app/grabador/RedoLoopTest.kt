package app.grabador

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** «Volver a transcribir»: the loop of Tx over the recordings sent to it by hand (MediaStore replaced by a list, Gemini by a lambda). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RedoLoopTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val gem = TxInfo(listOf("gemini:gemini-4-hydrogen"), null, 0)
    private val states = TxStates(c)
    private val asked = mutableListOf<String>()

    private fun rec(n: Int, byHand: Boolean = true): Library.Rec {
        val name = "2026-12-02_1$n-00-00_manual_${n}a1b2c3d4e5f"
        Tx.file(c, name).writeText("old $n")
        return Library.Rec(Uri.parse("content://x/$n"), name, n.toLong(), 60_000L).also { if (byHand) states[it.key] = "redo" }
    }
    private fun pass(recs: List<Library.Rec>, stopped: () -> Boolean = { false }, work: (Library.Rec) -> String): TxFail? =
        Tx.redoAll(c, recs, states, stopped, false) { r -> asked += r.key; work(r) to gem }
    /** The phone's list, with this recording alone. */
    private fun phoneHas(a: Library.Rec) {
        val store = object : android.content.ContentProvider() {
            override fun onCreate() = true
            override fun query(u: Uri, p: Array<String>?, s: String?, v: Array<String>?, o: String?) = android.database.MatrixCursor(p!!).apply { addRow(p.map<String, Any> { if (it == android.provider.MediaStore.Audio.Media.DISPLAY_NAME) a.name + ".m4a" else 1L }) }
            override fun getType(u: Uri) = null
            override fun insert(u: Uri, v: android.content.ContentValues?) = null
            override fun delete(u: Uri, s: String?, v: Array<String>?) = 0
            override fun update(u: Uri, v: android.content.ContentValues?, s: String?, w: Array<String>?) = 0
        }
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(android.provider.MediaStore.AUTHORITY, store)
    }
    private val badAnswer = { throw TxFail(TxFail.BUSY, "Gemini: line repeated", bad = true) }

    @Test fun onlyWhatWasSentByHandRunsWhoeverMadeTheText() {
        val a = rec(3, byHand = false); val b = rec(2, byHand = false); val d = rec(1)
        TxInfos(c)[b.key] = TxInfo(listOf("cloudflare:whisper"), null, 0) // an old Whisper text stays as it is until the person asks
        TxInfos(c)[d.key] = gem
        assertNull(pass(listOf(a, b, d)) { "new" })
        assertEquals(listOf(d.key), asked)
        assertEquals("new", Tx.text(c, d.name)); assertNull(states[d.key])
        assertEquals("old 2", Tx.text(c, b.name))
        assertNull(pass(listOf(a, b, d)) { "again" }); assertEquals(1, asked.size) // once
    }

    @Test fun aRecordingWhoseAnswersFailTheChecksRunsOnceKeepsItsTextAndDoesNotBlockTheRest() {
        val a = rec(3); val b = rec(2)
        assertNull(pass(listOf(a, b)) { r -> if (r.key == a.key) badAnswer() else "fixed" })
        assertEquals(listOf(a.key, b.key), asked) // a failed, b (older) still got its turn
        assertEquals("fixed", Tx.text(c, b.name)); assertEquals("old 3", Tx.text(c, a.name))
        assertNull(states[a.key]); assertTrue(states[Tx.WHY + a.key]!!.startsWith("repeated|"))
        asked.clear()
        assertNull(pass(listOf(a, b)) { "again" }); assertTrue(asked.isEmpty()) // not retried on every pass
        states[a.key] = "redo" // the person asks again: at once, the same day
        assertNull(pass(listOf(a)) { "good" }); assertEquals("good", Tx.text(c, a.name))
    }

    /** What the screen is told: the new text was no good, until the person asks again or a later one is. */
    @Test fun aRedoThatFailsIsToldUntilTheNextOne() {
        val a = rec(3)
        phoneHas(a)
        fun told() = loadItems(c, Uploads(c), "", keyless = false).single().redoFailed
        assertEquals(false, told())
        pass(listOf(a)) { badAnswer() }; assertEquals(true, told())
        states[a.key] = "redo"; assertEquals(false, told()) // asked again
        pass(listOf(a)) { throw TxFail(TxFail.BUSY, "Gemini: HTTP 503") }; assertEquals(false, told()) // still to be done
        // the same day, with every model already ruled out for it: no request is made, and it is told all the same
        val pieces = emptyPieces().apply { for (m in GEMINI_MODELS) set("gone_$m", System.currentTimeMillis().toString()) }
        val gemini = Gemini(listOf("k"), Ledger(c.getSharedPreferences("l", 0)), listOf("es"), api = "http://127.0.0.1:1")
        pass(listOf(a)) { Tx.overModels(GEMINI_MODELS, emptyPieces()) { m -> Transcriber(gemini).transcribeRecording(sequenceOf(Frame(ByteArray(8), 0)), 16_000, 1, 2, pieces, m, keepOld = true) } }
        assertEquals(0, gemini.requests.get()); assertTrue(states[Tx.WHY + a.key]!!.startsWith("ruled_out|")); assertEquals(true, told()); assertEquals("old 3", Tx.text(c, a.name))
        states[a.key] = "redo"; pass(listOf(a)) { "good" }; assertEquals(false, told())
    }

    /** One model was only busy, the other is out for today or its answer was no good: the recording waits for the busy one, so the pass asks for another and says busy. */
    @Test fun aModelThatWasOnlyBusyIsWhatTheRecordingWaitsFor() {
        val busy = TxFail(TxFail.MODEL, "Gemini m1: HTTP 503", again = true); val out = TxFail(TxFail.MODEL, "Gemini m2 out", 9 * 3_600_000L); val bad = TxFail(TxFail.MODEL, "Gemini m2: empty", bad = true)
        val a = rec(3); val b = rec(2)
        fun redo(vararg fails: TxFail): TxFail? { asked.clear(); for (r in listOf(a, b)) { Tx.file(c, r.name).writeText("old"); states[r.key] = "redo" }; return pass(listOf(a, b)) { r -> if (r.key == a.key) Tx.overModels(fails.indices.map { "$it" }, emptyPieces()) { m -> throw fails[m.toInt()] } else "ok" } }
        fun new(vararg fails: TxFail): TxFail? { asked.clear(); for (r in listOf(a, b)) Tx.file(c, r.name).delete(); return Tx.transcribePending(c, listOf(a, b), states) { r -> asked += r.key; (if (r.key == a.key) Tx.overModels(fails.indices.map { "$it" }, emptyPieces()) { m -> throw fails[m.toInt()] } else "ok") to gem } }
        for ((run, name) in listOf(::redo to "redo", ::new to "new")) for ((fails, rest) in listOf(arrayOf(busy, out) to false, arrayOf(out, busy) to false, arrayOf(busy, bad) to true, arrayOf(bad, busy) to true, arrayOf(busy, bad, out) to true)) {
            val case = "$name ${fails.map { it.message }}"
            val e = run(fails)
            assertEquals(case, TxFail.BUSY, e?.kind) // TxWorker answers retry() to it
            assertEquals(case, "busy", states[Tx.WHY + a.key]?.substringBefore('|'))
            assertEquals(case, if (name == "redo") "redo" else TxFail.BUSY, states[a.key]) // still to be done
            assertEquals(case, if (rest) listOf(a.key, b.key) else listOf(a.key), asked) // the next one would meet the same wall only when no model refused this very recording
        }
        assertNull(redo(bad, bad)); assertNull(states[a.key]) // nobody was busy: once is enough
        assertNull(redo(bad, out)); assertEquals("redo", states[a.key]) // back tomorrow, nothing to retry before
    }

    /** The whole worker, without a request: the first model rests for ten minutes (busy), the others are out for today. */
    @Test fun workManagerRetriesWhileAModelWasOnlyBusy() {
        val a = rec(3); phoneHas(a)
        val source = org.robolectric.shadows.util.DataSource.toDataSource(c, Library.list(c).single().uri)
        org.robolectric.shadows.ShadowMediaExtractor.addTrack(source, android.media.MediaFormat.createAudioFormat("audio/mp4a-latm", 16_000, 1), ByteArray(64) { 1 })
        Prefs(c).geminiKeys = listOf("k")
        val ledger = Ledger(c.getSharedPreferences("ledger", Context.MODE_PRIVATE)); val now = System.currentTimeMillis()
        GEMINI_MODELS.forEachIndexed { i, m -> ledger.cool(GKey("k"), m, now + if (i == 0) 600_000 else 9 * 3_600_000) }
        WorkManager.initialize(c, Configuration.Builder().setExecutor(java.util.concurrent.Executors.newFixedThreadPool(2)).build())
        val wm = WorkManager.getInstance(c)
        for (mark in listOf(null, "redo")) {
            states[a.key] = mark; Tx.file(c, a.name).run { if (mark == null) delete() else writeText("old") }
            val work = OneTimeWorkRequestBuilder<TxWorker>().build(); wm.enqueue(work)
            fun info() = wm.getWorkInfoById(work.id).get()!!
            val end = System.nanoTime() + 20_000_000_000
            while (info().run { runAttemptCount == 0 || state == WorkInfo.State.RUNNING } && !info().state.isFinished && System.nanoTime() < end) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(10) }
            assertEquals("$mark", WorkInfo.State.ENQUEUED, info().state); assertEquals("$mark", 1, info().runAttemptCount) // it waits for its second attempt
            assertEquals("$mark", "cooling", states[Tx.WHY + a.key]!!.substringBefore('|'))
        }
        assertEquals("each failed run is counted", 2, c.getSharedPreferences("alert", 0).getInt(Alert.Stuck.TEXT.name, 0))
    }

    @Test fun aRedoThatCannotReadItsFileIsToldAndNotAskedAgainByItself() {
        val a = rec(3); val b = rec(2)
        assertNull(pass(listOf(a, b)) { r -> if (r.key == a.key) throw NoSuchElementException("no AAC track") else "new" })
        assertNull(states[a.key]); assertTrue(states[Tx.WHY + a.key]!!.startsWith("error|"))
        assertEquals("old 3", Tx.text(c, a.name)); assertEquals("new", Tx.text(c, b.name))
    }

    @Test fun anUnreachableGeminiEndsThePassAndTheRequestWaitsForTheNextOne() {
        val a = rec(3); val b = rec(2)
        val e = pass(listOf(a, b)) { throw TxFail(TxFail.BUSY, "Gemini: HTTP 503") }
        assertEquals(TxFail.BUSY, e!!.kind); assertEquals(listOf(a.key), asked) // the same wall would be in front of b
        assertNull(pass(listOf(a, b)) { throw TxFail(TxFail.QUOTA, "out", 1000) }) // out for the day: no backoff
        assertEquals("redo", states[a.key]); assertEquals("redo", states[b.key])
        assertNull(pass(listOf(a, b)) { "ok" })
        assertEquals("ok", Tx.text(c, a.name)); assertEquals("ok", Tx.text(c, b.name))
    }

    @Test fun aStoppedPassLeavesTheRequestForTheNext() {
        val a = rec(3)
        assertNull(pass(listOf(a), stopped = { true }) { "x" })
        assertTrue(asked.isEmpty()); assertEquals("redo", states[a.key])
    }
}
