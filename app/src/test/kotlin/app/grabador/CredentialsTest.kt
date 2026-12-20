package app.grabador

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.grabador.ui.Engines
import app.grabador.ui.TxState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CredentialsTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val g1 = "AIza" + "a".repeat(35)
    private val g2 = "AIza" + "b".repeat(35)
    private val g3 = "AIza" + "c".repeat(35)
    private val acc = "0123456789abcdef".repeat(2)
    private val tok = "t".repeat(40)
    private val a = backupConfig("https://first.example.invalid", "ab12cd34".repeat(4))!!
    private val b = backupConfig("https://second.example.invalid", "ef56gh78".repeat(4))!!

    // --- the person's own keys ---

    @Test fun aPastedKeyIsRecognisedFromItsFormat() {
        assertEquals(g1, classifyKey("  $g1\n"))
        for (bad in listOf("", "hola", "AIza", acc, "$acc:$tok", " $acc : $tok ", "$acc:", ":$tok", "BIza" + "a".repeat(35))) assertNull(bad, classifyKey(bad)) // a Cloudflare account is not a key any more
    }

    @Test fun addingARepeatOrNonsenseChangesNothing() {
        val p = Prefs(c)
        addKey(p, g1); addKey(p, "$acc:$tok"); addKey(p, g1); addKey(p, "nonsense")
        assertEquals(listOf(g1), Prefs(c).geminiKeys)
    }

    // --- configuration link ---

    @Test fun aLinkRoundTripsWithTheServerAndTheKeys() {
        val link = ConfigLink.encode(SharedConfig(a, listOf(g1, g2)))
        assertTrue(link, link.startsWith("grabador://config#"))
        assertFalse(link.substringAfter('#').any { it in "+/=" }) // base64url, no padding: safe in a fragment
        val back = ConfigLink.decode(link)!!
        assertEquals(a, back.server); assertEquals(listOf(g1, g2), back.gemini)
        assertEquals(back.gemini, ConfigLink.decode(link.substringAfter('#'))!!.gemini) // the fragment alone, as Uri.encodedFragment gives it
        val keysOnly = ConfigLink.decode(ConfigLink.encode(SharedConfig(null, listOf(g1, g1))))!!
        assertNull(keysOnly.server); assertEquals(listOf(g1), keysOnly.gemini) // no server is fine, repeats collapse
        assertFalse(back.toString().contains(g1) || back.toString().contains(a.token))
        fun old(json: String) = ConfigLink.decode("grabador://config#" + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray()))
        assertEquals(listOf(g1), old("""{"v":1,"gemini":["$g1"],"cf":[{"account":"$acc","token":"$tok"}]}""")!!.gemini) // a link made by an older version: its Cloudflare accounts are ignored
        assertEquals(a, old("""{"v":1,"server":{"url":"${a.url}","token":"${a.token}"},"cf":[{"account":"nonsense"}]}""")!!.server) // even a malformed cf entry
        assertNull(old("""{"v":1,"cf":[{"account":"$acc","token":"$tok"}]}""")) // only Cloudflare: nothing to apply
    }

    @Test fun badLinksAreRejectedWhole() {
        fun link(json: String) = "grabador://config#" + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
        val srv = """{"url":"${a.url}","token":"${a.token}"}"""
        assertEquals(a, ConfigLink.decode(link("""{"v":1,"server":$srv}"""))!!.server) // the control: this shape is accepted
        for (bad in listOf(
            """{"v":2,"server":$srv}""", """{"server":$srv}""", """{"v":1}""", """{"v":1,"gemini":[],"cf":[]}""", // other or missing version, nothing in it
            """{"v":1,"server":{"url":"http://plain.example.invalid","token":"${a.token}"}}""", // not HTTPS
            """{"v":1,"server":{"url":"${a.url}","token":"short"}}""",
            """{"v":1,"gemini":["not-a-gemini-key"]}""", """{"v":1,"gemini":["$g1","oops"]}""", // one bad key spoils the link
                        "[1]", "null", "not json",
        )) assertNull(bad, ConfigLink.decode(link(bad)))
        for (junk in listOf(null, "", "grabador://config", "grabador://config#", "grabador://config#%%%", "grabador://config#" + "A".repeat(20_000))) assertNull(junk, ConfigLink.decode(junk))
    }

    @Test fun importingAddsToWhatThePhoneHasAndWipesNothing() {
        val p = Prefs(c)
        p.geminiKeys = listOf(g1)
        p.configureBackup(a)
        p.merge(SharedConfig(null, listOf(g1, g2))) // keys only: the server stays, g1 not repeated
        assertEquals(a, p.backup); assertEquals(listOf(g1, g2), p.geminiKeys)
        p.merge(SharedConfig(b, listOf(g3))) // another server is refused while one is configured, its keys are still added
        assertEquals(a, p.backup); assertEquals(listOf(g1, g2, g3), p.geminiKeys)
        p.configureBackup(null) // the person removed the server: the keys stay
        p.merge(SharedConfig(b, emptyList()))
        assertEquals(b, p.backup); assertEquals(listOf(g1, g2, g3), p.geminiKeys)
    }

    // --- status from the ledger ---

    private fun ledger() = Ledger(c.getSharedPreferences("l${System.nanoTime()}", Context.MODE_PRIVATE)) { "2026-12-02" }

    @Test fun aGeminiKeyShowsWhatTheLedgerKnows() {
        val l = ledger(); val k = GKey(g1); val now = 1_000_000L
        val m = GEMINI_MODELS
        assertEquals(KeyStatus.Untested, geminiStatus(l, g1, now))
        l.markWorked(k)
        assertEquals(KeyStatus.Works, geminiStatus(l, g1, now))
        m.dropLast(1).forEach { l.cool(k, it, now + 60_000) }
        assertEquals(KeyStatus.Works, geminiStatus(l, g1, now)) // one model with room: it still works
        l.cool(k, m.last(), now + 90_000)
        assertEquals(now + 60_000, (geminiStatus(l, g1, now) as KeyStatus.Cooling).untilMs) // every model out: back when the first one is
        assertEquals(KeyStatus.Works, geminiStatus(l, g1, now + 60_001)) // and back
        l.refuse(k, now + 3_600_000)
        assertEquals(KeyStatus.Refused, geminiStatus(l, g1, now)) // a refusal outranks the cooldowns
        assertEquals(KeyStatus.Works, geminiStatus(l, g1, now + 3_600_001)) // tomorrow it is tried again
        assertEquals(KeyStatus.Untested, geminiStatus(l, g2, now)) // another key is not affected
    }

    // --- input and texts ---

    @Test fun keysAreMaskedAndFormatsCheckedLoosely() {
        assertEquals("AIza…aaaa", mask(g1)); assertEquals("0123…cdef", mask(acc)); assertEquals("…", mask("short"))
        assertTrue(validGemini(g1)); assertTrue(validGemini("AIza" + "x_-".repeat(10)))
        assertTrue(validGemini("AQ." + "Ab1_-.".repeat(8))); assertNotNull(classifyKey("AQ." + "Ab1_-.".repeat(8)))
        for (bad in listOf("", "AIza", "BIza" + "a".repeat(35), "AIza" + "a".repeat(34) + " ", "AIza" + "a".repeat(80))) assertFalse(bad, validGemini(bad))
    }
}
