package app.grabador

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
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
        repeat(8) { Sync.kick(c); Thread.sleep(150) } // each waits for the answer of the one before: the real kicks come minutes apart
        assertTrue("passes: ${passes().map { it.state }}", passes().size in 1..2)
    }
}
