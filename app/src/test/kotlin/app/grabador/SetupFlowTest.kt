package app.grabador

import android.content.Context
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import app.grabador.ui.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The setup guide's decisions, the banner, the clipboard import and what the reorganised Settings shows. */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h3200dp-port-xxhdpi") // tall: a lazy list composes only what is on screen
class SetupFlowTest {
    @get:Rule val rule = createComposeRule()
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val g1 = "AIza" + "a".repeat(35)
    private val pw = "ab12cd34".repeat(4)
    private val all = perms(true, true, true, true, true, true, true)
    private val here = backupConfig("https://first.example.invalid", pw)!!

    // --- when the guide opens by itself ---

    /** Only a phone where the app has never been set up: anything given now or before, or one recording, and it stays away. */
    @Test fun theGuideOpensOnlyOnATrueFirstRun() {
        val none = perms(false, false, false, false, false, false, false)
        assertTrue(firstRun(none, known = false) { false })
        assertFalse(firstRun(none, known = true) { false }) // seen before: a permission lost later is a notice
        assertFalse(firstRun(none, known = false) { true }) // recordings from an earlier install
        for (p in listOf(perms(true, false, false, false, false, false, false), perms(false, true, false, false, false, false, false), perms(false, false, true, false, false, false, false), perms(false, false, false, true, false, false, false), perms(false, false, false, false, true, false, false)))
            assertFalse(firstRun(p, known = false) { false })
        assertTrue(firstRun(perms(false, false, false, false, false, true, true), known = false) { false }) // what Android gives by itself says nothing
    }

    @Test fun theGuideIsAskedOnceInTheLifeOfTheApp() {
        val none = perms(false, false, false, false, false, false, false)
        assertEquals(listOf(HOME, SETUP), firstScreens(c, Prefs(c), none))
        assertEquals(listOf(HOME), firstScreens(c, Prefs(c), none))
    }

    @Test fun missingPermissionsComeRequiredFirst() {
        val p = perms(false, true, false, false, true, false, false)
        assertEquals(listOf(Perm.Accessibility, Perm.Phone, Perm.CallLog, Perm.Notifications, Perm.Battery), p.missing())
        assertTrue(all.missing().isEmpty())
    }

    // --- the one notice of the main screen ---

    private val ok = Server(ServerKind.Ok)
    private fun status(fix: Fix? = null, keys: Int = 1, s: Server = ok, low: Boolean = false, refused: Boolean = false, chosen: Boolean = true, side: Issue? = null) = issue(fix, keys, s, low, chosen, refused, side)

    @Test fun theNoticeIsTheMostUrgentThingAndNothingWhenAllIsWell() {
        assertNull(status()); assertNull(status(s = Server(ServerKind.Unset))) // a server is optional
        assertEquals(Issue.Calls, status(fix = Fix.Accessibility, keys = 0, low = true, chosen = false)) // calls first, whatever else is wrong
        assertEquals(Issue.LowSpace, status(low = true, keys = 0))
        assertEquals(Issue.LowSpace, status(low = true, side = Issue.SideWifi)); assertEquals(Issue.SideWifi, status(side = Issue.SideWifi, keys = 0)) // a text can be made later, a voice that was not recorded cannot
        assertEquals(Issue.NoKeys, status(keys = 0, refused = true, s = Server(ServerKind.Token)))
        assertEquals(Issue.KeyRefused, status(refused = true, s = Server(ServerKind.Token)))
        assertEquals(Issue.Password, status(s = Server(ServerKind.Token), chosen = false))
        assertEquals(Issue.ServerSilent, status(s = Server(ServerKind.Stale, silent = true)))
        assertEquals(Issue.Languages, status(chosen = false)) // last, and only until they are chosen
    }

    /** What only takes time is no notice: there is nothing the person could press. */
    @Test fun whatIsTriedAgainByItselfIsNeverANotice() {
        for (kind in listOf(ServerKind.Offline, ServerKind.Pending, ServerKind.Unreachable)) assertNull("$kind", status(s = Server(kind)))
        assertNull(status(s = Server(ServerKind.Stale))) // a day without a copy with the server answering, or with the phone offline: the address is not at fault
    }

