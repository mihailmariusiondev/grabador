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
import org.robolectric.shadows.ShadowContentResolver
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.onAllNodesWithTag
import app.grabador.ui.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The main screen's search field: what typing does to the screen around it. */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h900dp-port-xxhdpi")
class HomeTest {
    @get:Rule val rule = createComposeRule()

    private var n = 0
    private fun row() = Item(android.net.Uri.parse("content://media/external/audio/media/${++n}"), java.time.LocalDateTime.now(), "manual", null, 192_000, Up.Done, name = "r$n")

    @Composable
    private fun Home(items: List<Item>, query: String = "", found: List<Found>? = null, issue: Issue? = null, search: (String) -> Unit = {}, listen: (Item, Moment) -> Unit = { _, _ -> }, open: (Item) -> Unit = {}) =
        AppTheme(false) { HomeScreen(items, query, found, issue, Sample.today, "", {}, search, {}, {}, open, listen) }

    /** The title, the notice and the list change while typing: the field must stay the same one, or the keyboard closes on the first key. */
    @Test fun theSearchFieldKeepsItsFocusWhileTheListSwitchesToResults() {
        var query by mutableStateOf("")
        rule.setContent { Home(Sample.items, query, if (query.isBlank()) null else emptyList(), search = { query = it }) }
        val field = rule.onNode(hasSetTextAction())
        field.performClick()
        for (key in "hol") {
            field.performTextInput(key.toString())
            rule.waitForIdle()
            field.assertIsFocused()
        }
        rule.runOnIdle { assertEquals("hol", query) }
    }

    /** A call from a number the phone has a name for shows the name; without one, the number. */
    @Test fun aRowShowsTheContactNameOrElseTheNumber() {
        rule.setContent { Home(listOf(row().copy(kind = "entrante", number = "+34612345678", who = "Ana Gómez"), row().copy(kind = "entrante", number = "+34915123456"))) }
        rule.onAllNodes(hasText("Ana Gómez")).assertCountEquals(1)
        rule.onAllNodes(hasText("+34 915 123 456")).assertCountEquals(1)
    }

    /** A number with no contact goes by who its newest call says it is, in all its rows; a saved contact always wins, and nobody else is touched. */
    @Test fun aNumberWithoutAContactTakesItsNameFromItsNewestCall() {
        val day = java.time.LocalDateTime.of(2026, 12, 1, 10, 0)
        fun call(name: String, daysAgo: Long, number: String?, who: String? = null, kind: String = "entrante") = Item(android.net.Uri.parse("content://x/$name"), day.minusDays(daysAgo), kind, number, 0, Up.Done, name, who = who)
        val said = mapOf("old" to "Banco Viejo", "new" to "Banco Ejemplo (tarjetas)", "saved" to "Otro", "app" to "Alguien")
        val got = named(listOf(call("old", 5, "+34915000001"), call("new", 2, "915000001"), call("newest", 0, "+34915000001"), call("saved", 0, "+34915000002", "Ana Ejemplo"), call("app", 0, "WhatsApp", kind = "voip"), call("hidden", 0, null), call("other", 0, "+34915000003")), said::get).associateBy { it.name }
        for (n in listOf("old", "new", "newest")) assertEquals(n, "Banco Ejemplo (tarjetas)", got[n]!!.caller)
        for (n in listOf("saved", "app", "hidden", "other")) assertEquals(n, null, got[n]!!.caller)
        assertEquals("Banco Ejemplo", Caller("Banco Ejemplo", "").label)
        rule.setContent { Home(listOf(got["new"]!!, got["saved"]!!)) }
        fun spoken(name: String) = rule.onNode(hasText(name)).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        assertEquals("Te llamó, sin guardar", spoken("Banco Ejemplo (tarjetas)")); assertEquals("Te llamó", spoken("Ana Ejemplo"))
    }

