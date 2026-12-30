package app.grabador

import android.telephony.TelephonyManager.*
import java.io.DataInputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

// Pure logic of a recording session (no Android services), unit-tested in ModelTest/SessionTest.

/** What the service must do next. */
sealed interface Act {
    data object None : Act
    /** Open the microphone for recording [id]; [kind] (entrante | saliente | llamada | voip | manual) and [number] are frozen here. */
    data class Start(val id: String, val kind: String, val number: String?, val auto: Boolean) : Act
    /** [by] says who ended it (the log and the saved record name it): button | bubble | notification | call_end | voip_end | phone_call (one answered over an internet call) | died | service_end. */
    data class Stop(val id: String, val by: String) : Act
}

/** The log line for an act: `act <Start|Stop> id=… kind=… auto=…` / `act <Start|Stop> id=… by=<cause>` (release builds shorten the class name). */
fun actLine(a: Act) = "act ${a.javaClass.simpleName} " + when (a) {
    is Act.Start -> "id=${a.id} kind=${a.kind} auto=${a.auto}"
    is Act.Stop -> "id=${a.id} by=${a.by}"
    Act.None -> ""
}

/** 12 hex characters with at least one letter, so an id can never be mistaken for a phone number in an old name. */
fun newId(): String = generateSequence { UUID.randomUUID().toString().replace("-", "").take(12) }.first { id -> id.any { it in 'a'..'f' } }

private val ID_AT_END = Regex("""_((?=[0-9]*[a-f])[0-9a-f]{12})$""")

/** The recording id at the end of a name written by 0.6+, null for older names. */
fun idOf(name: String): String? = ID_AT_END.find(name)?.groupValues?.get(1)

/** `date_time_manual_id` or `date_time_<number|desconocido>_<kind>_id` (kind: entrante | saliente | llamada | voip; for voip the number slot holds the app name). */
fun fileName(startWall: Long, kind: String, number: String?, id: String): String {
    val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date(startWall))
    return if (kind == "manual") "${stamp}_manual_$id" else "${stamp}_${number ?: "desconocido"}_${kind}_$id"
}

/** Digits and a leading-style '+' only (ASCII: Unicode digits would break the upload URL), null when nothing is left. */
fun cleanNumber(n: String?): String? = n?.filter { it in '0'..'9' || it == '+' }?.ifEmpty { null }

/**
 * Decides what to record: one recording at a time; call metadata frozen at start; an ambiguous call sequence (call waiting,
 * conference, the service connecting mid-call) gives kind "llamada" without a number rather than a wrong one. A manual recording
 * survives hang-up and a call never interrupts it; Grabar during a call makes a manual one; stopping a manual during a call does
 * not start an automatic one. Stops carry the id they were meant for, so a late tap or an old notification never hits another.
 * One call after another, or over another: each gets its own recording once the one before has closed ([phoneDue], [voipOn]), but for a call whose recording the person stopped or that failed.
 */
class Brain(private val makeId: () -> String = ::newId) {
    private companion object { const val UNKNOWN = -1 }

    private var call = UNKNOWN
    private var ringNumber: String? = null
    private var hadOffhook = false // an OFFHOOK already happened in this call episode: a later one is call waiting or a conference
    private var phoneDue: Act.Start? = null // a phone call that began while an automatic recording was still going or closing
    private var voipOn = false // the internet call's audio mode is on
    private var voipAuto = false // and it is to be recorded
    private var voipDone = false // its recording was stopped by the person, or failed: not another one until that call is over
    private var phoneDone = false // the same for the phone call that is on
    private var voipHeld = false // it was there before the phone call that is on now, and may come back after it
    private var voipSure = false // it is a call of its own: one that begins inside a phone call is usually that same call, carried by Android as an app's (Meet, Wi-Fi calling)

    /** Recording being started, recording or closing; null = the microphone is free. */
    var id: String? = null
        private set
    var auto = false
        private set
    var stopping = false
        private set
    /** The current call recording crossed an ambiguous sequence: it is saved as "llamada" without a number. */
    var ambiguous = false
        private set

