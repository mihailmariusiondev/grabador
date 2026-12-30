package app.grabador

import android.app.Notification
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The server's provisional text: asked for while there is none of the recording's own, shown by the notice, dropped when that one is saved. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DraftsTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val name = "2026-12-01_10-00-00_voip_0a1b2c3d4e5f"
    private val rid = "0a1b2c3d4e5f"
    private val token = "ab12cd34".repeat(4)
    private val url = "https://receiver.example.invalid"

    @Before fun clean() { Tx.file(c, name).delete(); Drafts.file(c, rid).delete(); Prefs(c).configureBackup(backupConfig(url, token)) }
    @After fun stop() { clean() }

    private fun rec(added: Long) = Library.Rec(Uri.parse("content://x/1"), name, added, 60_000)

    @Test fun asksWithThePasswordAndTheDeviceAndTakesNothingButA200() {
        val seen = mutableListOf<Seen>()
        var code = 200
        val server = fakeHttp { seen += it; code to "  texto provisional\n" }
        val at = "http://127.0.0.1:${server.localPort}"
        assertEquals("texto provisional", Drafts.ask(at, token, "phone-1", rid))
        assertEquals("GET /provisional/$rid HTTP/1.1", seen.single().line)
        assertEquals("Bearer $token", seen.single().headers["authorization"])
        assertEquals("phone-1", seen.single().headers["x-device"])
        for (no in listOf(404, 401, 500)) { code = no; assertNull(Drafts.ask(at, token, "phone-1", rid)) } // 404: also a server that does not serve it
        server.close()
    }

    @Test fun keepsAskingUntilItHasOneOrTheRealTextIsThere() {
        var asked = 0
        fun fetch(answer: () -> String?) = Drafts.fetch(c, rid, name) { _, _, _, _ -> asked++; answer() }
        assertFalse(fetch { null })
        assertFalse(fetch { throw java.io.IOException("no network") })
        assertNull(Drafts.text(c, rid))
        assertTrue(fetch { "texto provisional" })
        assertEquals("texto provisional", Drafts.text(c, rid))
        assertTrue(fetch { "otro" }); assertEquals(3, asked) // it has one: not asked again
        Tx.save(c, name, "[00:01] A: el bueno", kick = false)
        assertNull(Drafts.text(c, rid)) // the recording's own text: the provisional one is dropped
        assertTrue(fetch { "otro" }); assertEquals(3, asked)
    }

    @Test fun aRecordingDeletedDuringTheAskKeepsNoText() {
        var deleted = false
        assertTrue(Drafts.fetch(c, rid, name, stopped = { deleted }) { _, _, _, _ -> Drafts.forget(c, rid); deleted = true; "tarde" })
        assertNull(Drafts.text(c, rid))
    }

    /** A power cut leaves the old file or the whole new one: the text is on the disk before it has its name. */
    @Test fun aTextIsSyncedBeforeItTakesItsName() {
        val real = syncToDisk
        val dir = java.io.File(c.filesDir, "gpieces/sync").apply { deleteRecursively() }
        val seen = mutableListOf<Boolean>()
        try {
            syncToDisk = { seen += java.io.File(dir, "k.txt").exists() || Tx.file(c, name).exists() || Drafts.file(c, rid).exists(); real(it) }
            FilePieces(dir)["k"] = "trozo"
            dir.deleteRecursively() // each one must not see the files of the ones before
            Drafts.fetch(c, rid, name) { _, _, _, _ -> "provisional" }
            Drafts.file(c, rid).delete()
            Tx.save(c, name, "texto", kick = false)
            assertEquals(listOf(false, false, false), seen)
        } finally { syncToDisk = real }
    }

    /** «Volver a transcribir» after the app died between saving the text and deleting its pieces: they would answer for Gemini. */
    @Test fun redoForgetsThePiecesLeftBehind() {
        runCatching { androidx.work.WorkManager.initialize(c, androidx.work.Configuration.Builder().setExecutor(java.util.concurrent.Executors.newSingleThreadExecutor()).build()) } // once per process: another test of this class may have done it
        FilePieces(Tx.pieces(c, rid))["m_0_10"] = "lo de antes"
        Tx.redo(c, name)
        assertNull(FilePieces(Tx.pieces(c, rid))["m_0_10"])
    }

    /** From the computer: the ids sent are queued as «Volver a transcribir» queues them; only adb's shell may send. */
    @Test fun theShellCanAskForTextsAgain() {
        runCatching { androidx.work.WorkManager.initialize(c, androidx.work.Configuration.Builder().setExecutor(java.util.concurrent.Executors.newSingleThreadExecutor()).build()) } // once per process: another test of this class may have done it
        RedoReceiver().onReceive(c, android.content.Intent().putExtra("ids", "$rid, ../x,0f0f0f0f0f0f"))
        assertEquals(setOf(rid, "0f0f0f0f0f0f"), TxStates(c).sp.all.filterValues { it == "redo" }.keys)
        val r = c.packageManager.getReceiverInfo(android.content.ComponentName(c, RedoReceiver::class.java), 0)
        assertEquals("android.permission.DUMP", r.permission)
    }

    @Test fun aRealTextThatArrivesDuringTheAskWins() {
        assertTrue(Drafts.fetch(c, rid, name) { _, _, _, _ -> Tx.file(c, name).writeText("[00:01] A: el bueno"); "tarde" })
        assertNull(Drafts.text(c, rid))
    }

    @Test fun withoutAServerNothingIsAsked() {
        Prefs(c).configureBackup(null)
        assertTrue(Drafts.fetch(c, rid, name) { _, _, _, _ -> error("asked") })
    }

    @Test fun onlyARecentRecordingWhoseAudioIsThereAndHasNoTextIsAskedAbout() {
        val now = 2_000_000_000_000L
        val fresh = rec(now / 1000 - 3600)
        val there = object : Store { override fun get(rid: String) = receipt("sha", url, now); override fun set(rid: String, v: String) {} }
        val not = object : Store { override fun get(rid: String): String? = null; override fun set(rid: String, v: String) {} }
        fun wanted(r: Library.Rec, s: Store) = Drafts.wanted(c, listOf(r), s, url, now).size
        assertEquals(1, wanted(fresh, there))
        assertEquals(0, wanted(fresh, not))
        assertEquals(1, wanted(rec(now / 1000 - 3 * 3600), there))
        assertEquals(0, wanted(rec(now / 1000 - 5 * 3600), there)) // the server made it on arrival or never will
        Drafts.file(c, rid).apply { parentFile!!.mkdirs() }.writeText("x"); assertEquals(0, wanted(fresh, there))
        Drafts.file(c, rid).delete(); Tx.file(c, name).writeText("x"); assertEquals(0, wanted(fresh, there))
    }

    @Test fun theNoticeSaysTheProvisionalTextIsReady() {
        fun said(p: TxProgress) = TxNotice.info(c, p).notification.extras.let { listOf(it.getCharSequence(Notification.EXTRA_TITLE).toString(), it.getCharSequence(Notification.EXTRA_TEXT).toString()) }
        Drafts.file(c, rid).apply { parentFile!!.mkdirs() }.writeText("x")
        assertEquals(listOf("Texto provisional listo", "Gemini lo mejora, trozo 3 de 6"), said(TxProgress(rid, 2, 6)))
        assertEquals(listOf("Texto provisional listo", "Gemini lo mejora, trozo 3 de 6, reintentando"), said(TxProgress(rid, 2, 6, retry = true)))
        assertEquals(listOf("Texto provisional listo", "Gemini lo mejora"), said(TxProgress(rid, 0, 1)))
    }
}
