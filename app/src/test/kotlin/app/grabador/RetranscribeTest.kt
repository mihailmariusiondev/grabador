package app.grabador

import android.content.Context
import androidx.test.core.app.ApplicationProvider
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

/** The Whisper flag and what replacing a text keeps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RetranscribeTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private fun info(vararg used: String) = TxInfo(used.toList(), null, 0)
    private val gemini = "gemini:gemini-4-hydrogen"
    private val cf = "cloudflare:@cf/openai/whisper-large-v3-turbo"

    // --- flag and detector ---

    @Test fun whisperTextIsFlaggedByItsEngines() {
        assertTrue(info(cf).whisper); assertTrue(info("groq:whisper-large-v3-turbo").whisper); assertTrue(info(gemini, cf).whisper) // one piece through Whisper is enough
        assertFalse(info(gemini).whisper); assertFalse(info("restored:server").whisper) // a restored text: engine unknown, not claimed to be Whisper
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
}