    /** The current recording was opened by [onVoip]: only the end of the VoIP call ends it, never a telephony state. */
    private var voip = false

    /** SystemClock.elapsedRealtime at which the VoIP end grace runs out, null = no grace running: while set, the bubble counts down. */
    var graceEnd: Long? = null
        private set

    /**
     * The audio mode left the call mode: the VoIP recording stops by itself at [endsAt] unless the mode comes back ([onVoip] true) or someone stops it first. [phone]: it went to a phone
     * call's: when one is answered, its recording does not wait for the grace.
     */
    fun voipEnding(endsAt: Long, phone: Boolean = false): Act {
        voipOn = false
        if (voip && id != null && !stopping) { if (phone && phoneDue != null) return stop(id, "phone_call"); graceEnd = endsAt }
        return Act.None
    }

    /** With no recording on, an internet call may still be going that began inside the phone call just ended: [onVoip] is to be asked again in a moment, if its mode is still on. */
    val voipWaits get() = id == null && call != CALL_STATE_OFFHOOK && voipOn && voipAuto && !voipDone && !voipSure

    /** Whole seconds left of the grace at [now] (4 .. 1), null = none running. */
    fun graceLeft(now: Long): Int? = graceEnd?.let { ((it - now + 999) / 1000).toInt().coerceAtLeast(1) }

    /** What it decides from, for the log. */
    fun all() = mapOf(
        "call" to call, "ring_number" to (ringNumber != null), "had_offhook" to hadOffhook, "phone_due" to phoneDue?.id, "voip_on" to voipOn, "voip_auto" to voipAuto, "voip_done" to voipDone, "phone_done" to phoneDone, "voip_held" to voipHeld, "voip_sure" to voipSure,
        "id" to id, "auto" to auto, "stopping" to stopping, "ambiguous" to ambiguous, "voip" to voip, "grace_end" to graceEnd,
    )

    /** Number from the deprecated listener, kept only for the ringing episode it belongs to. */
    fun onNumber(state: Int, number: String?) {
        if (state == CALL_STATE_RINGING) ringNumber = number else if (state == CALL_STATE_IDLE) ringNumber = null
    }

    fun onCall(state: Int, autoOn: Boolean): Act {
        val prev = call
        call = state
        when (state) {
            CALL_STATE_RINGING -> if (prev == CALL_STATE_OFFHOOK) taint()
            CALL_STATE_OFFHOOK -> {
                val kind = when {
                    hadOffhook -> null
                    prev == CALL_STATE_RINGING -> "entrante"
                    prev == CALL_STATE_IDLE -> "saliente"
                    else -> null // first event seen is OFFHOOK: direction unknown
                }
                val first = !hadOffhook
                hadOffhook = true
                if (kind == null) taint()
                if (first && (voipOn || voip)) voipHeld = true
                if (first && autoOn) {
                    val a = start(Act.Start(makeId(), kind ?: "llamada", if (kind == "entrante") ringNumber else null, true))
                    return if (phoneDue != null && voip && graceEnd != null) stop(id, "phone_call") else a // the internet call had already left: the phone call took its place
                }
            }
            CALL_STATE_IDLE -> {
                hadOffhook = false; ringNumber = null; phoneDue = null; phoneDone = false
                if (auto && !voip) return stop(id, "call_end")
            }
        }
        return Act.None
    }

    /**
     * A VoIP call (WhatsApp, Messenger...) never changes the telephony state; Android only sets the audio mode to MODE_IN_COMMUNICATION while it lasts.
     * [active] = that mode is on (already settled: the service ignores a mode that flickers back within a few seconds).
     */
    fun onVoip(active: Boolean, autoOn: Boolean): Act = when {
        active -> {
            val inPhone = call == CALL_STATE_OFFHOOK && !voipHeld
            if (!voipOn) voipSure = !inPhone
            if (inPhone && phoneDone) voipDone = true // the call that was stopped, now carried as an app's
            voipOn = true; voipAuto = autoOn; graceEnd = null
            if (autoOn && !voipDone && !inPhone) start(Act.Start(makeId(), "voip", null, true)) else Act.None
        }
        else -> {
            voipOn = false
            voipGone()
            if (voip) stop(id, "voip_end") else Act.None
        }
    }

