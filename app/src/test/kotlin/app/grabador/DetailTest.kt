package app.grabador

import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.grabador.ui.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** One recording: what was agreed, what was said, the moment being heard, and its two menus. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-port-xxhdpi")
class DetailTest {
    @get:Rule val rule = createComposeRule()
    private val did = mutableListOf<String>()
    private var player by mutableStateOf<PlayerUi?>(null)
    private var script by mutableStateOf<Script?>(Script(Sample.TEXT))
    private val agreed = Sample.workshop.copy(points = Sample.points)
    private val actions = DetailActions({ did += "back" }, { did += "listen $it" }, { did += "person" }, { did += "contact" }, { did += "copy" }, { did += "audio" }, { did += "text" }, { did += "agreed" }, { did += "redo" }, { did += "delete noCopy=$it" })

    private fun show(r: Item = agreed, a: DetailActions = actions, backup: Boolean = true) = rule.setContent { AppTheme(false) { DetailScreen(r, script, Sample.ME, backup, Sample.today, { player }, {}, a) } }
    private fun count(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().size
    private fun menu(button: String): List<String> {
        rule.onNodeWithContentDescription(button).performClick()
        return rule.onAllNodes(hasAnyAncestor(isPopup()) and hasClickAction()).fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].first().text }
    }
    private fun choose(button: String, item: String) { menu(button); rule.onNode(hasText(item) and hasAnyAncestor(isPopup())).performClick() }

    @Test fun theProvisionalTextShowsMarkedAndCannotBeSharedAsTheText() {
        script = Script(null, "lo que oyó el motor del servidor")
        show(agreed.copy(points = emptyList(), tx = TxState.Running))
        rule.onNodeWithText("lo que oyó el motor del servidor").assertIsDisplayed()
        rule.onNodeWithText("Texto provisional. Tiene fallos: Gemini lo está mejorando.").assertExists()
        assertEquals(0, count("Preparando el texto… Aparecerá aquí solo."))
        assertEquals(listOf("El audio"), menu("Compartir"))
    }

    @Test fun withoutAKeyTheProvisionalNoteDoesNotPromiseGemini() {
        script = Script(null, "lo que oyó el motor del servidor")
        show(agreed.copy(points = emptyList(), tx = TxState.Key))
        rule.onNodeWithText("Texto provisional. Tiene fallos. Para mejorarlo falta una clave: añádela en Ajustes, Avanzado.").assertExists()
        assertEquals(0, count("Texto provisional. Tiene fallos: Gemini lo está mejorando."))
    }

    @Test fun whatWasAgreedComesFirstAndEachPointPlaysItsMoment() {
        show()
        rule.onNode(hasText("Pagar 180 €") and hasClickAction()).assertTextContains("1:24").performClick()
        rule.onNode(hasText("¡Qué bien! ¿Cuándo puedo ir a por él?") and hasClickAction()).assertTextContains("Tú").performClick() // the own name never shows
        assertEquals(listOf("listen 84000", "listen 12000"), did); assertEquals(0, count(Sample.ME))
        val turn = rule.onNode(hasText("¡Qué bien! ¿Cuándo puedo ir a por él?") and hasClickAction()).fetchSemanticsNode().config
        assertEquals("Escuchar desde 0:12", turn.getOrNull(SemanticsActions.OnClick)?.label) // what TalkBack offers
        assertTrue(rule.onNodeWithText("Lo acordado").fetchSemanticsNode().config.contains(SemanticsProperties.Heading))
    }

    /** The points come from the background, over the first turn: at the top they show, further down nothing moves. */
    @Test fun pointsThatArriveShowAtTheTopAndMoveNothingFurtherDown() {
        var r by mutableStateOf(agreed.copy(points = emptyList()))
        script = Script((0 until 40).joinToString("\n") { "[%02d:00] Ana: Frase %d".format(it, it) })
        rule.setContent { AppTheme(false) { DetailScreen(r, script, "", true, Sample.today, { null }, {}, DetailActions()) } }
        r = agreed; rule.waitForIdle()
        rule.onNodeWithText("Lo acordado").assertIsDisplayed(); rule.onNodeWithText("Recoger el coche").assertIsDisplayed()
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        fun turns() = rule.onAllNodesWithText("Frase", substring = true).fetchSemanticsNodes().map { it.boundsInRoot.top to it.config[SemanticsProperties.Text].last().text }
        val before = turns()
        r = agreed.copy(points = Sample.points.take(1)); rule.waitForIdle(); assertEquals(before, turns())
        r = agreed.copy(points = emptyList()); rule.waitForIdle(); assertEquals(before, turns())
    }

    @Test fun withNothingAgreedThereIsNoEmptyBlock() {
        show(agreed.copy(points = emptyList()))
        assertEquals(0, count("Lo acordado")); assertEquals(1, count("La conversación"))
        assertEquals(listOf("El texto", "El audio"), menu("Compartir"))
    }

    @Test fun theTurnBeingHeardIsMarkedAndTheListFollowsItUntilThePersonScrolls() {
        show()
        fun heard() = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Sonando")).fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].last().text }
        assertEquals(emptyList<String>(), heard())
        player = PlayerUi(true, 170_500, 192_000); rule.waitForIdle()
        assertEquals(listOf("Gracias. Hasta el jueves."), heard()) // it was under the edge
        val list = rule.onNode(hasScrollToIndexAction())
        list.performTouchInput { repeat(3) { swipeDown() } }; rule.waitForIdle()
        assertEquals(1, count("Lo acordado"))
        player = PlayerUi(true, 171_000, 192_000); rule.waitForIdle(); player = PlayerUi(true, 145_000, 192_000); rule.waitForIdle()
        assertEquals(1, count("Lo acordado")); assertEquals(emptyList<String>(), heard()) // the person is reading something else
        rule.onNode(hasText("Pagar 180 €") and hasClickAction()).performClick()
        player = PlayerUi(true, 84_000, 192_000); rule.waitForIdle()
        assertEquals(listOf("Son 180 euros. Se paga al recoger el coche."), heard()) // a tap takes it up again
    }

    @Test fun theMenusHoldWhatCanBeDoneAndNothingElse() {
        show()
        assertEquals(listOf("Lo acordado", "El texto", "El audio"), menu("Compartir"))
        rule.onNode(hasText("El audio") and hasAnyAncestor(isPopup())).performClick()
        assertEquals(listOf("Todas las llamadas con Taller Ejemplo", "Copiar texto", "Volver a transcribir", "Detalles", "Borrar"), menu("Más opciones"))
        rule.onNodeWithText("Volver a transcribir").performClick()
        choose("Más opciones", "Todas las llamadas con Taller Ejemplo"); choose("Más opciones", "Copiar texto"); choose("Compartir", "Lo acordado"); choose("Compartir", "El texto")
        assertEquals(listOf("audio", "redo", "person", "copy", "agreed", "text"), did)
    }

    @Test fun aNumberWithoutAContactKeepsItInSightAndCanBeSaved() {
        show(agreed.copy(who = null, caller = "Banco Ejemplo (tarjetas)", number = "+34915000001"))
        rule.onNodeWithText("Banco Ejemplo (tarjetas)").assertExists(); rule.onNodeWithText("915 000 001 · hoy, 14:32").assertExists()
        assertEquals(listOf("Todas las llamadas con Banco Ejemplo (tarjetas)", "Guardar en contactos"), menu("Más opciones").take(2))
        rule.onNodeWithText("Guardar en contactos").performClick(); assertEquals(listOf("contact"), did)
    }

    @Test fun aTextBeingMadeAgainCannotBeAskedTwice() {
        show(agreed.copy(redo = true))
        menu("Más opciones"); rule.onNodeWithText("Volviendo a transcribir…").assertIsNotEnabled()
    }

    @Test fun aNewTextThatDidNotComeOutWellIsTold() {
        val told = "Se volvió a transcribir, pero el texto nuevo no salió bien. Se queda el de antes."
        var r by mutableStateOf(agreed)
        rule.setContent { AppTheme(false) { DetailScreen(r, script, Sample.ME, true, Sample.today, { null }, {}, DetailActions()) } }
        assertEquals(0, count(told))
        r = agreed.copy(redoFailed = true); rule.waitForIdle(); assertEquals(1, count(told))
    }

    @Test fun withoutATextItSaysWhyInOneSentence() {
        script = Script(null)
        var r by mutableStateOf(Sample.writing)
        rule.setContent { AppTheme(false) { DetailScreen(r, script, "", false, Sample.today, { null }, {}, DetailActions()) } }
        rule.onNodeWithText("Preparando el texto… Aparecerá aquí solo.").assertExists()
        r = r.copy(tx = TxState.Key); rule.waitForIdle(); rule.onNodeWithText("hace falta una clave", substring = true).assertExists()
        r = r.copy(silent = SILENT_ALL); rule.waitForIdle(); rule.onNodeWithText("No se oye nada", substring = true).assertExists()
        assertEquals(listOf("Detalles", "Borrar"), menu("Más opciones")) // a note has nobody to look for, and there is no text to copy
    }

    /** While a call is being recorded nothing plays: its sound would be in the recording. */
    @Test fun nothingPlaysOverARecording() {
        show(a = DetailActions(listen = null))
        assertNull(rule.onNodeWithText("Pagar 180 €").fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick))
    }

    // --- deleting ---

    @Test fun aRecordingWhoseUploadFailedIsDeletedAfterAClearWarning() {
        show(agreed.copy(up = Up.Failed("HTTP 500")))
        choose("Más opciones", "Borrar")
        rule.onNodeWithText("¿Borrarla sin tener copia?").assertExists(); rule.onNodeWithText("no se podrá recuperar", substring = true).assertExists()
        rule.onNodeWithText("Cancelar").performClick(); assertEquals(emptyList<String>(), did)
        choose("Más opciones", "Borrar"); rule.onNodeWithText("Borrar para siempre").performClick()
        assertEquals(listOf("delete noCopy=true"), did)
    }

    @Test fun oneBeingTurnedIntoTextIsNotDeleted() {
        show(agreed.copy(tx = TxState.Running))
        choose("Más opciones", "Borrar")
        rule.onNodeWithText("Todavía no se puede borrar").assertExists(); rule.onNodeWithText("Vale").performClick()
        assertEquals(emptyList<String>(), did)
    }

    @Test fun theDetailsSayNothingOfAServerWithoutOne() {
        show(backup = false)
        choose("Más opciones", "Detalles")
        rule.onNodeWithText("Duración").assertExists(); assertEquals(0, count("Copia"))
    }
}
