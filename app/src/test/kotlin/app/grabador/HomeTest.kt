package app.grabador

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CallLog
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowContentResolver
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

    /** A call from a number the phone has a name for shows the name in the row (the number moves to the line under it); without a name, the number as before. */
    @Test fun aRowShowsTheContactNameAndKeepsTheNumberUnderIt() {
        val named = row().copy(kind = "entrante", number = "+34612345678", who = "Ana Gómez"); val plain = row().copy(kind = "entrante", number = "+34976123456")
        rule.setContent { AppTheme(false) { HomeScreen(HomeState(null, server = Server(ServerKind.Ok), items = listOf(named, plain)), HomeActions()) } }
        rule.onAllNodes(hasText("Ana Gómez")).assertCountEquals(1)
        rule.onAllNodes(hasText("+34 612 345 678", substring = true)).assertCountEquals(1) // under the name
        rule.onAllNodes(hasText("+34 976 123 456")).assertCountEquals(1) // the row without a name: the number is the title
    }

    /** The same phone in any format has one key; its newest call's name wins; blank names and short junk are ignored. */
    @Test fun namesAreKeyedByTheLastNineDigitsAndTheNewestCallWins() {
        assertEquals(numberKey("+34 976 123 456"), numberKey("976123456")); assertEquals(numberKey("0034976123456"), numberKey("976123456"))
        val names = namesByNumber(listOf("+34976123456" to "Taller", "976123456" to "Taller viejo", "+34612345678" to " ", null to "x", "123" to "corto"))
        assertEquals(mapOf(numberKey("976123456") to "Taller"), names)
    }

    /** The call log's cached names reach the list through the real query. */
    @Test fun theCallLogsCachedNamesAreRead() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val log = object : ContentProvider() {
            override fun onCreate() = true
            override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor = MatrixCursor(arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME)).apply { addRow(arrayOf("+34600111222", "Marta")) }
            override fun getType(u: Uri) = null
            override fun insert(u: Uri, v: ContentValues?) = null
            override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
            override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
        }
        ShadowContentResolver.registerProviderInternal(CallLog.AUTHORITY, log)
        assertEquals(mapOf(numberKey("600111222") to "Marta"), Library.contactNames(app))
    }

    /** The app's settings open only on a second refusal of a permission that Android will not ask about again: a first "no" (also a dismissed dialog on Android 11+, which leaves the explanation off too) never does. */
    @Test fun aPermissionRefusedTwiceAndNotAskableOpensTheAppSettings() {
        val mic = "android.permission.RECORD_AUDIO"
        assertEquals(false, blocked(mapOf(mic to false), { false }) { false }) // first refusal, even with the explanation off
        assertEquals(true, blocked(mapOf(mic to false), { true }) { false }) // refused before, refused again, not askable
        assertEquals(false, blocked(mapOf(mic to false), { true }) { true }) // refused before but asking again is still possible
        assertEquals(false, blocked(mapOf(mic to true), { true }) { false }) // granted
        val prefs = Prefs(ApplicationProvider.getApplicationContext())
        prefs.refused = setOf(mic); assertEquals(setOf(mic), prefs.refused)
    }
}