    /** The internet call's mode has been off for longer than it flickers inside one call: the call is over, and the next one is another. While a phone call rings or goes on it may only be waiting. */
    fun voipGone() { if (!voipOn && call <= CALL_STATE_IDLE) { voipDone = false; voipHeld = false } }

    fun userStart(): Act = start(Act.Start(makeId(), "manual", null, false))

    fun userStop(expected: String, by: String = "button"): Act {
        if (expected != id) return Act.None
        giveUp()
        return stop(id, by)
    }

    /** The calls heard now get no recording by themselves any more. One that waits behind a phone call does: it is not the one that was stopped. */
    private fun giveUp() { phoneDue = null; phoneDone = call == CALL_STATE_OFFHOOK; voipDone = voipDone || voipOn || voip }

    /** The capture ended on its own (read error, codec or disk failure). A recording that is stopping ends because it was asked to: its thread gone before [closed] is not a failure. */
    fun died(expected: String): Act = if (stopping) Act.None else userStop(expected, "died")

    /** Android refused or the microphone failed before anything was recorded. */
    fun startFailed(expected: String): Act { if (expected == id) giveUp(); return closed(expected) }

    /** The writer has closed and the microphone is released: the next recording may start. */
    fun closed(expected: String): Act {
        if (expected != id) return Act.None
        id = null; auto = false; stopping = false; ambiguous = false; voip = false; graceEnd = null
        val next = phoneDue.also { phoneDue = null }
        return when {
            next != null && call == CALL_STATE_OFFHOOK -> start(next)
            voipOn && voipAuto && !voipDone && voipSure -> start(Act.Start(makeId(), "voip", null, true))
            else -> Act.None
        }
    }

    private fun start(a: Act.Start): Act {
        if (id != null) {
            if (a.auto && a.kind != "voip" && (stopping || voip)) phoneDue = a // an internet call is remembered by its mode
            return Act.None
        }
        id = a.id; auto = a.auto; voip = a.kind == "voip"; ambiguous = a.kind == "llamada"
        return a
    }

    private fun stop(current: String?, by: String): Act {
        if (current == null || stopping) return Act.None
        stopping = true
        graceEnd = null
        return Act.Stop(current, by)
    }

    private fun taint() { if (id != null && auto) ambiguous = true }
}

private val VOIP_APPS = mapOf(
    "com.whatsapp" to "WhatsApp", "com.whatsapp.w4b" to "WhatsApp", "com.facebook.orca" to "Messenger", "com.facebook.mlite" to "Messenger",
    "org.telegram.messenger" to "Telegram", "org.telegram.messenger.web" to "Telegram", "org.thoughtcrime.securesms" to "Signal", "com.skype.raider" to "Skype",
    "com.google.android.apps.tachyon" to "Meet", "com.instagram.android" to "Instagram", "com.discord" to "Discord", "us.zoom.videomeetings" to "Zoom",
    "com.microsoft.teams" to "Teams", "com.viber.voip" to "Viber",
)

/** The name a VoIP app goes by in a file name and the list, null for a package this list does not know (the recording is then just "Llamada por internet"). */
fun voipApp(pkg: String?): String? = VOIP_APPS[pkg]

/** One call-log row: [date] epoch ms of the call start, [type] CallLog.Calls.*_TYPE. */
class CallRow(val date: Long, val type: Int, val number: String?, /** [date] and the seconds talked (the ringing is not in them) */ val end: Long = date)

/**
 * The rows that can be this recording's call: right type, started at most 2 min before the recording (ringing) and no later
 * than 10 s after it. Only a single candidate is trusted. (No end bound: Parar mid-call is allowed, the call goes on.)
 */
