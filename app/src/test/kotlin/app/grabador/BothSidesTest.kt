package app.grabador

import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

/** «Grabar los dos lados»: which source a recording reads, who may ask for the call's audio, and what the setup, a reboot and the switch decide. */
class BothSidesTest {
    // --- Route: the call or the microphone ---

    private fun Route.callFor(ms: Long, peak: Int): Boolean { repeat((ms / 20).toInt()) { if (call(20, peak)) return true }; return false }
    private fun Route.micFor(ms: Long, peak: Int = 500): Boolean { repeat((ms / 20).toInt()) { if (mic(20, peak)) return true }; return false }

    @Test fun aHealthyCallStaysOnTheCall() {
        val r = Route()
        assertFalse(r.callFor(Route.FIRST_MS - 20, 0)) // ringing
        assertFalse(r.callFor(60_000, 900))
        assertFalse(r.callFor(Route.HEARD_MS - 20, 0)) // both quiet
        assertFalse(r.callFor(1_000, 900))
        assertEquals(SOURCE_CALL, r.source); assertFalse(r.deaf)
    }

    @Test fun silenceGoesToTheMicrophoneAndComesBackWhenThereIsSound() {
        val r = Route()
        assertTrue(r.callFor(Route.FIRST_MS, QUIET_PEAK)); r.toMic()
        assertFalse(r.micFor(Route.RETRY_MS - 20)); assertTrue(r.micFor(20))
        assertTrue(r.callFor(Route.TRY_MS, 0)); r.toMic() // still ringing: only a moment away from the microphone
        assertFalse(r.micFor(2 * Route.RETRY_MS - 20)); assertTrue(r.micFor(20)) // later each time
        assertFalse(r.callFor(120_000, 700)) // answered
        assertEquals("$SOURCE_CALL+$SOURCE_MIC", r.source); assertFalse(r.deaf)
        assertTrue(r.callFor(Route.HEARD_MS, 0)); r.toMic() // on hold
        assertTrue(r.micFor(Route.RETRY_MS)) // and the wait starts small again
    }

    @Test fun aSourceThatNeverSoundsIsLeftAloneAndRemembered() {
        val r = Route()
        assertTrue(r.callFor(Route.FIRST_MS, 0)); r.toMic()
        repeat(Route.TRIES) { assertTrue(r.micFor(Route.RETRY_MAX_MS)); assertTrue(r.callFor(Route.TRY_MS, 0)); r.toMic() }
        assertFalse(r.micFor(3_600_000)) // the microphone keeps the rest of the call
        assertEquals(SOURCE_MIC, r.source); assertTrue(r.deaf)
        assertTrue(r.callMs <= Route.FIRST_MS + Route.TRIES * Route.TRY_MS) // all a phone that does not hand calls over costs
        val unanswered = Route().apply { callFor(Route.FIRST_MS, 0); micFor(60_000) }
        assertFalse(unanswered.deaf) // nobody answered: says nothing about the phone
        assertEquals(1, deafCalls(0, false, true)); assertEquals(2, deafCalls(2, false, false)); assertEquals(0, deafCalls(2, true, false))
    }

    @Test fun aCallDuringARecordingByHandIsTriedAtOnce() {
        val r = Route()
        r.micFor(300_000)
        r.began()
        assertTrue(r.mic(20, 500))
        assertFalse(r.callFor(10_000, 800))
        assertEquals("$SOURCE_CALL+$SOURCE_MIC", r.source)
    }

    @Test fun withoutTheProcessNothingChanges() {
        val r = Route()
        r.micFor(600_000)
        assertEquals(SOURCE_MIC, r.source); assertFalse(r.deaf) // the call source had no chance
    }

    // --- the port: who may ask, and what comes ---

    private val token = "ab12cd34".repeat(8)

    /** A capture the test feeds: what is in [blocks] and then, once stopped, an error like AudioRecord's. */
    private class Fake : Capture {
        val blocks = LinkedBlockingQueue<ByteArray>()
        @Volatile var stopped = false
        @Volatile var broken = false
        override fun read(b: ByteArray): Int { while (true) { blocks.poll(5, TimeUnit.MILLISECONDS)?.let { it.copyInto(b); return it.size }; if (broken) return -6; if (stopped) return 0 } }
        override fun stop() { stopped = true }
    }

    private fun process(open: () -> Capture = { Fake() }, quit: () -> Unit = {}): Int {
        val s = ServerSocket(0, 16, InetAddress.getByName(LOOPBACK))
        Thread { runCatching { CallServer(token, open, quit).serve(s) } }.apply { isDaemon = true; start() }
        return s.localPort
    }

