package app.grabador

import app.grabador.ui.Issue
import app.grabador.ui.oneSide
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

    /** One try from the microphone: nothing, and back. */
    private fun Route.vainTry() { opening(); assertTrue(callFor(Route.TRY_MS, 0)); toMic() }

    @Test fun aHealthyCallStaysOnTheCall() {
        val r = Route(dialling = true)
        assertFalse(r.callFor(Route.DIALLING_MS - 20, 0)) // ringing
        assertFalse(r.callFor(60_000, 900))
        assertFalse(r.callFor(Route.HEARD_MS - 20, 0)) // both quiet
        assertFalse(r.callFor(1_000, 900))
        assertEquals(SOURCE_CALL, r.source); assertFalse(r.deaf)
    }

    /** A phone whose call source is silent until the other person answers: however long it rings, the other side is there [Route.RETRY_MS] later at most. */
    @Test fun afterTheAnswerTheOtherSideIsMissingAtMostFiveSeconds() {
        for (rings in 9_000L..90_000L step 1_000) {
            val r = Route(dialling = true)
            var t = 0L; var onCall = true
            while (true) {
                t += 20
                val peak = if (t > rings) 900 else 0
                if (onCall) { if (r.call(20, peak)) { r.toMic(); onCall = false }; if (r.heard) break } else if (r.mic(20, 500)) { r.opening(); onCall = true }
            }
            assertTrue("rang $rings, heard at $t", t - rings <= Route.RETRY_MS + 40)
        }
    }

    /** What a call that came in loses of its microphone when the source is silent: 2 s at once and 0.7 s in each of four tries. */
    @Test fun anAnsweredCallWithASilentSourceLosesLittle() {
        val r = Route()
        assertTrue(r.callFor(Route.ANSWERED_MS, QUIET_PEAK)); r.toMic()
        repeat(Route.ANSWERED_TRIES) { assertFalse(r.micFor(Route.RETRY_MS - 20)); assertTrue(r.mic(20, 500)); r.vainTry() }
        assertFalse(r.micFor(3_600_000)) // the microphone keeps the rest
        assertEquals(4_800L, r.callMs); assertEquals(SOURCE_MIC, r.source); assertTrue(r.deaf)
        val out = Route(dialling = true)
        assertTrue(out.callFor(Route.DIALLING_MS, 0)); out.toMic()
        repeat(Route.DIALLING_TRIES) { assertTrue(out.micFor(Route.RETRY_MS)); out.vainTry() }
        assertFalse(out.micFor(3_600_000)); assertEquals(19_200L, out.callMs)
    }

    @Test fun aHoldIsWaitedForAndTriedLessOften() {
        val r = Route()
        assertFalse(r.callFor(10_000, 700)); assertTrue(r.callFor(Route.HEARD_MS, 0)); r.toMic()
        for (wait in listOf(5_000L, 10_000, 20_000, 20_000)) { assertFalse(r.micFor(wait - 20)); assertTrue(r.mic(20, 500)); r.vainTry() }
        assertTrue(r.micFor(Route.RETRY_MAX_MS)); r.opening(); assertFalse(r.callFor(120_000, 700)) // back, however long it was
        assertEquals("$SOURCE_CALL+$SOURCE_MIC", r.source)
    }

    @Test fun onlyALongSilentCallSaysThePhoneIsDeaf() {
        assertFalse(Route(dialling = true).apply { callFor(Route.DIALLING_MS, 0); toMic(); micFor(60_000) }.deaf) // nobody answered
        assertFalse(Route().apply { micFor(600_000) }.deaf) // no process: the source had no chance
        assertEquals(1, deafCalls(0, false, true)); assertEquals(2, deafCalls(2, false, false)); assertEquals(0, deafCalls(2, true, false))
    }

    @Test fun aCallDuringARecordingByHandIsTriedAtOnce() {
        val r = Route()
        r.micFor(300_000)
        r.began()
        assertTrue(r.mic(20, 500)); r.opening()
        assertFalse(r.callFor(Route.TRY_MS - 20, 0)); assertFalse(r.callFor(10_000, 800))
        assertEquals("$SOURCE_CALL+$SOURCE_MIC", r.source)
    }

    /** A process that is not there costs no try: it is asked for every five seconds for as long as the call lasts. */
    @Test fun anAbsentProcessIsAskedForUntilTheEnd() {
        val r = Route()
        repeat(200) { assertTrue(r.micFor(Route.RETRY_MS)) }
        assertEquals(SOURCE_MIC, r.source); assertFalse(r.deaf)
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
        override fun close() {}
    }

    private fun process(open: () -> Capture = { Fake() }, net: Boolean = true, quit: () -> Unit = {}): Int {
        val s = ServerSocket(0, 16, InetAddress.getByName(LOOPBACK))
        Thread { runCatching { CallServer(token, { open() }, { net }, quit).serve(s) } }.apply { isDaemon = true; start() }
        return s.localPort
    }

    private fun ping(port: Int) = CallLink.say(port, token, CallWire.PING)?.line

    @Test fun theSoundComesInOrderAndNothingIsLostAtTheStop() {
        val f = Fake()
        val port = process({ f })
        assertEquals(CallWire.OK + CallWire.NET, ping(port))
        val (link, line) = CallLink.open(port, token)
        assertEquals(CallWire.OK, line)
        assertEquals("recording" + CallWire.NET, ping(port))
        assertEquals(null to "busy", CallLink.open(port, token)) // never two captures
        repeat(100) { i -> f.blocks.add(ByteArray(640) { i.toByte() }) }
        val b = ByteArray(4096)
        repeat(60) { i -> assertEquals(640, link!!.read(b)); assertEquals(i.toByte(), b[639]) }
        link!!.stop()
        var n = 60
        while (link.read(b) > 0) { assertEquals(n.toByte(), b[0]); n++ }
        assertEquals(100, n); assertEquals("stopped", link.why)
        link.close()
        val end = System.nanoTime() + 3_000_000_000; while (ping(port) != CallWire.OK + CallWire.NET && System.nanoTime() < end) Thread.sleep(20)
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

    /** The phone takes longer to open the call's audio than the app waits: the app goes on with the microphone, and the process must not keep a capture nobody listens to. */
    @Test fun aSlowOpeningDoesNotLeaveTheProcessBusy() {
        val slow = Fake()
        var first = true
        val port = process({ if (first) { first = false; Thread.sleep(1_900); slow } else Fake() })
        assertEquals(null to null, CallLink.open(port, token))
        val end = System.nanoTime() + 6_000_000_000; while (!slow.stopped && System.nanoTime() < end) Thread.sleep(10)
        assertTrue("still capturing for nobody", slow.stopped)
        while (ping(port) != CallWire.OK + CallWire.NET && System.nanoTime() < end) Thread.sleep(20)
        assertNotNull(CallLink.open(port, token).first)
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
        assertEquals(CallWire.OK, CallLink.say(port, token, CallWire.QUIT)?.line); assertTrue(quit.await(3, TimeUnit.SECONDS))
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

    /** A process that answers and then says nothing must not keep the microphone waiting. */
    @Test fun aHungProcessCostsHalfASecond() {
        ServerSocket(0, 4, InetAddress.getByName(LOOPBACK)).use { s ->
            val t = System.nanoTime()
            assertNull(CallLink.say(s.localPort, token, CallWire.PING, 500))
            assertTrue((System.nanoTime() - t) / 1_000_000 in 400..900)
        }
    }

    /** The process version 1 of the protocol left running: the updated app records phone calls with it until it can start its own. */
    @Test fun anOlderProcessGoesOnServingPhoneCalls() {
        ServerSocket(0, 4, InetAddress.getByName(LOOPBACK)).use { s ->
            fun one(rest: (DataInputStream, java.io.DataOutputStream, Int) -> Unit) = Thread { s.accept().use { c ->
                val i = DataInputStream(c.getInputStream()); val o = java.io.DataOutputStream(c.getOutputStream())
                i.readUnsignedByte(); val app = ByteArray(16).also(i::readFully); val own = CallWire.nonce()
                o.write(byteArrayOf(1) + own + CallWire.mac(token, "process", 1, app, own)); o.flush()
                val command = i.readUnsignedByte(); assertArrayEquals(CallWire.mac(token, "app", command, app, own), ByteArray(32).also(i::readFully)); rest(i, o, command)
            } }.start()
            one { _, o, _ -> o.writeUTF("ok"); o.flush() }
            CallLink.say(s.localPort, token, CallWire.PING)!!.let { assertEquals(1, it.version); assertFalse(CallWire.NET in it.line) }
            one { i, o, command -> assertEquals('R'.code, command); o.writeUTF("ok"); o.flush(); assertEquals('T'.code, i.read()); o.writeShort(2); o.write(byteArrayOf(5, 6)); o.flush(); i.read() }
            CallLink.open(s.localPort, token).first!!.let { l -> assertEquals(2, l.read(ByteArray(4096))); l.close() }
        }
        val f = BothFacts(on = true, paired = true, granted = true, alive = true, old = true)
        assertEquals(BothState.Ready, bothState(f)); assertNull(bothStep(f.copy(wifi = false)))
        assertTrue(startNow(f, true, false)); assertFalse(startNow(f.copy(wifi = false), true, false)); assertFalse(startNow(f.copy(old = false), true, false)) // replaced by itself, with a Wi-Fi, with no code
    }

    /** Nothing is promised before it has been seen, and of internet calls only «if the app allows it». */
    @Test fun theLineSaysOnlyWhatHasBeenSeen() {
        fun line(proven: Boolean, old: Boolean = false, net: Boolean = false, state: BothState = BothState.Ready) = app.grabador.ui.bothLine(app.grabador.ui.BothView(state, old = old, net = net, proven = proven))
        assertEquals(listOf(R.string.both_l_unproven, R.string.both_n_yes), line(false, net = true))
        assertEquals(listOf(R.string.both_l_ready, R.string.both_n_yes), line(true, net = true))
        assertEquals(listOf(R.string.both_l_ready, R.string.both_n_no), line(true)); assertEquals(listOf(R.string.both_l_ready, R.string.both_n_old), line(true, old = true))
        assertEquals(listOf(R.string.both_l_deaf, R.string.both_n_only), line(true, net = true, state = BothState.Deaf))
    }

    @Test fun whatAnInternetCallWasRecordedFrom() {
        val r = Route().apply { repeat(3_000) { mic(20, 500) } } // a minute
        assertEquals(SOURCE_NET, sourceOf(r, true, 55_000)); assertEquals("$SOURCE_NET+$SOURCE_MIC", sourceOf(r, true, 40_000))
        assertEquals(SOURCE_MIC, sourceOf(r, false, 60_000)) // the app kept its sound to itself
        r.call(20, 900); assertEquals("$SOURCE_CALL+$SOURCE_MIC", sourceOf(r, true, 0))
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

    /** After a boot the Wi-Fi may not be ready: one failure is tried again half a minute later; the second is Android asking, and is not repeated on this connection. */
    @Test fun oneFailureOfWirelessDebuggingIsNotYetAQuestion() {
        var t = 1_000L
        val a = Asked<String> { t }
        val home = BothFacts(on = true, paired = true, granted = true)
        fun go(net: String = "home", byHand: Boolean = false) = startNow(home.copy(askedHere = a.here(net), resting = a.resting(net)), true, byHand)
        assertTrue(go())
        a.failed("home"); assertFalse(go()); assertTrue(go(byHand = true)); assertTrue(go("work")); assertFalse(a.here("home"))
        t += Asked.REST_MS; assertTrue(go()); assertTrue(retryWait(1)!! >= Asked.REST_MS)
        a.failed("home"); t += 3_600_000; assertFalse(go()); assertTrue(a.here("home"))
        a.failed("work"); assertFalse(a.here("work")); a.clear(); assertTrue(go())
        a.failed("home", sure = true); assertTrue(a.here("home")) // with the person there it was asked for 25 s
    }

    /** Only for a phone where it worked and is really gone, and each time with what brings it back. */
    @Test fun callsWithOneSideAreSaidOnlyWhereTheyHadBoth() {
        val gone = BothFacts(on = true, paired = true, granted = true, lost = true, wifi = false)
        assertEquals(Issue.SideWifi, oneSide(gone)); assertEquals(Issue.SideStep, oneSide(gone.copy(wifi = true, askedHere = true))) // on a Wi-Fi that is not allowed it is not another Wi-Fi that is missing
        val home = gone.copy(wifi = true)
        assertEquals(Issue.SideStart, oneSide(home)); assertEquals(Issue.SideStep, oneSide(home.copy(paired = false))) // the phone forgot the pairing
        assertNull(oneSide(home.copy(lost = false))) // never set up, or not looked at yet
        for (f in listOf(home, gone)) for (quiet in listOf(f.copy(on = false), f.copy(alive = true), f.copy(starting = true), f.copy(resting = true), f.copy(deaf = true))) assertNull("$quiet", oneSide(quiet))
    }

    @Test fun whatStaysOnIsNamed() {
        assertNull(stays(true, true, true, true)); assertNull(stays(false, false, true, true)); assertNull(stays(false, true, false, false))
        assertEquals(listOf(Stays.Usb, Stays.Wireless, Stays.Both), listOf(stays(false, true, true, false), stays(false, true, false, true), stays(false, true, true, true)))
    }

    @Test fun readsWhatTheShellSaid() {
        val s = "grant=java.lang.SecurityException: Neither user 2000 nor current process has GRANT_RUNTIME_PERMISSIONS\ngranted=android.permission.WRITE_SECURE_SETTINGS: granted=false, flags=[]\nusb=  screen_unlocked_functions=[MTP]\nautostart="
        assertTrue(said(s, "granted")!!.startsWith("android.permission")); assertEquals("", said(s, "autostart")); assertNull(said(s, "none"))
        assertTrue(usbData(said(s, "usb"))); assertFalse(usbData("screen_unlocked_functions=[]")); assertFalse(usbData("mScreenUnlockedFunctions=FUNCTION_NONE")); assertFalse(usbData(null))
    }
}