    @Test fun theVerdictIsTheLastCheckOtherwiseWhatTheBackupPassesFound() {
        assertEquals(ServerResult.Ok, verdict(null, Server(ServerKind.Ok)))
        assertEquals(ServerResult.Ok, verdict(null, Server(ServerKind.Stale)))
        assertEquals(ServerResult.Denied, verdict(null, Server(ServerKind.Token)))
        assertEquals(ServerResult.Offline, verdict(null, Server(ServerKind.Offline)))
        assertEquals(ServerResult.Unreachable, verdict(null, Server(ServerKind.Unreachable)))
        val old = listOf<Pair<Up, Long>>(Up.Pending to 0L)
        assertEquals(ServerResult.Unreachable, verdict(null, serverState(true, true, "offline", old, now = 2 * STALE_MS))) // waiting over a day and not answering
        assertEquals(ServerResult.Offline, verdict(null, serverState(true, false, "offline", old, now = 2 * STALE_MS)))
        assertEquals(ServerResult.Denied, verdict(ServerResult.Denied, Server(ServerKind.Ok))) // an imported server that was just refused
    }

    @Test fun relativeTimeUsesTheLargestUnit() {
        assertEquals(Ago.Now to 0, ago(59_000)); assertEquals(Ago.Min to 1, ago(60_000)); assertEquals(Ago.Min to 59, ago(59 * 60_000L))
        assertEquals(Ago.Hour to 1, ago(3_600_000)); assertEquals(Ago.Hour to 23, ago(23 * 3_600_000L)); assertEquals(Ago.Day to 1, ago(86_400_000)); assertEquals(Ago.Day to 12, ago(12 * 86_400_000L + 5))
    }

    // --- the clipboard import runs the same decode and checks as the tapped link ---

    private val shared = SharedConfig(backupConfig("https://new.example.invalid:8443", pw), listOf(g1))

    @Test fun aPastedChatMessageHoldingTheLinkIsDecodedLikeTheLink() {
        val link = ConfigLink.encode(shared)
        val msg = c.getString(R.string.cfg_share_text, link) + "\n"
        val got = ConfigLink.fromText(msg)!!
        assertEquals(shared.server, got.server); assertEquals(shared.gemini, got.gemini)
        assertNotNull(ConfigLink.fromText("  $link  ")) // the bare link, with spaces around it
        assertNotNull(ConfigLink.fromText("hola\n$link\ngracias")) // words on both sides
        assertEquals(ConfigLink.decode(link)!!.server, ConfigLink.fromText(link)!!.server)
    }

    @Test fun aPastedTextWithoutAValidLinkIsNothing() {
        assertNull(ConfigLink.fromText(null)); assertNull(ConfigLink.fromText("")); assertNull(ConfigLink.fromText("hola, qué tal"))
        assertNull(ConfigLink.fromText("grabador://config#")); assertNull(ConfigLink.fromText("grabador://config#bm90IGpzb24")) // not a configuration
        assertNull(ConfigLink.fromText("https://config/#" + ConfigLink.encode(shared).substringAfter('#'))) // another scheme
        assertNull(ConfigLink.fromText("grabador://config#" + "A".repeat(16_001))) // over the size cap
    }

    @Test fun aPastedServerOfAnotherOriginIsStillRefusedWhileOneIsConfigured() {
        val pasted = ConfigLink.fromText(ConfigLink.encode(shared))!!
        assertTrue(pasted.conflicts(here)) // same rule as the link: it would redirect the recordings
        assertNull(pasted.forCurrent(here).server); assertEquals(listOf(g1), pasted.forCurrent(here).gemini)
        Prefs(c).apply { configureBackup(here); merge(pasted) }
        assertEquals(here, Prefs(c).backup)
    }

    // --- what the screens say ---

    private val server = ServerView("https://receiver.example.invalid", ServerResult.Ok)
    private val keys = listOf(KeyRow("AIza…x3Fq", KeyStatus.Works), KeyRow("AIza…9kLm", KeyStatus.Cooling(1_800_000_000_000)))
    private fun advanced(both: BothView = BothView(BothState.Off), server: ServerView? = null, keys: List<KeyRow> = emptyList(), a: AdvancedActions = AdvancedActions()) = rule.setContent { AppTheme(false) { AdvancedScreen(both, keys, server, a) } }
    private fun settings(perms: Perms = all, a: SettingsActions = SettingsActions(), liveText: Boolean? = null) = rule.setContent { AppTheme(false) { SettingsScreen(true, "hidden", listOf("es", "ro"), false, perms, a, liveText, version = "9.8.7") } }
    private fun ComposeRule.count(t: String, sub: Boolean = false) = onAllNodes(hasText(t, substring = sub)).fetchSemanticsNodes().size
    private fun press(t: String) = rule.onNode(hasText(t) and hasClickAction()).performClick()

