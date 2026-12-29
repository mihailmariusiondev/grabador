package app.grabador

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import app.grabador.ui.Up
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** One backup pass runs and one waits: kicking again during an outage must not grow WorkManager's chain. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()

    @Test fun aNewPassIsQueuedOnlyWhenNoneIsWaiting() {
        val s = WorkInfo.State.entries
        assertTrue(Sync.needsPass(emptyList()))
        assertTrue(Sync.needsPass(listOf(WorkInfo.State.RUNNING, WorkInfo.State.SUCCEEDED, WorkInfo.State.FAILED, WorkInfo.State.CANCELLED))) // one running, none behind it: queue one
        assertFalse(Sync.needsPass(listOf(WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED))) // the one behind the running pass
        assertFalse(Sync.needsPass(listOf(WorkInfo.State.ENQUEUED))) // also where a pass backing off after Result.retry() waits
        assertEquals(setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED), s.filter { !Sync.needsPass(listOf(it)) }.toSet())
    }

    @Test fun manyKicksDuringAnOutageLeaveAtMostOnePassWaitingBehindTheOneRunning() {
        WorkManager.initialize(c, Configuration.Builder().setExecutor(Executors.newFixedThreadPool(2)).build())
        Prefs(c).configureBackup(backupConfig("https://receiver.example.invalid", "ab12cd34".repeat(4)))
        val wm = WorkManager.getInstance(c)
        fun passes() = wm.getWorkInfosForUniqueWork("sync").get().filter { !it.state.isFinished }
        repeat(8) { // each waits until the pass of the one before is saved: the real kicks come minutes apart
            Sync.kick(c)
            val end = System.nanoTime() + 10_000_000_000
            while (Sync.needsPass(passes().map { it.state }) && System.nanoTime() < end) Thread.sleep(10)
        }
        assertTrue("passes: ${passes().map { it.state }}", passes().size in 1..2)
    }

    /** A server that fails for four hours: the pass that follows its return comes within minutes, not after a gap as long as half of the fault. */
    @Test fun theTriesOfAnUploadNeverDriftHoursApart() {
        val spec = Sync.request().workSpec
        var at = 0L; var gap = 0L; var n = 0
        while (at < 4 * 3_600_000L) { gap = spec.copy(runAttemptCount = ++n, lastEnqueueTime = at).calculateNextRunTime() - at; at += gap }
        assertTrue("last gap ${gap / 60_000} min", gap <= 16 * 60_000); assertTrue("$n tries", n < 40)
    }

    /** The sync builds every text job with this: a text of the phone replaces whatever the receiver holds (and clears an old conflict, see TransferTest). */
    @Test fun everyTextTheSyncBuildsIsAReplacement() {
        val rec = Library.Rec(android.net.Uri.parse("content://media/external/audio/media/1"), "2026-12-02_10-00-00_manual_0a1b2c3d4e5f", 0, 0)
        val job = textJob(rec, java.io.File.createTempFile("text", ".txt").apply { deleteOnExit() })
        assertTrue(job.replace); assertTrue(job.mutable)
        assertEquals("texto/${rec.name}.txt", job.path); assertEquals(Uploads.TEXT + rec.key, job.receipt)
    }

    @Test fun failuresAndConflictsBelongToTheServerThatSaidThemConfirmedReceiptsStay() {
        val up = Uploads(c)
        up["a"] = "err:HTTP 500"; up["b"] = "conflict:" + "f".repeat(64); up[Uploads.TEXT + "a"] = "err:timeout"; up["c"] = receipt("1".repeat(64), "https://s.example", 5); up[Uploads.LAST] = "error https://s.example"
        up.forgetFailures()
        assertEquals(null, up["a"]); assertEquals(null, up["b"]); assertEquals(null, up[Uploads.TEXT + "a"])
        assertEquals(receipt("1".repeat(64), "https://s.example", 5), up["c"]); assertEquals("error https://s.example", up[Uploads.LAST])
    }

    @Test fun withoutAServerNoReceiptShowsAFailure() {
        for (st in listOf(null, "err:HTTP 500", "conflict:" + "f".repeat(64), receipt("1".repeat(64), "https://s.example"))) assertEquals(Up.Pending, upState(st, ""))
        assertEquals(Up.Done, upState(receipt("1".repeat(64), "https://s.example"), "https://s.example"))
        assertEquals(Up.Pending, upState(receipt("1".repeat(64), "https://old.example"), "https://s.example")) // another server's receipt: uploaded again to this one
        assertTrue(upState("err:HTTP 500", "https://s.example") is Up.Failed); assertEquals(Up.Conflict, upState("conflict:" + "f".repeat(64), "https://s.example"))
    }
}