    @Test fun theSoundComesInOrderAndNothingIsLostAtTheStop() {
        val f = Fake()
        val port = process({ f })
        assertEquals(CallWire.OK, CallLink.say(port, token, CallWire.PING))
        val (link, line) = CallLink.open(port, token)
        assertEquals(CallWire.OK, line)
        assertEquals("recording", CallLink.say(port, token, CallWire.PING))
        assertEquals(null to "busy", CallLink.open(port, token)) // never two captures
        repeat(100) { i -> f.blocks.add(ByteArray(640) { i.toByte() }) }
        val b = ByteArray(4096)
        repeat(60) { i -> assertEquals(640, link!!.read(b)); assertEquals(i.toByte(), b[639]) }
        link!!.stop()
        var n = 60
        while (link.read(b) > 0) { assertEquals(n.toByte(), b[0]); n++ }
        assertEquals(100, n); assertEquals("stopped", link.why)
        link.close()
        val end = System.nanoTime() + 3_000_000_000; while (CallLink.say(port, token, CallWire.PING) != CallWire.OK && System.nanoTime() < end) Thread.sleep(20)
        assertNotNull(CallLink.open(port, token).first) // and it can record the next call
    }

    @Test fun failuresAreSaidAndEndTheSound() {
        assertEquals(null, CallLink.open(process({ throw UnsupportedOperationException("Cannot create AudioRecord") }), token).let { (l, line) -> assertEquals("open failed: UnsupportedOperationException: Cannot create AudioRecord", line); l })
        val f = Fake()
        val link = CallLink.open(process({ f }), token).first!!
        f.broken = true // the audio server died: ERROR_DEAD_OBJECT
        assertEquals(0, link.read(ByteArray(4096))); assertEquals("read -6", link.why)
        assertEquals(null to null, CallLink.open(ServerSocket(0).use { it.localPort }, token)) // no process
        ServerSocket(0, 1, InetAddress.getByName(LOOPBACK)).use { s -> // the process dies in the middle of a call
            Thread { s.accept().use { c -> val i = DataInputStream(c.getInputStream()); CallWire.answer(i, c.getOutputStream(), token); java.io.DataOutputStream(c.getOutputStream()).run { writeUTF(CallWire.OK); writeShort(2); write(byteArrayOf(1, 2)); writeShort(640) } } }.start()
            val l = CallLink.open(s.localPort, token).first!!
            assertEquals(2, l.read(ByteArray(4096))); assertEquals(0, l.read(ByteArray(4096))); assertTrue(l.why, "EOFException" in l.why)
        }
    }

    @Test fun aCaptureEndsWhenTheAppGoes() {
        val f = Fake()
        CallLink.open(process({ f }), token).first!!.close()
        val end = System.nanoTime() + 3_000_000_000; while (!f.stopped && System.nanoTime() < end) Thread.sleep(10)
        assertTrue(f.stopped)
    }

    @Test fun nobodyWithoutTheTokenGetsAnything() {
        var opened = 0
        val quit = CountDownLatch(1)
        val port = process({ opened++; Fake() }) { quit.countDown() }
        assertEquals(null to null, CallLink.open(port, "ab12cd35".repeat(8)))
        assertNull(CallLink.say(port, "", CallWire.QUIT))
        fun raw(b: ByteArray) = Socket(LOOPBACK, port).use { s -> s.soTimeout = 5_000; s.getOutputStream().write(b); s.shutdownOutput(); runCatching { s.getInputStream().readBytes().size }.getOrDefault(0) }
        assertEquals(0, raw("R".toByteArray())) // a bare command
        assertEquals(49, raw("G".toByteArray() + ByteArray(16) + CallWire.RECORD.toByte() + ByteArray(32))) // its own proof and not a byte more
        // a proof taken from one conversation is no good in another, nor for another command
        val a = ByteArray(16) { 1 }; val p = ByteArray(16) { 2 }
        assertFalse(CallWire.mac(token, "app", CallWire.PING, a, p).contentEquals(CallWire.mac(token, "app", CallWire.RECORD, a, p)))
        assertFalse(CallWire.mac(token, "app", CallWire.PING, a, p).contentEquals(CallWire.mac(token, "process", CallWire.PING, a, p)))
        assertFalse(CallWire.mac(token, "app", CallWire.PING, a, p).contentEquals(CallWire.mac(token, "app", CallWire.PING, a, a)))
        assertEquals(0, opened); assertEquals(1, quit.count)
        assertEquals(CallWire.OK, CallLink.say(port, token, CallWire.QUIT)); assertTrue(quit.await(3, TimeUnit.SECONDS))
        assertNull(CallWire.answer(DataInputStream(("G" + "x".repeat(49)).byteInputStream()), java.io.ByteArrayOutputStream(), "")) // a process started without a token serves nobody
    }

