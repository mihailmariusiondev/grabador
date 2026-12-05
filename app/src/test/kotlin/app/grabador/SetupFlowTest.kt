package app.grabador

import android.content.Context
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.grabador.ui.Ago
import app.grabador.ui.AppTheme
import app.grabador.ui.Engines
import app.grabador.ui.Issue
import app.grabador.ui.Fix
import app.grabador.ui.HomeActions
import app.grabador.ui.HomeScreen
import app.grabador.ui.HomeState
import app.grabador.ui.KeyRow
import app.grabador.ui.Perm
import app.grabador.ui.Perms
import app.grabador.ui.Server
import app.grabador.ui.ServerKind
import app.grabador.ui.ServerResult
import app.grabador.ui.ServerView
import app.grabador.ui.SettingsActions
import app.grabador.ui.SettingsScreen
import app.grabador.ui.SettingsState
import app.grabador.ui.SetupActions
import app.grabador.ui.SetupScreen
import app.grabador.ui.SetupState
import app.grabador.ui.ago
import app.grabador.ui.issue
import app.grabador.ui.missing
import app.grabador.ui.needsSetup
import app.grabador.ui.verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The setup guide's decisions, the banner, the clipboard import and what the reorganised Settings shows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h3200dp-port-xxhdpi") // tall: a lazy list composes only what is on screen
class SetupFlowTest {
    @get:Rule val rule = createComposeRule()
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val g1 = "AIza" + "a".repeat(35)
    private val acc = "0123456789abcdef".repeat(2)
    private val tok = "t".repeat(40)
    private val pw = "ab12cd34".repeat(4)
    private val all = Perms(true, true, true, true, true, true, true)
    private val here = backupConfig("https://first.example.invalid", pw)!!

    // --- when the guide opens by itself ---

    @Test fun theGuideOpensWhilePermissionsOrTheStorageAnswerAreMissing() {
        assertTrue(needsSetup(Perms(false, true, true, true, true, true, true), true, STORAGE_SERVER)) // a required permission
        assertTrue(needsSetup(Perms(true, false, true, true, true, true, true), false, STORAGE_LOCAL))
        assertTrue(needsSetup(Perms(true, true, false, true, true, true, true), false, STORAGE_LOCAL))
        assertTrue(needsSetup(all, false, null)) // no answer, no server: a fresh install or a reinstall
        assertFalse(needsSetup(all, false, STORAGE_LOCAL)) // "only on this phone" is remembered, it does not nag
        assertFalse(needsSetup(all, false, STORAGE_SERVER)) // asked for a server: the banner takes over, not the guide
        assertFalse(needsSetup(all, true, null)) // an update from before 1.11.0 with a server: the server is the answer
        assertFalse(needsSetup(Perms(true, true, true, false, false, false, false), true, null)) // the optional ones never open it
    }

    @Test fun missingPermissionsComeRequiredFirst() {
        val p = Perms(accessibility = false, mic = true, phone = false, callLog = false, storage = true, notifications = false, battery = false)
        assertEquals(listOf(Perm.Accessibility, Perm.Phone, Perm.CallLog, Perm.Notifications, Perm.Battery), p.missing())
        assertTrue(all.missing().isEmpty())
    }

    // --- the one status line of the main screen ---

    private val ok = Server(ServerKind.Ok)
    private fun status(fix: Fix? = null, e: Engines = Engines(1), s: Server = ok, low: Boolean = false) = issue(fix, e, s, low)