fun callCandidates(rows: List<CallRow>, kind: String, start: Long): List<CallRow> {
    val types = when (kind) {
        "entrante" -> setOf(android.provider.CallLog.Calls.INCOMING_TYPE, android.provider.CallLog.Calls.ANSWERED_EXTERNALLY_TYPE)
        "saliente" -> setOf(android.provider.CallLog.Calls.OUTGOING_TYPE)
        else -> return emptyList()
    }
    return rows.filter { it.type in types && it.date in (start - 120_000)..(start + 10_000) }
}

/** The number of the one call-log row that is this call; the row is written within a second of the hang-up (measured), so [rows] is asked every [stepMs] until it is there, for 15 s.
 * A call that was going on when the recording began is this one, and is taken at once. Any other may be the call before, with this one's row still to come: it is looked at only from the sixth look (1.5 s) on. */
internal fun callNumber(kind: String, start: Long, stepMs: Long = 250, rows: () -> List<CallRow>): String? {
    repeat(60) { look ->
        Thread.sleep(stepMs)
        val found = runCatching { callCandidates(rows(), kind, start) }.getOrDefault(emptyList())
        found.singleOrNull { start in it.date..it.end }?.let { return cleanNumber(it.number) }
        if (look < 5) return@repeat
        if (found.size == 1) return cleanNumber(found[0].number)
        if (found.size > 1) return null // two calls fit: no guessing
    }
    return null
}

enum class Outcome { Ok, Token, Conflict, Permanent, Retry }

/** What an upload answer means: 200 counts only with our own hash; 401 and 409 must not loop; 4xx other than timeouts are final. */
fun classify(code: Int, body: String, sha: String): Outcome = when {
    code == 200 && body == sha -> Outcome.Ok
    code == 401 -> Outcome.Token
    code == 409 -> Outcome.Conflict
    code == 408 || code == 422 || code == 429 -> Outcome.Retry // 422: the body arrived short or damaged
    code in 400..499 -> Outcome.Permanent
    else -> Outcome.Retry
}

private val ID = Regex("[0-9a-f]{12}")

/** A recording key or name for the log: the id as it is, a whole name of before 0.6 (it holds the phone number) as a hash; "t:" marks a text receipt. */
fun tag(key: String): String {
    val k = key.removePrefix("t:")
    return (if (key.startsWith("t:")) "t:" else "") + (if (ID.matches(k)) k else idOf(k) ?: Integer.toHexString(k.hashCode()))
}

/** Upload receipt: the hash the receiver at [url] confirmed, and when ([at] epoch ms; receipts of 1.4 and before have none). */
fun receipt(sha: String, url: String, at: Long? = null) = "ok:$sha $url" + (at?.let { " $it" } ?: "")

private fun fields(state: String?, url: String) = state?.takeIf { it.startsWith("ok:") }?.removePrefix("ok:")?.split(' ')?.takeIf { it.size in 2..3 && it[1] == url }

/** The confirmed hash if [state] is a receipt from the receiver at [url] (old url-less receipts and other receivers do not count). */
fun confirmed(state: String?, url: String): String? = fields(state, url)?.get(0)

/** When the receipt was written, null for a receipt without a time. */
fun confirmedAt(state: String?, url: String): Long? = fields(state, url)?.getOrNull(2)?.toLongOrNull()

/** Notify only when recording broke: the service ran once and now is off in Settings or not running. */
fun accessibilityAlert(everConnected: Boolean, enabled: Boolean, running: Boolean) = everConnected && !(enabled && running)

/** Below 1 GB free the screen warns before the next recording (a 24 kbit/s hour is ~11 MB, a full disk cuts it short). */
const val LOW_SPACE = 1_000_000_000L

/** One 2-second route sample counts towards [EARPIECE_MARK_MS]: a call (never a manual recording) on the earpiece. */
fun earpieceSample(kind: String?, commType: Int?) = kind != null && kind != "manual" && commType == android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE

/** A call heard through the earpiece for at least this long: the far end is probably missing (the mic only hears the room). */
const val EARPIECE_MARK_MS = 15_000L

const val SILENT_ALL = "silent_all"
const val SILENT_PART = "silent_part"

/** Loudest 16-bit sample at or under which a recording of 3 s or more counts as silent: a microphone's own noise floor is far above it, digital zero is not. */
const val QUIET_PEAK = 8