    @Test fun everySettingIsARowThatOpensItsOwn() {
        val did = mutableListOf<String>()
        settings(a = SettingsActions({ did += "back" }, { did += "auto $it" }, { did += "$it" }, { did += "advanced" }, appSettings = { did += "app" }, autostart = { did += "autostart" },
            liveText = { did += "live $it" }, guide = { did += "guide" }, shareLog = { did += "log" }), liveText = false)
        rule.onAllNodesWithTag("row").assertCountEquals(13)
        assertEquals(1, rule.count("Español, Rumano")); assertEquals(1, rule.count("Sin poner: no sales como «Tú»")); assertEquals(1, rule.count("9.8.7"))
        for (t in listOf("Grabar las llamadas", "Botón flotante", "Idiomas de las llamadas", "Tu nombre", "Texto mientras hablas", "Avanzado", "Modo", "Todo en orden", "Inicio automático", "Abrir la guía", "Actividad", "Enviar registro técnico"))
            rule.onNode(hasText(t) and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf("auto false", "Bubble", "Languages", "Name", "live true", "advanced", "Mode", "app", "autostart", "guide", "Activity", "log"), did)
        rule.onNode(hasText("Versión")).assertHasNoClickAction()
        rule.onNode(hasText("Grabar las llamadas")).assertIsOn()
    }

    @Test fun onlyMissingPermissionsAreListedAndATapAsksForThatOne() {
        val asked = mutableListOf<Perm>()
        settings(perms(false, true, true, true, true, true, false), SettingsActions(perm = { asked += it }, appSettings = { asked.clear() }))
        assertEquals(0, rule.count("Micrófono")); assertEquals(0, rule.count("Todo en orden"))
        for (t in listOf("Accesibilidad", "Batería sin restricciones")) rule.onNode(hasText(t) and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf(Perm.Accessibility, Perm.Battery), asked)
        rule.onNode(hasText("¿Dice «ajuste restringido»?") and hasClickAction()).performScrollTo().performClick()
        assertEquals("the app's own settings", emptyList<Perm>(), asked)
    }

    @Test fun completePermissionsAreOneRow() { settings(); assertEquals(1, rule.count("Todo en orden")); assertEquals(0, rule.count("Accesibilidad")); assertEquals(0, rule.count("ajuste restringido", sub = true)) }

    @Test fun theLanguagesDialogStopsAtFive() {
        var saved: List<String>? = null
        rule.setContent { AppTheme(false) { LanguagesDialog(listOf("es", "en", "ro", "ca", "fr"), {}) { saved = it } } }
        rule.onNodeWithText("Alemán").assertIsNotEnabled() // five is the limit: the rest wait until one is unticked
        rule.onNodeWithText("Catalán").performClick() // untick one...
        rule.onNodeWithText("Alemán").assertIsEnabled() // ...and room is back
        rule.onNodeWithText("Guardar").performClick()
        assertEquals(setOf("es", "en", "ro", "fr"), saved!!.toSet())
    }

    @Test fun theKeysShowOneRowEachWithTheirStateAndGoOnlyAfterAsking() {
        val did = mutableListOf<String>()
        advanced(keys = keys, a = AdvancedActions(removeKey = { did += "remove $it" }, open = { did += "$it" }))
        assertEquals(1, rule.count("Funciona. Toca para quitarla")); assertEquals(1, rule.count("Descansa hasta las", sub = true)); assertEquals(1, rule.count("Otra, por si una descansa"))
        press("AIza…9kLm"); assertEquals(emptyList<String>(), did); rule.onNodeWithText("Quitar").performClick()
        press("Añadir una clave")
        assertEquals(listOf("remove 1", "Key"), did)
    }

    @Test fun theServerIsOptionalAndIsNeverDroppedByOneTap() {
        val did = mutableListOf<String>()
        var s by mutableStateOf<ServerView?>(null)
        var copies by mutableStateOf(emptyMap<Copy, CopyView>())
        rule.setContent { AppTheme(false) { AdvancedScreen(BothView(BothState.Off), emptyList(), s, AdvancedActions(removeServer = { did += "removed" }, copy = { did += "$it" }, open = { did += "$it" }), copies) } }
        assertEquals(1, rule.count("Opcional", sub = true)); assertEquals(0, rule.count("Notificaciones")); press("Conectar un servidor")
        s = server; rule.waitForIdle()
        assertEquals(1, rule.count("receiver.example.invalid")); assertEquals(0, rule.count("Opcional", sub = true))
        press("Desconectar"); assertEquals(1, rule.count("¿Desconectar del servidor?")); assertEquals(listOf("Server"), did)
        rule.onNode(hasText("Desconectar").and(hasAnyAncestor(isDialog()))).performClick()
        assertEquals(listOf("Server", "removed"), did)
        press("Notificaciones"); press("SMS"); assertEquals(listOf("Notices", "Sms"), did.takeLast(2)); assertEquals("every switch is off until the person turns it on", 6, rule.count("No se copia"))
        copies = mapOf(Copy.Photos to CopyView.NoAccess, Copy.Shots to CopyView.On); rule.waitForIdle(); assertEquals(1, rule.count("Falta el permiso", sub = true))
        s = ServerView(server.origin, ServerResult.Denied); rule.waitForIdle(); assertEquals(1, rule.count("No acepta la contraseña"))
    }

