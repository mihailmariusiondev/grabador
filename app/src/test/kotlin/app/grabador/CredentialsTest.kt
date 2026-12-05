package app.grabador

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.grabador.ui.Engines
import app.grabador.ui.TxState
import app.grabador.ui.engineName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    // --- effective keys ---

    @Test fun effectiveKeysAreManualThenServerWithoutRepeats() {
        assertEquals(listOf(1, 2, 3), mergeKeys(listOf(1, 2), listOf(2, 3), true))
        assertEquals(listOf(1, 2), mergeKeys(listOf(1, 2), listOf(2, 3), false)) // the switch off: only the person's own
        assertEquals(listOf(3), mergeKeys(emptyList(), listOf(3, 3), true))
    }

    @Test fun serverRefreshNeverTouchesManualKeysAndRemovingTheServerRemovesOnlyItsKeys() {
        val p = Prefs(c)
        p.manualGemini = listOf(g1); p.manualCf = listOf(CfKey(acc, tok))
        p.configureBackup(a)
        assertTrue(p.refreshBackupKeys(a, Keys(listOf(CfKey("srvacc", "srvtok")), listOf(g1, g2), 50))) // g1 is also manual: counted once
        assertEquals(listOf(g1, g2), p.geminiKeys)
        assertEquals(listOf(CfKey(acc, tok), CfKey("srvacc", "srvtok")), p.cfKeys)
        assertTrue(p.refreshBackupKeys(a, Keys(emptyList(), listOf(g3)))) // a rotated server set replaces the server's, not the manual
        assertEquals(listOf(g1, g3), p.geminiKeys); assertEquals(listOf(g1), p.manualGemini)
        p.useServerKeys = false
        assertEquals(listOf(g1), p.geminiKeys); assertEquals(listOf(CfKey(acc, tok)), p.cfKeys) // stored but unused
        p.useServerKeys = true
        p.configureBackup(b) // another server: the old one's keys go
        assertEquals(listOf(g1), p.geminiKeys); assertEquals(RETX_DAILY, p.retxDaily)
        assertTrue(p.refreshBackupKeys(b, Keys(emptyList(), listOf(g2))))
        p.configureBackup(null)
        assertNull(Prefs(c).backup)
        assertEquals(listOf(g1), Prefs(c).geminiKeys); assertEquals(listOf(CfKey(acc, tok)), Prefs(c).cfKeys) // only the manual ones are left
        assertEquals(emptyList<String>(), Prefs(c).serverGemini)
    }

    // --- configuration link ---

    @Test fun aLinkRoundTripsWithTheServerAndTheKeys() {
        val link = ConfigLink.encode(SharedConfig(a, listOf(g1, g2), listOf(CfKey(acc, tok))))
        assertTrue(link, link.startsWith("grabador://config#"))
        assertFalse(link.substringAfter('#').any { it in "+/=" }) // base64url, no padding: safe in a fragment
        val back = ConfigLink.decode(link)!!
        assertEquals(a, back.server); assertEquals(listOf(g1, g2), back.gemini); assertEquals(listOf(CfKey(acc, tok)), back.cf)
        assertEquals(back.gemini, ConfigLink.decode(link.substringAfter('#'))!!.gemini) // the fragment alone, as Uri.encodedFragment gives it
        val keysOnly = ConfigLink.decode(ConfigLink.encode(SharedConfig(null, listOf(g1, g1), emptyList())))!!
        assertNull(keysOnly.server); assertEquals(listOf(g1), keysOnly.gemini) // no server is fine, repeats collapse
        assertFalse(back.toString().contains(g1) || back.toString().contains(tok) || back.toString().contains(a.token))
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
            """{"v":1,"cf":[{"account":"xyz","token":"$tok"}]}""", """{"v":1,"cf":[{"account":"$acc"}]}""",
            "[1]", "null", "not json",
        )) assertNull(bad, ConfigLink.decode(link(bad)))
        for (junk in listOf(null, "", "grabador://config", "grabador://config#", "grabador://config#%%%", "grabador://config#" + "A".repeat(20_000))) assertNull(junk, ConfigLink.decode(junk))
    }

    @Test fun importingAddsToWhatThePhoneHasAndWipesNothing() {
        val p = Prefs(c)
        p.manualGemini = listOf(g1); p.manualCf = listOf(CfKey(acc, tok))
        p.configureBackup(a); p.refreshBackupKeys(a, Keys(emptyList(), listOf(g3)))
        p.merge(SharedConfig(null, listOf(g1, g2), emptyList())) // keys only: the server and its keys stay, g1 not repeated
        assertEquals(a, p.backup); assertEquals(listOf(g1, g2), p.manualGemini); assertEquals(listOf(g1, g2, g3), p.geminiKeys); assertEquals(listOf(CfKey(acc, tok)), p.manualCf)
        p.merge(SharedConfig(b, emptyList(), listOf(CfKey(acc, tok), CfKey("f".repeat(32), tok)))) // another server is refused while one is configured, its keys are still added
        assertEquals(a, p.backup); assertEquals(listOf(g1, g2, g3), p.geminiKeys); assertEquals(2, p.manualCf.size)
        p.configureBackup(null) // the person removed the server: its keys go, the manual stay
        p.merge(SharedConfig(b, emptyList(), emptyList()))
        assertEquals(b, p.backup); assertEquals(listOf(g1, g2), p.geminiKeys)
    }

    // --- status from the ledger ---

    private fun ledger() = Ledger(c.getSharedPreferences("l${System.nanoTime()}", Context.MODE_PRIVATE)) { "2026-12-02" }

    @Test fun aGeminiKeyShowsWhatTheLedgerKnows() {
        val l = ledger(); val k = CfKey("gemini", g1); val now = 1_000_000L
        assertEquals(KeyStatus.Untested, geminiStatus(l, g1, now))
        l.markWorked(k)
        assertEquals(KeyStatus.Works, geminiStatus(l, g1, now))
        l.cool(k, now + 60_000)
        assertEquals(now + 60_000, (geminiStatus(l, g1, now) as KeyStatus.Cooling).untilMs) // a 429: out until then
        assertEquals(KeyStatus.Works, geminiStatus(l, g1, now + 60_001)) // and back
        l.refuse(k, now + 3_600_000)
        assertEquals(KeyStatus.Refused, geminiStatus(l, g1, now)) // a refusal outranks the cooldown it also sets
        assertEquals(KeyStatus.Works, geminiStatus(l, g1, now + 3_600_001)) // tomorrow it is tried again
        assertEquals(KeyStatus.Untested, geminiStatus(l, g2, now)) // another key is not affected
    }

    @Test fun aCloudflareAccountShowsWhatTheLedgerKnows() {
        val l = ledger(); val k = CfKey(acc, tok); val now = System.currentTimeMillis()
        assertEquals(KeyStatus.Untested, cloudflareStatus(l, k, now))
        l.markWorked(k); l.add(acc, 100.0)
        assertEquals(KeyStatus.Works, cloudflareStatus(l, k, now))
        l.add(acc, CF_BUDGET)
        val until = (cloudflareStatus(l, k, now) as KeyStatus.Cooling).untilMs
        assertTrue(until > now && until <= now + 25 * 3_600_000L) // out of free share: until the next UTC day
        val l2 = ledger(); l2.block(acc)
        assertTrue(cloudflareStatus(l2, k, now) is KeyStatus.Cooling) // 3036
        l2.markBad(k)
        assertEquals(KeyStatus.Refused, cloudflareStatus(l2, k, now))
    }

    // --- input and texts ---

    @Test fun keysAreMaskedAndFormatsCheckedLoosely() {
        assertEquals("AIza…aaaa", mask(g1)); assertEquals("0123…cdef", mask(acc)); assertEquals("…", mask("short"))
        assertTrue(validGemini(g1)); assertTrue(validGemini("AIza" + "x_-".repeat(10)))
        for (bad in listOf("", "AIza", "BIza" + "a".repeat(35), "AIza" + "a".repeat(34) + " ", "AIza" + "a".repeat(80))) assertFalse(bad, validGemini(bad))
        assertTrue(validCf(acc, tok)); assertTrue(validCf(acc.uppercase(), tok))
        assertFalse(validCf(acc.drop(1), tok)); assertFalse(validCf(acc.replace('0', 'g'), tok)); assertFalse(validCf(acc, "short"))
    }

    @Test fun helpTextsNameTheEngineThatFailed() {
        val both = Engines(2, 1)
        assertEquals("Gemini y Cloudflare", engineName(TxState.Quota, both))
        assertEquals("Gemini", engineName(TxState.Quota, Engines(1, 0)))
        assertEquals("Cloudflare", engineName(TxState.Quota, Engines(0, 1)))
        assertEquals("Cloudflare", engineName(TxState.Failed, both)) // only Workers AI errors end in Failed
        assertEquals("Gemini", engineName(TxState.Waiting, both)); assertEquals("Cloudflare", engineName(TxState.Waiting, Engines(0, 1)))
    }
}
