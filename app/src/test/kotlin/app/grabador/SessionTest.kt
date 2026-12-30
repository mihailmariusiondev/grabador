package app.grabador

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTest {
    private val IDLE = 0
    private val RINGING = 1
    private val OFFHOOK = 2

    private fun brain(): Brain {
        var n = 0
        return Brain { "id${n++}" }.also { it.onCall(IDLE, true) } // registering the callback delivers the current state
    }

    @Test fun outgoingAndIncoming() {
        val b = brain()
        assertEquals(Act.Start("id0", "saliente", null, true), b.onCall(OFFHOOK, true))
        assertEquals(Act.Stop("id0", "call_end"), b.onCall(IDLE, true))
        assertEquals(Act.None, b.closed("id0"))
        b.onNumber(RINGING, "+34612345678")
        b.onCall(RINGING, true)
        assertEquals(Act.Start("id1", "entrante", "+34612345678", true), b.onCall(OFFHOOK, true))
        assertFalse(b.ambiguous)
    }

    @Test fun missedCallNumberDoesNotLeakIntoTheNextCall() {
        val b = brain()
        b.onNumber(RINGING, "+34600000000"); b.onCall(RINGING, true)
        assertEquals(Act.None, b.onCall(IDLE, true)) // missed: nothing opened
        b.onNumber(IDLE, null)
        assertEquals(Act.Start("id0", "saliente", null, true), b.onCall(OFFHOOK, true))
    }

    @Test fun callWaitingAndMidCallStartAreAmbiguous() {
        val b = brain()
        b.onCall(OFFHOOK, true)
        b.onCall(RINGING, true) // second call arrives
        assertEquals(Act.None, b.onCall(OFFHOOK, true)) // accepted: no second recorder
        assertTrue(b.ambiguous)
        assertEquals(Act.Stop("id0", "call_end"), b.onCall(IDLE, true))
        b.closed("id0")
        assertFalse(b.ambiguous)

        val late = Brain { "x" } // service connected while a call was already up
        assertEquals(Act.Start("x", "llamada", null, true), late.onCall(OFFHOOK, true))
        assertTrue(late.ambiguous)
    }

    @Test fun manualSurvivesHangUpAndIsNeverReplaced() {
        val b = brain()
        assertEquals(Act.Start("id0", "manual", null, false), b.userStart())
        assertEquals(Act.None, b.onCall(OFFHOOK, true)) // a call during a manual recording opens nothing
        assertEquals(Act.None, b.onCall(IDLE, true)) // hang-up does not stop a manual recording
        assertEquals("id0", b.id)
        assertEquals(Act.None, b.userStart()) // one at a time
    }

    @Test fun grabarDuringACallIsManual() {
        val b = brain()
        assertEquals(Act.None, b.onCall(OFFHOOK, false)) // automatic recording off
        assertEquals(Act.Start("id0", "manual", null, false), b.userStart())
        assertEquals(Act.None, b.onCall(IDLE, false))
    }

    @Test fun stoppingAManualDuringACallDoesNotStartAnAutomaticOne() {
        val b = brain()
        b.userStart()
        b.onCall(OFFHOOK, true)
        assertEquals(Act.Stop("id0", "button"), b.userStop("id0"))
        assertEquals(Act.None, b.closed("id0"))
        assertNull(b.id)
    }

    @Test fun hangUpAndStopTapRace() {
        val b = brain()
        b.onCall(OFFHOOK, true)
        assertEquals(Act.Stop("id0", "call_end"), b.onCall(IDLE, true))
        assertEquals(Act.None, b.userStop("id0")) // the tap arrives while closing: nothing twice
        b.closed("id0")
        assertEquals(Act.None, b.userStop("id0")) // and after: never turns into a new recording
        assertNull(b.id)
    }

    @Test fun staleNotificationActionIgnored() {
        val b = brain()
        b.onCall(OFFHOOK, true); b.onCall(IDLE, true); b.closed("id0")
        b.onCall(OFFHOOK, true) // id1
        assertEquals(Act.None, b.userStop("id0"))
        assertEquals("id1", b.id)
        assertEquals(Act.None, b.closed("id0")) // a late close of the old one changes nothing
        assertEquals("id1", b.id)
    }

    @Test fun backToBackCallsWaitForTheMicrophone() {
        val b = brain()
        b.onCall(OFFHOOK, true)
        b.onCall(IDLE, true) // id0 closing
        b.onNumber(RINGING, "+34611111111"); b.onCall(RINGING, true)
        assertEquals(Act.None, b.onCall(OFFHOOK, true)) // mic still held by id0
        assertEquals(Act.Start("id1", "entrante", "+34611111111", true), b.closed("id0"))

        val c = brain()
        c.onCall(OFFHOOK, true); c.onCall(IDLE, true)
        c.onCall(OFFHOOK, true); c.onCall(IDLE, true) // the second call ended before the first file closed
        assertEquals(Act.None, c.closed("id0"))
    }

    @Test fun failedStartFreesTheSession() {
        val b = brain()
        b.userStart()
        assertEquals(Act.None, b.startFailed("id0"))
        assertNull(b.id)
        assertEquals(Act.Start("id1", "manual", null, false), b.userStart())
    }

    @Test fun voipCallRecordsFromModeStartToModeEnd() {
        val b = brain()
        assertEquals(Act.Start("id0", "voip", null, true), b.onVoip(true, true))
        assertEquals(Act.None, b.onCall(IDLE, true)) // a telephony state never ends a VoIP recording
        assertEquals(Act.None, b.onCall(OFFHOOK, true)) // and a cellular call opens no second recorder
        assertEquals(Act.Stop("id0", "voip_end"), b.onVoip(false, true))
        assertEquals(Act.Start("id1", "saliente", null, true), b.closed("id0")) // the cellular call goes on: now it has its own
        assertEquals(Act.None, b.onVoip(false, true)) // nothing to end
    }

    // One call after another or over another, in both orders of the two things Android tells (the telephony state and the audio mode): each gets its recording.

    /** On WhatsApp, a phone call is answered: the recording changes to it at once, whichever news comes first. */
    @Test fun aPhoneCallOverAnInternetCallIsRecorded() {
        for (modeFirst in listOf(true, false)) for (waits in listOf(true, false)) {
            val b = brain(); b.onCall(IDLE, true); b.onVoip(true, true); b.onNumber(RINGING, "+34611111111"); b.onCall(RINGING, true)
            val stop = if (modeFirst) { assertEquals(Act.None, b.voipEnding(4_000, phone = true)); b.onCall(OFFHOOK, true) } else { assertEquals(Act.None, b.onCall(OFFHOOK, true)); b.voipEnding(4_000, phone = true) }
            assertEquals(Act.Stop("id0", "phone_call"), stop)
            assertEquals(Act.Start("id1", "entrante", "+34611111111", true), b.closed("id0"))
            if (waits) assertEquals(Act.None, b.onVoip(false, true)) // four seconds later
            // it ends and WhatsApp comes back
            if (modeFirst) { assertEquals(Act.None, b.onVoip(true, true)); assertEquals(Act.Stop("id1", "call_end"), b.onCall(IDLE, true)) }
            else { assertEquals(Act.Stop("id1", "call_end"), b.onCall(IDLE, true)); assertEquals(Act.None, b.onVoip(true, true)) }
            assertEquals("voip", (b.closed("id1") as Act.Start).kind)
        }
    }

    /** The mode goes through «ringtone» first, or the grace ends while the phone call is on: still recorded. */
    @Test fun theGraceNeverSwallowsAPhoneCall() {
        val b = brain(); b.onCall(IDLE, true); b.onVoip(true, true)
        b.voipEnding(4_000); b.onCall(RINGING, true)
        assertEquals(Act.Stop("id0", "phone_call"), b.onCall(OFFHOOK, true))
        assertEquals(Act.Start("id1", "entrante", null, true), b.closed("id0"))
        val c = brain(); c.onCall(IDLE, true); c.onVoip(true, true); c.onCall(OFFHOOK, true); c.voipEnding(4_000)
        assertEquals(Act.Stop("id0", "voip_end"), c.onVoip(false, true)); assertEquals(Act.Start("id1", "saliente", null, true), c.closed("id0"))
    }

    @Test fun anInternetCallRightAfterAPhoneCallIsRecorded() {
        val b = brain(); b.onCall(IDLE, true); b.onCall(OFFHOOK, true); b.onCall(IDLE, true)
        assertEquals(Act.None, b.onVoip(true, true)) // still closing
        assertEquals("voip", (b.closed("id0") as Act.Start).kind)
        val c = brain(); c.onCall(IDLE, true); c.onCall(OFFHOOK, true); c.onVoip(true, true); c.onCall(IDLE, true) // the mode first: Android may be carrying the same phone call as an app's
        assertEquals(Act.None, c.closed("id0")); assertTrue(c.voipWaits)
        assertEquals("voip", (c.onVoip(true, true) as Act.Start).kind) // two seconds later it is still there
        val meet = brain(); meet.onCall(IDLE, true); meet.onCall(OFFHOOK, true); meet.onVoip(true, true); meet.onCall(IDLE, true); meet.closed("id0")
        assertEquals(Act.None, meet.voipEnding(4_000)); assertFalse(meet.voipWaits); assertEquals(Act.None, meet.onVoip(false, true)) // one call, one recording
    }

    /** An app's call that is a phone call to Android too: whichever comes first, one recording. */
    @Test fun aCallThatIsBothIsRecordedOnce() {
        val b = brain(); b.onCall(IDLE, true); b.onVoip(true, true); assertEquals(Act.None, b.onCall(OFFHOOK, true))
        assertEquals(Act.None, b.voipEnding(4_000)); assertEquals(Act.None, b.onCall(IDLE, true))
        assertEquals(Act.Stop("id0", "voip_end"), b.onVoip(false, true)); assertEquals(Act.None, b.closed("id0")); assertNull(b.id)
    }

    @Test fun twoPhoneCallsInARowAreTwoRecordings() {
        val b = brain(); b.onCall(IDLE, true); b.onCall(OFFHOOK, true); b.onCall(IDLE, true); b.onCall(RINGING, true)
        assertEquals(Act.None, b.onCall(OFFHOOK, true)); assertEquals(Act.Start("id1", "entrante", null, true), b.closed("id0"))
        b.onCall(IDLE, true); assertEquals(Act.None, b.closed("id1"))
        assertEquals(Act.Start("id2", "saliente", null, true), b.onCall(OFFHOOK, true))
    }

    /** Parar means this call: nothing starts again by itself while it lasts, and the next one is recorded. */
    @Test fun aStopByHandIsNotUndone() {
        val b = brain(); b.onCall(IDLE, true); b.onVoip(true, true)
        b.userStop("id0"); assertEquals(Act.None, b.closed("id0")); assertFalse(b.voipWaits)
        b.voipEnding(4_000); assertEquals(Act.None, b.onVoip(true, true)) // the mode flickers
        b.voipEnding(8_000); b.onCall(RINGING, true); b.onVoip(false, true); b.onCall(IDLE, true); assertEquals(Act.None, b.onVoip(true, true)) // a phone call rang and was not taken
        b.onCall(OFFHOOK, true).let { assertTrue(it is Act.Start) } // a phone call over it is another call
        b.voipEnding(9_000, phone = true); b.onVoip(false, true); b.onCall(IDLE, true); b.onVoip(true, true); assertEquals(Act.None, b.closed("id1")) // and WhatsApp back after it is still the stopped one
        b.voipEnding(12_000); b.onVoip(false, true); assertTrue(b.onVoip(true, true) is Act.Start) // over; a new one

        val p = brain(); p.onCall(IDLE, true); p.onCall(OFFHOOK, true); p.userStop("id0"); assertEquals(Act.None, p.closed("id0"))
        assertEquals(Act.None, p.onVoip(true, true)); assertFalse(p.voipWaits) // the same phone call, carried as an app's from its answer on
        p.onCall(IDLE, true); assertFalse(p.voipWaits); assertEquals(Act.None, p.onVoip(true, true)); p.voipEnding(4_000); p.onVoip(false, true); assertTrue(p.onCall(OFFHOOK, true) is Act.Start)

        val w = brain(); w.onCall(IDLE, true); w.onVoip(true, true); w.onCall(OFFHOOK, true); w.voipEnding(4_000, phone = true); w.closed("id0")
        w.onVoip(false, true); w.userStop("id1"); w.closed("id1"); w.onCall(IDLE, true); assertTrue(w.onVoip(true, true) is Act.Start) // the phone call was stopped, not the WhatsApp waiting behind it
        val m = brain(); m.onCall(IDLE, true); m.userStart(); m.onVoip(true, true); m.userStop("id0"); assertEquals(Act.None, m.closed("id0")); assertFalse(m.voipWaits) // by hand, over a call
    }

    /** Stopped by hand, hung up, and another internet call at once: that one is recorded; a flicker of the mode inside the stopped call starts nothing. */
    @Test fun aNewInternetCallSoonAfterAStoppedOneIsRecorded() {
        val b = brain(); b.onCall(IDLE, true); b.onVoip(true, true); b.userStop("id0"); b.closed("id0")
        b.voipEnding(4_000); assertEquals(Act.None, b.onVoip(true, true)) // back within a moment
        b.voipGone(); assertEquals(Act.None, b.onVoip(true, true)) // a late timer with the mode on changes nothing
        b.voipEnding(8_000); b.voipGone(); assertTrue(b.onVoip(true, true) is Act.Start) // gone for a second and a half: another call, before the four seconds
        val r = brain(); r.onCall(IDLE, true); r.onVoip(true, true); r.userStop("id0"); r.closed("id0"); r.voipEnding(4_000); r.onCall(RINGING, true); r.voipGone(); r.onCall(IDLE, true)
        assertEquals(Act.None, r.onVoip(true, true)) // a phone call that rang over the stopped one
    }

    /** A microphone that fails is not tried for ever by a call that goes on. */
    @Test fun aFailureIsNotRepeated() {
        val b = brain(); b.onCall(IDLE, true); b.onVoip(true, true); assertEquals(Act.None, b.startFailed("id0")); assertFalse(b.voipWaits)
        val d = brain(); d.onCall(IDLE, true); d.onVoip(true, true); d.died("id0"); assertEquals(Act.None, d.closed("id0")); assertFalse(d.voipWaits)
    }

    /** Thousands of random orders of phone and internet calls with recordings that take their time to close: once all is quiet, the call that is on is being recorded. */
    @Test fun noOrderOfCallsLeavesOneOut() {
        for (seed in 1L..20_000L) {
            val rng = kotlin.random.Random(seed); val b = brain(); b.onCall(IDLE, true)
            var phone = 0; var app = false; var before = false; val trace = StringBuilder()
            fun note(s: String, a: Act) { trace.append(" $s"); if (a is Act.Stop) trace.append("(${a.by})") else if (a is Act.Start) trace.append("->${a.kind}") }
            repeat(3 + rng.nextInt(12)) {
                when (rng.nextInt(5)) {
                    0 -> { app = !app; if (app) note("app", b.onVoip(true, true)) else note("app-", b.voipEnding(1, phone == OFFHOOK)) }
                    1 -> if (!app) note("grace", b.onVoip(false, true))
                    2 -> { phone = if (phone == IDLE) listOf(RINGING, OFFHOOK).random(rng) else if (phone == RINGING) listOf(IDLE, OFFHOOK).random(rng) else IDLE; if (phone == OFFHOOK) before = app; note("phone$phone", b.onCall(phone, true)) }
                    else -> if (b.stopping) note("closed", b.closed(b.id!!))
                }
            }
            repeat(4) { if (!app) note("grace", b.onVoip(false, true)); if (b.stopping) note("closed", b.closed(b.id!!)); if (b.voipWaits && app) note("again", b.onVoip(true, true)) }
            if (phone == OFFHOOK || app) assertTrue("seed $seed:$trace", b.id != null && !b.stopping) else assertNull("seed $seed:$trace", b.id)
        }
    }

    @Test fun voipOffOrManualIsLeftAlone() {
        val b = brain()
        assertEquals(Act.None, b.onVoip(true, false)) // automatic recording off
        assertEquals(Act.Start("id0", "manual", null, false), b.userStart())
        assertEquals(Act.None, b.onVoip(true, true)) // one at a time
        assertEquals(Act.None, b.onVoip(false, true)) // the end of the VoIP call does not stop a manual recording
        assertEquals("id0", b.id)
    }

    @Test fun cellularCallAfterVoipStartsOnceTheMicIsFree() {
        val b = brain()
        b.onVoip(true, true)
        b.onCall(RINGING, true)
        assertEquals(Act.Stop("id0", "voip_end"), b.onVoip(false, true)) // the cellular call takes the audio mode away
        assertEquals(Act.None, b.onCall(OFFHOOK, true)) // mic still held by id0
        assertEquals(Act.Start("id1", "entrante", null, true), b.closed("id0"))
        assertEquals(Act.Stop("id1", "call_end"), b.onCall(IDLE, true)) // the cellular recording ends the cellular way
    }

    @Test fun voipAppNames() {
        assertEquals("WhatsApp", voipApp("com.whatsapp"))
        assertEquals("Messenger", voipApp("com.facebook.orca"))
        assertNull(voipApp("com.example.unknown"))
        assertNull(voipApp(null))
        assertEquals("2026-12-15_10-00-00_WhatsApp_voip_0a1b2c3d4e5f", fileName(java.time.LocalDateTime.of(2026, 12, 15, 10, 0, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(), "voip", "WhatsApp", "0a1b2c3d4e5f"))
    }

    @Test fun recorderDeathStopsOnlyItsOwnSession() {
        val b = brain()
        b.userStart()
        assertEquals(Act.None, b.died("other"))
        assertEquals(Act.Stop("id0", "died"), b.died("id0"))
    }

    @Test fun everyStopNamesItsCause() {
        assertEquals(Act.Stop("id0", "bubble"), brain().also { it.userStart() }.userStop("id0", "bubble"))
        assertEquals(Act.Stop("id0", "notification"), brain().also { it.userStart() }.userStop("id0", "notification"))
        assertEquals(Act.Stop("id0", "service_end"), brain().also { it.userStart() }.userStop("id0", "service_end"))
        assertEquals(Act.Stop("id0", "button"), brain().also { it.onVoip(true, true) }.userStop("id0")) // a tap during a VoIP call is the button, not the call
        assertEquals(Act.Stop("id0", "call_end"), brain().also { it.onCall(OFFHOOK, true) }.onCall(IDLE, true))
        assertEquals(Act.Stop("id0", "voip_end"), brain().also { it.onVoip(true, true) }.onVoip(false, true))
    }

    @Test fun theActLineNamesTheCause() {
        assertEquals("act Stop id=0a1b2c3d4e5f by=voip_end", actLine(Act.Stop("0a1b2c3d4e5f", "voip_end")))
        assertEquals("act Start id=0a1b2c3d4e5f kind=voip auto=true", actLine(Act.Start("0a1b2c3d4e5f", "voip", null, true)))
    }

    @Test fun graceCountsDownThenStopsByItself() {
        val b = brain()
        b.onVoip(true, true)
        assertNull(b.graceLeft(10_000))
        b.voipEnding(14_000) // the mode left at 10 s, grace 4 s
        assertEquals(4, b.graceLeft(10_000)); assertEquals(3, b.graceLeft(11_000)); assertEquals(1, b.graceLeft(13_999)); assertEquals(1, b.graceLeft(14_500)) // never 0 while it runs
        assertEquals(Act.Stop("id0", "voip_end"), b.onVoip(false, true))
        assertNull(b.graceLeft(14_000))
    }

    @Test fun modeComingBackCancelsTheGraceAndTheRecordingGoesOn() {
        val b = brain()
        b.onVoip(true, true)
        b.voipEnding(14_000)
        assertEquals(Act.None, b.onVoip(true, true)) // same recording continues
        assertNull(b.graceEnd)
        assertFalse(b.stopping)
        assertEquals("id0", b.id)
    }

    @Test fun buttonDuringTheGraceStopsAtOnce() {
        val b = brain()
        b.onVoip(true, true)
        b.voipEnding(14_000)
        assertEquals(Act.Stop("id0", "button"), b.userStop("id0"))
        assertNull(b.graceEnd)
        assertEquals(Act.None, b.onVoip(false, true)) // the grace timer firing late finds nothing to stop
    }

    @Test fun noGraceForAManualRecordingOrNoRecording() {
        val b = brain()
        b.voipEnding(14_000)
        assertNull(b.graceEnd)
        b.userStart()
        b.voipEnding(14_000)
        assertNull(b.graceEnd) // a manual recording never counts down
    }

    @Test fun callLogMatch() {
        val start = 1_000_000_000L
        val call = CallRow(start - 15_000, 1, "+34612345678") // rang 15 s, then 60 s talking
        val missed = CallRow(start - 60_000, 3, "+34600000000")
        val next = CallRow(start + 120_000, 1, "+34699999999")
        val out = CallRow(start - 1_000, 2, "+34915000000")
        assertEquals(listOf(call), callCandidates(listOf(call, missed, next, out), "entrante", start))
        assertEquals(listOf(out), callCandidates(listOf(call, missed, next, out), "saliente", start))
        assertEquals(2, callCandidates(listOf(call, CallRow(start - 5_000, 1, "+34611")), "entrante", start).size) // ambiguous: caller trusts none
        assertTrue(callCandidates(listOf(CallRow(start - 180_000, 1, "+34")), "entrante", start).isEmpty()) // began long before
        assertTrue(callCandidates(listOf(call), "manual", start).isEmpty())
        assertEquals("+34612345678", cleanNumber("+34 612-345-678"))
        assertNull(cleanNumber("٣٤٥")) // Unicode digits never reach a file name or URL
        assertNull(cleanNumber(""))
    }

    /** The row comes within a second of the hang-up; it is looked for as long as before, in case it does not. */
    @Test fun theNumberIsTakenAsSoonAsTheCallLogHasIt() {
        val start = 1_000_000_000_000L; val row = CallRow(start, 2, "+34915000000")
        val t0 = System.nanoTime(); fun ms() = (System.nanoTime() - t0) / 1_000_000
        assertEquals("+34915000000", callNumber("saliente", start) { if (ms() < 400) emptyList() else listOf(row) })
        assertTrue("${ms()} ms", ms() < 1_400)
        var n = 0
        assertNull(callNumber("saliente", start, 1) { n++; error("no answer") }); assertEquals(60, n) // sixty looks, 250 ms apart: 15 s
        assertNull(callNumber("saliente", start, 1) { listOf(row, CallRow(start - 5_000, 2, "+34611222333", start + 5_000)) }) // no guessing
    }

    /** Dialled again, on a phone that does not say when a row was written, or that touched the old row since: the old one is there from the start, this call's comes a moment later. */
    @Test fun theRowOfTheCallBeforeIsNotTakenWhileThisOneIsNotThereYet() {
        val start = 1_000_000_000_000L; val before = CallRow(start - 50_000, 2, "+34611222333", start - 10_000)
        fun number(row: CallRow): String? { var n = 0; return callNumber("saliente", start, 1) { if (++n < 4) listOf(before) else listOf(before, row) } }
        assertEquals("+34915000000", number(CallRow(start - 800, 2, "+34915000000", start + 20_000))) // it was going on when the recording began
        assertNull(number(CallRow(start - 800, 2, "+34915000000"))) // nobody answered: it could be either
        assertEquals("+34915000000", callNumber("saliente", start, 1) { listOf(CallRow(start - 800, 2, "+34915000000")) })
    }

    @Test fun uploadAnswers() {
        val sha = "a".repeat(64)
        assertEquals(Outcome.Ok, classify(200, sha, sha))
        assertEquals(Outcome.Retry, classify(200, "b".repeat(64), sha))
        assertEquals(Outcome.Token, classify(401, "unauthorized", sha))
        assertEquals(Outcome.Conflict, classify(409, "b".repeat(64), sha))
        assertEquals(Outcome.Permanent, classify(400, "bad request", sha))
        assertEquals(Outcome.Permanent, classify(413, "", sha))
        assertEquals(Outcome.Retry, classify(422, "short body", sha))
        assertEquals(Outcome.Retry, classify(503, "busy", sha))
        assertEquals(Outcome.Retry, classify(500, "", sha))
    }

    @Test fun receiptsAreBoundToTheReceiver() {
        val sha = "a".repeat(64)
        val url = "http://receiver.example.invalid:8080"
        assertEquals(sha, confirmed(receipt(sha, url), url)) // a 0.6.0 receipt still counts after the update: nothing re-uploaded
        assertNull(confirmed(receipt(sha, url), "http://other:1")) // a receipt from another receiver is no receipt
        assertNull(confirmed("ok:$sha", url)) // before 0.6: not bound to a receiver, uploaded again
        assertNull(confirmed("err:HTTP 500", url))
        assertNull(confirmed(null, url))
    }

    @Test fun adtsTrimsHalfWrittenFrame() {
        fun frame(len: Int) = ByteArray(len).also {
            it[0] = 0xFF.toByte(); it[1] = 0xF1.toByte(); it[2] = 0x50
            it[3] = (0x40 or (len shr 11)).toByte(); it[4] = (len shr 3 and 0xFF).toByte(); it[5] = ((len and 7) shl 5 or 0x1F).toByte(); it[6] = 0xFC.toByte()
        }
        val f = File.createTempFile("rec", ".aac")
        try {
            f.writeBytes(frame(20) + frame(33) + frame(20) + frame(40).copyOf(25)) // crash in the middle of the 4th frame
            assertEquals(73L, adtsEnd(f))
            f.writeBytes(byteArrayOf(1, 2, 3))
            assertEquals(0L, adtsEnd(f))
        } finally { f.delete() }
    }

    @Test fun idsAndNames() {
        repeat(200) { val id = newId(); assertTrue(id, Regex("[0-9a-f]{12}").matches(id) && id.any { it in 'a'..'f' }) }
        val id = "0a1b2c3d4e5f"
        val call = fileName(0, "entrante", "+34612345678", id)
        assertTrue(call, Regex("""\d{4}-\d\d-\d\d_\d\d-\d\d-\d\d_\+34612345678_entrante_0a1b2c3d4e5f""").matches(call))
        assertTrue(fileName(0, "saliente", null, id).endsWith("_desconocido_saliente_$id"))
        assertTrue(fileName(0, "manual", "+34", id).endsWith("_manual_$id"))
        assertEquals(id, idOf(call))
        assertEquals(id, idOf("_$id")) // raw files are <id>.aac
        assertNull(idOf("2026-11-30_10-00-00_saliente_346123456789")) // a 0.3.x number is not an id
        assertNull(idOf("2026-12-01_15-30-17_manual"))
    }

    /** The watchdog can see the recording thread gone before [Brain.closed] arrives: that is the stop ending, not a failure, and the next internet call is recorded. */
    @Test fun aRecordingThatIsStoppingHasNotDied() {
        val b = brain()
        assertEquals(Act.Start("id0", "voip", null, true), b.onVoip(true, true))
        assertEquals(Act.Stop("id0", "voip_end"), b.onVoip(false, true))
        assertEquals(Act.None, b.died("id0"))
        assertEquals(Act.None, b.closed("id0"))
        assertEquals(Act.Start("id1", "voip", null, true), b.onVoip(true, true))
    }
}
