package app.grabador

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.grabador.ui.AppTheme
import app.grabador.ui.LiveScreen
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The text of the recording in progress stays at its end, unless the reader has gone up to read something. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-port-xxhdpi")
class LiveScreenTest {
    @get:Rule val rule = createComposeRule()

    private fun lines(n: Int) = (1..n).joinToString("\n") { "[%02d:00] Frase número %d de una grabación a mano, sin nombres delante.".format(it, it) }

    @Test fun itFollowsTheEndUnlessTheReaderHasScrolledUp() {
        var text by mutableStateOf("")
        rule.setContent { AppTheme(false) { LiveScreen("Nota de voz", "manual", text, {}, {}) } }
        fun shows(n: Int) = rule.onAllNodesWithText("Frase número $n de", substring = true).fetchSemanticsNodes().isNotEmpty()
        fun end(n: Int) { rule.onNodeWithText("Frase número $n de", substring = true).assertIsDisplayed() }
        text = lines(30); rule.waitForIdle(); end(30)
        text = lines(31) + "\n[32:00] ~ y la"; rule.waitForIdle(); rule.onNodeWithText("y la▌", substring = true).assertIsDisplayed()
        text = lines(40); rule.waitForIdle(); end(40)
        rule.onNodeWithTag("live").performTouchInput { swipeDown() }; rule.waitForIdle()
        text = lines(50); rule.waitForIdle(); assertFalse(shows(50))
        repeat(6) { rule.onNodeWithTag("live").performTouchInput { swipeUp() }; rule.waitForIdle() }
        end(50)
        text = lines(60); rule.waitForIdle(); end(60)
    }
}
