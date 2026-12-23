package app.grabador

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import app.grabador.ui.AppTheme
import app.grabador.ui.Fix
import app.grabador.ui.HomeScreen
import app.grabador.ui.HomeState
import app.grabador.ui.Item
import app.grabador.ui.Server
import app.grabador.ui.ServerKind
import app.grabador.ui.SettingsActions
import app.grabador.ui.SettingsScreen
import app.grabador.ui.SettingsState
import app.grabador.KeyStatus
import app.grabador.ui.KeyRow
import androidx.compose.ui.test.performScrollToNode
import app.grabador.ui.Up
import com.github.takahirom.roborazzi.captureRoboImage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.grabador.ui.Engines
import app.grabador.ui.Perms
import app.grabador.ui.ServerResult
import app.grabador.ui.ServerView
import app.grabador.ui.SetupActions
import app.grabador.ui.SetupScreen
import app.grabador.ui.SetupState
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** One screenshot per screen state, written to $SHOTS_DIR (default app/build/shots): `SHOTS_DIR=... ./gradlew :app:testDebugUnitTest -Proborazzi.test.record=true`. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-port-xxhdpi")
class Shots {
    @get:Rule val rule = createComposeRule()
    private val out = File(System.getenv("SHOTS_DIR") ?: "build/shots").apply { mkdirs() }
    private val today = LocalDate.of(2026, 12, 1)

