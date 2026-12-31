package app.grabador

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import app.grabador.ui.*
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The invented phone every picture and screen test draws: a first of December with seven recordings. */
object Sample {
    val today: LocalDate = LocalDate.of(2026, 12, 1)
    private var n = 0
    fun rec(day: LocalDate, h: Int, m: Int, kind: String, who: String?, secs: Int, points: List<Point> = emptyList(), words: String? = null, tx: TxState = TxState.Done, number: String? = "+3491500000${n % 10}") = Item(
        Uri.parse("content://media/external/audio/media/${++n}"), LocalDateTime.of(day, java.time.LocalTime.of(h, m)), kind, if (kind == "manual") null else number, secs * 1000L, Up.Done, "r$n", tx, words = words, points = points, who = who,
        textUp = if (tx == TxState.Done) Up.Done else null, sizeBytes = secs * 8_000L, source = SOURCE_CALL,
    )
    private fun one(what: String, day: String = "") = listOf(Point(what, day, "", 0))
    val points = listOf(Point("Recoger el coche", "Jueves 3 de diciembre, 10:00", "", 52_000), Point("Pagar 180 €", "Al recoger el coche", "", 84_000), Point("Llevar la factura", "", "La antigua, el jueves", 130_000))
    val workshop = rec(today, 14, 32, "entrante", "Taller Ejemplo", 192, one("Recoger el coche", "Jueves 10:00"))
    val note = rec(today, 9, 40, "manual", null, 305, words = "Compra e ideas")
    val writing = note.copy(words = null, tx = TxState.Waiting, textUp = null)
    private val rest = listOf(
        rec(today.minusDays(1), 20, 12, "entrante", "Ana Ejemplo", 360, one("Cena", "Sábado 21:00")),
        rec(today.minusDays(1), 13, 2, "saliente", null, 47, words = "Número equivocado", number = "+34600001001"),
        rec(today.minusDays(1), 10, 15, "entrante", "Empresa Prueba", 1440, one("Segunda entrevista", "Lunes 11:30")),
        rec(LocalDate.of(2026, 11, 28), 9, 20, "saliente", "Clínica Muestra", 240, one("Nueva cita", "12 de enero, 9:15")),
    )
    val insurer = rec(today, 11, 5, "saliente", "Seguros Muestra", 720, one("Te responden", "Antes del 15 de enero"))
    val items = listOf(workshop, insurer, writing) + rest
    val quiet = listOf(workshop, insurer, note) + rest
    val odd = listOf(
        rec(today, 12, 10, "entrante", null, 64, number = null).copy(silent = SILENT_ALL),
        Item(null, LocalDateTime.of(today, java.time.LocalTime.of(11, 0)), "manual", null, 0, Up.Pending, failWhy = "mic"),
        rec(today, 10, 30, "saliente", "Un nombre de contacto bastante largo", 64, one("Mandar el contrato firmado", "Antes del 15 de enero")),
        rec(today, 10, 0, "voip", null, 64, words = "Hola, ¿me oyes bien? Te llamo por lo del viernes, que al final no puedo.", number = "WhatsApp"),
        rec(today, 9, 30, "entrante", null, 64, one("Mandar el DNI", "Hoy")).copy(caller = "Banco Ejemplo (tarjetas)"),
        rec(today, 9, 0, "llamada", null, 64, tx = TxState.Key, number = null),
        rec(today, 8, 0, "manual", null, 64),
    )
    const val TEXT = """[00:00] Taller Ejemplo: Buenas tardes, le llamo de Taller Ejemplo. Su coche ya está listo.
[00:12] Persona Ejemplo: ¡Qué bien! ¿Cuándo puedo ir a por él?
[00:21] Taller Ejemplo: Esta semana, cuando quiera. ¿Le viene bien el jueves?
[00:34] Persona Ejemplo: Sí, el jueves por la mañana me va bien.
[00:52] Taller Ejemplo: Entonces quedamos el jueves a las diez.
[01:09] Persona Ejemplo: Perfecto. ¿Cuánto es al final?
[01:24] Taller Ejemplo: Son 180 euros. Se paga al recoger el coche.
[01:41] Persona Ejemplo: Muy bien. ¿Tengo que llevar algo?
[02:10] Taller Ejemplo: Sí, traiga la factura antigua, por favor.
[02:24] Persona Ejemplo: De acuerdo, la busco y la llevo.
[02:50] Taller Ejemplo: Gracias. Hasta el jueves."""
    const val ME = "Persona Ejemplo"
    val OLD = "Hola, buenas tardes, te llamo del taller, el coche ya está listo, puedes pasar el jueves a las diez. Si no puedes el jueves, el viernes por la mañana también tenemos hueco. " +
        "Vale, perfecto, el jueves a las diez entonces. ¿Tengo que llevar alguna cosa? Sí, trae la factura antigua, que la necesitamos para la garantía. Muy bien, la busco esta tarde y la llevo. Gracias, hasta luego. Hasta el jueves."
    val all = perms(true, true, true, true, true, true, true)
    val call = Live("a", "entrante", 0, "+34915000001")
}

