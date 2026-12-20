package app.grabador

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import app.grabador.ui.AppTheme
import app.grabador.ui.HomeActions
import app.grabador.ui.HomeScreen
import app.grabador.ui.HomeState
import app.grabador.ui.Item
import app.grabador.ui.PlayerActions
import app.grabador.ui.PlayerBar
import app.grabador.ui.PlayerUi
import app.grabador.ui.Playing
import app.grabador.ui.Server
import app.grabador.ui.ServerKind
import app.grabador.ui.Up
import app.grabador.ui.skipTo
import app.grabador.ui.speedText
import app.grabador.ui.stampSeeks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The player: a bar to drag, back/forward 10 s, pause/resume, in the list and in the detail; a tap on a stamp of the text seeks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h900dp-port-xxhdpi")
class PlayerTest {
    @get:Rule val rule = createComposeRule()

    private fun count(d: String) = rule.onAllNodes(hasContentDescription(d)).fetchSemanticsNodes().size
    private fun texts(t: String) = rule.onAllNodes(hasText(t, substring = true)).fetchSemanticsNodes().size

    @Test fun skippingNeverLeavesTheRecording() {
        assertEquals(40_000L, skipTo(30_000, 10_000, 200_000)); assertEquals(20_000L, skipTo(30_000, -10_000, 200_000))
        assertEquals(0L, skipTo(4_000, -10_000, 200_000)); assertEquals(200_000L, skipTo(195_000, 10_000, 200_000)); assertEquals(0L, skipTo(0, 10_000, 0))
    }

    /** The poll writes a new PlayerUi every 200 ms while playing: an unchanged one must be equal, so the screen does not redraw for nothing. */
    @Test fun anUnchangedPlayerStateIsEqual() {
        assertEquals(PlayerUi(true, 42_000, 192_000), PlayerUi(true, 42_000, 192_000)); assertTrue(PlayerUi(true, 42_000, 192_000) != PlayerUi(false, 42_000, 192_000))
    }

    @Test fun everyStampOfTheTextPointsAtItsSecond() {
        val text = "[00:05] hola\n[01:30] adiós [74:12] y [1:2] no [12:60] tampoco"
        assertEquals(listOf(5_000L, 90_000L, 74 * 60_000L + 12_000L), stampSeeks(text).map { it.second })
        assertEquals(listOf("[00:05]", "[01:30]", "[74:12]"), stampSeeks(text).map { (r, _) -> text.substring(r.first, r.last + 1) })
        assertTrue(stampSeeks("sin marcas, 12:30 sin corchetes").isEmpty())
    }

    @Test fun theBarShowsTheTimeAndEveryButtonDoesItsJob() {
        var toggled = 0; val skips = mutableListOf<Long>()
        rule.setContent { AppTheme(false) { PlayerBar(PlayerUi(true, 42_000, 192_000), 0, PlayerActions(toggle = { toggled++ }, skip = { skips += it })) } }
        assertEquals(1, texts("0:42 / 3:12"))
        rule.onNodeWithContentDescription("Pausa").performClick(); assertEquals(1, toggled)
        rule.onNodeWithContentDescription("Retroceder 10 segundos").performClick(); rule.onNodeWithContentDescription("Adelantar 10 segundos").performClick()
        assertEquals(listOf(-10_000L, 10_000L), skips)
    }

    @Test fun theSpeedButtonSaysTheSpeedAndAsksForTheNextOne() {
        var asked = 0
        rule.setContent { AppTheme(false) { PlayerBar(PlayerUi(true, 0, 60_000, 1.5f), 0, PlayerActions(speed = { asked++ })) } }
        assertEquals(1, texts("1,5×"))
        rule.onNodeWithContentDescription("Velocidad de reproducción 1,5×").performClick(); assertEquals(1, asked)
        assertEquals(listOf("1×", "1,5×", "2×"), listOf(1f, 1.5f, 2f).map(::speedText))
    }

    @Test fun pausedShowsPlayAndDraggingTheBarSeeksWhenTheFingerLifts() {
        val seeks = mutableListOf<Long>()
        val at = androidx.compose.runtime.mutableLongStateOf(0L)
        rule.setContent { AppTheme(false) { PlayerBar(PlayerUi(false, at.longValue, 200_000), 0, PlayerActions(seek = { seeks += it; at.longValue = it })) } }
        assertEquals(1, count("Reproducir")); assertEquals(0, count("Pausa"))
        rule.onNodeWithContentDescription("Posición en la grabación").performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        assertEquals(listOf(100_000L), seeks)
        assertEquals(1, texts("1:40 / 3:20")) // and the player's new position is what the bar shows
    }

    @Test fun withNoLengthYetTheBarWaitsDisabled() {
        rule.setContent { AppTheme(false) { PlayerBar(PlayerUi(), 0, PlayerActions()) } }
        rule.onNodeWithContentDescription("Posición en la grabación").assertIsNotEnabled()
        assertEquals(1, texts("0:00 / 0:00"))
    }

    private var n = 0
    private fun row() = Item(android.net.Uri.parse("content://media/external/audio/media/${++n}"), java.time.LocalDateTime.now(), "manual", null, 192_000, Up.Done, name = "r$n")

    @Test fun theListPinsAPlayerBarOnlyWhileARecordingIsLoadedAndItsRowSaysPause() {
        val a = row(); val b = row(); var closed = 0; var played: String? = null
        rule.setContent { AppTheme(false) { HomeScreen(HomeState(null, server = Server(ServerKind.Ok), items = listOf(a, b), playing = Playing(a.name, PlayerUi(true, 42_000, 192_000))), HomeActions(closePlayer = { closed++ }, play = { played = it.name })) } }
        assertEquals(1, texts("0:42 / 3:12"))
        assertEquals(2, count("Pausa")) // the bar's button and the playing row's
        assertEquals(1, count("Reproducir")) // the other row
        rule.onNodeWithContentDescription("Cerrar el reproductor").performClick(); assertEquals(1, closed)
        rule.onAllNodes(hasContentDescription("Reproducir"))[0].performClick(); assertEquals(b.name, played)
    }

    @Test fun withoutARecordingLoadedThereIsNoBar() {
        val a = row()
        rule.setContent { AppTheme(false) { HomeScreen(HomeState(null, server = Server(ServerKind.Ok), items = listOf(a)), HomeActions()) } }
        assertEquals(0, texts(" / ")); assertEquals(0, count("Cerrar el reproductor")); assertEquals(1, count("Reproducir"))
    }
}