    @Test fun savingAContactOpensThePhonesOwnScreenFilledIn() {
        val i = newContact("Banco Ejemplo (tarjetas)", "+34915000001")
        assertEquals(android.content.Intent.ACTION_INSERT, i.action); assertEquals(android.provider.ContactsContract.Contacts.CONTENT_URI, i.data)
        assertEquals("Banco Ejemplo (tarjetas)", i.getStringExtra(android.provider.ContactsContract.Intents.Insert.NAME)); assertEquals("+34915000001", i.getStringExtra(android.provider.ContactsContract.Intents.Insert.PHONE))
    }

    /** One sentence, in the order it is read, and one action; a recording that was never made only informs. */
    @Test fun talkBackHearsARowAsOneSentenceWithOneAction() {
        var opened: String? = null
        rule.setContent { Home(listOf(Sample.workshop, Sample.odd[1])) { opened = it.name } }
        val rows = rule.onAllNodesWithTag("row")
        rows.assertCountEquals(2)
        val c = rows[0].fetchSemanticsNode().config
        assertEquals("Te llamó", c[SemanticsProperties.ContentDescription].single())
        assertEquals(listOf("Taller Ejemplo", "14:32", "Jueves 10:00 · Recoger el coche"), c[SemanticsProperties.Text].map { it.text })
        assertEquals("Abrir", c[SemanticsActions.OnClick].label); assertEquals(false, c.contains(SemanticsActions.OnLongClick))
        rows[0].performClick(); assertEquals(Sample.workshop.name, opened)
        assertEquals(false, rows[1].fetchSemanticsNode().config.contains(SemanticsActions.OnClick))
    }

    /** What the background does to a row is only its words: every row keeps the height it had, so nothing under it moves. */
    @Test fun noStateOfARecordingChangesTheHeightOfItsRow() {
        val states = listOf(Sample.writing, Sample.writing.copy(tx = TxState.Running), Sample.writing.copy(tx = TxState.Key), Sample.note, Sample.note.copy(words = null), Sample.note.copy(silent = SILENT_ALL), Sample.note.copy(points = Sample.points), Sample.note.copy(up = Up.Failed("x")), Sample.note.copy(up = Up.Conflict, redo = true))
        var one by mutableStateOf(states[0])
        var issue by mutableStateOf<Issue?>(null)
        rule.setContent { Home(listOf(one, Sample.workshop), issue = issue) }
        val before = rule.onAllNodesWithTag("row").fetchSemanticsNodes().map { it.boundsInRoot }
        for (s in states) { one = s; rule.waitForIdle(); assertEquals("$s", before, rule.onAllNodesWithTag("row").fetchSemanticsNodes().map { it.boundsInRoot }) }
        for (i in Issue.entries) { issue = i; rule.waitForIdle(); assertEquals("$i", before, rule.onAllNodesWithTag("row").fetchSemanticsNodes().map { it.boundsInRoot }) } // nor does a notice
    }

    /** A list keeps its place by its rows, so the first call of a day would land out of sight, over the top. Further down, nothing moves. */
    @Test fun aNewRecordingShowsAtTheTopAndMovesNothingFurtherDown() {
        var items by mutableStateOf(Sample.items.drop(3) + (1..20).map { Sample.rec(Sample.today.minusDays(9L + it), 9, 0, "manual", null, 5, words = "Nota $it") })
        rule.setContent { Home(items) }
        items = listOf(Sample.workshop) + items; rule.waitForIdle()
        rule.onNodeWithText("Hoy").assertIsDisplayed(); rule.onNodeWithText("Taller Ejemplo").assertIsDisplayed()
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        fun rows() = rule.onAllNodesWithTag("row").fetchSemanticsNodes().map { it.boundsInRoot.top to it.config[SemanticsProperties.Text][1].text }
        val before = rows()
        items = listOf(Sample.insurer) + items; rule.waitForIdle()
        assertEquals(before, rows())
    }

