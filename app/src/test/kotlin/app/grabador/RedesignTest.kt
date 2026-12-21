package app.grabador

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.grabador.ui.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.21.0: what TalkBack hears and what each new control does (the FAB, the live bar, a row's long press, a script line, the detail's menu). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h900dp-port-xxhdpi")
class RedesignTest {
    @get:Rule val rule = createComposeRule()

    private val row = Item(android.net.Uri.parse("content://media/external/audio/media/1"), java.time.LocalDateTime.now(), "entrante", "+34600000000", 192_000, Up.Done, name = "r1")

    @Test fun grabarIsTheFloatingButtonAndGivesWayToTheLiveBarsParar() {
        var started = 0; var stopped: String? = null
        val live = mutableStateOf<Live?>(null)
        rule.setContent { AppTheme(false) { HomeScreen(HomeState(live.value, items = listOf(row)), HomeActions(start = { started++ }, stop = { stopped = it })) } }
        rule.onNode(hasContentDescription("Grabar") and hasClickAction()).performClick(); assertEquals(1, started)
        live.value = Live("a", "entrante", 0, "+34600000000")
        rule.waitForIdle()
        assertEquals(0, rule.onAllNodes(hasContentDescription("Grabar") and hasClickAction()).fetchSemanticsNodes().size) // one recording at a time
        rule.onNodeWithText("Grabando llamada").assertExists()
        rule.onNodeWithContentDescription("Nivel del micrófono").assertExists()
        rule.onNode(hasText("Parar") and hasClickAction()).performClick(); assertEquals("a", stopped)
    }

    @Test fun aLongPressOnARowOffersSharingItsAudio() {
        var shared: String? = null
        rule.setContent { AppTheme(false) { HomeScreen(HomeState(null, items = listOf(row)), HomeActions(share = { shared = it.name })) } }
        val node = rule.onNode(hasText("+34 600 000 000", substring = true).and(hasClickAction()).or(hasAnyDescendant(hasText("+34 600 000 000", substring = true)).and(hasClickAction())))
        assertEquals("Acciones de la grabación", node.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnLongClick)?.label)
        node.performTouchInput { longClick() }
        rule.onNodeWithText("Compartir audio").performClick(); assertEquals("r1", shared)
    }

    @Test fun aScriptLineSaysAndPlaysFromItsTime() {
        var at: Long? = null
        val text = "[00:00] Operadora: Buenas tardes.\n[00:09] Tú: Hola."
        rule.setContent { AppTheme(false) { DetailScreen(row, text, null, { PlayerUi() }, DetailActions(jump = { at = it })) } }
        rule.onNodeWithText("Operadora").assertExists()
        val line = rule.onNode(hasClickAction() and hasAnyDescendant(hasText("Hola.")), useUnmergedTree = true)
        assertEquals("Reproducir desde 0:09", line.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.label)
        line.performClick(); assertEquals(9_000L, at)
    }

    @Test fun theDetailMenuHoldsRedoAndDeleteAndTheChipsTakeTheTextOut() {
        var redo = 0; var copied = 0
        rule.setContent { AppTheme(false) { DetailScreen(row, "hola", null, { PlayerUi() }, DetailActions(redo = { redo++ }, copy = { copied++ })) } }
        rule.onNodeWithText("Copiar texto").performClick(); assertEquals(1, copied)
        rule.onNodeWithContentDescription("Más opciones").performClick()
        rule.onNodeWithText("Borrar grabación").assertExists()
        rule.onNodeWithText("Volver a transcribir").performClick(); assertEquals(1, redo)
        // the screen's title is a heading for TalkBack
        assertEquals(1, rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and hasText("+34 600 000 000")).fetchSemanticsNodes().size)
    }
}
