package app.grabador

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import app.grabador.ui.Issue
import app.grabador.ui.oneSide
import androidx.test.core.app.ApplicationProvider
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The switch of «Grabar los dos lados» against Android's settings: what it remembers and what it turns off, and the notification that takes the code. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h3200dp-port-xxhdpi")
class BothSwitchTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val sp = c.getSharedPreferences("both", 0)
    private val token = "ab12cd34".repeat(8)
    // Robolectric keeps a number and a text under one name apart, Android does not: the switches are numbers here, the pairing's time a text
    private fun put(k: String, v: String) = if (k == TIME) Settings.Global.putString(c.contentResolver, k, v) else Settings.Global.putInt(c.contentResolver, k, v.toInt())
    private fun get(k: String): String? = if (k == TIME) Settings.Global.getString(c.contentResolver, k) else Settings.Global.getInt(c.contentResolver, k, -1).toString()
    private fun until(seconds: Long = 5, what: () -> Boolean) { val end = System.nanoTime() + seconds * 1_000_000_000; while (!what()) { assertTrue("too slow", System.nanoTime() < end); Thread.sleep(10) } }

    private fun process(quit: () -> Unit): Int = ServerSocket(0, 8, InetAddress.getByName(LOOPBACK)).let { s -> Thread { runCatching { CallServer(token, { error("no") }, { false }, quit).serve(s) } }.apply { isDaemon = true; start() }; s.localPort }

    @Test fun offTurnsOffOnlyWhatTheSetupTurnedOnAndEndsTheProcess() {
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        put("development_settings_enabled", "1"); put("adb_enabled", "1"); put("adb_wifi_enabled", "0") // a phone that already had USB debugging
        Both.begin()
        assertTrue(Both.on)
        put("adb_wifi_enabled", "1") // the person, in the setup
        val quit = CountDownLatch(1)
        sp.edit().putBoolean("paired", true).putString("token", token).putInt("port", process(quit::countDown)).commit()
        assertTrue(Both.alive())
        Both.look("test") // with the process running: the pairing loses its end
        until { get(TIME) == "0" }
        Both.off()
        assertTrue(quit.await(5, TimeUnit.SECONDS))
        until { get("adb_wifi_enabled") == "0" && get(TIME) == null }
        assertEquals("1", get("adb_enabled")); assertEquals("1", get("development_settings_enabled")); assertEquals(Stays.Usb, Both.stays) // and the screen says so
        assertFalse(Both.on); assertFalse(Both.alive()); assertNull(Both.open())

        put("development_settings_enabled", "0"); put("adb_enabled", "0"); put(TIME, "3600000")
        Both.begin()
        for (k in listOf("development_settings_enabled", "adb_enabled")) put(k, "1")
        sp.edit().putString("pairing_time", "3600000").commit(); put(TIME, "0")
        Both.off()
        until { get("development_settings_enabled") == "0" && get("adb_enabled") == "0" && get(TIME) == "3600000" }
        assertNull(Both.stays)
    }

    /** Android as it is on a Wi-Fi it does not know: it puts the switch back to 0 and asks; the answer, whenever it comes, turns it on. */
    private fun asks(): Thread = Thread { try { while (true) { if (get("adb_wifi_enabled") == "1" && !answered) put("adb_wifi_enabled", "0"); Thread.sleep(20) } } catch (_: InterruptedException) {} }.apply { isDaemon = true; start() }
    private fun joinWifi(id: Int = 7) {
        val cm = c.getSystemService(android.net.ConnectivityManager::class.java)
        shadowOf(cm).clearAllNetworks() // it begins with one of its own
        val net = org.robolectric.shadows.ShadowNetwork.newInstance(id)
        shadowOf(cm).addNetwork(net, org.robolectric.shadows.ShadowNetworkInfo.newInstance(android.net.NetworkInfo.DetailedState.CONNECTED, android.net.ConnectivityManager.TYPE_WIFI, 0, true, true))
        shadowOf(cm).setNetworkCapabilities(net, org.robolectric.shadows.ShadowNetworkCapabilities.newInstance().also { shadowOf(it).addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI) })
    }
    private fun leaveWifi() = shadowOf(c.getSystemService(android.net.ConnectivityManager::class.java)).clearAllNetworks()
    @Volatile private var answered = false
    private fun answer() { answered = true; put("adb_wifi_enabled", "1"); c.contentResolver.notifyChange(Settings.Global.getUriFor("adb_wifi_enabled"), null) }

    @Test fun aLateAnswerToAndroidsQuestionDoesNotLeaveWirelessDebuggingOn() {
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        joinWifi()
        for (off in listOf(false, true)) { // still switched on, and switched off while the question was on the screen
            answered = false; put("adb_wifi_enabled", "0")
            sp.edit().clear().putBoolean("on", true).putBoolean("paired", true).putBoolean("granted", true).commit()
            val question = asks()
            Both.kick("boot", byHand = off) // by hand the question is waited for longer; a background start gives up after 3 s
            until(60) { org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(400)); Both.facts().let { it.resting || it.askedHere } && !Both.facts().starting }
            if (off) { Both.off(); until { !sp.contains("own") } } else sp.edit().putBoolean("paired", false).commit() // nothing to start: only the answer is on trial
            answer()
            until { shadowOf(android.os.Looper.getMainLooper()).idle(); get("adb_wifi_enabled") == "0" }
            Thread.sleep(200); assertEquals("0", get("adb_wifi_enabled"))
            question.interrupt()
        }
        sp.edit().putBoolean("late", true).commit(); put("adb_wifi_enabled", "1"); Both.init(c) // the app was killed in the middle of a start
        until { get("adb_wifi_enabled") == "0" && !sp.contains("late") }
        put("adb_wifi_enabled", "1"); c.contentResolver.notifyChange(Settings.Global.getUriFor("adb_wifi_enabled"), null) // and one the person turns on stays
        shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(300)
        assertEquals("1", get("adb_wifi_enabled"))
    }

    /** What is found behind the ports of this phone when they are all tried. */
    private fun phone(server: () -> java.net.Socket?) { Both.knock = server }
    private val memory = Both::class.java.getDeclaredField("asked").apply { isAccessible = true }.get(Both) as Asked<*>
    @org.junit.Before fun fresh() { // what one test was refused is nothing to the next
        phone { null } // the real one would try the ports of this machine
        memory.clear(); Both::class.java.getDeclaredField("fails").apply { isAccessible = true }.setInt(null, 0)
    }
    @org.junit.After fun reset() { phone { null }; org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build.VERSION::class.java, "SDK_INT", 35); sp.edit().putInt("port", 0).commit(); Both.off(); done() }

    /** Everything asked of the feature so far is over, whatever it waited for: its thread is one, and the clock runs. */
    private fun done() { var over = false; Both.check { _, _ -> over = true }; until(60) { org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(100)); shadowOf(android.os.Looper.getMainLooper()).idle(); over } }

    private fun looked(why: String = "watch", byHand: Boolean = false) { Both.kick(why, byHand); done() }

    /** Android 17 on a Wi-Fi it does not know: the switch stays on, there is no server, and only a yes brings one. */
    @Test fun aSwitchThatStaysOnWithoutAServerIsNotAYes() {
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        joinWifi(); put("adb_wifi_enabled", "0")
        sp.edit().putBoolean("on", true).putBoolean("paired", true).putBoolean("granted", true).commit()
        looked(byHand = true); assertFalse("up to Android 16 a switch that stays on is a yes", Both.facts().askedHere)
        org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build.VERSION::class.java, "SDK_INT", 37)
        looked(byHand = true)
        assertTrue(Both.facts().askedHere); assertEquals("0", get("adb_wifi_enabled"))
        put("adb_wifi_enabled", "1"); assertTrue(Both.facts().askedHere) // nor when it is the person who switches it on
        put("adb_wifi_enabled", "0")

        // the proof of «permitir siempre», with the process running
        sp.edit().putString("token", token).putInt("port", process {}).commit()
        var on = 0 // how many times it was switched on, as Android sees it
        var was = false
        var allows: (Int) -> Boolean = { true }
        phone { val now = get("adb_wifi_enabled") == "1"; if (now && !was) on++; was = now; if (now && allows(on)) java.net.Socket() else null }
        allows = { it == 1 }; looked(byHand = true)
        assertEquals(2, on); assertTrue("allowed once is not always", Both.facts().askedHere); assertEquals("0", get("adb_wifi_enabled"))
        on = 0; allows = { true }; looked(byHand = true)
        assertEquals(2, on); assertFalse(Both.facts().askedHere); assertEquals("0", get("adb_wifi_enabled"))
    }

    /** Android 17's side of it: the server runs once [yes] was said, and only the switch going from on to off ends it. */
    private inner class Server : Thread() {
        @Volatile var open = false
        init { isDaemon = true; start(); phone { if (open) java.net.Socket() else null } }
        override fun run() { try { var was = false; while (true) { val now = get("adb_wifi_enabled") == "1"; if (was && !now) open = false; was = now; sleep(5) } } catch (_: InterruptedException) {} }
    }

    private fun android17(wifi: Int = 7) {
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS, android.Manifest.permission.POST_NOTIFICATIONS)
        org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build.VERSION::class.java, "SDK_INT", 37)
        joinWifi(wifi); put("adb_wifi_enabled", "0")
        sp.edit().clear().putBoolean("on", true).putBoolean("ran", true).putBoolean("paired", true).putBoolean("granted", true).commit()
    }

    /** After a restart, the yes that comes late starts the server and leaves the switch off: however many looks came before it, the next one finds it, starts the process and closes it. */
    @Test fun aLateYesStartsTheProcess() {
        android17(); connected(true)
        val android = Server()
        looked("service"); repeat(3) { later(60_000); looked() }
        assertTrue(Both.facts().askedHere); assertEquals("0", get("adb_wifi_enabled"))
        assertEquals(c.getString(R.string.side_step), told().single().extras.getString("android.text"))
        android.open = true
        phone { if (android.open && get("adb_wifi_enabled") == "1") sp.edit().putString("token", token).putInt("port", process {}).commit(); if (android.open) java.net.Socket() else null } // what the start leaves there
        looked()
        assertTrue(Both.facts().alive); assertFalse(Both.facts().askedHere); assertEquals(0, told().size)
        until { !android.open }; assertEquals("0", get("adb_wifi_enabled")); android.interrupt()
    }

    /** The same yes with the process running: nothing needs that server, so it is closed, whatever changed since the question. */
    @Test fun aLateYesThatNobodyNeedsIsClosed() {
        for (since in listOf("nothing", "the app started again", "the Wi-Fi came again", "switched off")) {
            android17(wifi = 8)
            sp.edit().putString("token", token).putInt("port", process {}).commit()
            val android = Server()
            looked(byHand = true) // with the process there: the button asks nothing yet
            sp.edit().putInt("port", 0).commit(); looked(byHand = true); assertTrue(since, Both.facts().askedHere)
            sp.edit().putInt("port", process {}).commit(); looked(); looked(byHand = true); repeat(3) { looked() } // the button, and nobody answers
            when (since) { "the app started again" -> memory.clear(); "the Wi-Fi came again" -> joinWifi(9); "switched off" -> { Both.off(); done() } }
            android.open = true
            if (since == "the app started again") { Both.init(c); done() } else looked()
            assertFalse("left open after: $since", android.open); assertEquals("0", get("adb_wifi_enabled")); assertFalse(sp.contains("late"))
            var tries = 0; phone { tries++; null }; looked(); assertEquals("nothing is waited for any more", 0, tries)
            android.interrupt()
        }
    }

    /** The app may be killed with the question on the screen: that it was asked is on disk before the wait. */
    @Test fun theQuestionIsWrittenDownBeforeItsAnswerIsWaitedFor() {
        android17()
        val written = mutableListOf<Boolean>(); phone { written += sp.contains("pending"); null }
        looked(byHand = true)
        assertTrue("$written", written.isNotEmpty() && written.all { it })
    }

    /** Going through the ports is work: not during a recording, nor for a question that a restart of the phone ended. */
    @Test fun theServerIsLookedForOnlyWhileItMayCome() {
        android17()
        looked(byHand = true)
        sp.edit().putString("token", token).putInt("port", process {}).commit()
        var tries = 0; phone { tries++; null }
        looked(); assertEquals(1, tries)
        val live = GrabadorService::class.java.getDeclaredField("live\$delegate").apply { isAccessible = true }.get(null)
        @Suppress("UNCHECKED_CAST") (live as androidx.compose.runtime.MutableState<Live?>).run { value = Live("a1b2c3d4e5f6", "entrante", 0, null); Both.kick("watch"); Thread.sleep(300); value = null }
        done(); assertEquals("during a recording", 1, tries)
        leaveWifi(); looked(); assertEquals("without Wi-Fi", 1, tries); joinWifi()
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 5); looked(); assertEquals("after a restart", 1, tries)
    }

    /** An allowed Wi-Fi whose server takes 4.7 s, on a phone that needs 4 s to go through its ports: the first sweep misses it and the second one counts. */
    @Test fun aSlowServerIsStillAlwaysAllowed() {
        android17()
        looked(byHand = true); assertTrue(Both.facts().askedHere)
        sp.edit().putString("token", token).putInt("port", process {}).commit()
        fun now() = android.os.SystemClock.elapsedRealtime()
        val clock = Any(); var since = 0L // when it was switched on
        val watch = Thread { try { while (true) { synchronized(clock) { if (get("adb_wifi_enabled") != "1") since = 0L else if (since == 0L) since = now() }; Thread.sleep(2) } } catch (_: InterruptedException) {} }.apply { isDaemon = true; start() }
        phone { val up = synchronized(clock) { since > 0 && now() - since >= 4_700 }; org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(4)); if (up) java.net.Socket() else null }
        Both.kick("button", byHand = true)
        var over = false; Both.check { _, _ -> over = true }
        until(60) { org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(10)); shadowOf(android.os.Looper.getMainLooper()).idle(); over } // the clock at its own pace
        watch.interrupt()
        assertFalse(Both.facts().askedHere)
    }

    /** Up to Android 16 the switch comes on with the yes: one at the end of the 25 s still has the seconds its server needs. */
    @Test fun aYesAtTheLastMomentWaitsForItsServer() {
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        joinWifi(); answered = false; put("adb_wifi_enabled", "0")
        sp.edit().putBoolean("on", true).putBoolean("paired", true).putBoolean("granted", true).commit()
        fun now() = android.os.SystemClock.elapsedRealtime()
        val question = asks()
        var yes = 0L; var used = false
        phone { if (yes > 0 && now() - yes > 5_000) { used = true; java.net.Socket() } else null }
        Both.kick("button", byHand = true); until { sp.contains("late") }
        val began = now(); var over = false
        Both.check { _, _ -> over = true }
        until(60) {
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(if (now() - began < 18_000) 100 else 20)) // slow at the end: the app looks every 1.5 s of the real clock
            if (yes == 0L && now() - began >= 23_500) { yes = now(); answered = true; put("adb_wifi_enabled", "1") }
            shadowOf(android.os.Looper.getMainLooper()).idle(); over
        }
        question.interrupt()
        assertTrue(used); assertFalse(Both.facts().askedHere)
    }

    private fun told() = shadowOf(c.getSystemService(NotificationManager::class.java)).allNotifications.filter { it.extras.getString("android.title") == c.getString(R.string.issue_side) }
    private fun later(ms: Long) { org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(ms)); done(); done() } // what was due by then, and what that asked for
    @Suppress("UNCHECKED_CAST") private val service get() = GrabadorService::class.java.getDeclaredField("connected\$delegate").apply { isAccessible = true }.get(null) as androidx.compose.runtime.MutableState<Boolean>
    private fun connected(v: Boolean) { service.value = v }

    /** The phone restarted away from home: said on the screen at once and in one notification after two minutes; both go when it is back, and the next loss has its own. */
    @Test fun aRestartAwayFromHomeIsToldOnceUntilItIsBack() {
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        connected(true); leaveWifi()
        val closed = ServerSocket(0).use { it.localPort }
        sp.edit().putBoolean("on", true).putBoolean("paired", true).putBoolean("granted", true).putString("token", token).putInt("port", process {}).commit()
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 1)
        looked(); assertEquals(BothState.Ready, bothState(Both.facts())); assertNull(oneSide(Both.facts()))

        sp.edit().putInt("port", closed).commit(); Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 2)
        looked("service")
        assertEquals(Issue.SideWifi, oneSide(Both.facts())); assertEquals(0, told().size) // it may be coming back
        later(60_000); assertEquals(0, told().size)
        val audio = c.getSystemService(android.media.AudioManager::class.java)
        audio.mode = android.media.AudioManager.MODE_IN_CALL; later(70_000); looked(); assertEquals("in a call", 0, told().size)
        audio.mode = android.media.AudioManager.MODE_NORMAL; looked(); assertEquals(1, told().size)
        assertEquals(c.getString(R.string.side_wifi), told().single().extras.getString("android.text"))
        assertEquals(MainActivity::class.java.name, shadowOf(told().single().contentIntent).savedIntent.component!!.className)
        c.getSystemService(NotificationManager::class.java).cancelAll() // swiped away
        repeat(5) { later(900_000); looked() }; assertEquals("told again", 0, told().size)

        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 3); looked(); assertEquals("another restart", 1, told().size)
        sp.edit().putInt("port", process {}).commit(); looked("wifi") // back
        assertNull(oneSide(Both.facts())); assertEquals(0, told().size)
        sp.edit().putInt("port", closed).commit(); looked(); later(121_000); assertEquals("lost without a restart", 1, told().size)
        Both.off(); assertEquals(0, told().size)
    }

    /** At home, on the allowed Wi-Fi, the first starts after a restart may fail: nothing is told while one more is to come, and it is once none is. */
    @Test fun aRestartAtHomeTellsNothingWhileItIsBeingTried() {
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS, android.Manifest.permission.WRITE_SECURE_SETTINGS)
        connected(true); joinWifi()
        val closed = ServerSocket(0).use { it.localPort }
        for (bad in listOf(1, 2, 9)) {
            put("adb_wifi_enabled", "0")
            sp.edit().putBoolean("on", true).putBoolean("ran", true).putBoolean("paired", true).putBoolean("granted", true).putString("token", token).putInt("port", closed).commit()
            var tries = 0; var was = false; var most = 0
            phone { val on = get("adb_wifi_enabled") == "1"; if (on && !was) tries++; was = on; if (tries > bad) sp.edit().putInt("port", process {}).commit(); if (tries > bad) java.net.Socket() else null } // the start that works leaves a process there
            val switches = Thread { try { while (true) { if (get("adb_wifi_enabled") == "0") was = false; Thread.sleep(5) } } catch (_: InterruptedException) {} }.apply { isDaemon = true; start() }
            looked("service") // the only push: the rest are its own retries
            for (i in 1..130) { later(5_000); if (bad < 9) most = maxOf(most, told().size); if (Both.facts().alive) break }
            switches.interrupt()
            if (bad < 9) { assertTrue("back after $bad", Both.facts().alive); assertEquals(bad + 1, tries); assertEquals("told after $bad", 0, most) }
            else { assertEquals(4, tries); assertEquals(1, told().size); assertEquals(c.getString(R.string.side_fix), told().single().extras.getString("android.text")) }
            Both.off(); done()
        }
    }

    /** It is back before the two minutes are over; and who never had it, or has no call recorded at all, is told nothing. */
    @Test fun nothingIsToldIfItIsBackInTimeNorToWhoNeverHadIt() {
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        connected(true); leaveWifi()
        val closed = ServerSocket(0).use { it.localPort }
        sp.edit().putBoolean("on", true).putBoolean("paired", true).putBoolean("granted", true).putString("token", token).putInt("port", closed).commit()
        looked(); later(200_000); looked(); assertNull(oneSide(Both.facts())); assertEquals("never worked here", 0, told().size)
        sp.edit().putInt("port", process {}).commit(); looked()
        sp.edit().putInt("port", closed).commit(); looked("service"); assertNotNull(oneSide(Both.facts()))
        later(90_000); sp.edit().putInt("port", process {}).commit(); looked("wifi"); later(60_000); looked(); assertEquals("a restart at home", 0, told().size)
        connected(false); sp.edit().putInt("port", closed).commit(); looked(); later(200_000); looked(); assertEquals("no call is recorded: another notice", 0, told().size)
    }

    @Test fun aPhoneThatStaysSilentIsNotAskedAgainUntilSomeoneChecks() {
        sp.edit().putBoolean("on", true).putString("token", token).putInt("port", process {}).commit()
        assertTrue(Both.alive())
        val r = Route().apply { repeat(5_000) { call(20, 0) } }
        repeat(DEAF_CALLS) { assertTrue(Both.alive()); Both.judged(r) }
        assertFalse(Both.alive()); assertNull(Both.open()); assertEquals(BothState.Deaf, bothState(Both.facts()))
        var said: String? = null
        Both.check { a, _ -> said = a }
        until { shadowOf(android.os.Looper.getMainLooper()).idle(); said != null }
        assertEquals("open failed: IllegalStateException: no", said)
        assertTrue(Both.alive())
    }

    /** A phone that refuses the call's audio every time (the server here does) is no more «both sides» than a silent one; a call that has it says so. */
    @Test fun aRefusedCallIsNotSaidToHaveBothSides() {
        sp.edit().putBoolean("on", true).putBoolean("paired", true).putBoolean("granted", true).putString("token", token).putInt("port", process {}).commit()
        assertTrue(Both.alive()); assertFalse(Both.facts().proven)
        Both.judged(Route().apply { call(20, 900) }); assertTrue(Both.facts().proven)
        val short = Route().apply { repeat(100) { mic(128, 300) } } // 13 s
        repeat(2 * DEAF_CALLS) { assertNull(Both.open()); Both.judged(short); assertFalse(Both.facts().proven) } // no promise after them, but they switch nothing off
        val mic = Route().apply { repeat(800) { mic(128, 300) } }
        repeat(DEAF_CALLS) { i ->
            assertEquals(BothState.Ready, bothState(Both.facts()))
            assertNull(Both.open()); Both.judged(mic); assertFalse("after refusal $i", Both.facts().proven)
        }
        assertEquals(BothState.Deaf, bothState(Both.facts()))
        sp.edit().remove("deaf").commit(); Both.judged(mic); assertEquals(BothState.Ready, bothState(Both.facts())) // a recording that did not ask for it says nothing
    }

    /** Switched off with the process hanging: it cannot be told to end, so the screen says what does. */
    @Test fun aProcessThatWillNotEndIsSaid() {
        ServerSocket(0, 16, InetAddress.getByName(LOOPBACK)).use { hung ->
            sp.edit().putBoolean("on", true).putString("token", token).putInt("port", hung.localPort).commit()
            Both.off(); until(10) { Both.stuck }
        }
        Both.begin(); assertFalse(Both.stuck)
        sp.edit().putInt("port", process {}).putString("token", token).commit(); Both.off(); Thread.sleep(500); assertFalse(Both.stuck)
    }

    /** A wrong or unreachable code leaves the setup waiting for the next one, and the code is in no log line. */
    @Test fun aCodeThatFailsIsSaidAndNeverLogged() {
        sp.edit().putBoolean("on", true).commit()
        val closed = ServerSocket(0).use { it.localPort }
        val i = Intent(c, CodeReceiver::class.java).putExtra(CodeReceiver.PORT, closed)
        android.app.RemoteInput.addResultsToIntent(arrayOf(android.app.RemoteInput.Builder(CodeReceiver.CODE).build()), i, android.os.Bundle().apply { putCharSequence(CodeReceiver.CODE, "482 913") })
        CodeReceiver().onReceive(c, i)
        val nm = shadowOf(c.getSystemService(NotificationManager::class.java))
        until { nm.allNotifications.any { it.extras.getString("android.title") == c.getString(R.string.both_code_failed) } }
        assertFalse(Both.facts().paired); assertEquals(BothStep.Perms, bothStep(Both.facts()))
        assertTrue(org.robolectric.shadows.ShadowLog.getLogsForTag("Grabador").none { "482" in it.msg || "913" in it.msg })
    }

    private companion object { const val TIME = "adb_allowed_connection_time" }

    // --- «Depuración inalámbrica siempre en casa» ---

    private val here = "aa:bb:cc:dd:ee:01"
    private val homes get() = sp.getStringSet("homes", emptySet())!!
    /** The switch, as adb writes it too. */
    private fun atHomeSwitch(on: Boolean) = put("grabador_adb_home", if (on) "1" else "0")
    private fun running(access: () -> String): Int = ServerSocket(0, 8, InetAddress.getByName(LOOPBACK)).let { s -> Thread { runCatching { CallServer(token, { error("no") }, { false }, {}, access).serve(s) } }.apply { isDaemon = true; start() }; s.localPort }
    private fun paired() {
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        joinWifi(); put("adb_wifi_enabled", "0")
        sp.edit().clear().putBoolean("on", true).putBoolean("paired", true).putBoolean("granted", true).commit()
    }

    @Test fun whereItWasAllowedWirelessDebuggingIsPutOnAgainAndNowhereElse() {
        paired()
        var at = here
        sp.edit().putString("token", token).putInt("port", running { at }).commit()
        atHomeSwitch(true); looked()
        assertEquals("a Wi-Fi it never saw it on", "0", get("adb_wifi_enabled"))
        put("adb_wifi_enabled", "1"); looked() // the person, or a computer, at home
        assertEquals(setOf(here), homes)
        put("adb_wifi_enabled", "0"); looked("wifi") // Android, when the Wi-Fi went
        assertEquals("1", get("adb_wifi_enabled"))
        put("adb_wifi_enabled", "0"); at = "aa:bb:cc:dd:ee:02"; looked("wifi")
        assertEquals("another Wi-Fi", "0", get("adb_wifi_enabled"))
        at = here; leaveWifi(); looked()
        assertEquals("no Wi-Fi", "0", get("adb_wifi_enabled"))
        joinWifi(8); atHomeSwitch(false); looked()
        assertEquals("switched off", "0", get("adb_wifi_enabled"))
        assertEquals("", bssid("Wifi is connected to \"x\"\nWifiInfo: SSID: \"x\", BSSID: 02:00:00:00:00:00, MAC: aa:bb:cc:dd:ee:ff"))
        assertEquals(here, bssid("WifiInfo: SSID: \"x\", BSSID: $here, MAC: aa:bb:cc:dd:ee:ff, Security type: 2"))
    }

    @Test fun whereAndroidAsksAfterAllItIsForgotten() {
        paired()
        sp.edit().putString("token", token).putInt("port", running { here }).putStringSet("homes", setOf(here)).commit()
        val question = asks()
        atHomeSwitch(true); looked()
        question.interrupt()
        assertEquals(emptySet<String>(), homes)
        put("adb_wifi_enabled", "0"); looked()
        assertEquals("0", get("adb_wifi_enabled"))
    }

    @org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF) // the one inside Robolectric gives back an RSA key the app cannot read, the JVM's own does
    @Test fun atHomeTheAppsOwnStartLeavesWirelessDebuggingOn() {
        for (on in listOf(true, false)) {
            done(); paired(); atHomeSwitch(on)
            val adbd = adbd()
            phone { runCatching { Adb.hello(adbd.localPort, 1_000, 2_000) }.getOrNull() }
            Both.kick("boot")
            until(60) { org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(200)); shadowOf(android.os.Looper.getMainLooper()).idle(); sp.getInt("port", 0) > 0 && !Both.facts().starting }
            done()
            assertTrue("the process runs", Both.alive())
            assertEquals("switch $on", if (on) "1" else "0", get("adb_wifi_enabled"))
            assertEquals(setOf(here), homes)
            phone { null }; adbd.close()
            sp.edit().putInt("port", 0).commit()
        }
    }

    /** The phone's adbd and shell, as far as a start uses them: the process it is told to start is [running] here, nothing runs in a real shell. */
    private fun adbd(): ServerSocket = ServerSocket(0, 8, InetAddress.getByName(LOOPBACK)).also { server ->
        val key = AdbKey.create()
        fun talk(s: java.net.Socket) {
            val plain = DataInputStream(s.getInputStream())
            Adb.read(plain); s.getOutputStream().write(Adb.message(Adb.STLS, Adb.VERSION, 0)); Adb.read(plain)
            val t = (key.tls().socketFactory.createSocket(s, LOOPBACK, s.port, true) as javax.net.ssl.SSLSocket).apply { useClientMode = false; startHandshake() }
            val out = t.outputStream; val input = DataInputStream(t.inputStream)
            out.write(Adb.message(Adb.CNXN, Adb.VERSION, 4096, "device::\u0000".toByteArray()))
            Adb.read(input); out.write(Adb.message(Adb.OKAY, 77, 1))
            while (true) {
                val m = Adb.read(input)
                if (m.command != Adb.WRTE) continue
                out.write(Adb.message(Adb.OKAY, 77, 1))
                val line = String(m.data)
                val mark = line.substringAfter("echo ").substringBefore("a;")
                var said = ""
                if ("cat '" in line) said = java.io.File(line.substringAfter("cat '").substringBefore("'")).readText().trim()
                if ("app_process" in line) {
                    val port = line.substringAfter("app.grabador.CallAudioProcess ").substringBefore(' ').toInt()
                    val secret = line.substringAfter("GRABADOR_TOKEN=").substringBefore(' ')
                    val own = ServerSocket(port, 8, InetAddress.getByName(LOOPBACK))
                    Thread { runCatching { CallServer(secret, { error("no") }, { false }, {}, { here }).serve(own) } }.apply { isDaemon = true; start() }
                }
                out.write(Adb.message(Adb.WRTE, 77, 1, "${mark}a\n$said\n${mark}z\n".toByteArray()))
            }
        }
        Thread { while (!server.isClosed) { val s = runCatching { server.accept() }.getOrNull() ?: break; Thread { runCatching { s.use(::talk) } }.apply { isDaemon = true; start() } } }.apply { isDaemon = true; start() }
    }
}