    @Test fun theShareDialogSaysWhatTheLinkCarries() {
        var shared = 0
        rule.setContent { AppTheme(false) { ShareConfigDialog(true, {}) { shared++ } } }
        assertEquals(1, rule.count("tus claves y la contraseña de tu servidor", sub = true))
        assertEquals(1, rule.count("pídele a quien gestiona el servidor un enlace para este móvil", sub = true)) // each phone should get its own link from the server's owner
        rule.onNodeWithText("Compartir").assertIsNotEnabled() // the person's own password is not shared by a single tap
        rule.onNodeWithText("Quiero compartir mi contraseña igualmente").performClick()
        rule.onNodeWithText("Compartir").assertIsEnabled().performClick()
        assertEquals(1, shared)
    }

    @Test fun onThePhoneAloneTheShareDialogSaysItCarriesTheKeys() {
        rule.setContent { AppTheme(false) { ShareConfigDialog(false, {}, {}) } }
        assertEquals(1, rule.count("recibirá tus claves de transcripción", sub = true)); rule.onNodeWithText("Compartir").assertIsEnabled() // no server password: no tick
    }

    @Test fun thereIsNothingToShareWithoutAKeyOrAServerAndPasteIsAlwaysThere() {
        val did = mutableListOf<String>()
        advanced(a = AdvancedActions(paste = { did += "paste" }))
        assertEquals(0, rule.count("Pasar claves y servidor")); assertEquals(1, rule.count("Sin clave no hay texto"))
        press("Pegar configuración")
        assertEquals(listOf("paste"), did)
    }

    /** The address of the keys is where a key is typed, also from the guide. A field blinks for ever and no test gets idle over it: the words are checked here, the dialog in [Shots]. */
    @Test fun theKeyDialogSaysWhereKeysComeFrom() { assertTrue("aistudio.google.com/apikey" in c.getString(R.string.key_hint)) }

    /** The both-sides status lives here now: the switch, the one step that is missing, and its button. */
    @Test fun bothSidesSaysItsStateOrTheMissingStep() {
        val did = mutableListOf<String>()
        val a = AdvancedActions(both = BothActions({ did += "set $it" }, { did += "open $it" }, { did += "retry" }, { did += "done" }, { did += "check" }, { did += "home $it" }))
        var v by mutableStateOf(BothView(BothState.Off))
        rule.setContent { AppTheme(false) { AdvancedScreen(v, emptyList(), null, a) } }
        press("Grabar los dos lados")
        v = BothView(BothState.Setup, BothStep.Usb); rule.waitForIdle(); assertEquals(1, rule.count("Paso 4 de 6")); press("Abrir ajustes")
        v = BothView(BothState.Ready, proven = true, net = true); rule.waitForIdle(); assertEquals(1, rule.count("se graban los dos lados", sub = true)); press("Comprobar")
        v = BothView(BothState.Down); rule.waitForIdle(); press("Probar ahora"); press("Grabar los dos lados")
        assertEquals("not offered", 0, rule.count("desde el servidor", sub = true))
        v = BothView(BothState.Ready, home = false); rule.waitForIdle(); assertEquals(1, rule.count("Preparado: falta probar en una llamada")); assertEquals(1, rule.count("No se enciende sola")); press("Instalar apps desde el servidor")
        assertEquals(listOf("set true", "open Usb", "check", "retry", "set false", "home true"), did)
    }