private var bars: () -> Unit = {}

/** One phone screen as the person sees it: the system's bars (real insets, drawn on top) and, while typing, a keyboard. */
@Composable
fun Phone(clock: String = "14:41", keyboard: Boolean = false, content: @Composable () -> Unit) {
    val view = LocalView.current
    val px = LocalDensity.current.density
    SideEffect { bars = { // given once the screen listens for them: Robolectric's own are empty
        fun type(t: Int, top: Int = 0, bottom: Int = 0) = t to Insets.of(0, (top * px).toInt(), 0, (bottom * px).toInt())
        val b = WindowInsetsCompat.Builder()
        for ((t, i) in listOf(type(WindowInsetsCompat.Type.statusBars(), top = 32), type(WindowInsetsCompat.Type.navigationBars(), bottom = 24), type(WindowInsetsCompat.Type.ime(), bottom = if (keyboard) 248 else 0))) b.setInsets(t, i)
        view.dispatchApplyWindowInsets(b.build().toWindowInsets())
    } }
    Box(Modifier.fillMaxSize()) {
        content()
        CompositionLocalProvider(LocalDensity provides Density(px, 1f)) {
            Row(Modifier.fillMaxWidth().height(32.dp).padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(clock, Modifier.weight(1f), style = Type.smallStrong)
                for (i in listOf(Icons.Rounded.SignalCellular4Bar, Icons.Rounded.SignalWifi4Bar, Icons.Rounded.BatteryFull)) Icon(i, null, Modifier.padding(start = 4.dp).size(14.dp))
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (keyboard) Column(Modifier.fillMaxWidth().height(224.dp).background(colors.surfaceContainerHigh).padding(4.dp), Arrangement.spacedBy(8.dp)) {
                    for (keys in listOf("qwertyuiop", "asdfghjklñ", "zxcvbnm", " ")) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) { for (k in keys) Box(Modifier.weight(1f).height(48.dp).background(colors.surfaceContainerLowest, Radius.piece(false, false)), Alignment.Center) { Text("$k", style = Type.body) } }
                }
                Box(Modifier.fillMaxWidth().height(24.dp).then(if (keyboard) Modifier.background(colors.surfaceContainerHigh) else Modifier), Alignment.Center) { Box(Modifier.size(108.dp, 4.dp).background(colors.onSurface, Radius.round)) }
            }
        }
    }
}

