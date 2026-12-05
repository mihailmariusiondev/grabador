package app.grabador

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.grabador.ui.Item
import app.grabador.ui.Up
import app.grabador.ui.pendingLines
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Whisper flag, the hallucination detector, which recordings go back to Gemini and the day's share of requests for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RetranscribeTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private fun info(vararg used: String) = TxInfo(used.toList(), null, 0)
    private val gemini = "gemini:gemini-3.5-flash-lite"
    private val cf = "cloudflare:@cf/openai/whisper-large-v3-turbo"

    // --- flag and detector ---

    @Test fun whisperTextIsFlaggedByItsEngines() {
        assertTrue(info(cf).whisper); assertTrue(info("groq:whisper-large-v3-turbo").whisper); assertTrue(info(gemini, cf).whisper) // one piece through Whisper is enough
        assertFalse(info(gemini).whisper); assertFalse(info("restored:server").whisper) // a restored text: engine unknown, not claimed to be Whisper
    }

    @Test fun theDetectorFindsTheListedPhrasesInAnyLanguageAndAccent() {
        for (t in listOf("Nu uitați să vă abonați la canal!", "[00:10] Mulțumesc pentru vizionare.", "Subtitrare realizată de X", "Субтитры сделал DimaTorzok", "Gracias por ver el vídeo", "SUSCRÍBETE y dale a like", "Thanks for watching!"))
            assertNotNull(t, hallucination(t))
        assertNull(hallucination("Hola, ¿qué tal? Te llamo por lo del pedido de la tienda. Vale, mañana nos vemos."))
        assertNull(hallucination("[00:00] Bună ziua, vă sun pentru comandă.\n[00:30] Da, mâine la zece."))
        assertTrue(HALLUCINATIONS.all { it == it.lowercase() })
    }

    @Test fun aRepeatedShortSentenceIsAPersonTalkingNotAFlag() {
        assertNull(hallucination("Gracias. Gracias. Gracias. Gracias.")) // only the phrase list flags: «Sí.» four times is a real call
        assertNull(hallucination("[00:00] ¿Sí?\n[00:05] ¿Sí?\n[00:10] ¿Sí?\n[00:15] ¿Sí?"))
        assertNull(hallucination((1..10).joinToString(" ") { "Frase número $it distinta." }))
    }

    // --- which recordings go back to Gemini, and how many a day ---

    @Test fun everyTextNotMadeByGeminiIsQueuedAndGeminiTextsAreSkipped() {
        assertEquals(Retx.Go, retx(null, false, 0, 1)) // before 1.7: no record at all
        assertEquals(Retx.Go, retx(info(cf), false, 0, 1))
        assertEquals(Retx.Go, retx(info("restored:server"), false, 0, 1))
        assertEquals(Retx.Go, retx(info(gemini, cf), false, 0, 1))
        assertEquals(Retx.Skip, retx(info(gemini), false, 0, 1))
        assertEquals(Retx.Skip, retx(info("server:"), false, 0, 1)) // the text the server made is the server's: the phone never redoes it
        assertFalse(info().byGemini()); assertTrue(info(gemini).byGemini())
        assertEquals(Retx.Go, retx(info(gemini), true, 0, 1)) // «Volver a transcribir» on a Gemini text
    }

    @Test fun theDayKeepsHeadroomForNewCalls() {
        assertEquals(Retx.Go, retx(info(cf), false, RETX_DAILY - 8, 8)) // exactly the share
        assertEquals(Retx.Full, retx(info(cf), false, RETX_DAILY - 7, 8)) // one request over: stop for today
        assertEquals(Retx.Full, retx(null, false, RETX_DAILY, 1))
        assertEquals(Retx.Go, retx(info(cf), true, RETX_DAILY + 50, 8)) // a button press is not rationed
        assertTrue(RETX_DAILY <= 300) // the free tier gives 500 a day: new calls always have 200
    }

    @Test fun theDayCountResetsAtMidnightPacific() {
        var day = "2026-12-02"
        val l = Ledger(c.getSharedPreferences("r${System.nanoTime()}", Context.MODE_PRIVATE), pacific = { day }) { "2026-12-02" }
        l.addRetx(120); l.addRetx(30)
        assertEquals(150, l.retx())
        day = "2026-12-03"
        assertEquals(0, l.retx()); l.addRetx(5); assertEquals(5, l.retx())
        day = "2026-12-02"
        assertEquals(150, l.retx()) // yesterday's count is not touched
    }

    // --- a replaced text keeps the old one on the phone and asks for a new backup ---

    @Test fun aReplacedTextKeepsTheOldCopyAndIsNoLongerBackedUp() {
        val name = "2026-12-02_10-00-00_+34600_entrante_0123456789ab"
        val key = idOf(name)!!
        val url = "https://receiver.example.invalid"
        Prefs(c).configureBackup(backupConfig(url, "synthetic-token"))
        Tx.file(c, name).writeText("Nu uitați să vă abonați la canal")
        Uploads(c)[key] = receipt("a".repeat(64), url, 1)
        Uploads(c)[Uploads.TEXT + key] = receipt(digest({ java.io.ByteArrayInputStream("Nu uitați să vă abonați la canal".toByteArray()) }).sha, url, 1)
        assertTrue(Library.deletable(c, name))
        Tx.replace(c, name, "[00:00] Hola, ¿qué tal?", kick = false) // no WorkManager in a unit test
        assertEquals("[00:00] Hola, ¿qué tal?", Tx.text(c, name))
        assertTrue(Uploads(c)[Uploads.TEXT + key]!!.startsWith("ok:")) // no marker: the receipt is the old text's, and the new bytes do not match it
        assertFalse(Library.deletable(c, name)) // the delete rule waits for the new upload
        assertTrue(Tx.rewritten(c, name)) // what makes the upload a replacement; a text never replaced is not
        assertFalse(Tx.rewritten(c, "2026-12-02_10-00-00_+34600_entrante_ba9876543210"))
        assertEquals(listOf("Nu uitați să vă abonați la canal"), java.io.File(Tx.dir(c), "old").listFiles()!!.map { it.readText() })
        assertTrue(Search.get(c).search("Hola").any { it.name == name })
        Library.forget(c, name)
        assertTrue(java.io.File(Tx.dir(c), "old").listFiles()!!.isEmpty())
    }

    @Test fun uploadAndConfigDecisionsReachLogcatWithoutTextKeysOrNumbers() {
        org.robolectric.shadows.ShadowLog.clear()
        val wire = Wire { Reply(200, "") }
        val old = "2026-11-20_10-00-00_+34600111222_entrante"
        val up = MapStore()
        runPass(listOf(Job("t:0a1b2c3d4e5f", "texto/2026-12-02_10-00-00_+34600111222_entrante_0a1b2c3d4e5f.txt", true) { java.io.ByteArrayInputStream("secret words".toByteArray()) },
            Job(old, "audio/$old.m4a") { java.io.ByteArrayInputStream("x".toByteArray()) }), up, "https://s.example", wire, "d")
        val lines = org.robolectric.shadows.ShadowLog.getLogsForTag("Grabador").map { it.msg }
        assertEquals("upload t:0a1b2c3d4e5f HTTP 200 replace=true", lines[0]) // the receipt id, not the path with the number
        assertEquals("upload ${tag(old)} HTTP 200 replace=false", lines[1]) // a name from before 0.6: a hash
        assertTrue(lines.none { "secret" in it || "+34" in it || "2026-" in it })
    }

    @Test fun diagnosticListsEveryCopyTheServerHasNotConfirmed() {
        val uri = android.net.Uri.parse("content://x/1")
        fun item(name: String, up: Up, textUp: Up?, u: android.net.Uri? = uri) = Item(u, LocalDateTime.of(2026, 12, 1, 20, 17), "manual", null, 0, up, name = name, textUp = textUp)
        val lines = pendingLines(listOf(
            item("a", Up.Done, Up.Done), item("b", Up.Done, Up.Conflict), item("c", Up.Failed("HTTP 503 busy"), null), item("d", Up.Pending, Up.Pending), item("e", Up.Pending, null, u = null), // a failed attempt has no file
        ))
        assertEquals(listOf("b · texto · conflicto", "c · audio · error: HTTP 503 busy", "d · audio · pendiente", "d · texto · pendiente"), lines)
    }
}
