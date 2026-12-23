package app.grabador

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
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
    @Volatile private var answered = false
    private fun answer() { answered = true; put("adb_wifi_enabled", "1"); c.contentResolver.notifyChange(Settings.Global.getUriFor("adb_wifi_enabled"), null) }

    @Test fun aLateAnswerToAndroidsQuestionDoesNotLeaveWirelessDebuggingOn() {
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        val cm = c.getSystemService(android.net.ConnectivityManager::class.java)
        val net = org.robolectric.shadows.ShadowNetwork.newInstance(7)
        shadowOf(cm).addNetwork(net, org.robolectric.shadows.ShadowNetworkInfo.newInstance(android.net.NetworkInfo.DetailedState.CONNECTED, android.net.ConnectivityManager.TYPE_WIFI, 0, true, true))
        shadowOf(cm).setNetworkCapabilities(net, org.robolectric.shadows.ShadowNetworkCapabilities.newInstance().also { shadowOf(it).addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI) })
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
}
