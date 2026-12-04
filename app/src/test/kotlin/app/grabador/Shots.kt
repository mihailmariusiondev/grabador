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
import app.grabador.ui.ProbeUi
import androidx.compose.ui.test.performScrollToNode
import app.grabador.ui.Up
import com.github.takahirom.roborazzi.captureRoboImage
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

    private fun shot(name: String, dark: Boolean = false, fontScale: Float = 1f, content: @Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) { AppTheme(dark, content) }
        }
        rule.onRoot().captureRoboImage(File(out, "$name.png").path)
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



    @Test @Config(qualifiers = "w360dp-h1700dp-port-xxhdpi") fun settingsTall() = shot("settings-tall", content = { SettingsScreen(settings(), SettingsActions()) })

    @Test @Config(qualifiers = "w360dp-h2300dp-port-xxhdpi") fun settingsBigFont() = shot("font-scale-1.3-settings", fontScale = 1.3f, content = { SettingsScreen(settings(), SettingsActions()) })

    private fun settings(probe: ProbeUi = ProbeUi()) = SettingsState(
        accessibility = true, mic = true, phone = true, callLog = false, storage = false, notifications = true, battery = false,
        auto = true, bubble = "hidden", server = "https://receiver.example.invalid", probe = probe,
    )

    @Test fun settingsLight() = shot("settings", content = { SettingsScreen(settings(), SettingsActions()) })

    @Test fun settingsDark() = shot("dark-settings", dark = true, content = { SettingsScreen(settings(), SettingsActions()) })

    @Test fun settingsProbe() {
        val lines = listOf(
            "Estado de llamada activa, altavoz sí",
            "VOICE_CALL: IllegalArgumentException: Error code -2 when initializing native AudioRecord object.",
            "VOICE_DOWNLINK: AudioRecord no inicializado", "VOICE_UPLINK: AudioRecord no inicializado",
            "VOICE_COMMUNICATION: -38.2 dBFS, pico 910, 64000 muestras, silenciada por Android",
            "VOICE_RECOGNITION: -31.5 dBFS, pico 4200, 64000 muestras", "MIC: -31.7 dBFS, pico 4100, 64000 muestras",
            app.grabador.Probe.PLAYBACK_NOTE,
        )
        rule.setContent { AppTheme(false) { SettingsScreen(settings(ProbeUi(false, lines)), SettingsActions()) } }
        rule.onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToNode(androidx.compose.ui.test.hasText("Compartir resultados"))
        rule.onRoot().captureRoboImage(File(out, "settings-probe.png").path)
    }
}