/**
 * Mark for a recording Android silenced for [silencedMs] of its [totalMs]: all (within a second) or part; null = never. A recording whose
 * samples never rose above [QUIET_PEAK] is silent even when Android did not say so (a far end that never came through).
 */
fun silence(totalMs: Long, silencedMs: Long, peak: Int = Int.MAX_VALUE): String? = when {
    totalMs >= 3000 && peak <= QUIET_PEAK -> SILENT_ALL
    silencedMs <= 0 -> null
    silencedMs >= totalMs - 1000 -> SILENT_ALL
    else -> SILENT_PART
}

/** Where the sound goes, as the detail screen names it: speaker | earpiece | bt | wired | other; null = unknown. */
fun routeLabel(type: Int?): String? = when (type) {
    null -> null
    android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> "speaker"
    android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
    android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC -> "mic"
    android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO, android.media.AudioDeviceInfo.TYPE_BLE_HEADSET, android.media.AudioDeviceInfo.TYPE_HEARING_AID -> "bt"
    android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES, android.media.AudioDeviceInfo.TYPE_USB_HEADSET -> "wired"
    else -> "other"
}

/**
 * Which of the phone's [inputs] (type to address) to capture from, given the device the call's audio goes through ([comm]): the headset's own
 * microphone when the call is on Bluetooth or a wired/USB headset, so the owner's voice is always the one recorded; null = the phone's microphone.
 * Index into [inputs]; the same address wins when several headsets are connected.
 */
fun pickInput(comm: Pair<Int, String>?, inputs: List<Pair<Int, String>>): Int? {
    val (type, address) = comm ?: return null
    if (routeLabel(type) !in setOf("bt", "wired")) return null
    return inputs.indexOfFirst { it.first == type && it.second == address }.takeIf { it >= 0 } ?: inputs.indexOfFirst { it.first == type }.takeIf { it >= 0 }
}

/** Byte length of the complete ADTS frames at the start of [f]: a crash can leave the last one half written. */
fun adtsEnd(f: File): Long = DataInputStream(f.inputStream().buffered(1 shl 16)).use { s ->
    val h = ByteArray(7)
    val size = f.length()
    var pos = 0L
    while (pos + 7 <= size) {
        s.readFully(h)
        if (h[0] != 0xFF.toByte() || (h[1].toInt() and 0xF0) != 0xF0) break
        val len = ((h[3].toInt() and 0x03) shl 11) or ((h[4].toInt() and 0xFF) shl 3) or ((h[5].toInt() and 0xE0) shr 5)
        if (len < 7 || pos + len > size || s.skipBytes(len - 7) != len - 7) break
        pos += len
    }
    pos
}

/** The two places a recording's sound can come from, as [Fact.source] keeps them and the detail names them. */
const val SOURCE_CALL = "VOICE_CALL"
const val SOURCE_MIC = "VOICE_RECOGNITION"
/** The microphone and, mixed into it, a copy of what the calling app plays ([FarSide]): both sides of an internet call. */
const val SOURCE_NET = "PLAYBACK"

/** What a recording was made from: the call's own sound when it gave any, else the microphone with or without the other side of an internet call; «+» and the microphone when it was alone for over ten seconds. */
fun sourceOf(r: Route, farHeard: Boolean, farMs: Long) = if (r.heard || !farHeard) r.source else if (r.micMs - farMs > 10_000) "$SOURCE_NET+$SOURCE_MIC" else SOURCE_NET

/**
 * Which source a phone call's recording reads: the call itself (both sides, through [CallAudioProcess]) or the microphone, never both open at once (a vendor's audio driver may
 * serve only one, and nothing I could read says this phone serves two). It counts sound, not clock time. The call source leaves for the microphone when it
 * gives only digital silence, and is tried again from there, later each time: before the other phone answers, or on hold, a healthy one is silent too.
 */
