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
        kind, number, dur * 1000, up, bt, recovered, silent, interrupted,
    )

    private val several = listOf(
        rec(0, 14, 32, "entrante", "+34612345678", 192),
        rec(0, 11, 5, "saliente", "+34976123456", 47, Up.Pending),
        rec(0, 9, 40, "manual", null, 305),
        rec(1, 20, 12, "entrante", null, 88),
        rec(1, 13, 2, "saliente", "+40700001001", 421),
        rec(3, 18, 47, "manual", null, 1260),
        rec(5, 8, 15, "entrante", "+34976987654", 64),
    )
    private val call = app.grabador.Live("a", "entrante", 0, "+34612345678")

    @Test fun idleEmpty() = shot("empty", content = home(HomeState(null, fix = null, server = Server(ServerKind.Ok))))

    @Test fun list() = shot("list-days", content = home(HomeState(null, server = Server(ServerKind.Pending, 1), items = several)))

    @Test fun recordingCall() = shot("recording-call", content = home(HomeState(call, androidx.compose.runtime.mutableStateOf(83_000L to 0.55f), items = several)))

    @Test fun recordingCallNoNumber() = shot("recording-call-no-number", content = home(HomeState(app.grabador.Live("b", "saliente", 0, null), androidx.compose.runtime.mutableStateOf(7_000L to 0.2f), items = several)))

    @Test fun recordingManual() = shot("recording-manual", content = home(HomeState(app.grabador.Live("c", "manual", 0, null), androidx.compose.runtime.mutableStateOf(3_725_000L to 0.8f), items = several)))

    @Test fun pendingOffline() = shot(
        "pending-offline",
        content = home(HomeState(null, server = Server(ServerKind.Offline, 3), online = false, items = listOf(
            rec(0, 14, 32, "entrante", "+34612345678", 192, Up.Pending), rec(0, 11, 5, "saliente", "+34976123456", 47, Up.Pending),
            rec(0, 9, 40, "manual", null, 305, Up.Pending), rec(1, 20, 12, "entrante", null, 88),
        ))),
    )

    @Test fun uploadError() = shot(
        "upload-error-retry",
        content = home(HomeState(null, server = Server(ServerKind.Failed, 1), items = listOf(
            rec(0, 14, 32, "entrante", "+34612345678", 192, Up.Failed("HTTP 401 unauthorized")), rec(0, 11, 5, "saliente", "+34976123456", 47),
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
        content = home(HomeState(null, items = listOf(rec(0, 17, 8, "entrante", "+34612345678", 215, bt = true), rec(0, 12, 30, "saliente", "+34976123456", 66)))),
    )

    @Test fun recovered() = shot(
        "recovered-after-crash",
        content = home(HomeState(null, items = listOf(rec(0, 15, 1, "manual", null, 734, Up.Pending, recovered = true), rec(0, 9, 40, "entrante", "+34612345678", 192)))),
    )

    @Test fun recordError() = shot("error-cannot-record", content = home(HomeState(null, error = R.string.rec_failed, items = several.take(3))))

    @Test fun stopping() = shot("stopping", content = home(HomeState(call.copy(stopping = true), androidx.compose.runtime.mutableStateOf(184_000L to 0f), items = several)))

    @Test fun silenced() = shot(
        "silenced-row",
        content = home(HomeState(null, items = listOf(
            rec(0, 14, 32, "entrante", "+34612345678", 192, silent = SILENT_ALL), rec(0, 11, 5, "saliente", "+34976123456", 47, silent = SILENT_PART),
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
            rec(0, 14, 32, "entrante", "+34612345678", 192, Up.Pending), rec(0, 11, 5, "saliente", "+34976123456", 47, Up.Pending),
            rec(1, 20, 12, "entrante", null, 88, Up.Conflict),
        ))),
    )

    @Test fun couldNotRecord() = shot(
        "no-se-pudo-grabar",
        content = home(HomeState(null, error = R.string.fgs_refused, items = listOf(rec(0, 14, 32, "entrante", null, 0, failed = true), rec(0, 9, 40, "manual", null, 305)))),
    )

    @Test fun serviceNotRunning() = shot("service-not-running", content = home(HomeState(null, fix = Fix.Service, server = Server(ServerKind.Unset), items = several.take(3))))

    @Test fun darkIdle() = shot("dark-list", dark = true, content = home(HomeState(null, server = Server(ServerKind.Pending, 1), items = several)))

    @Test fun darkRecording() = shot("dark-recording-call", dark = true, content = home(HomeState(call, androidx.compose.runtime.mutableStateOf(83_000L to 0.55f), items = several)))

    @Test fun darkWarning() = shot("dark-accessibility-off", dark = true, content = home(HomeState(null, fix = Fix.Accessibility, items = several)))

    @Test fun bigFont() = shot("font-scale-1.3", fontScale = 1.3f, content = home(HomeState(null, server = Server(ServerKind.Pending, 1), items = several)))

    // --- 1.0.0: search, detail, transcription and backup states ---

    private val talk = "Hola, buenas tardes, te llamo del taller, el coche ya está listo, puedes pasar el jueves a las diez. " +
        "Si no puedes el jueves, el viernes por la mañana también tenemos hueco. Vale, perfecto, el jueves a las diez entonces. Gracias, hasta luego."
    private val call3 = rec(0, 14, 32, "entrante", "+34976123456", 192).copy(snippet = "x").let {
        app.grabador.ui.Item(it.uri, it.at, it.kind, it.number, it.durationMs, Up.Done, name = "n", textUp = Up.Done)
    }

    @Test fun detail() = shot("detail") {
        app.grabador.ui.DetailScreen(call3, talk, place("+34976123456"), app.grabador.ui.PlayerUi(true, 42_000, 192_000), app.grabador.ui.DetailActions())
    }

    @Test fun detailDark() = shot("dark-detail", dark = true) {
        app.grabador.ui.DetailScreen(call3, talk, place("+34976123456"), app.grabador.ui.PlayerUi(false, 0, 192_000), app.grabador.ui.DetailActions())
    }

    @Test fun detailPending() = shot("detail-transcription-pending") {
        val r = app.grabador.ui.Item(call3.uri, call3.at, "saliente", "+40700001001", 421_000, Up.Pending, earpiece = true, tx = app.grabador.ui.TxState.Offline, name = "p")
        app.grabador.ui.DetailScreen(r, null, place(r.number), app.grabador.ui.PlayerUi(), app.grabador.ui.DetailActions())
    }

    @Test fun searchResults() = shot("search-results", content = home(HomeState(null, query = "taller jueves", items = several, results = listOf(
        app.grabador.ui.Item(call3.uri, call3.at, "entrante", "+34976123456", 192_000, Up.Done, name = "a",
            snippet = "…te llamo del ${HIT_ON}taller$HIT_OFF, el coche ya está listo, puedes pasar el ${HIT_ON}jueves$HIT_OFF a las diez…"),
        app.grabador.ui.Item(Uri.parse("content://media/9"), call3.at.minusDays(3), "manual", null, 305_000, Up.Done, name = "b",
            snippet = "…apunta que el ${HIT_ON}taller$HIT_OFF cierra el ${HIT_ON}jueves$HIT_OFF por la tarde…"),
    ))))

    @Test fun searchNothing() = shot("search-empty", content = home(HomeState(null, query = "camión", items = several, results = emptyList())))

    @Test fun transcriptionPendingRows() = shot("transcription-pending", content = home(HomeState(null, server = Server(ServerKind.Pending, 2), items = listOf(
        app.grabador.ui.Item(Uri.parse("content://media/1"), call3.at, "entrante", "+34976123456", 192_000, Up.Pending, tx = app.grabador.ui.TxState.Running, name = "1"),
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
        row(1, 16, "entrante", "+34976123456", 192, text = "Hola, buenas tardes, te llamo del taller, el coche ya está listo, puedes pasar el jueves a las diez."),
        row(2, 15, "saliente", "+40700001001", 421, text = "Salut, sunt eu. Am vorbit cu curierul și zice că mai trebuie o semnătură pentru colet, îți trimit poza mai târziu."),
        row(3, 13, "entrante", null, 31, up = Up.Pending, tx = app.grabador.ui.TxState.Running),
        row(4, 12, "manual", null, 305, tx = app.grabador.ui.TxState.Quota),
        row(5, 11, "saliente", "+34600001001", 47, up = Up.Failed("HTTP 401 unauthorized"), text = "Vale, perfecto, el jueves entonces."),
        row(6, 10, "entrante", "+34612345678", 215, bt = true, text = "Sí, dime. Te llamaba por lo de la reforma del baño, que el fontanero viene mañana."),
        row(7, 9, "entrante", "+34976987654", 64, earpiece = true, tx = app.grabador.ui.TxState.Offline),
        row(8, 8, "llamada", null, 88, silent = SILENT_ALL, tx = app.grabador.ui.TxState.Failed),
        row(9, 7, "manual", null, 734, recovered = true, up = Up.Pending, interrupted = true),
    )

    @Test @Config(qualifiers = "w360dp-h1900dp-port-xxhdpi") fun mixedList() = shot("mixed-list", content = home(HomeState(null, server = Server(ServerKind.Pending, 2), items = mixed)))

    @Test @Config(qualifiers = "w360dp-h1900dp-port-xxhdpi") fun mixedListDark() = shot("dark-mixed-list", dark = true, content = home(HomeState(null, server = Server(ServerKind.Pending, 2), items = mixed)))

    @Test @Config(qualifiers = "w360dp-h2600dp-port-xxhdpi") fun mixedListBigFont() = shot("font-scale-1.3-mixed-list", fontScale = 1.3f, content = home(HomeState(null, server = Server(ServerKind.Pending, 2), items = mixed)))

    private val marked = app.grabador.ui.Item(
        call3.uri, call3.at, "entrante", "+34976123456", 192_000, Up.Done, bluetooth = true, earpiece = true, silent = SILENT_PART, name = "d", textUp = Up.Done,
        sizeBytes = 1_450_000, fact = app.grabador.Fact("VOICE_RECOGNITION", "bubble", "speaker,bt", 910, "bt,mic"), upAt = 1_764_600_000_000, upSha = "ab12cd34".repeat(8),
    )

    @Test @Config(qualifiers = "w360dp-h1500dp-port-xxhdpi") fun detailMarks() = shot("detail-marks") {
        app.grabador.ui.DetailScreen(marked, talk, place("+34976123456"), app.grabador.ui.PlayerUi(false, 0, 192_000), app.grabador.ui.DetailActions())
    }

    @Test @Config(qualifiers = "w360dp-h1500dp-port-xxhdpi") fun detailMarksDark() = shot("dark-detail-marks", dark = true) {
        app.grabador.ui.DetailScreen(marked, talk, place("+34976123456"), app.grabador.ui.PlayerUi(false, 0, 192_000), app.grabador.ui.DetailActions())
    }

    @Test @Config(qualifiers = "w360dp-h1900dp-port-xxhdpi") fun detailMarksBigFont() = shot("font-scale-1.3-detail-marks", fontScale = 1.3f) {
        app.grabador.ui.DetailScreen(marked, talk, place("+34976123456"), app.grabador.ui.PlayerUi(false, 0, 192_000), app.grabador.ui.DetailActions())
    }



    private val allPerms = Perms(true, true, true, true, true, true, true)
    private val somePerms = Perms(accessibility = true, mic = true, phone = true, callLog = false, storage = false, notifications = true, battery = false)
    private val noPerms = Perms(false, false, false, false, false, false, false)
    private val fiveMinutesAgo get() = System.currentTimeMillis() - 5 * 60_000
    private fun view(v: ServerResult = ServerResult.Ok, checking: Boolean = false) = ServerView("https://receiver.example.invalid", v, checking, fiveMinutesAgo)
    private val geminiKey = KeyRow("AIza…x3Fq", "Gemini", KeyStatus.Works)
    private val twoKeys = listOf(geminiKey, KeyRow("AIza…9kLm", "Gemini", KeyStatus.Cooling(System.currentTimeMillis() + 3_600_000)), KeyRow("0123…cdef", "Cloudflare", KeyStatus.Works))
    private val languages = listOf("es", "ro")
    private fun settings(perms: Perms = allPerms, storage: String? = STORAGE_LOCAL, server: ServerView? = null, keys: List<KeyRow> = twoKeys, tx: Boolean? = true, langs: List<String> = languages, pending: List<String> = emptyList()) =
        SettingsState(perms, true, "hidden", langs, storage, server, tx, keys, pending)
    private val serverMode = settings(storage = STORAGE_SERVER, server = view(), keys = emptyList())

    // --- 1.12.0: one status line, Ajustes without hidden parts, the guide with languages ---

    private val srv = Engines(server = true, serverTranscribes = true)
    @Test fun homeAllWorks() = shot("home-all-works", content = home(HomeState(null, server = Server(ServerKind.Ok), items = several)))
    @Test fun homeAllWorksServerMode() = shot("home-all-works-server", content = home(HomeState(null, server = Server(ServerKind.Ok), engines = srv, items = several)))
    @Test fun homeNoServer() = shot("home-issue-no-server", content = home(HomeState(null, server = Server(ServerKind.Unset), engines = srv, items = several)))
    @Test fun homeNoServerDark() = shot("dark-home-issue-no-server", dark = true, content = home(HomeState(null, server = Server(ServerKind.Unset), engines = srv, items = several)))
    @Test @Config(qualifiers = "w360dp-h1100dp-port-xxhdpi") fun homeNoServerBig() = shot("font-scale-1.3-home-issue-no-server", fontScale = 1.3f, content = home(HomeState(null, server = Server(ServerKind.Unset), engines = srv, items = several)))
    @Test fun homeRejected() = shot("home-issue-rejected", content = home(HomeState(null, server = Server(ServerKind.Token, 2), engines = srv, items = several)))
    @Test fun homeServerDown() = shot("home-issue-server-down", content = home(HomeState(null, server = Server(ServerKind.Stale, 3), engines = srv, items = several)))
    @Test fun homeServerNoTx() = shot("home-issue-server-no-transcription", content = home(HomeState(null, server = Server(ServerKind.Ok), engines = Engines(server = true, serverTranscribes = false), items = several)))
    @Test fun homeNoKeys() = shot("home-issue-no-keys", content = home(HomeState(null, server = Server(ServerKind.Unset), engines = Engines(0, 0), items = several)))
    @Test fun homeNoKeysDark() = shot("dark-home-issue-no-keys", dark = true, content = home(HomeState(null, server = Server(ServerKind.Unset), engines = Engines(0, 0), items = several)))
    @Test fun homeLowSpace() = shot("home-issue-low-space", content = home(HomeState(null, freeBytes = 740_000_000, items = several)))

    private fun setup(s: SetupState) = @Composable { SetupScreen(s, SetupActions()) }

    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun setupFirstRun() = shot("setup-first-run", content = setup(SetupState(noPerms, null, null, languages)))
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun setupFirstRunDark() = shot("dark-setup-first-run", dark = true, content = setup(SetupState(noPerms, null, null, languages)))
    @Test @Config(qualifiers = "w360dp-h3300dp-port-xxhdpi") fun setupFirstRunBig() = shot("font-scale-1.3-setup-first-run", fontScale = 1.3f, content = setup(SetupState(noPerms, null, null, languages)))
    @Test @Config(qualifiers = "w360dp-h1700dp-port-xxhdpi") fun setupNothingChosen() = shot("setup-nothing-chosen", content = setup(SetupState(allPerms, null, null, languages)))
    @Test @Config(qualifiers = "w360dp-h1800dp-port-xxhdpi") fun setupLocalNoKey() = shot("setup-local-no-key", content = setup(SetupState(allPerms, STORAGE_LOCAL, null, languages, 0)))
    @Test @Config(qualifiers = "w360dp-h1800dp-port-xxhdpi") fun setupLocalNoKeyDark() = shot("dark-setup-local-no-key", dark = true, content = setup(SetupState(allPerms, STORAGE_LOCAL, null, languages, 0)))
    @Test @Config(qualifiers = "w360dp-h2500dp-port-xxhdpi") fun setupLocalNoKeyBig() = shot("font-scale-1.3-setup-local-no-key", fontScale = 1.3f, content = setup(SetupState(allPerms, STORAGE_LOCAL, null, languages, 0)))
    @Test @Config(qualifiers = "w360dp-h1700dp-port-xxhdpi") fun setupLocalReady() = shot("setup-local-ready", content = setup(SetupState(allPerms, STORAGE_LOCAL, null, languages, 2)))
    @Test @Config(qualifiers = "w360dp-h1800dp-port-xxhdpi") fun setupServerChoice() = shot("setup-server-choice", content = setup(SetupState(allPerms, STORAGE_SERVER, null, languages)))
    @Test @Config(qualifiers = "w360dp-h1800dp-port-xxhdpi") fun setupServerChoiceDark() = shot("dark-setup-server-choice", dark = true, content = setup(SetupState(allPerms, STORAGE_SERVER, null, languages)))
    @Test @Config(qualifiers = "w360dp-h2500dp-port-xxhdpi") fun setupServerChoiceBig() = shot("font-scale-1.3-setup-server-choice", fontScale = 1.3f, content = setup(SetupState(allPerms, STORAGE_SERVER, null, languages)))
    @Test @Config(qualifiers = "w360dp-h1700dp-port-xxhdpi") fun setupConnected() = shot("setup-connected", content = setup(SetupState(allPerms, STORAGE_SERVER, view(), languages)))
    @Test @Config(qualifiers = "w360dp-h1700dp-port-xxhdpi") fun setupConnectedDark() = shot("dark-setup-connected", dark = true, content = setup(SetupState(allPerms, STORAGE_SERVER, view(), languages)))
    @Test @Config(qualifiers = "w360dp-h1700dp-port-xxhdpi") fun setupChecking() = shot("setup-checking", content = setup(SetupState(allPerms, STORAGE_SERVER, view(checking = true), languages)))
    @Test @Config(qualifiers = "w360dp-h1700dp-port-xxhdpi") fun setupDenied() = shot("setup-denied", content = setup(SetupState(allPerms, STORAGE_SERVER, view(ServerResult.Denied), languages)))
    @Test @Config(qualifiers = "w360dp-h1700dp-port-xxhdpi") fun setupUnreachable() = shot("setup-unreachable", content = setup(SetupState(allPerms, STORAGE_SERVER, view(ServerResult.Unreachable), languages)))
    // a field in a dialog blinks its caret forever, so these step the clock by hand
    @Test @Config(qualifiers = "w360dp-h1700dp-port-xxhdpi") fun setupServerDialog() = shot("setup-type-dialog", screen = true, act = { rule.mainClock.autoAdvance = false; rule.onNodeWithText("Escribir dirección y contraseña").performClick(); rule.mainClock.advanceTimeBy(500) }, content = setup(SetupState(allPerms, STORAGE_SERVER, null, languages)))
    @Test @Config(qualifiers = "w360dp-h1800dp-port-xxhdpi") fun setupKeyDialog() = shot("setup-key-dialog", screen = true, act = { rule.mainClock.autoAdvance = false; rule.onNodeWithText("Añadir clave").performClick(); rule.mainClock.advanceTimeBy(500) }, content = setup(SetupState(allPerms, STORAGE_LOCAL, null, languages, 0)))
    @Test @Config(qualifiers = "w360dp-h1700dp-port-xxhdpi") fun setupLanguagesDialog() = shot("setup-languages-dialog", screen = true, act = { rule.onNodeWithText("Cambiar").performClick() }, content = setup(SetupState(allPerms, null, null, languages)))

    @Test @Config(qualifiers = "w360dp-h2400dp-port-xxhdpi") fun settingsPhone() = shot("settings-phone", content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2400dp-port-xxhdpi") fun settingsPhoneDark() = shot("dark-settings-phone", dark = true, content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h3200dp-port-xxhdpi") fun settingsPhoneBig() = shot("font-scale-1.3-settings-phone", fontScale = 1.3f, content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun settingsServer() = shot("settings-server", content = { SettingsScreen(serverMode, SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun settingsServerDark() = shot("dark-settings-server", dark = true, content = { SettingsScreen(serverMode, SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h3000dp-port-xxhdpi") fun settingsServerBig() = shot("font-scale-1.3-settings-server", fontScale = 1.3f, content = { SettingsScreen(serverMode, SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2600dp-port-xxhdpi") fun settingsProblems() = shot("settings-problems", content = { SettingsScreen(settings(somePerms, STORAGE_SERVER, view(ServerResult.Denied), emptyList(), false, pending = listOf("2026-12-02_10-00-00_manual_0a1b2c3d4e5f · audio · pendiente")), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2500dp-port-xxhdpi") fun settingsNotConnected() = shot("settings-server-not-connected", content = { SettingsScreen(settings(storage = STORAGE_SERVER, server = null, keys = emptyList(), tx = null), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun settingsNoKeys() = shot("settings-no-keys", content = { SettingsScreen(settings(keys = emptyList()), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2700dp-port-xxhdpi") fun settingsMissingPerms() = shot("settings-missing-permissions", content = { SettingsScreen(settings(noPerms), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun settingsKeyProblems() = shot("settings-key-problems", content = { SettingsScreen(settings(keys = listOf(
        KeyRow("AIza…9kLm", "Gemini", KeyStatus.Cooling(System.currentTimeMillis() + 3_600_000)), KeyRow("AIza…q1Wz", "Gemini", KeyStatus.Refused), KeyRow("AIza…0pOi", "Gemini", KeyStatus.Untested))), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun languagesDialog() = shot("languages-dialog", screen = true, act = { rule.onAllNodes(androidx.compose.ui.test.hasText("Cambiar"))[0].performClick() }, content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun languagesDialogDark() = shot("dark-languages-dialog", dark = true, screen = true, act = { rule.onAllNodes(androidx.compose.ui.test.hasText("Cambiar"))[0].performClick() }, content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun keyDialog() = shot("add-key-dialog", screen = true, act = { rule.mainClock.autoAdvance = false; rule.onNodeWithText("Añadir clave").performClick(); rule.mainClock.advanceTimeBy(500) }, content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun shareServer() = shot("share-dialog-server", screen = true, act = { rule.onNodeWithText("Compartir configuración").performClick() }, content = { SettingsScreen(serverMode, SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun shareKeys() = shot("share-dialog-keys", screen = true, act = { rule.onNodeWithText("Compartir configuración").performClick() }, content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun shareKeysDark() = shot("dark-share-dialog-keys", dark = true, screen = true, act = { rule.onNodeWithText("Compartir configuración").performClick() }, content = { SettingsScreen(settings(), SettingsActions()) })
    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun settingsDisconnect() = shot("settings-disconnect-dialog", screen = true, act = { rule.onAllNodes(androidx.compose.ui.test.hasText("Solo en este móvil"))[0].performClick() }, content = { SettingsScreen(serverMode, SettingsActions()) })
}