    /** [act] runs before the capture (open an expander, a dialog); a dialog is its own window: [screen] captures the dialog node, not the page behind it. */
    private fun shot(name: String, dark: Boolean = false, fontScale: Float = 1f, screen: Boolean = false, act: () -> Unit = {}, content: @Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) { AppTheme(dark, content) }
        }
        act()
        if (screen) rule.onNode(androidx.compose.ui.test.isDialog()).captureRoboImage(File(out, "$name.png").path) else rule.onRoot().captureRoboImage(File(out, "$name.png").path)
    }

    private fun home(s: HomeState) = @Composable { HomeScreen(s, app.grabador.ui.HomeActions(), today) }

    private fun rec(
        daysAgo: Int, h: Int, m: Int, kind: String?, number: String?, dur: Long, up: Up = Up.Done, bt: Boolean = false, recovered: Boolean = false,
        silent: String? = null, interrupted: Boolean = false, failed: Boolean = false,
    ) = Item(
        if (failed) null else Uri.parse("content://media/$daysAgo/$h/$m"), LocalDateTime.of(today.minusDays(daysAgo.toLong()), java.time.LocalTime.of(h, m)),
        kind, number, dur * 1000, up, bt, recovered, silent, interrupted, name = "r$daysAgo-$h-$m",
    )

    private val several = listOf(
        rec(0, 14, 32, "entrante", "+34612345678", 192),
        rec(0, 11, 5, "saliente", "+34915123456", 47, Up.Pending),
        rec(0, 9, 40, "manual", null, 305),
        rec(1, 20, 12, "entrante", null, 88),
        rec(1, 13, 2, "saliente", "+40700001001", 421),
        rec(3, 18, 47, "manual", null, 1260),
        rec(5, 8, 15, "entrante", "+34915987654", 64),
    )
    private val call = app.grabador.Live("a", "entrante", 0, "+34612345678")

    @Test fun idleEmpty() = shot("empty", content = home(HomeState(null, fix = null, server = Server(ServerKind.Ok))))

    @Test fun list() = shot("list-days", content = home(HomeState(null, server = Server(ServerKind.Pending, 1), items = several)))

    @Test fun listPlaying() = shot("list-playing", content = home(HomeState(null, server = Server(ServerKind.Ok), items = several, playing = app.grabador.ui.Playing(several[1].name, app.grabador.ui.PlayerUi(true, 23_000, 47_000)))))

    @Test fun listPlayingDark() = shot("dark-list-playing", dark = true, content = home(HomeState(null, server = Server(ServerKind.Ok), items = several, playing = app.grabador.ui.Playing(several[0].name, app.grabador.ui.PlayerUi(false, 61_000, 192_000)))))

    @Test fun recordingCall() = shot("recording-call", content = home(HomeState(call, androidx.compose.runtime.mutableStateOf(app.grabador.ui.Pulse(83_000L, 0.55f)), items = several)))

    @Test fun recordingCallNoNumber() = shot("recording-call-no-number", content = home(HomeState(app.grabador.Live("b", "saliente", 0, null), androidx.compose.runtime.mutableStateOf(app.grabador.ui.Pulse(7_000L, 0.2f)), items = several)))

    @Test fun recordingManual() = shot("recording-manual", content = home(HomeState(app.grabador.Live("c", "manual", 0, null), androidx.compose.runtime.mutableStateOf(app.grabador.ui.Pulse(3_725_000L, 0.8f)), items = several)))

    @Test fun pendingOffline() = shot(
        "pending-offline",
        content = home(HomeState(null, server = Server(ServerKind.Offline, 3), online = false, items = listOf(
            rec(0, 14, 32, "entrante", "+34612345678", 192, Up.Pending), rec(0, 11, 5, "saliente", "+34915123456", 47, Up.Pending),
            rec(0, 9, 40, "manual", null, 305, Up.Pending), rec(1, 20, 12, "entrante", null, 88),
        ))),
    )

    @Test fun uploadError() = shot(
        "upload-error-retry",
        content = home(HomeState(null, server = Server(ServerKind.Failed, 1), items = listOf(
            rec(0, 14, 32, "entrante", "+34612345678", 192, Up.Failed("HTTP 401 unauthorized")), rec(0, 11, 5, "saliente", "+34915123456", 47),
            rec(1, 20, 12, "entrante", null, 88),
        ))),
    )

    @Test fun accessibilityOff() = shot("accessibility-off", content = home(HomeState(null, fix = Fix.Accessibility, server = Server(ServerKind.Ok), items = several)))

    @Test fun permissionMissing() = shot("mic-permission-missing", content = home(HomeState(null, fix = Fix.Mic, server = Server(ServerKind.Unset), items = several)))

    @Test fun hiddenNumber() = shot(
        "hidden-number",
        content = home(HomeState(null, items = listOf(rec(0, 16, 20, "entrante", null, 31), rec(0, 10, 3, "saliente", null, 12), rec(1, 19, 55, "entrante", "+34612345678", 140)))),
    )

    @Test fun bluetooth() = shot(
        "bluetooth",
        content = home(HomeState(null, items = listOf(rec(0, 17, 8, "entrante", "+34612345678", 215, bt = true), rec(0, 12, 30, "saliente", "+34915123456", 66)))),
    )

    @Test fun recovered() = shot(
        "recovered-after-crash",
        content = home(HomeState(null, items = listOf(rec(0, 15, 1, "manual", null, 734, Up.Pending, recovered = true), rec(0, 9, 40, "entrante", "+34612345678", 192)))),
    )

    @Test fun recordError() = shot("error-cannot-record", content = home(HomeState(null, error = R.string.rec_failed, items = several.take(3))))

    @Test fun stopping() = shot("stopping", content = home(HomeState(call.copy(stopping = true), androidx.compose.runtime.mutableStateOf(app.grabador.ui.Pulse(184_000L, 0f)), items = several)))

    @Test fun silenced() = shot(
        "silenced-row",
        content = home(HomeState(null, items = listOf(
            rec(0, 14, 32, "entrante", "+34612345678", 192, silent = SILENT_ALL), rec(0, 11, 5, "saliente", "+34915123456", 47, silent = SILENT_PART),
            rec(0, 9, 40, "manual", null, 305),
        ))),
    )

    @Test fun interrupted() = shot(
        "interrupted-row",
        content = home(HomeState(null, items = listOf(rec(0, 14, 32, "entrante", "+34612345678", 92, interrupted = true), rec(0, 11, 5, "llamada", null, 47), rec(0, 9, 40, "manual", null, 305)))),
    )

    @Test fun tokenWrong() = shot(
        "token-incorrecto",
        content = home(HomeState(null, server = Server(ServerKind.Token, 2), items = listOf(
            rec(0, 14, 32, "entrante", "+34612345678", 192, Up.Pending), rec(0, 11, 5, "saliente", "+34915123456", 47, Up.Pending),
            rec(1, 20, 12, "entrante", null, 88, Up.Conflict),
        ))),
    )

    @Test fun couldNotRecord() = shot(
        "no-se-pudo-grabar",
        content = home(HomeState(null, error = R.string.fgs_refused, items = listOf(rec(0, 14, 32, "entrante", null, 0, failed = true), rec(0, 9, 40, "manual", null, 305)))),
    )

    @Test fun serviceNotRunning() = shot("service-not-running", content = home(HomeState(null, fix = Fix.Service, server = Server(ServerKind.Unset), items = several.take(3))))

    @Test fun darkIdle() = shot("dark-list", dark = true, content = home(HomeState(null, server = Server(ServerKind.Pending, 1), items = several)))

    @Test fun darkRecording() = shot("dark-recording-call", dark = true, content = home(HomeState(call, androidx.compose.runtime.mutableStateOf(app.grabador.ui.Pulse(83_000L, 0.55f)), items = several)))

    @Test fun darkWarning() = shot("dark-accessibility-off", dark = true, content = home(HomeState(null, fix = Fix.Accessibility, items = several)))

    @Test fun bigFont() = shot("font-scale-1.3", fontScale = 1.3f, content = home(HomeState(null, server = Server(ServerKind.Pending, 1), items = several)))

    // --- 1.0.0: search, detail, transcription and backup states ---

    private val talk = "Hola, buenas tardes, te llamo del taller, el coche ya está listo, puedes pasar el jueves a las diez. " +
        "Si no puedes el jueves, el viernes por la mañana también tenemos hueco. Vale, perfecto, el jueves a las diez entonces. Gracias, hasta luego."
    private val call3 = rec(0, 14, 32, "entrante", "+34915123456", 192).copy(snippet = "x").let {
        app.grabador.ui.Item(it.uri, it.at, it.kind, it.number, it.durationMs, Up.Done, name = "n", textUp = Up.Done)
    }

    @Test fun detail() = shot("detail") {
        app.grabador.ui.DetailScreen(call3, talk, place("+34915123456"), { app.grabador.ui.PlayerUi(true, 42_000, 192_000) }, app.grabador.ui.DetailActions())
    }

    @Test fun detailDark() = shot("dark-detail", dark = true) {
        app.grabador.ui.DetailScreen(call3, talk, place("+34915123456"), { app.grabador.ui.PlayerUi(false, 0, 192_000) }, app.grabador.ui.DetailActions())
    }

    @Test fun detailPending() = shot("detail-transcription-pending") {
        val r = app.grabador.ui.Item(call3.uri, call3.at, "saliente", "+40700001001", 421_000, Up.Pending, earpiece = true, tx = app.grabador.ui.TxState.Offline, name = "p")
        app.grabador.ui.DetailScreen(r, null, place(r.number), { app.grabador.ui.PlayerUi() }, app.grabador.ui.DetailActions())
    }

    @Test fun searchResults() = shot("search-results", content = home(HomeState(null, query = "taller jueves", items = several, results = listOf(
        app.grabador.ui.Item(call3.uri, call3.at, "entrante", "+34915123456", 192_000, Up.Done, name = "a",
            snippet = "…te llamo del ${HIT_ON}taller$HIT_OFF, el coche ya está listo, puedes pasar el ${HIT_ON}jueves$HIT_OFF a las diez…"),
        app.grabador.ui.Item(Uri.parse("content://media/9"), call3.at.minusDays(3), "manual", null, 305_000, Up.Done, name = "b",
            snippet = "…apunta que el ${HIT_ON}taller$HIT_OFF cierra el ${HIT_ON}jueves$HIT_OFF por la tarde…"),
    ))))

    @Test fun searchNothing() = shot("search-empty", content = home(HomeState(null, query = "camión", items = several, results = emptyList())))

    @Test fun transcriptionPendingRows() = shot("transcription-pending", content = home(HomeState(null, server = Server(ServerKind.Pending, 2), items = listOf(
        app.grabador.ui.Item(Uri.parse("content://media/1"), call3.at, "entrante", "+34915123456", 192_000, Up.Pending, tx = app.grabador.ui.TxState.Running, name = "1"),
        app.grabador.ui.Item(Uri.parse("content://media/2"), call3.at.minusHours(2), "saliente", "+34600001001", 47_000, Up.Done, tx = app.grabador.ui.TxState.Offline, name = "2"),
        app.grabador.ui.Item(Uri.parse("content://media/3"), call3.at.minusHours(3), "manual", null, 305_000, Up.Done, tx = app.grabador.ui.TxState.Quota, name = "3"),
        app.grabador.ui.Item(Uri.parse("content://media/4"), call3.at.minusHours(4), "entrante", null, 88_000, Up.Done, earpiece = true, name = "4"),
    ))))

    @Test fun backupStale() = shot("backup-pending-red", content = home(HomeState(null, server = Server(ServerKind.Stale, 3), items = several)))

    @Test fun backupUnreachable() = shot("backup-unreachable", content = home(HomeState(null, server = Server(ServerKind.Unreachable, 1), items = several)))

    @Test fun lowSpace() = shot("low-space", content = home(HomeState(null, freeBytes = 740_000_000, items = several)))

    @Test fun accessibilityAlert() = shot("accessibility-alert", content = home(HomeState(null, fix = Fix.Service, server = Server(ServerKind.Ok), items = several)))

    // --- 1.6.0 design pass: every state of the list in one tall shot, and the detail with marks ---

    private fun row(id: Int, h: Int, kind: String?, number: String?, dur: Long, daysAgo: Int = 0, up: Up = Up.Done, tx: app.grabador.ui.TxState = app.grabador.ui.TxState.Done,
        bt: Boolean = false, earpiece: Boolean = false, recovered: Boolean = false, silent: String? = null, interrupted: Boolean = false, text: String? = null) =
        app.grabador.ui.Item(
            Uri.parse("content://media/m$id"), LocalDateTime.of(today.minusDays(daysAgo.toLong()), java.time.LocalTime.of(h, 10 + id)), kind, number, dur * 1000, up,
            bluetooth = bt, recovered = recovered, silent = silent, interrupted = interrupted, name = "m$id", tx = tx, earpiece = earpiece,
            textUp = if (text != null) Up.Done else null, preview = text,
        )

    private val mixed = listOf(
        row(1, 16, "entrante", "+34915123456", 192, text = "Hola, buenas tardes, te llamo del taller, el coche ya está listo, puedes pasar el jueves a las diez."),
        row(2, 15, "saliente", "+40700001001", 421, text = "Salut, sunt eu. Am vorbit cu curierul și zice că mai trebuie o semnătură pentru colet, îți trimit poza mai târziu."),
        row(3, 13, "entrante", null, 31, up = Up.Pending, tx = app.grabador.ui.TxState.Running),
        row(4, 12, "manual", null, 305, tx = app.grabador.ui.TxState.Quota),
        row(5, 11, "saliente", "+34600001001", 47, up = Up.Failed("HTTP 401 unauthorized"), text = "Vale, perfecto, el jueves entonces."),
        row(6, 10, "entrante", "+34612345678", 215, bt = true, text = "Sí, dime. Te llamaba por lo de la reforma del baño, que el fontanero viene mañana."),
        row(7, 9, "entrante", "+34915987654", 64, earpiece = true, tx = app.grabador.ui.TxState.Offline),
        row(8, 8, "llamada", null, 88, silent = SILENT_ALL, tx = app.grabador.ui.TxState.Failed),
        row(9, 7, "manual", null, 734, recovered = true, up = Up.Pending, interrupted = true),
    )

    @Test @Config(qualifiers = "w360dp-h1900dp-port-xxhdpi") fun mixedList() = shot("mixed-list", content = home(HomeState(null, server = Server(ServerKind.Pending, 2), items = mixed)))

    @Test @Config(qualifiers = "w360dp-h1900dp-port-xxhdpi") fun mixedListDark() = shot("dark-mixed-list", dark = true, content = home(HomeState(null, server = Server(ServerKind.Pending, 2), items = mixed)))

    @Test @Config(qualifiers = "w360dp-h2600dp-port-xxhdpi") fun mixedListBigFont() = shot("font-scale-1.3-mixed-list", fontScale = 1.3f, content = home(HomeState(null, server = Server(ServerKind.Pending, 2), items = mixed)))

    private val marked = app.grabador.ui.Item(
        call3.uri, call3.at, "entrante", "+34915123456", 192_000, Up.Done, bluetooth = true, earpiece = true, silent = SILENT_PART, name = "d", textUp = Up.Done,
        sizeBytes = 1_450_000, fact = app.grabador.Fact("VOICE_RECOGNITION", "bubble", "speaker,bt", 910, "bt,mic"), upAt = 1_764_600_000_000, upSha = "ab12cd34".repeat(8),
    )

    @Test @Config(qualifiers = "w360dp-h1500dp-port-xxhdpi") fun detailMarks() = shot("detail-marks") {
        app.grabador.ui.DetailScreen(marked, talk, place("+34915123456"), { app.grabador.ui.PlayerUi(false, 0, 192_000) }, app.grabador.ui.DetailActions())
    }

    @Test @Config(qualifiers = "w360dp-h1500dp-port-xxhdpi") fun detailMarksDark() = shot("dark-detail-marks", dark = true) {
        app.grabador.ui.DetailScreen(marked, talk, place("+34915123456"), { app.grabador.ui.PlayerUi(false, 0, 192_000) }, app.grabador.ui.DetailActions())
    }

    @Test @Config(qualifiers = "w360dp-h1900dp-port-xxhdpi") fun detailMarksBigFont() = shot("font-scale-1.3-detail-marks", fontScale = 1.3f) {
        app.grabador.ui.DetailScreen(marked, talk, place("+34915123456"), { app.grabador.ui.PlayerUi(false, 0, 192_000) }, app.grabador.ui.DetailActions())
    }



    private val allPerms = Perms(true, true, true, true, true, true, true)
    private val somePerms = Perms(accessibility = true, mic = true, phone = true, callLog = false, storage = false, notifications = true, battery = false)
    private val noPerms = Perms(false, false, false, false, false, false, false)
    private val fiveMinutesAgo get() = System.currentTimeMillis() - 5 * 60_000
    private fun view(v: ServerResult = ServerResult.Ok, checking: Boolean = false) = ServerView("https://receiver.example.invalid", v, checking, fiveMinutesAgo)
    private val geminiKey = KeyRow("AIza…x3Fq", "Gemini", KeyStatus.Works)
    private val twoKeys = listOf(geminiKey, KeyRow("AIza…9kLm", "Gemini", KeyStatus.Cooling(System.currentTimeMillis() + 3_600_000)))
    private val languages = listOf("es", "ro")
    private fun settings(perms: Perms = allPerms, server: ServerView? = null, keys: List<KeyRow> = twoKeys, langs: List<String> = languages, pending: List<String> = emptyList()) =
        SettingsState(perms, true, "hidden", langs, server, keys, pending)
    private val withServer = settings(server = view())

    // --- 1.12.0: one status line, Ajustes without hidden parts, the guide with languages ---

    @Test fun homeAllWorks() = shot("home-all-works", content = home(HomeState(null, server = Server(ServerKind.Ok), items = several)))
    @Test fun homeRejected() = shot("home-issue-rejected", content = home(HomeState(null, server = Server(ServerKind.Token, 2), items = several)))
    @Test fun homeServerDown() = shot("home-issue-server-down", content = home(HomeState(null, server = Server(ServerKind.Stale, 3), items = several)))
    @Test fun homeUploadFailed() = shot("home-issue-upload-failed", content = home(HomeState(null, server = Server(ServerKind.Failed, 1), items = several)))
    @Test fun homeUploadFailedDark() = shot("dark-home-issue-upload-failed", dark = true, content = home(HomeState(null, server = Server(ServerKind.Failed, 1), items = several)))
    @Test fun homeTxFailed() = shot("home-issue-tx-failed", content = home(HomeState(null, server = Server(ServerKind.Unset), items = several.map { it.copy(tx = app.grabador.ui.TxState.Failed) })))
    @Test fun homeNoKeys() = shot("home-issue-no-keys", content = home(HomeState(null, server = Server(ServerKind.Unset), engines = Engines(0), items = several)))
    @Test fun homeNoKeysDark() = shot("dark-home-issue-no-keys", dark = true, content = home(HomeState(null, server = Server(ServerKind.Unset), engines = Engines(0), items = several)))
    @Test fun homeLowSpace() = shot("home-issue-low-space", content = home(HomeState(null, freeBytes = 740_000_000, items = several)))

    private fun setup(s: SetupState) = @Composable { SetupScreen(s, SetupActions()) }

    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun setupFirstRun() = shot("setup-first-run", content = setup(SetupState(noPerms, languages)))
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun setupFirstRunDark() = shot("dark-setup-first-run", dark = true, content = setup(SetupState(noPerms, languages)))
    @Test @Config(qualifiers = "w360dp-h3300dp-port-xxhdpi") fun setupFirstRunBig() = shot("font-scale-1.3-setup-first-run", fontScale = 1.3f, content = setup(SetupState(noPerms, languages)))
    @Test @Config(qualifiers = "w360dp-h1800dp-port-xxhdpi") fun setupNoKey() = shot("setup-no-key", content = setup(SetupState(allPerms, languages, 0)))
    @Test @Config(qualifiers = "w360dp-h1800dp-port-xxhdpi") fun setupNoKeyDark() = shot("dark-setup-no-key", dark = true, content = setup(SetupState(allPerms, languages, 0)))
    @Test @Config(qualifiers = "w360dp-h2500dp-port-xxhdpi") fun setupNoKeyBig() = shot("font-scale-1.3-setup-no-key", fontScale = 1.3f, content = setup(SetupState(allPerms, languages, 0)))
    @Test @Config(qualifiers = "w360dp-h1700dp-port-xxhdpi") fun setupReady() = shot("setup-ready", content = setup(SetupState(allPerms, languages, 2)))
    // a field in a dialog blinks its caret forever, so these step the clock by hand
    @Test @Config(qualifiers = "w360dp-h1800dp-port-xxhdpi") fun setupKeyDialog() = shot("setup-key-dialog", screen = true, act = { rule.mainClock.autoAdvance = false; rule.onNodeWithText("Añadir clave").performClick(); rule.mainClock.advanceTimeBy(500) }, content = setup(SetupState(allPerms, languages, 0)))
    @Test @Config(qualifiers = "w360dp-h1700dp-port-xxhdpi") fun setupLanguagesDialog() = shot("setup-languages-dialog", screen = true, act = { rule.onNodeWithText("Cambiar").performClick() }, content = setup(SetupState(allPerms, languages)))

    @Test @Config(qualifiers = "w360dp-h2400dp-port-xxhdpi") fun settingsPhone() = shot("settings-phone", content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2400dp-port-xxhdpi") fun settingsPhoneDark() = shot("dark-settings-phone", dark = true, content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h3200dp-port-xxhdpi") fun settingsPhoneBig() = shot("font-scale-1.3-settings-phone", fontScale = 1.3f, content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun settingsServer() = shot("settings-server", content = { SettingsScreen(withServer, SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun settingsServerDark() = shot("dark-settings-server", dark = true, content = { SettingsScreen(withServer, SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h3000dp-port-xxhdpi") fun settingsServerBig() = shot("font-scale-1.3-settings-server", fontScale = 1.3f, content = { SettingsScreen(withServer, SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2600dp-port-xxhdpi") fun settingsProblems() = shot("settings-problems", content = { SettingsScreen(settings(somePerms, view(ServerResult.Denied), emptyList(), pending = listOf("2026-12-02_10-00-00_manual_0a1b2c3d4e5f · audio · pendiente")), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun serverDialog() = shot("settings-server-dialog", screen = true, act = { rule.mainClock.autoAdvance = false; rule.onNodeWithText("Escribir dirección y contraseña").performClick(); rule.mainClock.advanceTimeBy(500) }, content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun settingsNoKeys() = shot("settings-no-keys", content = { SettingsScreen(settings(keys = emptyList()), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2700dp-port-xxhdpi") fun settingsMissingPerms() = shot("settings-missing-permissions", content = { SettingsScreen(settings(noPerms), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun settingsKeyProblems() = shot("settings-key-problems", content = { SettingsScreen(settings(keys = listOf(
        KeyRow("AIza…9kLm", "Gemini", KeyStatus.Cooling(System.currentTimeMillis() + 3_600_000)), KeyRow("AIza…q1Wz", "Gemini", KeyStatus.Refused), KeyRow("AIza…0pOi", "Gemini", KeyStatus.Untested))), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun languagesDialog() = shot("languages-dialog", screen = true, act = { rule.onAllNodes(androidx.compose.ui.test.hasText("Cambiar"))[0].performClick() }, content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun languagesDialogDark() = shot("dark-languages-dialog", dark = true, screen = true, act = { rule.onAllNodes(androidx.compose.ui.test.hasText("Cambiar"))[0].performClick() }, content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun keyDialog() = shot("add-key-dialog", screen = true, act = { rule.mainClock.autoAdvance = false; rule.onNodeWithText("Añadir clave").performClick(); rule.mainClock.advanceTimeBy(500) }, content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun shareServer() = shot("share-dialog-server", screen = true, act = { rule.onNodeWithText("Compartir configuración").performClick() }, content = { SettingsScreen(withServer, SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun shareKeys() = shot("share-dialog-keys", screen = true, act = { rule.onNodeWithText("Compartir configuración").performClick() }, content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun shareKeysDark() = shot("dark-share-dialog-keys", dark = true, screen = true, act = { rule.onNodeWithText("Compartir configuración").performClick() }, content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun settingsDisconnect() = shot("settings-disconnect-dialog", screen = true, act = { rule.onNodeWithText("Desconectar").performClick() }, content = { SettingsScreen(withServer, SettingsActions()) })

    // --- 1.20.0: what is happening, on screen ---

    private val clock = androidx.compose.runtime.mutableLongStateOf(1_766_311_000_000L) // a fixed «now»: the shots never depend on the hour they are made
    private val now get() = clock.longValue
    private val hydrogen = "gemini-4-hydrogen"
    private fun progress(key: String, sentAgoMs: Long = 92_000, piece: Int = 0, pieces: Int = 1) = app.grabador.TxProgress(key, "new", hydrogen, piece, pieces, 2, 4, if (sentAgoMs >= 0) now - sentAgoMs else 0)
    private val pausedAll = GEMINI_MODELS.mapIndexed { i, m -> m to (now + (6 + i) * 60_000L) }
    private val txRows = listOf(
        app.grabador.ui.Item(Uri.parse("content://media/t1"), call3.at, "entrante", "+34915123456", 192_000, Up.Done, tx = app.grabador.ui.TxState.Waiting, name = "t1", place = 1, queue = 3),
        app.grabador.ui.Item(Uri.parse("content://media/t2"), call3.at.minusHours(1), "saliente", "+34600001001", 47_000, Up.Done, tx = app.grabador.ui.TxState.Busy, name = "t2", place = 2, queue = 3,
            wait = app.grabador.ui.TxWait("busy", now - 300_000)),
        app.grabador.ui.Item(Uri.parse("content://media/t3"), call3.at.minusHours(2), "manual", null, 305_000, Up.Done, tx = app.grabador.ui.TxState.Busy, name = "t3", place = 3, queue = 3),
        app.grabador.ui.Item(Uri.parse("content://media/t4"), call3.at.minusHours(3), "entrante", "+34612345678", 88_000, Up.Done, name = "t4", preview = "Hola, te llamo por lo del presupuesto."),
    )
    private fun txView(p: app.grabador.TxProgress? = null, next: Long? = null, pauses: List<Pair<String, Long?>> = GEMINI_MODELS.map { it to null }) = app.grabador.ui.TxView(p, next, pauses, true, clock)

    @Test fun homeTranscribingNow() = shot("home-tx-running", content = home(HomeState(null, server = Server(ServerKind.Ok), items = txRows, tx = txView(progress("t1")))))
    @Test fun homeTranscribingDark() = shot("dark-home-tx-running", dark = true, content = home(HomeState(null, server = Server(ServerKind.Ok), items = txRows, tx = txView(progress("t1")))))
    @Test fun homeWaitingForGemini() = shot("home-tx-waiting-next-try", content = home(HomeState(null, server = Server(ServerKind.Ok), items = txRows, tx = txView(next = now + 6 * 60_000))))
    @Test fun homeGeminiPaused() = shot("home-tx-gemini-paused", content = home(HomeState(null, server = Server(ServerKind.Ok), items = txRows, tx = txView(pauses = pausedAll))))
    @Test fun homeSaving() = shot("home-saving-after-stop", content = home(HomeState(null, server = Server(ServerKind.Ok), items = several, saving = call)))
    @Test fun homeOkWithLastCopy() = shot("home-ok-last-copy", content = home(HomeState(null, server = Server(ServerKind.Ok), items = several, lastCopy = System.currentTimeMillis() - 120_000)))
    @Test fun recordingWithWarnings() = shot("recording-call-warnings", content = home(HomeState(call, androidx.compose.runtime.mutableStateOf(app.grabador.ui.Pulse(83_000L, 0.4f, silenced = true, earpiece = true)), items = several)))
    @Test fun uploadErrorPlainWords() = shot("upload-error-plain-words", content = home(HomeState(null, server = Server(ServerKind.Failed, 1), items = listOf(
        rec(0, 14, 32, "entrante", "+34612345678", 192, Up.Failed("java.security.cert.CertPathValidatorException: Trust anchor for certification path not found.")), rec(0, 11, 5, "saliente", "+34915123456", 47),
    ))))
    @Test fun homeLongRecordingPieces() = shot("home-tx-running-pieces", content = home(HomeState(null, server = Server(ServerKind.Ok), items = txRows, tx = txView(progress("t1", piece = 1, pieces = 3)))))

    private fun detailTx(r: app.grabador.ui.Item, t: app.grabador.ui.TxView, open: Boolean = false, dark: Boolean = false, name: String) = shot(name, dark = dark, act = { if (open) rule.onNodeWithText("Ver detalles").performClick() }) {
        app.grabador.ui.DetailScreen(r, null, place(r.number), { app.grabador.ui.PlayerUi() }, app.grabador.ui.DetailActions(), tx = t)
    }

    @Test @Config(qualifiers = "w360dp-h1300dp-port-xxhdpi") fun detailRunning() = detailTx(txRows[0], txView(progress("t1", piece = 1, pieces = 3)), name = "detail-tx-running")
    @Test @Config(qualifiers = "w360dp-h1300dp-port-xxhdpi") fun detailRunningDetails() = detailTx(txRows[0], txView(progress("t1")), open = true, name = "detail-tx-running-details")
    @Test @Config(qualifiers = "w360dp-h1300dp-port-xxhdpi") fun detailBusy() = detailTx(txRows[1], txView(next = now + 6 * 60_000), name = "detail-tx-busy")
    @Test @Config(qualifiers = "w360dp-h1500dp-port-xxhdpi") fun detailBusyDetails() = detailTx(
        txRows[1].copy(wait = app.grabador.ui.TxWait("busy", now - 300_000, mapOf(hydrogen to 3), mapOf("gemini-3.8-flash" to now + 20 * 3_600_000L))),
        txView(next = now + 6 * 60_000, pauses = listOf(hydrogen to now + 8 * 60_000, "gemini-3.8-flash" to null, "gemini-3.6-flash" to now + 14 * 3_600_000L)), open = true, name = "detail-tx-busy-details",
    )
    @Test @Config(qualifiers = "w360dp-h1500dp-port-xxhdpi") fun detailBusyDetailsDark() = detailTx(
        txRows[1].copy(wait = app.grabador.ui.TxWait("timeout", now - 300_000, mapOf(hydrogen to 5))), txView(pauses = pausedAll), open = true, dark = true, name = "dark-detail-tx-paused-details",
    )

    @Test @Config(qualifiers = "w360dp-h3000dp-port-xxhdpi") fun settingsActivity() = shot("settings-models-activity-sync", content = { SettingsScreen(
        settings(server = view()).let { b -> SettingsState(b.perms, b.auto, b.bubble, b.languages, b.server, b.keys, b.pending,
            // the Modelos block compares with the real clock, like modelPauses
            pauses = System.currentTimeMillis().let { t -> listOf(hydrogen to t + 8 * 60_000, "gemini-3.8-flash" to null, "gemini-3.6-flash" to t + 14 * 3_600_000L) },
            sync = app.grabador.ui.SyncNow(false, 4, now + 9 * 60_000), ownName = "Persona Ejemplo",
            feed = listOf(Feed.Event(now - 60_000, Feed.TX_FAIL, "busy"), Feed.Event(now - 120_000, Feed.MODEL_NEXT, hydrogen), Feed.Event(now - 180_000, Feed.SAVED, "saliente"), Feed.Event(now - 400_000, Feed.SYNC, "offline"), Feed.Event(now - 900_000, Feed.TX_OK, "gemini-3.8-flash"))) },
        SettingsActions()) })

    // --- 1.21.0 redesign: speaker labels, 200 % font, the error and recording states in both themes ---

    private val dialog = "[00:00] Operadora: Taller Ejemplo, buenas tardes, ¿en qué puedo ayudarle?\n" +
        "[00:04] Tú: Hola, llamaba por el coche, el que dejé el lunes.\n" +
        "[00:09] Operadora: Ah sí, ya está listo. Puede pasar el jueves a las diez, o el viernes por la mañana si le va mejor.\n" +
        "[00:21] Tú: El jueves a las diez me va bien.\n" +
        "[00:24] Operadora: Perfecto, se lo apunto. Hasta el jueves.\n" +
        "[00:27] Tú: Gracias, hasta luego."
    private val spoken = call3.copy(preview = "Taller Ejemplo, buenas tardes, ¿en qué puedo ayudarle?")

    @Test @Config(qualifiers = "w360dp-h1300dp-port-xxhdpi") fun detailSpeakers() = shot("detail-speakers") {
        app.grabador.ui.DetailScreen(spoken, dialog, place("+34915123456"), { app.grabador.ui.PlayerUi(true, 9_000, 192_000) }, app.grabador.ui.DetailActions())
    }
    @Test @Config(qualifiers = "w360dp-h1300dp-port-xxhdpi") fun detailSpeakersDark() = shot("dark-detail-speakers", dark = true) {
        app.grabador.ui.DetailScreen(spoken, dialog, place("+34915123456"), { app.grabador.ui.PlayerUi(false, 0, 192_000) }, app.grabador.ui.DetailActions())
    }
    @Test @Config(qualifiers = "w360dp-h2600dp-port-xxhdpi") fun detailSpeakersFont2() = shot("font-scale-2-detail-speakers", fontScale = 2f) {
        app.grabador.ui.DetailScreen(spoken, dialog, place("+34915123456"), { app.grabador.ui.PlayerUi(false, 0, 192_000) }, app.grabador.ui.DetailActions())
    }
    @Test fun homeFont2() = shot("font-scale-2-home", fontScale = 2f, content = home(HomeState(null, server = Server(ServerKind.Ok), items = several)))
    @Test fun recordingFont2() = shot("font-scale-2-recording-call", fontScale = 2f, content = home(HomeState(call, androidx.compose.runtime.mutableStateOf(app.grabador.ui.Pulse(83_000L, 0.55f)), items = several)))
    @Test fun homeTxRunningFont2() = shot("font-scale-2-home-tx-running", fontScale = 2f, content = home(HomeState(null, server = Server(ServerKind.Ok), items = txRows, tx = txView(progress("t1", piece = 1, pieces = 3)))))
    @Test fun darkRecordingWarnings() = shot("dark-recording-call-warnings", dark = true, content = home(HomeState(call, androidx.compose.runtime.mutableStateOf(app.grabador.ui.Pulse(83_000L, 0.4f, silenced = true, earpiece = true)), items = several)))
    @Test fun darkErrorCannotRecord() = shot("dark-error-cannot-record", dark = true, content = home(HomeState(null, error = R.string.rec_failed, items = several.take(3))))
    @Test fun darkEmpty() = shot("dark-empty", dark = true, content = home(HomeState(null, fix = null, server = Server(ServerKind.Ok))))
    @Test @Config(qualifiers = "w360dp-h1300dp-port-xxhdpi") fun detailTxFailed() = detailTx(txRows[1].copy(tx = app.grabador.ui.TxState.Failed, wait = app.grabador.ui.TxWait("rejected", now - 300_000)), txView(), name = "detail-tx-failed")
    @Test @Config(qualifiers = "w360dp-h1300dp-port-xxhdpi") fun detailTxRunningDark() = detailTx(txRows[0], txView(progress("t1", piece = 1, pieces = 3)), dark = true, name = "dark-detail-tx-running")
    @Test @Config(qualifiers = "w900dp-h600dp-land-xhdpi") fun homeTablet() = shot("tablet-home", content = home(HomeState(null, server = Server(ServerKind.Ok), items = mixed)))

    // --- 1.23.0: both sides of a phone call ---

    private fun both(s: BothState, step: BothStep? = null) = app.grabador.ui.BothView(s, step, xiaomi = true, net = true, proven = true)
    private fun line(name: String, v: app.grabador.ui.BothView, dark: Boolean = false, fontScale: Float = 1f) = shot(name, dark, fontScale, content = home(HomeState(null, server = Server(ServerKind.Ok), items = several, both = v)))

    @Test fun bothHomeReady() = line("both-home-ready", both(BothState.Ready))
    @Test fun bothHomeReadyDark() = line("dark-both-home-ready", both(BothState.Ready), dark = true)
    @Test fun bothHomeOff() = line("both-home-off", both(BothState.Off))
    @Test fun bothHomeWifi() = line("both-home-wifi", both(BothState.NeedsWifi, BothStep.Wifi), fontScale = 1.3f)
    @Test fun bothRecording() = shot("both-recording", content = home(HomeState(call, androidx.compose.runtime.mutableStateOf(app.grabador.ui.Pulse(83_000L, 0.55f, both = true)), items = several, both = both(BothState.Ready))))
    @Test fun bothRecordingMic() = shot("both-recording-mic", content = home(HomeState(call, androidx.compose.runtime.mutableStateOf(app.grabador.ui.Pulse(83_000L, 0.55f, earpiece = true, both = false)), items = several, both = both(BothState.Down))))

    /** Every step and every state of the card, one under another. */
    private val cards = @Composable {
        androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.background) { androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(androidx.compose.ui.unit.Dp(28f))) {
            for (v in BothStep.entries.map { both(if (it < BothStep.UsbMode) BothState.Setup else BothState.Ready, it) } + BothState.entries.filter { it != BothState.Setup }.map { both(it) } + listOf(app.grabador.ui.BothView(BothState.Ready, net = true), app.grabador.ui.BothView(BothState.Ready, proven = true), app.grabador.ui.BothView(BothState.Ready, old = true, proven = true), app.grabador.ui.BothView(BothState.Off, stuck = true)) + Stays.entries.map { app.grabador.ui.BothView(BothState.Off, stays = it) } + app.grabador.ui.BothView(BothState.Setup, BothStep.Code, halfway = true)) app.grabador.ui.BothCard(v, app.grabador.ui.BothActions())
        } }
    }
    @Test @Config(qualifiers = "w360dp-h9000dp-port-hdpi") fun bothCards() = shot("both-cards", content = cards)
    @Test @Config(qualifiers = "w360dp-h9000dp-port-hdpi") fun bothCardsDark() = shot("dark-both-cards", dark = true, content = cards)

    @Test @Config(qualifiers = "w360dp-h2100dp-port-xxhdpi") fun bothSetup() = shot("both-setup-code", content = setup(SetupState(allPerms, languages, 2, both = both(BothState.Setup, BothStep.Code))))
    @Test @Config(qualifiers = "w360dp-h2900dp-port-xxhdpi") fun bothSetupBig() = shot("font-scale-1.3-both-setup-code", fontScale = 1.3f, content = setup(SetupState(allPerms, languages, 2, both = both(BothState.Setup, BothStep.Code))))
    private fun withBoth(v: app.grabador.ui.BothView) = settings().let { b -> SettingsState(b.perms, b.auto, b.bubble, b.languages, b.server, b.keys, b.pending, both = v) }
    @Test @Config(qualifiers = "w360dp-h2700dp-port-xxhdpi") fun bothSettings() = shot("both-settings", content = { SettingsScreen(withBoth(app.grabador.ui.BothView(BothState.Ready, net = true, checked = app.grabador.ui.checked(CallWire.OK, CallWire.OK))), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2700dp-port-xxhdpi") fun bothSettingsError() = shot("dark-both-settings-error", dark = true, content = { SettingsScreen(withBoth(app.grabador.ui.BothView(BothState.Down, checked = app.grabador.ui.checked("open failed: UnsupportedOperationException: Cannot create AudioRecord"))), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h1700dp-port-xxhdpi") fun bothDetail() = shot("both-detail") {
        val r = app.grabador.ui.Item(call3.uri, call3.at, "saliente", "+34915123456", 192_000, Up.Done, name = "b", sizeBytes = 576_000, fact = Fact("$SOURCE_CALL+$SOURCE_MIC", "direct", "bt", 9_100, "mic"))
        app.grabador.ui.DetailScreen(r, talk, place(r.number), { app.grabador.ui.PlayerUi() }, app.grabador.ui.DetailActions())
    }

    // --- 1.24.0: both sides of an internet call, and a microphone the phone refuses ---

    private val chat = app.grabador.Live("w", "voip", 0, null)
    private fun live(name: String, p: app.grabador.ui.Pulse, v: app.grabador.ui.BothView, dark: Boolean = false) = shot(name, dark, content = home(HomeState(chat, androidx.compose.runtime.mutableStateOf(p), items = several, both = v)))
    @Test fun netRecording() = live("net-recording", app.grabador.ui.Pulse(83_000L, 0.55f, both = true), both(BothState.Ready))
    @Test fun netRecordingMicDark() = live("dark-net-recording-mic", app.grabador.ui.Pulse(83_000L, 0.3f, both = false), app.grabador.ui.BothView(BothState.Ready), dark = true)
    @Test fun netInterrupted() = live("recording-interrupted", app.grabador.ui.Pulse(83_000L, 0f, both = false, interrupted = true), both(BothState.Ready))
    @Test fun netHomeOld() = line("both-home-old", app.grabador.ui.BothView(BothState.Ready, old = true, proven = true))
    @Test fun netHomeUnproven() = line("both-home-unproven", app.grabador.ui.BothView(BothState.Ready, net = true))
    @Test fun netHomeDeafDark() = line("dark-both-home-deaf", app.grabador.ui.BothView(BothState.Deaf, net = true), dark = true)
    @Test fun netHomeNo() = line("both-home-android-13", app.grabador.ui.BothView(BothState.Ready, proven = true))
    @Test @Config(qualifiers = "w360dp-h1700dp-port-xxhdpi") fun netDetail() = shot("net-detail") {
        val r = app.grabador.ui.Item(call3.uri, call3.at, "voip", "WhatsApp", 192_000, Up.Done, name = "b", sizeBytes = 576_000, fact = Fact(SOURCE_NET, "direct", "bt", 9_100, "bt"))
        app.grabador.ui.DetailScreen(r, talk, null, { app.grabador.ui.PlayerUi() }, app.grabador.ui.DetailActions())
    }
}
