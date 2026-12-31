package app.grabador

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.MediaStore
import android.provider.Settings
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import app.grabador.ui.Issue
import app.grabador.ui.Panel
import app.grabador.ui.TxState
import app.grabador.ui.Up
import app.grabador.ui.person
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as Phone
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

/** The app as it runs, with a phone's recordings under it: where each step leads, what Back does, and what nothing does by itself. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Phone(sdk = [35], qualifiers = "w360dp-h800dp-port-xxhdpi")
class AppTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var scenario: ActivityScenario<MainActivity>? = null

    /** Rows of the phone's media store, newest first: name to seconds. */
    private val rows = mutableListOf<String>()
    private val store = object : ContentProvider() {
        override fun onCreate() = true
        override fun query(u: Uri, p: Array<String>?, q: Bundle?, c: CancellationSignal?): Cursor = if (q?.getInt(MediaStore.QUERY_ARG_MATCH_PENDING) == MediaStore.MATCH_ONLY) MatrixCursor(p!!) else query(u, p, null, null, null) // no half-made rows
        override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor = MatrixCursor(p!!).apply {
            rows.forEachIndexed { i, name -> addRow(p.map<String, Any> { when (it) { MediaStore.Audio.Media._ID -> i + 1L; MediaStore.Audio.Media.DISPLAY_NAME -> "$name.m4a"; MediaStore.Audio.Media.DURATION -> 192_000L; else -> 1_796_000_000L } }) }
        }
        override fun getType(u: Uri) = null
        override fun insert(u: Uri, v: ContentValues?) = null
        override fun delete(u: Uri, s: String?, a: Array<String>?) = 1.also { rows.removeAt(ContentUris.parseId(u).toInt() - 1) }
        override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    private fun name(day: LocalDate, hour: Int, number: String, n: Int) = "%s_%02d-00-00_%s_entrante_%012x".format(day, hour, number, 0xa00000000000L + n)

    @Before fun phone() {
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, store)
        Prefs(app).languages = listOf("es")
        runCatching { WorkManager.initialize(app, Configuration.Builder().setExecutor { }.build()) } // passes are queued and never run: nothing leaves this machine
        org.robolectric.shadows.ShadowStatFs.registerStats(android.os.Environment.getExternalStorageDirectory().path, 10_000_000, 10_000_000, 10_000_000)
        val today = LocalDate.now()
        for (i in 0 until 30) rows += name(today.minusDays(i / 6L), 20 - i % 6, "+3491500%04d".format(if (i % 3 == 0) 7 else i), i)
        for (r in rows) ("[00:00] Operadora: Hola, dígame.\n[00:05] Tú: Llamo por el pedido ${r.takeLast(2)}.\n" + (1..30).joinToString("\n") { "[%02d:30] Operadora: Frase número %d de la llamada.".format(it, it) }).let { Tx.file(app, r).writeText(it); Search.put(app, r, it) } // the index outlives a test, and one of them deletes
    }

    @After fun close() { scenario?.close() }

    private fun give() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG)
        Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "${app.packageName}/${GrabadorService::class.java.name}")
        Settings.Secure.putString(app.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, "1")
        @Suppress("UNCHECKED_CAST") (GrabadorService::class.java.getDeclaredField("connected\$delegate").apply { isAccessible = true }.get(null) as androidx.compose.runtime.MutableState<Boolean>).value = true // as if Android had started it
    }

    private fun open() { scenario = ActivityScenario.launch(MainActivity::class.java); settle() }

    /** The lists are read on other threads: waits for them for real. */
    private fun settle(what: () -> Boolean = { true }) { repeat(3) { Thread.sleep(60); rule.waitForIdle() }; runCatching { rule.waitUntil(10_000) { Thread.sleep(20); what() } }.onFailure { throw AssertionError("on screen: " + rule.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes().flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }, it) } }
    private fun count(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().size
    private fun seen(text: String) = count(text) > 0
    private fun back() { scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }; settle() }
    private fun press(text: String) { rule.onNode(hasText(text) and hasClickAction()).performClick(); settle() }
    private fun tap(says: String) { rule.onNodeWithContentDescription(says).performClick(); settle() }
    private val list get() = rule.onNode(hasScrollToIndexAction())
    private fun top() = rule.onAllNodesWithTag("row").fetchSemanticsNodes().map { it.config[SemanticsProperties.Text][0].text + it.boundsInRoot.top }.first()
    private fun atHome() = rule.onAllNodesWithContentDescription("Buscar en lo que se dijo").fetchSemanticsNodes().isNotEmpty()
    private fun dialogs() = rule.onAllNodes(isDialog()).fetchSemanticsNodes().size

    // --- the guide ---

    @Test fun aNewPhoneStartsInTheGuideWhichStaysThroughARotationAndNeverComesBack() {
        rows.clear()
        open()
        assertTrue(seen("1 de 4"))
        scenario!!.recreate(); settle(); assertTrue(seen("1 de 4"))
        back(); assertTrue(atHome()); assertEquals(0, count("1 de 4")); assertTrue(seen("Las llamadas no se graban")) // what is missing is a notice, with its button
        scenario!!.recreate(); settle(); assertEquals(0, count("1 de 4"))
    }

    @Test fun losingAPermissionOrTheLastKeyIsANoticeOnTheListNotTheGuide() {
        give(); Prefs(app).geminiKeys = listOf("AIza" + "a".repeat(35))
        open()
        assertTrue(atHome())
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        scenario!!.moveToState(androidx.lifecycle.Lifecycle.State.STARTED); scenario!!.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED); settle()
        assertTrue(seen("Las llamadas no se graban")); assertEquals(0, count("2 de 4"))
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        tap("Ajustes"); press("Avanzado"); press("AIza…aaaa"); rule.onNodeWithText("Quitar").performClick(); settle()
        assertTrue(seen("Avanzado")); assertEquals(0, count("4 de 4")) // still where the person was
        back(); back()
        settle { seen("Falta la clave para tener el texto") }
        assertEquals(listOf(null, null, null, null, null, Panel.Key, Panel.Key, Panel.Server, Panel.Server, Panel.Languages), Issue.entries.map(::panelOf)) // each button opens the field itself, not the top of the settings (a field on screen never lets a test get idle: see Shots)
    }

    /** The other side's process is gone after a restart: a notice whose button leads to what brings it back; not over a call, and not once it answers again. */
    @Test fun callsWithOneSideAreANoticeUntilTheProcessIsBack() {
        val text = app.getString(R.string.issue_side); val token = "ab12cd34".repeat(8)
        val sp = app.getSharedPreferences("both", 0).apply { edit().putBoolean("on", true).putBoolean("ran", true).putString("token", token).putInt("port", java.net.ServerSocket(0).use { it.localPort }).commit() }
        @Suppress("UNCHECKED_CAST") val live = GrabadorService::class.java.getDeclaredField("live\$delegate").apply { isAccessible = true }.get(null) as androidx.compose.runtime.MutableState<Live?>
        try {
            give(); Prefs(app).geminiKeys = listOf("AIza" + "a".repeat(35))
            open(); assertEquals(0, count(text)) // nobody has looked yet
            Both.kick("watch"); settle { seen(text) }
            live.value = Live("a1b2c3d4e5f6", "entrante", android.os.SystemClock.elapsedRealtime(), null); settle { !seen(text) }
            live.value = null; settle { seen(text) }
            press("Revisar"); assertTrue(seen("Avanzado")); back(); assertTrue(atHome())
            java.net.ServerSocket(0, 8, java.net.InetAddress.getByName(LOOPBACK)).use { s ->
                Thread { runCatching { CallServer(token, { error("no") }, { false }, {}).serve(s) } }.apply { isDaemon = true; start() }
                sp.edit().putInt("port", s.localPort).commit(); Both.kick("wifi"); settle { !seen(text) }
            }
        } finally { live.value = null; Both.off() }
    }

    /** «Texto mientras hablas»: the switch; then the recording in progress is on the list, opens on what has been said, and once hung up is the recording's own screen. */
    @Test fun theRecordingBeingWrittenIsOnTheListOpensAndBecomesTheRecording() {
        @Suppress("UNCHECKED_CAST") fun <T> state(name: String) = GrabadorService::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(null) as androidx.compose.runtime.MutableState<T>
        val live = state<Live?>("live"); val said = state<Pair<String, String>?>("said")
        dictationApp()
        fun shows(t: String) = rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty()
        val id = "a1b2c3d4e5f6"
        try {
            give(); open()
            tap("Ajustes"); assertEquals(false, Prefs(app).liveText); assertTrue(seen("Llega al terminar"))
            row("Texto mientras hablas")
            assertTrue(Prefs(app).liveText); assertTrue(seen("Lo escribe la app de dictado"))
            back(); assertTrue(atHome()); assertEquals(0, count("En curso"))
            said.value = id to ""; live.value = Live(id, "entrante", android.os.SystemClock.elapsedRealtime(), "+34915009999")
            settle { seen("En curso") }
            assertTrue(shows("tócala para ver el texto"))
            said.value = id to "[00:02] Yo: hola, buenas\n[00:05] Otro: ~ le llamo por"
            settle { shows("le llamo por") }
            rule.onNodeWithTag("ongoing").performClick(); settle { shows("hola, buenas") }
            assertTrue(shows("Al colgar, Gemini lo corrige")); assertTrue(shows("▌")); assertTrue(shows("Grabando"))
            back(); assertTrue(atHome()); rule.onNodeWithTag("ongoing").performClick(); settle { shows("hola, buenas") }
            LiveText.file(app, id).apply { parentFile!!.mkdirs(); writeText("[00:02] Yo: hola, buenas\n[00:05] Otro: le llamo por el pedido") }
            rows.add(0, "%s_23-00-00_+34915009999_entrante_%s".format(LocalDate.now(), id))
            live.value = null; GrabadorService.bump()
            settle { shows("le llamo por el pedido") }
            assertEquals(0, rule.onAllNodesWithTag("live").fetchSemanticsNodes().size) // the recording's own screen
            back(); assertTrue(atHome()); assertEquals(0, count("En curso"))
        } finally { live.value = null; said.value = null; LiveText.file(app, id).delete() }
    }

    @Test fun theGuideOpenedFromSettingsGoesBackThere() {
        give(); open(); tap("Ajustes")
        row("Abrir la guía")
        assertTrue(seen("1 de 4")); press("Seguir"); assertTrue(seen("2 de 4"))
        back(); assertTrue(seen("1 de 4")); back(); assertTrue(seen("Avanzado")) // one step each
    }

    // --- the settings say what happens ---

    /** A row further down than the screen: scrolled to, then pressed. */
    private fun row(name: String) { rule.onNode(hasText(name) and hasClickAction()).performScrollTo(); press(name) }

    /** A dictation app with its live service, signed like this one. */
    private fun dictationApp() {
        val pm = shadowOf(app.packageManager)
        val key = arrayOf(android.content.pm.Signature("aa"))
        pm.getInternalMutablePackageInfo(app.packageName).signatures = key
        pm.installPackage(android.content.pm.PackageInfo().apply { packageName = "app.dictado"; signatures = key; applicationInfo = android.content.pm.ApplicationInfo().also { it.packageName = "app.dictado" } })
        val service = android.content.ComponentName("app.dictado", "app.dictado.Live")
        pm.addServiceIfNotPresent(service).exported = true
        pm.addIntentFilterForService(service, android.content.IntentFilter("app.grabador.action.LIVE"))
    }

    /** Everything Android can be asked for, given. */
    private fun giveAll() {
        give()
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(android.os.PowerManager::class.java)).setIgnoringBatteryOptimizations(app.packageName, true)
    }

    /** Robolectric has no shared storage until it is given one, and asking for the access to it fails. */
    private fun storage() { org.robolectric.shadows.ShadowEnvironment.addExternalDir("shared") }

    private fun filesAccess(given: Boolean) = shadowOf(app.getSystemService(android.app.AppOpsManager::class.java))
        .setMode("android:manage_external_storage", app.applicationInfo.uid, app.packageName, if (given) android.app.AppOpsManager.MODE_ALLOWED else android.app.AppOpsManager.MODE_ERRORED)

    private val server = backupConfig("https://copias.example.invalid", "p".repeat(64))

    @Test fun theCallsAndTheButtonPromiseNothingWithoutAccessibility() {
        Prefs(app).bubble = "always"
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_PHONE_STATE)
        open(); if (seen("1 de 4")) back(); tap("Ajustes")
        assertEquals(0, count("Todas, siempre")); assertEquals(0, count("Siempre a la vista"))
        assertTrue(seen("No puede: mira Permisos")); assertTrue(seen("No puede: falta Accesibilidad"))
    }

    @Test fun withTheCallsOffTheButtonStillRecordsThem() {
        give(); Prefs(app).auto = false
        open(); tap("Ajustes")
        assertEquals(0, count("Ninguna: solo notas de voz")); assertTrue(seen("Solo si pulsas grabar"))
    }

    @Test fun callsSwitchedOffByThePersonHideNoOtherNotice() {
        give(); Prefs(app).apply { auto = false; geminiKeys = emptyList() }
        open()
        assertTrue(seen("Falta la clave para tener el texto")); assertEquals(0, count("Las llamadas no se graban"))
    }

    @Test fun withoutTheDictationAppThereIsNoLiveTextSwitch() {
        give(); open(); tap("Ajustes"); assertEquals(0, count("Texto mientras hablas"))
        row("Avanzado"); assertEquals(0, count("Texto mientras hablas")); assertEquals(0, count("En directo"))
    }

    @Test fun aCopyWithoutItsAccessIsNotAllInOrderAndATapOnlyAsksForIt() {
        giveAll(); storage(); filesAccess(false); Prefs(app).apply { configureBackup(server); copy(Copy.Photos, true) }
        open(); tap("Ajustes")
        assertEquals(0, count("Todo en orden")); assertEquals(0, count("Todos concedidos"))
        row("Avanzado"); assertTrue(seen("Falta el permiso: toca para darlo"))
        row("Fotos y vídeos")
        assertTrue("still on", Prefs(app).copies(Copy.Photos))
        filesAccess(true); leaveAndComeBack()
        assertTrue("given: it stays on", Prefs(app).copies(Copy.Photos))
    }

    @Test fun aCopyWhoseAccessIsRefusedGoesOff() {
        giveAll(); Prefs(app).apply { configureBackup(server); copy(Copy.Sms, true) }
        open(); tap("Ajustes"); row("Avanzado"); row("SMS")
        leaveAndComeBack() // Android's question, answered no, or not even shown
        assertFalse(Prefs(app).copies(Copy.Sms)); assertEquals(0, count("Falta el permiso: toca para darlo"))
    }

    private fun leaveAndComeBack() { scenario!!.moveToState(androidx.lifecycle.Lifecycle.State.STARTED); scenario!!.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED); settle() }

    @Test fun aCopyThatHoldsVideosForWifiAndALinkWithThePasswordSaySo() {
        giveAll(); storage(); filesAccess(true)
        Prefs(app).apply { configureBackup(server); geminiKeys = listOf("AIza" + "a".repeat(35)); copy(Copy.Photos, true); copy(Copy.Downloads, true) }
        open(); tap("Ajustes"); row("Avanzado")
        assertEquals(1, count("Lo nuevo; vídeos, con wifi")); assertEquals(1, count("Lo nuevo; más de 10 MB, con wifi"))
        assertEquals(0, count("Un enlace con tus claves")); assertEquals(1, count("Un enlace con claves y contraseña"))
    }

    @Test fun bothSidesAreNotPromisedBeforeTheyAreThere() {
        app.getSharedPreferences("both", 0).edit().putBoolean("on", true).commit()
        try {
            give(); open(); tap("Ajustes"); row("Avanzado")
            assertEquals(0, count("También con auriculares")); assertEquals(0, count("Sí, también con auriculares"))
            assertTrue(seen("Ahora, solo el micrófono"))
        } finally { Both.off() }
    }

    @Test fun theModeChosenShowsInItsRow() {
        give(); open(); tap("Ajustes"); row("Modo")
        assertEquals(1, dialogs()); press("Oscuro"); settle { seen("Siempre oscuro") }
        assertEquals("dark", app.getSharedPreferences("grabador", 0).getString("mode", null)); assertEquals(0, dialogs())
    }

    // --- Back ---

    @Test fun backUndoesTheLastStepAndNeverMoreThanOne() {
        give(); open()
        settle { rule.onAllNodesWithTag("row").fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithTag("row")[0].performClick(); settle { seen("Hola, dígame.") }
        tap("Más opciones"); press("Todas las llamadas con +34 915 000 007"); assertTrue(seen("11 llamadas"))
        rule.onAllNodesWithTag("row")[2].performClick(); settle { seen("Hola, dígame.") }
        back(); assertTrue(seen("11 llamadas"))
        back(); assertTrue(seen("Hola, dígame."))
        back(); assertTrue(atHome())
        rule.onNode(hasSetTextAction()).performTextInput("pedido"); settle { seen("30 resultados") }
        back(); assertTrue(atHome()); assertEquals(0, count("30 resultados")) // the search, not the app
        scenario!!.onActivity { assertEquals(false, it.isFinishing) }
        tap("Ajustes"); press("Avanzado"); back(); assertTrue(seen("Tu nombre")); back(); assertTrue(atHome())
        back(); scenario!!.onActivity { assertTrue(it.isFinishing) }
    }

    @Test fun deletingTheLastCallWithAPersonLeavesTheirEmptyScreen() {
        give(); open()
        settle { rule.onAllNodesWithTag("row").fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithTag("row")[1].performClick(); settle { seen("Hola, dígame.") }
        tap("Más opciones"); press("Todas las llamadas con +34 915 000 001"); assertTrue(seen("1 llamada"))
        rule.onAllNodesWithTag("row")[0].performClick(); settle { seen("Hola, dígame.") }
        tap("Más opciones"); press("Borrar"); press("Borrar para siempre")
        settle { rows.size == 29 && count("0 llamadas") == 0 && atHome() } // through its own detail, gone too
        rule.onAllNodesWithTag("row")[0].performClick(); settle { seen("Hola, dígame.") } // and the list answers
    }

    @Test fun twoQuickTapsOpenOneScreen() {
        give(); open()
        settle { rule.onAllNodesWithTag("row").fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.autoAdvance = false
        val row = rule.onAllNodesWithTag("row")[0]
        row.performClick(); row.performClick()
        rule.mainClock.autoAdvance = true; settle { seen("Hola, dígame.") }
        back(); assertTrue(atHome())
    }

    // --- places ---

    @Test fun eachListKeepsItsPlaceUnderAnotherScreenAndThroughARotation() {
        give(); open()
        settle { rule.onAllNodesWithTag("row").fetchSemanticsNodes().isNotEmpty() }
        list.performScrollToIndex(20); settle()
        val home = top()
        rule.onAllNodesWithTag("row")[2].performClick(); settle { seen("Hola, dígame.") }
        list.performScrollToIndex(15); settle()
        val turn = rule.onAllNodesWithText("Frase número", substring = true).fetchSemanticsNodes().first().config[SemanticsProperties.Text].toString()
        scenario!!.recreate(); settle { seen("Compartir").or(rule.onAllNodesWithText("Frase número", substring = true).fetchSemanticsNodes().isNotEmpty()) }
        assertEquals(turn, rule.onAllNodesWithText("Frase número", substring = true).fetchSemanticsNodes().first().config[SemanticsProperties.Text].toString())
        back(); settle { rule.onAllNodesWithTag("row").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(home, top())
        tap("Ajustes"); back(); assertEquals(home, top())
        scenario!!.recreate(); settle { rule.onAllNodesWithTag("row").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(home, top())
    }

    // --- search, sound, dialogs ---

    @Test fun aSearchHitOpensItsRecordingAtThatMoment() {
        give(); open()
        rule.onNode(hasSetTextAction()).performTextInput("dígame"); settle { seen("30 resultados") }
        rule.onAllNodesWithTag("row")[1].performClick(); settle { rule.onAllNodesWithText("Llamo por el pedido", substring = true).fetchSemanticsNodes().isNotEmpty() }
        back(); assertTrue(seen("30 resultados"))
    }

    @Test fun aSearchWaitsForAPauseInTheTyping() {
        give(); open()
        settle { rule.onAllNodesWithTag("row").fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.autoAdvance = false
        fun pass(frames: Int) = repeat(frames) { rule.mainClock.advanceTimeByFrame(); Thread.sleep(40) } // real time for the other threads
        rule.onNode(hasSetTextAction()).performTextInput("ped"); pass(9)
        assertEquals(0, count("30 resultados"))
        rule.onNode(hasSetTextAction()).performTextInput("ido"); pass(9)
        assertEquals(0, count("30 resultados")) // 300 ms since the first letter, half of it since the last
        for (i in 1..250) if (count("30 resultados") == 0) pass(1) // the search itself takes what the machine needs
        assertEquals(1, count("30 resultados"))
    }

    @Test fun aCancelledSearchStopsAtTheNextRecording() {
        val items = loadItems(app, Uploads(app), "", keyless = false)
        var read = 0; val job = Job()
        val phone = object : ContextWrapper(app) { override fun getFilesDir() = super.getFilesDir().also { read++; job.cancel() } } // every text read goes through here
        Search.get(app)
        runCatching { runBlocking { withContext(job) { find(phone, "pedido", items) } } }
        assertEquals(1, read)
        assertEquals(30, runBlocking { find(app, "pedido", items) }.size)
    }

    @Test fun nothingOpensADialogByItself() {
        give(); open()
        for (screen in listOf<() -> Unit>({}, { tap("Ajustes") }, { press("Avanzado") }, { back(); back() }, { scenario!!.recreate(); settle() })) { screen(); assertEquals(0, dialogs()) }
    }

    /** A configuration link is the one thing that arrives from outside, and only because the person tapped it. */
    @Test fun aConfigurationLinkAsksOnceAndSaysWhatItBrings() {
        give()
        val link = ConfigLink.encode(SharedConfig(null, listOf("AIza" + "b".repeat(35))))
        open()
        scenario!!.onActivity {
            val launched = it.intent
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, Intent(app, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse(link)))
            assertEquals(null, it.intent.data) // the link is not kept: coming back from the recents list cannot ask again
            it.intent = launched // the scenario knows its activity by this
        }
        settle()
        assertEquals(1, dialogs()); rule.onNodeWithText("Guardar").performClick(); settle()
        assertEquals(0, dialogs()); assertEquals(1, Prefs(app).geminiKeys.size)
        scenario!!.recreate(); settle(); assertEquals(0, dialogs())
    }

    // --- a recording that could not be saved ---

    @Test fun aRecordingStillToBeSavedIsARowThatOnlyInformsUntilItIsSaved() {
        val id = "b1b2c3d4e5f6"; val raw = java.io.File(Library.pendingDir(app), "$id.aac").apply { writeText("no sound frame in it") }
        Recs(app)[id] = Meta(System.currentTimeMillis(), "entrante", "+34915000001")
        fun unsaved() = loadItems(app, Uploads(app), "", keyless = false).filter { it.failWhy == "unsaved" }
        Library.busy += id; assertEquals(0, unsaved().size); Library.busy -= id // being recorded or saved
        with(unsaved().single()) { assertEquals(null, uri); assertEquals("entrante", kind); assertEquals(null, person); assertEquals(LocalDate.now(), at.toLocalDate()) }
        rows.add(0, name(LocalDate.now(), 23, "+34915000001", 99).dropLast(12) + id); assertEquals(0, unsaved().size); rows.removeAt(0) // published, only its raw file is left over
        give(); open()
        settle { seen("Sin guardar todavía, se reintenta") }
        rule.onNodeWithText("Sin guardar todavía, se reintenta").assert(hasClickAction().not()) // nothing to play, open or delete
        rule.onNode(hasSetTextAction()).performTextInput("pedido"); settle { seen("30 resultados") }; back()
        settle { seen("+34 915 000 001") }
        press("+34 915 000 001"); settle { seen("Hola, dígame.") } // by its name: where it is depends on the hour
        tap("Más opciones"); press("Todas las llamadas con +34 915 000 001"); assertTrue(seen("1 llamada")); back(); back()
        Library.recoverOrphans(app); assertEquals(false, raw.exists()) // the retry of every 15 minutes: here it finds that there is no sound
        settle { seen("No se grabó nada") && !seen("Sin guardar todavía, se reintenta") } // by itself, with the app open
    }

    /** What the list shows of each recording is what its files say. */
    @Test fun theListIsReadFromTheRecordingsTheirTextsAndTheirMarks() {
        Tx.file(app, rows[1]).delete()
        Marks(app).add(SILENT_ALL, idOf(rows[2])!!); Marks(app).add(Marks.FAILED, "1796000000000|manual|mic")
        TxInfos(app)[idOf(rows[3])!!] = TxInfo(listOf("groq:m"), null, 0); TxStates(app)[idOf(rows[3])!!] = "redo"
        val url = "https://receiver.example.invalid"; val up = Uploads(app)
        up[idOf(rows[0])!!] = receipt("a".repeat(64), url, 5L); up[idOf(rows[3])!!] = "err:HTTP 500"
        val byName = loadItems(app, up, url, keyless = false).associateBy { it.name }
        with(byName[rows[0]]!!) { assertEquals(Up.Done, this.up); assertEquals(5L, upAt); assertTrue(words!!.startsWith("Hola, dígame. Llamo por el pedido 00.")); assertEquals(TxState.Done, tx) }
        assertEquals(TxState.Waiting, byName[rows[1]]!!.tx)
        assertEquals(SILENT_ALL, byName[rows[2]]!!.silent)
        with(byName[rows[3]]!!) { assertTrue(oldText && redo && this.up is Up.Failed) }
        assertEquals("mic", byName[""]!!.failWhy); assertEquals(null, byName[""]!!.uri)
        assertEquals(TxState.Key, loadItems(app, up, url, keyless = true).first { it.name == rows[1] }.tx)
        val quick = loadItems(app, up, url, keyless = false, read = 1)
        assertEquals(31, quick.size); assertEquals(null, quick.first { it.name == rows[5] }.words) // the first screen does not wait for the last text
    }
}