    /** Another app on the port while the process is down: the app sends a random number, sees that the answer is not proof, and says nothing else. */
    @Test fun anImpostorLearnsNothing() {
        ServerSocket(0, 1, InetAddress.getByName(LOOPBACK)).use { s ->
            var got = ByteArray(0)
            val t = Thread { s.accept().use { c -> val i = DataInputStream(c.getInputStream()); i.readFully(ByteArray(17)); c.getOutputStream().write(byteArrayOf(CallWire.VERSION.toByte()) + ByteArray(48)); got = i.readBytes() } }.apply { start() }
            assertNull(CallLink.say(s.localPort, token, CallWire.PING))
            t.join(5_000)
            assertEquals(0, got.size)
        }
    }

    // --- setup, reboot, retries ---

    @Test fun theSetupNamesTheStepThatIsMissing() {
        var f = BothFacts(on = true, perms = false, wifi = false, autostart = false)
        fun next(s: BothStep?, change: BothFacts.() -> BothFacts) { assertEquals(s, bothStep(f)); f = f.change() }
        next(BothStep.Perms) { copy(perms = true) }
        next(BothStep.Wifi) { copy(wifi = true) }
        next(BothStep.Developer) { copy(developer = true) }
        next(BothStep.Usb) { copy(usb = true) }
        next(BothStep.Wireless) { copy(wireless = true) }
        assertEquals(BothState.Setup, bothState(f))
        next(BothStep.Code) { copy(paired = true, alive = true, refused = true, askedHere = true, usbData = true) }
        next(BothStep.Security) { copy(granted = true, refused = false) }
        next(BothStep.Network) { copy(askedHere = false) }
        next(BothStep.UsbMode) { copy(usbData = false) }
        assertEquals(BothState.Ready, bothState(f)) // what is missing now is for the next reboot: the calls are already recorded whole
        next(BothStep.Autostart) { copy(autostart = true) }
        next(null) { copy(usb = false, developer = false, wireless = false, wifi = false) }
        assertNull(bothStep(f)); assertEquals(BothState.Ready, bothState(f)) // away from home nothing is missing
        assertEquals(BothStep.Usb, bothStep(BothFacts(on = true, wireless = true))) // a phone that hides the developer switch from apps does not stop here
        assertEquals(BothStep.Wireless, bothStep(BothFacts(on = true, paired = true, refused = true))) // without its permission the app cannot turn it on
    }

    @Test fun afterARebootItStartsByItselfOnAKnownWifi() {
        val boot = BothFacts(on = true, paired = true, granted = true, usb = true, wifi = false)
        assertEquals(BothState.NeedsWifi, bothState(boot)); assertFalse(startNow(boot, true, false))
        val home = boot.copy(wifi = true)
        assertTrue(startNow(home, true, false)); assertEquals(BothState.Down, bothState(home)); assertEquals(BothState.Starting, bothState(home.copy(starting = true)))
        assertFalse(startNow(home.copy(askedHere = true), true, false)); assertTrue(startNow(home.copy(askedHere = true), true, true)) // a café's Wi-Fi: one question, not one every time
        assertEquals(BothState.Setup, bothState(home.copy(askedHere = true)))
        assertFalse(startNow(home, false, true)) // nothing it could switch on
        assertFalse(startNow(home.copy(alive = true), true, true)); assertTrue(startNow(home.copy(alive = true, granted = false), true, true)); assertTrue(startNow(home.copy(alive = true, usbData = true), true, true))
        assertFalse(startNow(home.copy(on = false), true, true)); assertFalse(startNow(home.copy(paired = false), true, true))
        assertEquals(BothState.Setup, bothState(home.copy(paired = false))) // the phone forgot the pairing: the code again
        assertEquals(BothState.Deaf, bothState(home.copy(alive = true, deaf = true))); assertEquals(BothState.Off, bothState(home.copy(on = false, alive = true)))
        assertEquals(listOf(null, 30_000L, 120_000L, 300_000L, null), (0..4).map(::retryWait))
    }

    @Test fun readsWhatTheShellSaid() {
        val s = "grant=java.lang.SecurityException: Neither user 2000 nor current process has GRANT_RUNTIME_PERMISSIONS\ngranted=android.permission.WRITE_SECURE_SETTINGS: granted=false, flags=[]\nusb=  screen_unlocked_functions=[MTP]\nautostart="
        assertTrue(said(s, "granted")!!.startsWith("android.permission")); assertEquals("", said(s, "autostart")); assertNull(said(s, "none"))
        assertTrue(usbData(said(s, "usb"))); assertFalse(usbData("screen_unlocked_functions=[]")); assertFalse(usbData("mScreenUnlockedFunctions=FUNCTION_NONE")); assertFalse(usbData(null))
    }
}
