package app.grabador

import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.grabador.ui.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The dock: idle, recording and playing in one place, and what each of its buttons does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-port-xxhdpi")
class PlayerTest {
    @get:Rule val rule = createComposeRule()
    private var now by mutableStateOf<Now>(Now.Idle())
    private val pulse = mutableStateOf(Pulse())
    private var player by mutableStateOf(PlayerUi())
    private val did = mutableListOf<String>()

    private fun show() = rule.setContent {
        AppTheme(false) { Dock(now, pulse, { player }, DockActions({ did += "record" }, { did += "stop $it" }, { did += "toggle" }, { did += "seek $it"; player = player.copy(positionMs = it) }, { did += "rewind" })) }
    }

    private fun button(says: String) = rule.onNode(hasContentDescription(says) and hasClickAction())
    private fun place() = rule.onNodeWithTag("dock").fetchSemanticsNode().boundsInRoot to rule.onNodeWithTag("main").fetchSemanticsNode().boundsInRoot

    /** The poll writes a new PlayerUi every 200 ms while playing: an unchanged one must be equal, so the dock does not redraw for nothing. */
    @Test fun anUnchangedPlayerStateIsEqual() {
        assertEquals(PlayerUi(true, 42_000, 192_000), PlayerUi(true, 42_000, 192_000)); assertTrue(PlayerUi(true, 42_000, 192_000) != PlayerUi(false, 42_000, 192_000))
    }

    @Test fun theThreeStatesTakeTheSamePlaceAndEachHasItsOneButton() {
        show()
        button("Grabar nota de voz").performClick()
        val idle = place()
        now = Now.Idle(saving = true); rule.waitForIdle()
        rule.onNodeWithText("Guardando…").assertExists(); assertEquals(idle, place())
        now = Now.Rec(Live("a", "entrante", 0, null), "Taller Ejemplo"); rule.waitForIdle()
        assertEquals(idle, place())
        rule.onAllNodes(hasContentDescription("Grabar nota de voz")).assertCountEquals(0) // one recording at a time
        rule.onNodeWithText("Taller Ejemplo").assertExists()
        button("Parar").performClick()
        now = Now.Play(192_000); rule.waitForIdle()
        assertEquals(idle, place())
        button("Escuchar").performClick(); button("Volver 10 segundos").performClick()
        assertEquals(listOf("record", "stop a", "toggle", "rewind"), did)
    }

    @Test fun whatStopsTheVoicesIsSaidWhereTheNameWas() {
        now = Now.Rec(Live("a", "voip", 0, null), null)
        show()
        val before = place()
        rule.onNodeWithText("Llamada por internet").assertExists()
        for ((p, text) in listOf(Pulse(65_000, silenced = true) to "No entra sonido", Pulse(65_000, earpiece = true) to "Pon el altavoz", Pulse(65_000, silenced = true, interrupted = true) to "Sin micrófono ahora")) {
            pulse.value = p; rule.waitForIdle()
            rule.onNodeWithText(text).assertExists(); rule.onNodeWithText("1:05").assertExists(); assertEquals(before, place())
        }
        now = Now.Rec(Live("a", "voip", 0, null, stopping = true), null); rule.waitForIdle()
        button("Parar").assertIsNotEnabled() // pressed once: it is closing
    }

    @Test fun theBarSaysTheMomentAndSeeksWhenTheFingerLifts() {
        now = Now.Play(0); player = PlayerUi(false, 0, 200_000)
        show()
        val bar = rule.onNodeWithContentDescription("Momento de la grabación")
        assertEquals("0:00 de 3:20", bar.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        bar.performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        assertEquals(listOf("seek 100000"), did); assertEquals("1:40 de 3:20", bar.fetchSemanticsNode().config[SemanticsProperties.StateDescription]) // and the player's new position is what the bar shows
        player = player.copy(playing = true); rule.waitForIdle(); button("Pausar").assertExists()
    }

    @Test fun beforeTheFileOpensTheKnownLengthIsShownAndWithNoneTheBarWaits() {
        now = Now.Play(192_000); show()
        val bar = rule.onNodeWithContentDescription("Momento de la grabación")
        assertEquals("0:00 de 3:12", bar.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        now = Now.Play(0); rule.waitForIdle(); bar.assertIsNotEnabled()
    }

    /** What changes ten times a second is read inside the dock: the screen that holds it is composed once. */
    @Test fun theClockAndTheLevelDoNotRedrawTheScreenAroundTheDock() {
        var around = 0
        now = Now.Rec(Live("a", "manual", 0, null), null)
        rule.setContent { AppTheme(false) { Page({ Dock(now, pulse, { player }, DockActions()) }) { SideEffect { around++ } } } }
        rule.waitForIdle(); val first = around
        repeat(20) { pulse.value = Pulse(it * 100L, it / 20f); rule.waitForIdle() }
        assertEquals(first, around)
    }
}