    @Test fun noScreenTextUsesTheWordsAnOrdinaryPersonDoesNotKnow() {
        val xml = java.io.File("src/main/res/values/strings.xml").readText()
        val values = Regex("<string name=\"[^\"]+\">(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { it.groupValues[1] }.toList()
        assertTrue(values.size > 200)
        for (w in listOf("token", "receptor", "plan b", "cupo", "api key", "gemini 3", "flash", "503", "429")) assertEquals(w, emptyList<String>(), values.filter { w in it.lowercase() })
    }

    /** Settings › Actividad: one line for each recording that is not whole on the server, with what it waits for. */
    @Test fun everyRecordingTheServerHasNotConfirmedIsListedOnce() {
        val uri = android.net.Uri.parse("content://x/1")
        fun item(name: String, up: Up, textUp: Up?, u: android.net.Uri? = uri) = Item(u, java.time.LocalDateTime.of(2026, 12, 1, 20, 17), "manual", null, 0, up, name = name, textUp = textUp)
        val got = uncopied(listOf(item("a", Up.Done, Up.Done), item("b", Up.Done, Up.Conflict), item("c", Up.Failed("HTTP 503 busy"), null), item("d", Up.Pending, Up.Pending), item("e", Up.Pending, null, u = null)))
        assertEquals(listOf("b", "c", "d"), got.map { it.first.name }); assertEquals(Up.Conflict, got[0].second); assertEquals(Up.Pending, got[2].second)
    }

    // --- the guide ---

    private fun guide(perms: Perms, keys: Int = 0, first: Int = 0): MutableList<String> {
        val did = mutableListOf<String>()
        rule.setContent { AppTheme(false) { SetupScreen(perms, keys, SetupActions({ did += "close" }, { did += "$it" }, { did += "settings" }, { did += "type" }), first) } }
        return did
    }

    @Test fun theGuideGoesOneStepAtATimeAndOnlyWhenThePersonSaysSo() {
        var perms by mutableStateOf(perms(false, false, false, false, false, false, false)); val did = mutableListOf<String>()
        rule.setContent { AppTheme(false) { SetupScreen(perms, 0, SetupActions({ did += "close" }, { did += "$it" })) } }
        assertEquals(1, rule.count("1 de 4")); assertEquals(0, rule.count("Ahora no"))
        rule.onNodeWithText("Abrir Accesibilidad").performClick(); rule.waitForIdle()
        assertEquals(1, rule.count("Ahora no")) // it was asked and it is still missing: nobody gets stuck
        perms = perms(true, false, false, false, false, false, false); rule.waitForIdle()
        assertEquals(1, rule.count("1 de 4")); rule.onNodeWithText("Seguir").performClick() // given: it says so and waits
        assertEquals(1, rule.count("2 de 4")); rule.onNodeWithText("Permitir el micrófono").performClick(); rule.onNodeWithText("Ahora no").performClick()
        assertEquals(1, rule.count("3 de 4")); rule.onNodeWithContentDescription("Volver").performClick()
        assertEquals(1, rule.count("2 de 4")); rule.onNodeWithContentDescription("Volver").performClick(); rule.onNodeWithContentDescription("Volver").performClick()
        assertEquals(listOf("Calls", "Mic", "close"), did)
    }

    @Test fun theLastStepTakesALinkOrAKeyAndCanBeLeftForLater() {
        val did = guide(all, first = 3)
        rule.onNodeWithText("Pegar configuración").performClick(); rule.onNodeWithText("Escribir una clave").performClick(); rule.onNodeWithText("Ahora no").performClick()
        assertEquals(listOf("Text", "type", "close"), did)
    }

    @Test fun withAKeyTheLastStepBegins() {
        val did = guide(all, keys = 1, first = 3)
        assertEquals(0, rule.count("Ahora no")); rule.onNodeWithText("Empezar").performClick(); assertEquals(listOf("close"), did)
    }

    // --- languages: a phone that never chose (an update from 1.11.0, a fresh install) is asked once, and sends the phone's language until it answers ---

    private fun phoneFrom111() { // what an old version left in the preferences: a server and its password, no languages
        c.getSharedPreferences("grabador", Context.MODE_PRIVATE).edit().clear().putString("url", here.url).putString("token", here.token).putString("storage", "server").commit()
    }

    @Test fun anOldPhoneHasNoLanguageChoiceYetAndSendsThePhonesLanguage() {
        phoneFrom111()
        val p = Prefs(c)
        assertEquals(here, p.backup) // the server is the sync target
        assertFalse(p.languagesChosen) // and made no choice for the person
        assertEquals(listOf(phoneLanguage()), p.languages) // until then the phone's language is what goes out
        assertFalse(Prefs(c).languagesChosen) // opening the app again does not turn the default into a choice
        p.languages = listOf("es", "ro")
        assertTrue(Prefs(c).languagesChosen); assertEquals(listOf("es", "ro"), Prefs(c).languages)
    }
}

private typealias ComposeRule = androidx.compose.ui.test.junit4.ComposeContentTestRule
