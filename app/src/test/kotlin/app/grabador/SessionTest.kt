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
        assertEquals(Act.None, b.closed("id0"))
        assertEquals(Act.None, b.onVoip(false, true)) // nothing to end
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
        val out = CallRow(start - 1_000, 2, "+34976000000")
        assertEquals(listOf(call), callCandidates(listOf(call, missed, next, out), "entrante", start))
        assertEquals(listOf(out), callCandidates(listOf(call, missed, next, out), "saliente", start))
        assertEquals(2, callCandidates(listOf(call, CallRow(start - 5_000, 1, "+34611")), "entrante", start).size) // ambiguous: caller trusts none
        assertTrue(callCandidates(listOf(CallRow(start - 180_000, 1, "+34")), "entrante", start).isEmpty()) // began long before
        assertTrue(callCandidates(listOf(call), "manual", start).isEmpty())
        assertEquals("+34612345678", cleanNumber("+34 612-345-678"))
        assertNull(cleanNumber("٣٤٥")) // Unicode digits never reach a file name or URL
        assertNull(cleanNumber(""))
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

    @Test fun silenceMarks() {
        assertNull(silence(10_000, 0))
        assertEquals(SILENT_ALL, silence(10_000, 9_500))
        assertEquals(SILENT_PART, silence(10_000, 3_000))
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
}