    @Test fun theStatusLineSaysAllWorksOrTheOneThingThatDoesNot() {
        assertNull(status()) // keys on the phone, calls recorded
        assertNull(status(e = Engines(server = true, serverTranscribes = true)))
        assertNull(status(e = Engines(server = true, serverTranscribes = null))) // not asked yet is not a problem
        assertNull(status(s = Server(ServerKind.Offline, 3))) // no internet is waiting, not a thing to fix
        assertNull(status(s = Server(ServerKind.Pending, 1), e = Engines(server = true, serverTranscribes = true)))
        assertEquals(Issue.Calls, status(fix = Fix.Mic)) // calls first, whatever else is wrong
        assertEquals(Issue.Calls, status(fix = Fix.Accessibility, e = Engines(0), low = true))
        assertEquals(Issue.LowSpace, status(low = true, e = Engines(0)))
        val srv = Engines(server = true, serverTranscribes = true)
        assertEquals(Issue.NoServer, status(e = srv, s = Server(ServerKind.Unset))) // chose a server, none connected: never silent
        assertEquals(Issue.Rejected, status(e = srv, s = Server(ServerKind.Token, 2)))
        assertEquals(Issue.ServerDown, status(e = srv, s = Server(ServerKind.Stale, 3)))
        assertEquals(Issue.ServerDown, status(e = srv, s = Server(ServerKind.Unreachable, 1)))
        assertEquals(Issue.ServerNoTx, status(e = Engines(server = true, serverTranscribes = false)))
        assertEquals(Issue.NoKeys, status(e = Engines(0, 0))) // the phone alone and no key
        assertNull(status(e = Engines(0, 1))) // one Cloudflare account is enough to transcribe
        assertNull(status(e = Engines(0, 0, server = true, serverTranscribes = true))) // with a server, keys are not its business
        assertNull(status(e = Engines(1, 0), s = Server(ServerKind.Unset))) // the phone alone never needs a server
        assertNull(status(e = Engines(1, 0), s = Server(ServerKind.Token, 2))) // and a stale password of a server nobody uses does not speak
    }

    @Test fun theVerdictIsTheLastCheckOtherwiseWhatTheBackupPassesFound() {
        assertEquals(ServerResult.Ok, verdict(null, Server(ServerKind.Ok)))
        assertEquals(ServerResult.Ok, verdict(null, Server(ServerKind.Stale, 3)))
        assertEquals(ServerResult.Denied, verdict(null, Server(ServerKind.Token, 1)))
        assertEquals(ServerResult.Offline, verdict(null, Server(ServerKind.Offline, 1)))
        assertEquals(ServerResult.Unreachable, verdict(null, Server(ServerKind.Unreachable, 1)))
        assertEquals(ServerResult.Denied, verdict(ServerResult.Denied, Server(ServerKind.Ok))) // an imported server that was just refused
    }

    @Test fun relativeTimeUsesTheLargestUnit() {
        assertEquals(Ago.Now to 0, ago(59_000)); assertEquals(Ago.Min to 1, ago(60_000)); assertEquals(Ago.Min to 59, ago(59 * 60_000L))
        assertEquals(Ago.Hour to 1, ago(3_600_000)); assertEquals(Ago.Hour to 23, ago(23 * 3_600_000L)); assertEquals(Ago.Day to 1, ago(86_400_000)); assertEquals(Ago.Day to 12, ago(12 * 86_400_000L + 5))
    }

    @Test fun theChoiceIsRemembered() {
        val p = Prefs(c)
        assertNull(p.storage)
        p.storage = STORAGE_LOCAL
        assertEquals(STORAGE_LOCAL, Prefs(c).storage)
    }

    // --- the clipboard import runs the same decode and checks as the tapped link ---

    private val shared = SharedConfig(backupConfig("https://new.example.invalid:8443", pw), listOf(g1), listOf(CfKey(acc, tok)))

