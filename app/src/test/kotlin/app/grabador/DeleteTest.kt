package app.grabador

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.grabador.ui.Up
import app.grabador.ui.Goodbye
import app.grabador.ui.goodbye
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Deleting a recording from the phone: only when the server has it, and it clears exactly that recording's stores. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeleteTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()

    @Test fun theDialogSaysWhetherThereIsACopyBeforeAnythingIsDeleted() {
        assertEquals(Goodbye.Copied, goodbye(Up.Done, Up.Done, false, backup = true))
        assertEquals(Goodbye.Copied, goodbye(Up.Done, null, false, backup = true)) // no text yet: the server has the audio, the text can be made again
        for (bad in listOf(Up.Pending, Up.Failed("x"), Up.Conflict)) {
            assertEquals(Goodbye.NoCopy, goodbye(bad, null, false, backup = true))
            assertEquals(Goodbye.NoCopy, goodbye(Up.Done, bad, false, backup = true)) // a text only the phone has
        }
        assertEquals(Goodbye.Busy, goodbye(Up.Done, Up.Done, true, backup = true)) // transcribing now
        assertEquals(Goodbye.Only, goodbye(Up.Pending, Up.Pending, false, backup = false)); assertEquals(Goodbye.Busy, goodbye(Up.Pending, Up.Pending, true, backup = false))
    }

    /** The dialog was opened from the screen's state; what counts is what the receiver has confirmed when Borrar is pressed. */
    @Test fun deletingIsCheckedAgainstTheReceiptsAtTheMomentItHappens() {
        val name = "2026-12-01_12-00-00_manual_2a1b2c3d4e5f"; val key = "2a1b2c3d4e5f"
        val url = "https://receiver.example.invalid"
        Prefs(c).configureBackup(backupConfig(url, "synthetic-token"))
        val up = Uploads(c)
        assertFalse(Library.deletable(c, name)) // no receipt: the server may not have it
        assertTrue(Library.deletable(c, name, noCopy = true)) // told so, and deleted all the same
        up[key] = receipt("a".repeat(64), url)
        assertTrue(Library.deletable(c, name)) // audio confirmed, no text yet
        Tx.file(c, name).writeText("texto nuevo") // a transcript appeared after the dialog was opened
        assertFalse(Library.deletable(c, name)) // its only copy is on the phone
        val textSha = { digest({ java.io.ByteArrayInputStream(Tx.file(c, name).readBytes()) }).sha }
        up[Uploads.TEXT + key] = receipt("b".repeat(64), url)
        assertFalse(Library.deletable(c, name)) // the receipt is for other bytes than the text now on the phone
        up[Uploads.TEXT + key] = receipt(textSha(), url)
        assertTrue(Library.deletable(c, name))
        Tx.file(c, name).writeText("texto reescrito") // a re-transcription replaced it and its upload is still to come
        assertFalse(Library.deletable(c, name))
        up[Uploads.TEXT + key] = receipt(textSha(), url)
        assertTrue(Library.deletable(c, name))
        up[key] = receipt("a".repeat(64), "https://other.example") // the receipt is for another server
        assertFalse(Library.deletable(c, name))
        up[key] = "conflict:" + "a".repeat(64)
        assertFalse(Library.deletable(c, name))
        up[key] = receipt("a".repeat(64), url)
        Library.busy += key; assertFalse(Library.deletable(c, name)); assertFalse(Library.deletable(c, name, noCopy = true)); Library.busy -= key // still being saved
    }

    @Test fun anUnconfiguredReceiverDoesNotBlockLocalDeletion() {
        assertTrue(Library.deletable(c, "2032-01-02_12-00-00_manual_fixture"))
    }

    @Test fun forgetClearsOneRecordingAndKeepsTheOther() {
        val a = "2026-12-01_10-00-00_+34915123456_entrante_0a1b2c3d4e5f"
        val b = "2026-12-01_11-00-00_manual_1a1b2c3d4e5f"
        val up = Uploads(c)
        val marks = Marks(c)
        for ((n, id) in listOf(a to "0a1b2c3d4e5f", b to "1a1b2c3d4e5f")) {
            Tx.file(c, n).writeText("hola de $id"); Search.put(c, n, "hola de $id") // Tx.save would also queue WorkManager
            up[id] = "ok:x u"; up[Uploads.TEXT + id] = "ok:y u"
            TxStates(c)[id] = "error"
            for (k in listOf(Marks.BT, Marks.EARPIECE, SILENT_PART)) marks.add(k, id)
        }
        marks.add(Marks.FAILED, "1|manual")
        val pos = c.getSharedPreferences(POSITIONS, 0); pos.edit().putLong(a, 50_000).putLong(b, 60_000).commit() // where the player left each
        Library.forget(c, a)
        assertFalse(pos.contains(a)); assertEquals(60_000L, pos.getLong(b, 0)) // a deleted recording leaves no resume position behind
        val id = "0a1b2c3d4e5f"
        assertNull(Tx.text(c, a))
        assertEquals(listOf(b), Search.get(c).search("hola").map { it.name })
        assertNull(up[id]); assertNull(up[Uploads.TEXT + id]); assertNull(TxStates(c)[id])
        for (k in listOf(Marks.BT, Marks.EARPIECE, SILENT_PART)) assertEquals(setOf("1a1b2c3d4e5f"), marks[k])
        assertEquals(setOf("1|manual"), marks[Marks.FAILED])
        assertEquals("hola de 1a1b2c3d4e5f", Tx.text(c, b)) // the other one is untouched
        assertEquals("ok:x u", up["1a1b2c3d4e5f"])
    }
}
