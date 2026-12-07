package app.grabador

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.grabador.ui.AppTheme
import app.grabador.ui.HomeActions
import app.grabador.ui.HomeScreen
import app.grabador.ui.HomeState
import app.grabador.ui.Item
import app.grabador.ui.Server
import app.grabador.ui.ServerKind
import app.grabador.ui.Up
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The main screen's search field: what typing does to the screen around it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h900dp-port-xxhdpi")
class HomeTest {
    @get:Rule val rule = createComposeRule()

    private var n = 0
    private fun row() = Item(android.net.Uri.parse("content://media/external/audio/media/${++n}"), java.time.LocalDateTime.now(), "manual", null, 192_000, Up.Done, name = "r$n")

    /** The field sits in a list whose items before it come and go (the status line is hidden while searching): it must stay the same field, or the keyboard closes on the first key. */
    @Test fun theSearchFieldKeepsItsFocusWhileTheListSwitchesToResults() {
        val all = listOf(row(), row())
        var query by mutableStateOf("")
        rule.setContent {
            AppTheme(false) {
                HomeScreen(
                    HomeState(null, server = Server(ServerKind.Ok), items = all, query = query, results = if (query.isBlank()) null else all.take(1)),
                    HomeActions(search = { query = it }),
                )
            }
        }
        val field = rule.onNode(hasSetTextAction())
        field.performClick()
        for (key in "hol") {
            field.performTextInput(key.toString())
            rule.waitForIdle()
            field.assertIsFocused()
        }
        rule.runOnIdle { assert(query == "hol") { "typed text lost: '$query'" } }
        rule.onNodeWithText("hol").assertIsFocused()
    }
}