    @Test fun everyNoticeIsOneSentenceWithTheOneButtonThatFixesIt() {
        var issue by mutableStateOf(Issue.Calls); val fixed = mutableListOf<Issue>()
        rule.setContent { AppTheme(false) { HomeScreen(Sample.items, "", null, issue, Sample.today, "", {}, {}, {}, { fixed += it }, {}, { _, _ -> }) } }
        for ((i, button) in listOf(Issue.Calls to "Activar", Issue.LowSpace to "Liberar", Issue.SideWifi to "Ir a wifi", Issue.SideStart to "Activar", Issue.SideStep to "Revisar", Issue.NoKeys to "Añadir", Issue.KeyRefused to "Cambiar", Issue.Password to "Corregir", Issue.ServerSilent to "Revisar", Issue.Languages to "Elegir")) {
            issue = i; rule.waitForIdle()
            rule.onNode(hasText(button) and hasClickAction()).performClick()
        }
        assertEquals(Issue.entries, fixed)
    }

    @Test fun aSearchCountsTheMomentsAndEachOnePlaysItsOwn() {
        val moments = moments(turns(Sample.TEXT), "jueves"); val heard = mutableListOf<Long?>()
        rule.setContent { Home(Sample.items, "jueves", listOf(Found(Sample.workshop, moments)), listen = { _, m -> heard += m.ms }) }
        rule.onNodeWithText("4 resultados").assertExists(); rule.onNodeWithText("Taller Ejemplo, hoy 14:32").assertExists()
        rule.onNode(hasText("Entonces quedamos el jueves a las diez.") and hasClickAction()).performClick()
        assertEquals(listOf<Long?>(52_000), heard)
    }

    @Test fun aRecordingFullOfHitsShowsTheFirstOnesAndCountsThemAll() {
        rule.setContent { Home(Sample.items, "vale", listOf(Found(Sample.workshop, (0 until 50).map { Moment(it * 1000L, null, "Vale $it") }))) }
        rule.onNodeWithText("50 resultados").assertExists()
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(21)
        rule.onNodeWithText("Vale 19").assertExists(); rule.onNodeWithText("y 30 más").assertIsDisplayed()
    }

    /** The same phone in any format has one key; its newest call's name wins; blank names and short junk are ignored. */
    @Test fun namesAreKeyedByTheLastNineDigitsAndTheNewestCallWins() {
        assertEquals(numberKey("+34 915 123 456"), numberKey("915123456")); assertEquals(numberKey("0034915123456"), numberKey("915123456"))
        val names = namesByNumber(listOf("+34915123456" to "Taller", "915123456" to "Taller viejo", "+34612345678" to " ", null to "x", "123" to "corto"))
        assertEquals(mapOf(numberKey("915123456") to "Taller"), names)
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

    /** Dialled again within two minutes: the first call was in the log before the second began. */
    @Test fun theRowOfAnEarlierCallIsNotThisCall() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val start = 1_000_000_000_000L
        var columns = arrayOf(CallLog.Calls._ID, CallLog.Calls.LAST_MODIFIED, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE)
        val WRITTEN = "written"; var written = start + 20_000
        val rows = listOf(mapOf(CallLog.Calls.NUMBER to "+34600111222", CallLog.Calls.DATE to start - 50_000, CallLog.Calls.LAST_MODIFIED to start - 9_000), mapOf(CallLog.Calls.NUMBER to "+34600111333", CallLog.Calls.DATE to start - 800, CallLog.Calls.LAST_MODIFIED to WRITTEN))
        val log = object : ContentProvider() {
            override fun onCreate() = true
            override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor = (p ?: columns).let { c -> MatrixCursor(c).apply { rows.forEach { r -> addRow(c.map { r[it].let { v -> if (v == WRITTEN) written else v } ?: 2 }) } } }
            override fun getType(u: Uri) = null
            override fun insert(u: Uri, v: ContentValues?) = null
            override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
            override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
        }
        ShadowContentResolver.registerProviderInternal(CallLog.AUTHORITY, log)
        fun numbers() = callCandidates(Library.callRows(app, start), "saliente", start).map { it.number }
        assertEquals(listOf("+34600111333"), numbers())
        for (w in listOf(0L, start - 60_000)) { written = w; assertEquals("written $w", listOf("+34600111333"), numbers()) } // the column is there and empty, or the clock was set back during the call: not known to be earlier
        written = start + 20_000
        columns = columns.filter { it != CallLog.Calls.LAST_MODIFIED }.toTypedArray(); assertEquals(2, numbers().size) // a phone that lacks the column: as before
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