class Route(private var dialling: Boolean = false) {
    companion object {
        /**
         * Silence from the start before leaving for the microphone: a call that comes in is answered already, one that goes out begins with silence on some phones. Android tells an app
         * only that a call is «dialing, active, or on hold» (https://developer.android.com/reference/android/telephony/TelephonyManager#CALL_STATE_OFFHOOK); the state that says
         * «active» needs READ_PRECISE_PHONE_STATE, which no installed app can hold (https://developer.android.com/reference/android/telephony/TelephonyCallback.PreciseCallStateListener).
         */
        const val DIALLING_MS = 8_000L
        const val ANSWERED_MS = 2_000L
        /** Silence after it gave sound: a longer one, both people can be quiet. */
        const val HEARD_MS = 20_000L
        /** What a try from the microphone gets to give a sound: only a moment, the microphone is not heard meanwhile. */
        const val TRY_MS = 700L
        /** Between tries until the first sound: how long the other side can be missing after the answer. */
        const val RETRY_MS = 5_000L
        /** After it gave sound, tries go 5, 10 and then 20 s apart: a hold can be long. */
        const val RETRY_MAX_MS = 20_000L
        /** Tries of a source that never gave a sound: for a call going out as long as a phone rings (90 s); one that came in should have sounded at once. */
        const val DIALLING_TRIES = 16
        const val ANSWERED_TRIES = 4
        /** A recording this long whose call source never gave a sound says the phone does not hand calls over ([deaf]); a shorter one may be a call nobody answered. */
        const val DEAF_MS = 90_000L
    }

    private var limit = if (dialling) DIALLING_MS else ANSWERED_MS
    private var quiet = 0L
    private var wait = RETRY_MS
    private var sinceMic = 0L
    private var tries = 0
    /** Sound read from each source, in ms. */
    var callMs = 0L
        private set
    var micMs = 0L
        private set
    /** The call source gave something louder than digital silence at least once. */
    var heard = false
        private set
    /** Loudest sample the microphone gave: the headset fallback judges the microphone alone. */
    var micPeak = 0
        private set

    fun all() = mapOf("source" to source, "dialling" to dialling, "call_ms" to callMs, "mic_ms" to micMs, "mic_peak" to micPeak, "heard" to heard, "deaf" to deaf, "quiet_ms" to quiet, "quiet_limit_ms" to limit, "next_try_ms" to wait, "since_mic_ms" to sinceMic, "tries" to tries)

    /** [ms] of the call source were read, [peak] at the loudest: true = go to the microphone. */
    fun call(ms: Long, peak: Int): Boolean {
        callMs += ms
        if (peak > QUIET_PEAK) { heard = true; quiet = 0; limit = HEARD_MS; wait = RETRY_MS; return false }
        quiet += ms
        return quiet >= limit
    }

    /** [ms] of the microphone were read: true = time to see whether the call source is there; [opening] follows if it is. */
    fun mic(ms: Long, peak: Int): Boolean {
        micMs += ms; sinceMic += ms; micPeak = maxOf(micPeak, peak)
        if (sinceMic < wait || (!heard && tries >= if (dialling) DIALLING_TRIES else ANSWERED_TRIES)) return false
        sinceMic = 0; wait = maxOf(wait, RETRY_MS)
        return true
    }

    /** The call source is being opened: only this counts as a try, a process that is not there costs nothing and may still come. */
    fun opening() { tries++; limit = TRY_MS; quiet = 0; if (heard) wait = minOf(wait * 2, RETRY_MAX_MS) }

    /** The microphone took over. */
    fun toMic() { sinceMic = 0 }

    /** A phone call began while the microphone was recording: the call source is tried at the next block. Who called whom is not known here. */
    fun began() { wait = 0; tries = 0; dialling = true }

    /** The call source has had its chance in a recording worth judging and stayed silent. */
    val deaf get() = !heard && callMs > 0 && long
    /** Long enough to judge the phone by it. */
    val long get() = callMs + micMs >= DEAF_MS

    /** What the recording was made from: the call source counts only when it gave sound. */
    val source get() = when { !heard -> SOURCE_MIC; micMs == 0L -> SOURCE_CALL; else -> "$SOURCE_CALL+$SOURCE_MIC" }
}
