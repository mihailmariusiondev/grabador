package app.grabador

import android.content.Context
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.grabador.ui.Ago
import app.grabador.ui.AppTheme
import app.grabador.ui.Banner
import app.grabador.ui.Fix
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
import app.grabador.ui.banner
import app.grabador.ui.health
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

    // --- the banner on the main screen ---

    @Test fun theBannerSaysSoWhenNoServerIsConnectedUnlessThePersonChoseThePhone() {
        val unset = Server(ServerKind.Unset)
        assertEquals(Banner.NoServer, banner(false, null, unset)) // after a reinstall: never silent
        assertEquals(Banner.NoServer, banner(false, STORAGE_SERVER, unset)) // wanted a server, none saved
        assertNull(banner(false, STORAGE_LOCAL, unset))
        assertEquals(Banner.Rejected, banner(true, STORAGE_SERVER, Server(ServerKind.Token, 2)))
        assertNull(banner(true, STORAGE_SERVER, Server(ServerKind.Ok)))
        assertNull(banner(true, null, Server(ServerKind.Pending, 1)))
        assertNull(banner(true, STORAGE_SERVER, Server(ServerKind.Offline, 1))) // no internet is waiting, not a thing to fix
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

    @Test fun anEngineIsFineWhileOneKeyWorksOrIsUntried() {
        fun row(s: KeyStatus) = KeyRow("k", s, true)
        assertNull(health(emptyList()))
        assertEquals(KeyStatus.Works, health(listOf(row(KeyStatus.Refused), row(KeyStatus.Works))))
        assertEquals(KeyStatus.Untested, health(listOf(row(KeyStatus.Cooling(5)), row(KeyStatus.Untested))))
        assertEquals(10L, (health(listOf(row(KeyStatus.Cooling(30)), row(KeyStatus.Cooling(10)))) as KeyStatus.Cooling).untilMs) // the nearest retry time
        assertEquals(KeyStatus.Refused, health(listOf(row(KeyStatus.Refused))))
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

    private fun settings(perms: Perms = all, server: ServerView? = ServerView("https://receiver.example.invalid", ServerResult.Ok), gemini: List<KeyRow> = emptyList(), fix: Fix? = null) =
        SettingsState(perms, fix, true, "hidden", server, gemini = gemini)

    private fun show(s: SettingsState, a: SettingsActions = SettingsActions()) = rule.setContent { AppTheme(false) { SettingsScreen(s, a) } }

    private fun ComposeRule.count(t: String, sub: Boolean = false) = onAllNodes(hasText(t, substring = sub)).fetchSemanticsNodes().size

    @Test fun completePermissionsAreOneLineAndMissingOnesAreListed() {
        show(settings(all))
        assertEquals(1, rule.count("Todo concedido")); assertEquals(0, rule.count("Micrófono"))
        rule.onNodeWithText("Todo concedido").performClick()
        assertEquals(1, rule.count("Micrófono")) // tapping opens the list
    }

    @Test fun missingPermissionsShowOpenWithTheirButtons() {
        show(settings(Perms(false, true, true, true, true, true, true)))
        assertEquals(1, rule.count("Falta 1 permiso")); assertEquals(1, rule.count("Accesibilidad"))
    }

    @Test fun theShareDialogHasAWorkingCheckboxOnlyWhenThereAreTypedKeys() {
        val own = listOf(KeyRow("AIza…x3Fq", KeyStatus.Works, true), KeyRow("AIza…9kLm", KeyStatus.Works, false))
        show(settings(gemini = own))
        rule.onNodeWithText("Enviar enlace a otro móvil").performClick()
        rule.onNodeWithText("Incluir también las claves que escribiste (1)").assertIsEnabled() // enabled and on: not greyed out
        assertEquals(0, rule.count("Las claves de transcripción las pone tu servidor."))
        assertEquals(1, rule.count("contraseña de tu servidor", sub = true)) // the warning is there
    }

    @Test fun withNoTypedKeysTheDialogSaysTheServerSuppliesThem() {
        show(settings(gemini = listOf(KeyRow("AIza…x3Fq", KeyStatus.Works, true))))
        rule.onNodeWithText("Enviar enlace a otro móvil").performClick()
        assertEquals(1, rule.count("Las claves de transcripción las pone tu servidor."))
        assertEquals(0, rule.count("Incluir también las claves", sub = true))
        rule.onNodeWithText("Compartir").assertIsEnabled() // the link always carries the server
    }

    @Test fun theSharedLinkCarriesTypedKeysOnlyWhenTheBoxIsOn() {
        var asked: Boolean? = null
        show(settings(gemini = listOf(KeyRow("AIza…9kLm", KeyStatus.Works, false))), SettingsActions(shareConfig = { asked = it }))
        rule.onNodeWithText("Enviar enlace a otro móvil").performClick()
        rule.onNodeWithText("Incluir también las claves que escribiste (1)").performClick() // off
        rule.onNodeWithText("Compartir").performClick()
        assertEquals(false, asked)
    }

    @Test fun pasteIsInSettingsAndSetupAndTheTypedFieldsAreHiddenUntilAsked() {
        var pastes = 0
        show(settings(server = null), SettingsActions(paste = { pastes++ }))
        assertEquals(0, rule.count("Dirección", sub = true)) // no raw fields on the screen
        rule.onAllNodes(hasText("Pegar enlace de configuración")).fetchSemanticsNodes().let { assertEquals(2, it.size) } // the server card and the sharing section
        rule.onAllNodes(hasText("Pegar enlace de configuración"))[0].performClick()
        assertEquals(1, pastes)
        assertEquals(1, rule.count("Escribir dirección y contraseña")) // the way to the fields
    }

    @Test fun theGuideReadsReadyOnlyWithPermissionsAndAnAnswer() {
        var closed = 0
        fun guide(s: SetupState) = rule.setContent { AppTheme(false) { SetupScreen(s, SetupActions(close = { closed++ })) } }
        guide(SetupState(all, STORAGE_LOCAL, null))
        rule.onNodeWithText("Empezar").performClick(); assertEquals(1, closed)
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
        assertEquals(0, rule.count("Pegar enlace de configuración")) // nothing to paste until the server is the answer
        rule.onNodeWithText("También en mi servidor").performClick()
        assertEquals(STORAGE_SERVER, chosen)
        assertEquals(1, rule.count("Pegar enlace de configuración")); assertEquals(1, rule.count("Escribir dirección y contraseña"))
    }

    @Test fun aRefusedServerShowsTheReasonInPlainWords() {
        rule.setContent { AppTheme(false) { SetupScreen(SetupState(all, STORAGE_SERVER, ServerView("https://receiver.example.invalid", ServerResult.Denied)), SetupActions()) } }
        assertEquals(1, rule.count("No se puede conectar: revisa la contraseña"))
        assertEquals(1, rule.count("Cambiar")); assertEquals(1, rule.count("Desconectar"))
    }
}

private typealias ComposeRule = androidx.compose.ui.test.junit4.ComposeContentTestRule