    @Test fun aPastedChatMessageHoldingTheLinkIsDecodedLikeTheLink() {
        val link = ConfigLink.encode(shared)
        val msg = c.getString(R.string.cfg_share_text, link) + "\n"
        val got = ConfigLink.fromText(msg)!!
        assertEquals(shared.server, got.server); assertEquals(shared.gemini, got.gemini); assertEquals(shared.cf, got.cf)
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
    private val keys = listOf(KeyRow("AIza…x3Fq", "Gemini", KeyStatus.Works), KeyRow("0123…cdef", "Cloudflare", KeyStatus.Cooling(1_800_000_000_000)))
    private fun settings(perms: Perms = all, storage: String? = STORAGE_LOCAL, server: ServerView? = null, keys: List<KeyRow> = emptyList(), tx: Boolean? = null, languages: List<String> = listOf("es", "ro")) =
        SettingsState(perms, true, "hidden", languages, storage, server, tx, keys)

    private fun show(s: SettingsState, a: SettingsActions = SettingsActions()) = rule.setContent { AppTheme(false) { SettingsScreen(s, a) } }

    private fun ComposeRule.count(t: String, sub: Boolean = false) = onAllNodes(hasText(t, substring = sub)).fetchSemanticsNodes().size

    @Test fun completePermissionsAreOneLineAndNothingIsHiddenBehindATap() {
        show(settings())
        assertEquals(1, rule.count("Todo concedido")); assertEquals(0, rule.count("Micrófono")); assertEquals(0, rule.count("Avanzado"))
    }

    @Test fun onlyMissingPermissionsAreListedWithTheirButtons() {
        show(settings(Perms(false, true, true, true, true, true, true)))
        assertEquals(1, rule.count("Falta 1 permiso")); assertEquals(1, rule.count("Accesibilidad")); assertEquals(0, rule.count("Micrófono")); assertEquals(0, rule.count("Todo concedido"))
    }

    @Test fun theLanguagesShowAsPlainNamesAndTheDialogStopsAtFive() {
        var saved: List<String>? = null
        show(settings(languages = listOf("es", "en", "ro", "ca", "fr")), SettingsActions(setLanguages = { saved = it }))
        assertEquals(1, rule.count("Español, Inglés, Rumano, Catalán, Francés")) // the phone's names, no codes
        rule.onAllNodes(hasText("Cambiar"))[0].performClick()
        rule.onNodeWithText("Alemán").assertIsNotEnabled() // five is the limit: the rest wait until one is unticked
        rule.onNodeWithText("Catalán").performClick() // untick one...
        rule.onNodeWithText("Alemán").assertIsEnabled() // ...and room is back
        rule.onNodeWithText("Guardar").performClick()
        assertEquals(setOf("es", "en", "ro", "fr"), saved!!.toSet())
    }

    @Test fun storageOnThePhoneShowsTheKeysOneRowEachWithTheirState() {
        show(settings(keys = keys))
        assertEquals(1, rule.count("Solo en este móvil")); assertEquals(1, rule.count("En un servidor")); assertEquals(0, rule.count("Conectado", sub = true))
        assertEquals(1, rule.count("AIza…x3Fq · Gemini")); assertEquals(1, rule.count("funciona"))
        assertEquals(1, rule.count("0123…cdef · Cloudflare")); assertEquals(1, rule.count("vuelve a las", sub = true)) // from the time the limit comes back
        assertEquals(1, rule.count("Añadir clave")); assertEquals(1, rule.count("aistudio.google.com/apikey", sub = true)) // and where to get one
        assertEquals(0, rule.count("Las pasa a texto tu servidor"))
    }

    @Test fun withNoKeysThePhoneSaysNothingIsTranscribed() {
        show(settings())
        assertEquals(1, rule.count("Sin claves: las llamadas no se pasan a texto"))
    }

    @Test fun inServerModeThereAreNoKeysAndTheServerIsNamed() {
        show(settings(storage = STORAGE_SERVER, server = server, keys = keys, tx = true))
        assertEquals(1, rule.count("Conectado a receiver.", sub = true)) // the host, in words
        assertEquals(1, rule.count("Las pasa a texto tu servidor")); assertEquals(0, rule.count("Añadir clave")); assertEquals(0, rule.count("AIza…x3Fq · Gemini")) // the keys of the person are not used here
    }

    @Test fun aServerThatDoesNotTranscribeIsSaidAndANotConnectedOneToo() {
        show(settings(storage = STORAGE_SERVER, server = server, tx = false))
        assertEquals(1, rule.count("Tu servidor no las pasa a texto", sub = true))
    }

    @Test fun chosenButNotConnectedOffersToConnect() {
        var typed = 0
        show(settings(storage = STORAGE_SERVER), SettingsActions(testServer = { _, _, _ -> typed++ }))
        assertEquals(1, rule.count("Sin conectar")); assertEquals(1, rule.count("Las pasará a texto tu servidor cuando lo conectes"))
        rule.onNodeWithText("Conectar").assertIsEnabled()
    }

    @Test fun choosingWhereTheRecordingsGoAsksBeforeDisconnecting() {
        var chosen: String? = null; var removed = 0
        show(settings(storage = STORAGE_SERVER, server = server), SettingsActions(chooseStorage = { chosen = it }, removeServer = { removed++ }))
        rule.onAllNodes(hasText("Solo en este móvil"))[0].performClick()
        assertEquals(1, rule.count("¿Desconectar del servidor?")); assertEquals(0, removed) // a server is never dropped by one tap
        rule.onNodeWithText("Desconectar").performClick()
        assertEquals(1, removed); assertNull(chosen)
    }

    @Test fun choosingAServerFromThePhoneIsOneTap() {
        var chosen: String? = null
        show(settings(storage = STORAGE_LOCAL), SettingsActions(chooseStorage = { chosen = it }))
        rule.onAllNodes(hasText("En un servidor"))[0].performClick()
        assertEquals(STORAGE_SERVER, chosen)
    }

    @Test fun theShareDialogSaysWhatTheLinkCarriesPerMode() {
        var shared = 0
        show(settings(storage = STORAGE_SERVER, server = server), SettingsActions(shareConfig = { shared++ }))
        rule.onNodeWithText("Compartir configuración").performClick()
        assertEquals(1, rule.count("contraseña de tu servidor", sub = true)); assertEquals(0, rule.count("Incluir", sub = true)) // no checkbox for keys: the server is all there is
        assertEquals(1, rule.count("pídele a quien gestiona el servidor un enlace para este móvil", sub = true)); assertEquals(0, rule.count("receiver.py", sub = true)) // no command shown to an ordinary reader; each phone should get its own link from the server's owner
        rule.onNodeWithText("Compartir").assertIsNotEnabled() // the person's own password is not shared by a single tap
        rule.onNodeWithText("Quiero compartir mi contraseña igualmente").performClick()
        rule.onNodeWithText("Compartir").assertIsEnabled().performClick()
        assertEquals(1, shared)
    }

    @Test fun onThePhoneAloneTheShareDialogSaysItCarriesTheKeys() {
        show(settings(keys = keys))
        rule.onNodeWithText("Compartir configuración").performClick()
        assertEquals(1, rule.count("recibirá tus claves de transcripción", sub = true))
        assertEquals(0, rule.count("pídele a quien gestiona", sub = true)); rule.onNodeWithText("Compartir").assertIsEnabled() // the phone alone shares as before, no tick
    }

    @Test fun sharingIsOffWithNothingToShare() {
        show(settings())
        rule.onNodeWithText("Compartir configuración").assertIsNotEnabled()
        assertEquals(1, rule.count("Primero conecta un servidor o añade una clave."))
    }

    @Test fun pasteIsAlwaysThereAndTheTypedFieldsAreHiddenUntilAsked() {
        var pastes = 0
        show(settings(storage = STORAGE_SERVER), SettingsActions(paste = { pastes++ }))
        assertEquals(0, rule.count("Dirección", sub = true)) // no raw fields on the screen
        rule.onNodeWithText("Pegar configuración").performClick()
        assertEquals(1, pastes)
    }

    @Test fun noScreenTextUsesTheWordsAnOrdinaryPersonDoesNotKnow() {
        val xml = java.io.File("src/main/res/values/strings.xml").readText()
        val values = Regex("<string name=\"[^\"]+\">(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { it.groupValues[1] }.toList()
        assertTrue(values.size > 200)
        for (w in listOf("token", "receptor", "plan b", "cupo", "avanzado", "api key")) assertEquals(w, emptyList<String>(), values.filter { w in it.lowercase() })
    }

    @Test fun theGuideReadsReadyOnlyWithPermissionsAndAnAnswer() {
        var closed = 0
        fun guide(s: SetupState) = rule.setContent { AppTheme(false) { SetupScreen(s, SetupActions(close = { closed++ })) } }
        guide(SetupState(all, STORAGE_LOCAL, null, listOf("es"), keys = 1))
        rule.onNodeWithText("Empezar").performClick(); assertEquals(1, closed)
    }

    @Test fun onThePhoneAloneTheGuideAsksForAKeyAndSaysWhereToGetOne() {
        rule.setContent { AppTheme(false) { SetupScreen(SetupState(all, STORAGE_LOCAL, null, listOf("es"), keys = 0), SetupActions()) } }
        assertEquals(0, rule.count("Empezar")); assertEquals(1, rule.count("Añadir clave")); assertEquals(1, rule.count("aistudio.google.com/apikey", sub = true))
    }

    @Test fun theGuideShowsTheLanguagesStepBetweenPermissionsAndStorage() {
        rule.setContent { AppTheme(false) { SetupScreen(SetupState(all, null, null, listOf("es", "ro")), SetupActions()) } }
        assertEquals(1, rule.count("Español, Rumano")); assertEquals(1, rule.count("Idiomas de tus llamadas"))
    }

    // --- languages: a phone that never chose (an update from 1.11.0, a fresh install) is asked once, and sends the phone's language until it answers ---

    private fun phoneFrom111() { // what 1.11.0 left in the preferences: a server and its password, a storage answer, no version marker, no languages
        c.getSharedPreferences("grabador", Context.MODE_PRIVATE).edit().clear().putString("url", here.url).putString("token", here.token).putString("storage", STORAGE_SERVER).commit()
    }

    @Test fun aMigratedPhoneHasNoLanguageChoiceYetAndSendsThePhonesLanguage() {
        phoneFrom111()
        val p = Prefs(c)
        assertEquals(STORAGE_SERVER, p.storage); assertEquals(here, p.backup) // the migration itself ran
        assertFalse(p.languagesChosen) // and made no choice for the person
        assertEquals(listOf(phoneLanguage()), p.languages) // until then the phone's language is what goes out
        assertFalse(Prefs(c).languagesChosen) // opening the app again does not turn the default into a choice
        p.languages = listOf("es", "ro")
        assertTrue(Prefs(c).languagesChosen); assertEquals(listOf("es", "ro"), Prefs(c).languages)
        assertEquals(2, c.getSharedPreferences("grabador", Context.MODE_PRIVATE).getInt("v", 0)) // migrated once: the next start keeps the choice
    }

    @Test fun theStatusLineAsksForTheLanguagesLastAndOnlyUntilTheyAreChosen() {
        assertEquals(Issue.Languages, issue(null, Engines(1), ok, false, languagesChosen = false))
        assertNull(issue(null, Engines(1), ok, false, languagesChosen = true))
        assertEquals(Issue.NoKeys, issue(null, Engines(0, 0), ok, false, languagesChosen = false)) // a real problem comes first
        assertEquals(Issue.Calls, issue(Fix.Mic, Engines(1), ok, false, languagesChosen = false))
    }

    @Test fun theMainScreenAsksInOneLineAndSavesTheAnswer() {
        var saved: List<String>? = null
        rule.setContent { AppTheme(false) { HomeScreen(HomeState(null, languages = listOf("es"), languagesChosen = false), HomeActions(setLanguages = { saved = it })) } }
        assertEquals(1, rule.count("¿En qué idiomas son tus llamadas?")); assertEquals(0, rule.count("Todo funciona"))
        rule.onNodeWithText("Elegir idiomas").performClick()
        rule.onNodeWithText("Alemán").performClick()
        rule.onNodeWithText("Guardar").performClick()
        assertEquals(setOf("es", "de"), saved!!.toSet())
    }

    @Test fun onceChosenTheMainScreenDoesNotAsk() {
        rule.setContent { AppTheme(false) { HomeScreen(HomeState(null, languages = listOf("es", "ro"), languagesChosen = true), HomeActions()) } }
        assertEquals(0, rule.count("¿En qué idiomas son tus llamadas?")); assertEquals(1, rule.count("Todo funciona"))
    }

    @Test fun theGuideIsNotReadyUntilTheLanguagesAreConfirmed() {
        rule.setContent { AppTheme(false) { SetupScreen(SetupState(all, STORAGE_LOCAL, null, listOf("es"), keys = 1, languagesChosen = false), SetupActions()) } }
        assertEquals(0, rule.count("Empezar")); assertEquals(1, rule.count("Terminar más tarde"))
    }

    @Test fun theGuideWithMissingStepsOffersToFinishLater() {
        rule.setContent { AppTheme(false) { SetupScreen(SetupState(Perms(false, true, true, true, true, true, true), null, null), SetupActions()) } }
        assertEquals(1, rule.count("Terminar más tarde")); assertEquals(0, rule.count("Empezar"))
        assertEquals(1, rule.count("Activar")) // one card, one button, for the one missing permission
    }

    @Test fun choosingTheServerOffersPasteFirst() {
        var chosen: String? = null
        val step = androidx.compose.runtime.mutableStateOf<String?>(null)
        rule.setContent { AppTheme(false) { SetupScreen(SetupState(all, step.value, null), SetupActions(choose = { chosen = it; step.value = it })) } }
        assertEquals(0, rule.count("Pegar configuración")) // nothing to paste until the server is the answer
        rule.onNodeWithText("En un servidor").performClick()
        assertEquals(STORAGE_SERVER, chosen)
        assertEquals(1, rule.count("Pegar configuración")); assertEquals(1, rule.count("Escribir dirección y contraseña"))
    }

    @Test fun aRefusedServerShowsTheReasonInPlainWords() {
        rule.setContent { AppTheme(false) { SetupScreen(SetupState(all, STORAGE_SERVER, ServerView("https://receiver.example.invalid", ServerResult.Denied)), SetupActions()) } }
        assertEquals(1, rule.count("No se puede conectar: revisa la contraseña"))
        assertEquals(2, rule.count("Cambiar")) // the languages step and the server card
    }
}

private typealias ComposeRule = androidx.compose.ui.test.junit4.ComposeContentTestRule
