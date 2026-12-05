package app.grabador

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.input.KeyboardType
import androidx.test.core.app.ApplicationProvider
import app.grabador.ui.ImportDialog
import app.grabador.ui.SECRET_KEYBOARD
import java.net.ServerSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The security fixes of the configuration link, the typed password, the keyboard and the receiver check. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConfigSecurityTest {
    @get:Rule val rule = createComposeRule()
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val g1 = "AIza" + "a".repeat(35)
    private val acc = "0123456789abcdef".repeat(2)
    private val tok = "t".repeat(40)
    private val pw = "ab12cd34".repeat(4)
    private val here = backupConfig("https://first.example.invalid:8443", pw)!!
    private fun link(url: String, token: String = pw, gemini: List<String> = emptyList()) = SharedConfig(backupConfig(url, token), gemini, emptyList())

    // --- P0: the link may not move the recordings to another server ---

    @Test fun aServerOfAnotherOriginIsRefusedWhileOneIsConfigured() {
        assertFalse(link("https://first.example.invalid:8443").conflicts(here)) // same origin: fine
        assertFalse(link("https://FIRST.example.invalid:8443").conflicts(here)) // host case does not matter
        assertFalse(link("https://first.example.invalid:8443", "other-token-1234").conflicts(here)) // a rotated password of the same server
        assertTrue(link("https://evil.example.invalid:8443").conflicts(here)) // another host
        assertTrue(link("https://first.example.invalid").conflicts(here)) // same host, other port (443 against 8443)
        assertTrue(link("https://first.example.invalid:9443").conflicts(here))
        assertFalse(link("https://evil.example.invalid").conflicts(null)) // nothing configured yet: shown for confirmation, not refused
        assertFalse(SharedConfig(null, listOf(g1), emptyList()).conflicts(here)) // keys only: always fine
        val refused = link("https://evil.example.invalid", gemini = listOf(g1)).forCurrent(here)
        assertNull(refused.server); assertEquals(listOf(g1), refused.gemini) // the keys stay
        assertFalse(link("https://evil.example.invalid").forCurrent(here).changes(here)) // nothing left to save: Guardar is off
        assertTrue(link("https://evil.example.invalid").forCurrent(null).changes(null))
        assertFalse(link(here.url, pw).changes(here)); assertTrue(link(here.url, "other-token-1234").changes(here))
    }

    @Test fun mergeRefusesAnotherServerWhoeverCallsIt() {
        val p = Prefs(c)
        p.configureBackup(here)
        p.merge(link("https://evil.example.invalid", gemini = listOf(g1)))
        assertEquals(here, p.backup); assertEquals(listOf(g1), p.geminiKeys)
        p.configureBackup(null)
        p.merge(link("https://second.example.invalid")) // none configured: taken
        assertEquals("https://second.example.invalid", p.backup!!.url)
    }

    private fun dialog(l: SharedConfig, current: BackupConfig?, recordings: Int = 0) =
        rule.setContent { app.grabador.ui.AppTheme(false) { ImportDialog(l, current, recordings, {}, {}) } }

    @Test fun theDialogShowsTheWholeOriginTheCopyCountAndEachKeyMask() {
        val key2 = "AIza" + "z".repeat(31) + "9kLm"
        dialog(SharedConfig(backupConfig("https://new.example.invalid:8443", pw), listOf(g1, key2), listOf(CfKey(acc, tok))), null, 3)
        rule.onNodeWithText("Servidor: https://new.example.invalid:8443").assertExists() // port included, no zero-width spaces
        rule.onNodeWithText("Se copiarán tus 3 grabaciones y sus textos a este servidor.").assertExists()
        rule.onNodeWithText("Claves de Gemini: ${mask(g1)}, ${mask(key2)}").assertExists()
        rule.onNodeWithText("Cuentas de Cloudflare: ${mask(acc)}").assertExists()
        rule.onNodeWithText("Guardar").assertIsEnabled()
        assertTrue(rule.onAllNodesWithTextCount(g1) == 0 && rule.onAllNodesWithTextCount(tok) == 0) // never the secrets
    }

    @Test fun theDialogRefusesAnotherServerAndKeepsTheKeys() {
        dialog(link("https://evil.example.invalid", gemini = listOf(g1)), here)
        rule.onNodeWithText("Primero desconecta el servidor actual en Ajustes", substring = true).assertExists()
        rule.onNodeWithText("Servidor: https://evil.example.invalid").assertExists()
        rule.onNodeWithText("Claves de Gemini: ${mask(g1)}").assertExists()
        rule.onNodeWithText("Guardar").assertIsEnabled()
    }

    @Test fun aRefusedServerWithNoKeysCannotBeSavedAndTheNoteIsTrue() {
        dialog(link("https://evil.example.invalid"), here)
        rule.onNodeWithText("Guardar").assertIsNotEnabled()
    }

    @Test fun aNewPasswordForTheSameServerSaysSoInsteadOfPromisingNothingChanges() {
        dialog(link(here.url, "other-token-1234"), here)
        rule.onNodeWithText("Cambia la contraseña del servidor actual", substring = true).assertExists()
        rule.onNodeWithText("Las claves que escribiste en la app se conservan.").assertExists()
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextCount(t: String) =
        onAllNodes(androidx.compose.ui.test.hasText(t, substring = true)).fetchSemanticsNodes().size

    // --- P1: the saved password only goes to the saved server ---

    @Test fun theSavedPasswordIsReusedOnlyForTheSavedOrigin() {
        assertEquals(here, typedConfig("https://first.example.invalid:8443", "", here)) // untouched address: the saved password
        assertEquals(pw, typedConfig(" https://FIRST.example.invalid:8443/ ", "  ", here)!!.token) // same origin, other spelling
        assertNull(typedConfig("https://evil.example.invalid:8443", "", here)) // another host: a password is required
        assertNull(typedConfig("https://first.example.invalid", "", here)) // another port
        assertNull(typedConfig("https://first.example.invalid:8443", "", null)) // nothing saved
        assertEquals("https://evil.example.invalid", typedConfig("https://evil.example.invalid", pw, here)!!.url) // typed: used
        assertEquals(pw, typedConfig("https://evil.example.invalid", pw, here)!!.token)
        assertTrue(sameOrigin("https://a.example.invalid", "https://A.example.invalid/")); assertFalse(sameOrigin("https://a.example.invalid", null)); assertFalse(sameOrigin("http://a.example.invalid", "http://a.example.invalid"))
    }

    // --- P1: no keyboard learning of secrets ---

    @Test fun secretsUseThePasswordKeyboardWithoutAutocorrect() {
        assertEquals(KeyboardType.Password, SECRET_KEYBOARD.keyboardType); assertEquals(false, SECRET_KEYBOARD.autoCorrectEnabled)
    }

    // --- P2: only a receiver answers {"transcribes": ...} ---

    /** One canned HTTP answer on a loopback socket (the JVM's own HttpServer is not on the Android classpath). */
    private fun check(status: Int, body: String): Setup.Check {
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { srv ->
            val t = Thread {
                runCatching {
                    srv.accept().use { s ->
                        val r = s.getInputStream().bufferedReader()
                        while (r.readLine().orEmpty().isNotEmpty()) { /* request headers */ }
                        val b = body.toByteArray()
                        s.getOutputStream().apply { write("HTTP/1.1 $status X\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() }
                    }
                }
            }.apply { isDaemon = true; start() }
            val r = Setup.check("http://127.0.0.1:${srv.localPort}", "tok")
            t.join(2000)
            return r
        }
    }

    @Test fun checkTellsReceiversFromEverythingElse() {
        assertTrue((check(200, """{"transcribes":true}""") as Setup.Check.Ok).transcribes)
        assertFalse((check(200, """{"transcribes":false}\n""") as Setup.Check.Ok).transcribes) // a receiver that only stores
        assertEquals(Setup.Check.NotReceiver, check(200, """{"gemini_keys":["k"]}""")) // an old receiver that hands out keys: not this one
        assertEquals(Setup.Check.NotReceiver, check(200, """{"transcribes":"yes"}""")); assertEquals(Setup.Check.NotReceiver, check(200, "{}"))
        assertEquals(Setup.Check.NotReceiver, check(503, "config unavailable\n")) // the 1.11 answer of a receiver with no engine: a receiver answers 200 now, so a 503 is some other server
        assertEquals(Setup.Check.NotReceiver, check(503, "Service Unavailable"))
        assertEquals(Setup.Check.NotReceiver, check(503, ""))
        assertEquals(Setup.Check.NotReceiver, check(200, "<html>hello</html>"))
        assertEquals(Setup.Check.NotReceiver, check(404, "not found"))
        assertEquals(Setup.Check.Denied, check(401, "unauthorized"))
        val port = ServerSocket(0).use { it.localPort }
        assertEquals(Setup.Check.Offline, Setup.check("http://127.0.0.1:$port", "tok")) // nobody listens
    }

    // --- P2: a link is taken once, never from the recents list ---

    private fun view(uri: String, flags: Int = 0) = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(flags)

    @Test fun onlyAFreshViewIntentOfOurLinkCarriesAConfiguration() {
        assertEquals("config", configLink(view("grabador://config#abc"))!!.host)
        assertNull(configLink(view("grabador://config#abc", Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))) // reopened from recents
        assertNull(configLink(Intent(Intent.ACTION_MAIN, Uri.parse("grabador://config#abc"))))
        assertNull(configLink(view("grabador://other#abc"))); assertNull(configLink(view("https://config/#abc"))); assertNull(configLink(null))
    }

    @Test fun theActivityForgetsTheLinkOnceItHasTakenIt() {
        val a = org.robolectric.Robolectric.buildActivity(MainActivity::class.java, view("grabador://config#abc")).create()
        assertNull(a.get().intent.data) // a recreation or a relaunch from history finds no link
        assertEquals(Intent.ACTION_VIEW, a.get().intent.action)
        a.newIntent(view("grabador://config#def"))
        assertNull(a.get().intent.data)
        val h = org.robolectric.Robolectric.buildActivity(MainActivity::class.java, view("grabador://config#abc", Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)).create()
        assertNull(h.get().intent.data) // ignored, and cleared too
    }
}