/** Every screen and state, in light, dark, large text and on a small phone, written to $SHOTS_DIR (default app/build/shots): `SHOTS_DIR=... ./gradlew :app:testDebugUnitTest --tests '*Shots*' -Proborazzi.test.record=true`. Each one is also measured: what a picture cannot prove. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-port-xxhdpi")
class Shots {
    @get:Rule val rule = createComposeRule()
    private val out = File(System.getenv("SHOTS_DIR") ?: "build/shots").apply { mkdirs() }
    private val s = Sample
    private val script = Script(Sample.TEXT)

    @Composable
    private fun Home(
        items: List<Item>? = s.items, query: String = "", found: List<Found>? = null, issue: Issue? = null, now: Now = Now.Idle(quiet = issue != null), pulse: Pulse = Pulse(83_000, 1f), player: PlayerUi = PlayerUi(), clock: String = "14:41", ongoing: Ongoing? = null,
    ) = Phone(clock, keyboard = query.isNotEmpty()) { HomeScreen(items, query, found, issue, s.today, s.ME, { Dock(now, remember { mutableStateOf(pulse) }, { player }, DockActions()) }, {}, {}, {}, {}, { _, _ -> }, ongoing) }

    private val spoken = "[00:02] Yo: Buenas, llamaba por el presupuesto del jueves.\n[00:07] Otro: Sí, dígame, lo tengo aquí delante.\n[00:12] Yo: El martes a las diez me va bien.\n[01:15] Otro: ~ perfecto, ¿te mando la"
    private fun ongoing(who: String? = "Taller Ejemplo", words: String = latest(spoken, 90)) = Ongoing("a", who, "entrante", words, false)

    @Composable
    private fun Live(text: String = spoken) = Phone { LiveScreen("Taller Ejemplo", "entrante", text, { Dock(Now.Rec(s.call, "Taller Ejemplo", latest(text, 30)), remember { mutableStateOf(Pulse(83_000, 1f)) }, { PlayerUi() }, DockActions()) }, {}) }

    @Composable
    private fun Detail(r: Item = s.workshop.copy(points = s.points), text: Script? = script, player: PlayerUi? = null, now: Now = Now.Play(r.durationMs)) = Phone {
        DetailScreen(r, text, s.ME, true, s.today, { player }, { Dock(now, remember { mutableStateOf(Pulse(83_000, 1f)) }, { player ?: PlayerUi() }, DockActions()) }, DetailActions(person = {}))
    }

    @Composable
    private fun Advanced(both: BothView = BothView(BothState.Off), keys: List<KeyRow> = listOf(KeyRow("AIza…x3Fq", KeyStatus.Works), KeyRow("AIza…9kLm", KeyStatus.Refused)), server: ServerView? = ServerView("https://copias.example.invalid", ServerResult.Ok), copies: Map<Copy, CopyView> = emptyMap()) =
        Phone { AdvancedScreen(both, keys, server, AdvancedActions(), copies) }

    @Composable
    private fun Settings(perms: Perms = s.all, auto: Boolean = true, bubble: String = "calls", liveText: Boolean? = true) =
        Phone { SettingsScreen(auto, bubble, listOf("es"), true, perms, SettingsActions(), liveText, version = "2.7.0") }

    private val screens: List<Pair<String, @Composable () -> Unit>> = listOf(
        "01-home" to @Composable { Home() },
        "03-recording" to @Composable { Home(s.items.drop(1), now = Now.Rec(s.call, "Taller Ejemplo"), clock = "14:33") },
        "04-detail" to @Composable { Detail() },
        "32-live-home" to @Composable { Home(s.items.drop(1), now = Now.Rec(s.call, "Taller Ejemplo", latest(spoken, 30)), clock = "14:33", ongoing = ongoing()) },
        "33-live-home-start" to @Composable { Home(s.items.drop(1), now = Now.Rec(s.call, null, ""), clock = "14:33", ongoing = ongoing(null, "")) },
        "34-live-text" to @Composable { Live() },
        "35-live-long" to @Composable { Live((1..30).joinToString("\n") { "[%02d:00] Frase número %d de una grabación a mano, sin nombres delante.".format(it, it) } + "\n[31:00] ~ y la última") },
        "36-live-empty" to @Composable { Live("") },
        "05-detail-playing" to @Composable { Detail(player = PlayerUi(true, 86_000, 192_000)) },
        "06-attention" to @Composable { Home(s.quiet, issue = Issue.Calls) },
        "07-settings" to @Composable { Settings() },
        "08-setup" to @Composable { Phone { SetupScreen(perms(true, false, false, false, false, false, false), 0, SetupActions(), 1) } },
        "09-search" to @Composable { Home(query = "jueves", found = listOf(Found(s.workshop, moments(script.turns, "jueves")))) },
        "11-advanced" to @Composable { Advanced() },
        "12-person" to @Composable { Phone { PersonScreen("Taller Ejemplo", listOf(s.workshop, s.workshop.copy(uri = Uri.parse("content://x/1"), at = s.workshop.at.minusDays(9), kind = "saliente", points = emptyList(), words = "Hola, llamaba para pedir cita.")), s.today, { Dock(Now.Idle(), remember { mutableStateOf(Pulse()) }, { PlayerUi() }, DockActions()) }, {}, {}) } },
        "13-home-playing" to @Composable { Home(now = Now.Play(192_000), player = PlayerUi(true, 86_000, 192_000)) },
        "14-home-saving" to @Composable { Home(now = Now.Idle(saving = true)) },
        "15-home-odd-rows" to @Composable { Home(s.odd) },
        "16-home-empty" to @Composable { Home(emptyList()) },
        "17-search-none" to @Composable { Home(query = "camión", found = emptyList()) },
        "18-detail-preparing" to @Composable { Detail(s.writing, Script(null)) },
        "19-detail-old-text" to @Composable { Detail(s.insurer.copy(points = emptyList()), Script(s.OLD)) },
        "20-detail-long-points" to @Composable { Detail(s.workshop.copy(points = listOf(Point("Enviar el contrato firmado hoy", "Antes del 15 de enero", "Al correo que sale en la carta, con la foto del documento por delante", 5_000), s.points[1]))) },
        "28-detail-caller" to @Composable { Detail(s.workshop.copy(who = null, caller = "Banco Ejemplo (banca telefónica)")) },
        "29-home-unsaved" to @Composable { Home(listOf(Item(null, LocalDateTime.of(s.today, java.time.LocalTime.of(14, 36)), "entrante", null, 0, Up.Pending, "raw", failWhy = "unsaved")) + s.items) },
        "31-detail-redo-failed" to @Composable { Detail(s.workshop.copy(points = s.points.take(1), redoFailed = true)) },
        "21-detail-recording" to @Composable { Detail(now = Now.Rec(s.call, null)) },
        "22-recording-trouble" to @Composable { Home(s.items.drop(1), now = Now.Rec(s.call, "Taller Ejemplo"), pulse = Pulse(3_725_000, .1f, silenced = true)) },
        "23-setup-calls" to @Composable { Phone { SetupScreen(perms(false, false, false, false, false, false, false), 0, SetupActions()) } },
        "24-setup-phone" to @Composable { Phone { SetupScreen(perms(true, true, false, false, false, false, false), 0, SetupActions(), 2) } },
        "25-setup-text" to @Composable { Phone { SetupScreen(s.all, 0, SetupActions(), 3) } },
        "26-setup-done" to @Composable { Phone { SetupScreen(s.all, 1, SetupActions(), 3) } },
        "27-advanced-missing" to @Composable { Advanced(keys = emptyList(), server = null) },
        "37-settings-missing" to @Composable { Settings(perms(false, false, false, false, false, false, false), bubble = "always", liveText = null) },
        "38-advanced-all" to @Composable {
            Advanced(
                BothView(BothState.Ready, net = true, home = true),
                listOf(KeyRow("AIza…x3Fq", KeyStatus.Works), KeyRow("AIza…9kLm", KeyStatus.Cooling(1_800_000_000_000)), KeyRow("AIza…Qw2e", KeyStatus.Untested)),
                copies = mapOf(Copy.Notices to CopyView.On, Copy.Shots to CopyView.On, Copy.Photos to CopyView.On, Copy.Downloads to CopyView.On, Copy.Sms to CopyView.NoAccess),
            )
        },
    ) + Issue.entries.drop(1).map { i -> "30-notice-${i.name.lowercase()}" to @Composable { Home(s.quiet, issue = i) } }

    /** The settings screens: rows as tall as their own words need. */
    private val SETTINGS = listOf("07", "11", "27", "37", "38")

    /** Texts that may lose their end: a name or a sentence longer than its row, whose whole is one tap away. */
    private val long = setOf("Un nombre de contacto bastante largo", "Banco Ejemplo (tarjetas)", "Antes del 15 de enero · Mandar el contrato firmado", "Antes del 15 de enero\nMandar el contrato firmado", s.odd[3].words)

    private fun all(suffix: String = "", dark: Boolean = false, scale: Float = 1f, linear: Boolean = false, cuts: Boolean = true, pick: (String) -> Boolean = { true }) {
        var shown by mutableStateOf(screens.first())
        rule.setContent { CompositionLocalProvider(LocalDensity provides LocalDensity.current.density.let { if (linear) Linear(it, scale) else Density(it, scale) }) { AppTheme(dark) { key(shown.first) { shown.second() } } } }
        val faults = mutableListOf<String>()
        for (one in screens.filter { pick(it.first) }) {
            shown = one
            rule.waitForIdle()
            rule.runOnUiThread { bars() }
            rule.waitForIdle()
            rule.onRoot().captureRoboImage(File(out, one.first + suffix + ".png").path)
            runCatching { measure(one.first, scale, cuts) }.onFailure { faults += "${one.first}$suffix: ${it.message}" }
        }
        assertTrue(faults.joinToString("\n"), faults.isEmpty())
    }

    private fun measure(name: String, scale: Float, cuts: Boolean) {
        val px = rule.density.density
        fun nodes(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
        fun place(tag: String) = nodes(tag).firstOrNull()?.boundsInRoot?.run { Rect(left / px, top / px, right / px, bottom / px) }
        if (name.take(2) !in listOf("04", "20") + SETTINGS) nodes("row").map { it.size.height }.let { assertTrue("rows differ $it", it.distinct().size <= 1) }
        rule.onAllNodes(hasClickAction() or SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)).fetchSemanticsNodes().forEach {
            // a row half under the edge is clipped, not small: its own size counts too
            val w = maxOf(it.touchBoundsInRoot.width, it.size.width.toFloat()) / px; val h = maxOf(it.touchBoundsInRoot.height, it.size.height.toFloat()) / px
            assertTrue("small target ${w}x$h ${it.config}", w >= 47.9f && h >= 47.9f)
        }
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes().forEach { n ->
            val r = mutableListOf<TextLayoutResult>().also { n.config[SemanticsActions.GetTextLayoutResult].action!!(it) }.first()
            val text = n.config.getOrNull(SemanticsProperties.Text)?.first()?.text ?: return@forEach
            if (cuts && text !in long) assertTrue("cuts «$text»", !r.didOverflowHeight && (0 until r.lineCount).none { r.isLineEllipsized(it) || r.getLineRight(it) - r.getLineLeft(it) > r.size.width + 1 })
        }
        val root = rule.onRoot().fetchSemanticsNode().size
        val w = root.width / px; val h = root.height / px
        if (scale == 1f && nodes("dock").isNotEmpty()) { val end = minOf(w, (w + 640) / 2); assertEquals("dock", Rect(w - end, h - 112, end, h - 24), place("dock")); assertEquals("button", Rect(end - 72, h - 96, end - 16, h - 40), place("main")) }
        if (rule.onAllNodesWithContentDescription("Buscar en lo que se dijo").fetchSemanticsNodes().isNotEmpty()) place("row")?.let { if (scale == 1f && h > 480 && nodes("ongoing").isEmpty()) assertEquals("the list moved", 192f, it.top, .5f) }
    }

    /** Android 12 and 13 enlarge every size alike; from 14 the large ones grow less. */
    private class Linear(override val density: Float, override val fontScale: Float) : Density {
        override fun androidx.compose.ui.unit.TextUnit.toDp() = androidx.compose.ui.unit.Dp(value * fontScale)
        override fun androidx.compose.ui.unit.Dp.toSp() = androidx.compose.ui.unit.TextUnit(value / fontScale, androidx.compose.ui.unit.TextUnitType.Sp)
    }

    @Test fun light() = all()
    @Test fun dark() = all("-dark", dark = true)
    @Test fun font130() = all("-font130", scale = 1.3f)
    @Test fun font130OnAndroid12() = all("-font130-linear", scale = 1.3f, linear = true) { it.take(2).toInt() in 1..12 }
    @Test @Config(qualifiers = "w320dp-h640dp-port-xhdpi") fun small() = all("-small", cuts = false)
    @Test fun font200() = all("-font200", scale = 2f, linear = true, cuts = false)
    @Test @Config(qualifiers = "w800dp-h360dp-land-xhdpi") fun onItsSide() = all("-land") { it.take(2) in listOf("01", "03", "04", "09") }
    @Test @Config(qualifiers = "w360dp-h1800dp-port-xhdpi") fun settingsWhole() = all("-whole") { it.take(2) in SETTINGS }
    @Test @Config(qualifiers = "w360dp-h1800dp-port-xhdpi") fun settingsWholeDark() = all("-whole-dark", dark = true) { it.take(2) in SETTINGS }
    @Test @Config(qualifiers = "w360dp-h3600dp-port-xhdpi") fun settingsWholeHuge() = all("-whole-font200", scale = 2f, linear = true, cuts = false) { it.take(2) in SETTINGS }
    @Test @Config(qualifiers = "w360dp-h3600dp-port-xhdpi") fun settingsWholeHugeDark() = all("-whole-font200-dark", dark = true, scale = 2f, linear = true, cuts = false) { it.take(2) in SETTINGS }

    @Test fun mode() = dialog("49-mode") { ModeDialog("auto", {}, {}) }
    @Test @Config(fontScale = 2f) fun modeDarkHuge() = dialog("49-mode-dark-font200", dark = true) { ModeDialog("auto", {}, {}) }

    // --- both sides, menus and dialogs: a window of their own ---

    private fun dialog(name: String, act: () -> Unit = {}, dark: Boolean = false, content: @Composable () -> Unit) {
        rule.setContent { AppTheme(dark, content) }
        act()
        rule.waitForIdle()
        rule.onNode(isDialog() or isPopup()).captureRoboImage(File(out, "$name.png").path)
    }

    private fun menu(name: String, button: String) = dialog(name, { rule.onNodeWithContentDescription(button).performClick() }) { Detail() }
    private fun fromMenu(name: String, item: String, r: Item = s.workshop, backup: Boolean = true) = dialog(name, { rule.onNodeWithContentDescription("Más opciones").performClick(); rule.onNodeWithText(item).performClick() }) {
        DetailScreen(r, script, s.ME, backup, s.today, { null }, {}, DetailActions())
    }

    @Test fun menuShare() = menu("40-menu-share", "Compartir")
    @Test fun menuMore() = menu("41-menu-more", "Más opciones")
    @Test fun details() = fromMenu("42-details", "Detalles", s.workshop.copy(earpiece = true, oldText = true, upAt = System.currentTimeMillis() - 7_200_000))
    @Test fun deleteCopied() = fromMenu("43-delete-copied", "Borrar")
    @Test fun deleteNoCopy() = fromMenu("44-delete-no-copy", "Borrar", s.workshop.copy(up = Up.Failed("HTTP 500")))
    @Test fun bubble() = dialog("45-bubble") { BubbleDialog("calls", {}, {}) }
    @Test fun languages() = dialog("46-languages") { LanguagesDialog(listOf("es", "en"), {}, {}) }
    @Test fun shareConfig() = dialog("47-share-config") { ShareConfigDialog(true, {}, {}) }
    @Test fun activity() = dialog("48-activity") { ActivityDialog(listOf(s.workshop to Up.Failed("HTTP 500"), s.note to Up.Pending), listOf(Feed.Event(1_796_130_000_000, Feed.TX_OK, ""), Feed.Event(1_796_129_000_000, Feed.SAVED, "manual")), {}) }

    /** A field blinks its caret for ever: the clock is moved by hand. */
    private fun field(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        var open by mutableStateOf(false)
        rule.setContent { AppTheme(dark) { if (open) content() } }
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { open = true; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(500)
        rule.onNode(isDialog()).captureRoboImage(File(out, "$name.png").path)
    }
    @Test fun key() = field("52-key") { KeyDialog({}, {}) }
    @Test @Config(fontScale = 2f) fun keyDarkHuge() = field("52-key-dark-font200", dark = true) { KeyDialog({}, {}) }
    @Test fun server() = field("53-server") { ServerDialog("https://copias.example.invalid", { _, _, _ -> }, {}) }
    @Test fun ownName() = field("54-name") { NameDialog("Persona Ejemplo", {}, {}) }

    private fun both(name: String, v: BothView) { rule.setContent { AppTheme(false) { Advanced(both = v, keys = emptyList(), server = null) } }; rule.waitForIdle(); rule.runOnUiThread { bars() }; rule.waitForIdle(); rule.onRoot().captureRoboImage(File(out, "$name.png").path) }
    @Test fun bothStep() = both("50-both-step", BothView(BothState.Setup, BothStep.Code, xiaomi = true, halfway = true))
    @Test fun bothReady() = both("51-both-ready", BothView(BothState.Ready, proven = true, net = true, checked = checked(CallWire.OK, CallWire.OK), home = false))

    @Test fun contrast() {
        fun ratio(a: Color, b: Color) = (maxOf(a.luminance(), b.luminance()) + .05f) / (minOf(a.luminance(), b.luminance()) + .05f)
        for ((n, p) in listOf("light" to (lightColors to lightSignals), "dark" to (darkColors to darkSignals))) {
            val (c, g) = p
            for ((what, pair, min) in listOf(
                Triple("text/block", c.onSurface to c.surfaceContainerLowest, 4.5f), Triple("soft/block", c.onSurfaceVariant to c.surfaceContainerLowest, 4.5f), Triple("text/page", c.onSurface to c.surface, 4.5f), Triple("soft/page", c.onSurfaceVariant to c.surface, 4.5f),
                Triple("text/dock", c.onSurface to c.surfaceContainerHigh, 4.5f), Triple("soft/dock and dialogs", c.onSurfaceVariant to c.surfaceContainerHigh, 4.5f), Triple("accent/dialogs", c.primary to c.surfaceContainerHigh, 4.5f), Triple("alert/dialogs", g.alert to c.surfaceContainerHigh, 4.5f),
                Triple("accent/block", c.primary to c.surfaceContainerLowest, 4.5f), Triple("on accent", c.onPrimary to c.primary, 4.5f), Triple("being heard", c.onPrimaryContainer to c.primaryContainer, 4.5f), Triple("snackbar", c.inverseOnSurface to c.inverseSurface, 4.5f),
                Triple("rec text", g.onRecBlock to g.recBlock, 4.5f), Triple("stop", g.onRec to g.rec, 4.5f), Triple("stop/dock", g.rec to g.recBlock, 3f), Triple("alert text", g.onAlertBlock to g.alertBlock, 4.5f), Triple("alert button", g.onAlert to g.alert, 4.5f),
                Triple("alert glyph/block", g.alert to c.surfaceContainerLowest, 3f), Triple("alert/block", g.alert to g.alertBlock, 3f), Triple("track/dock", c.outline to c.surfaceContainerHigh, 3f), Triple("outline/block", c.outline to c.surfaceContainerLowest, 3f),
            )) assertTrue("$n $what ${ratio(pair.first, pair.second)}", ratio(pair.first, pair.second) >= min)
        }
    }
}
