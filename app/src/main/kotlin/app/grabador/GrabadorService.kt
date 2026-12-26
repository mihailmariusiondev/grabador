package app.grabador

import android.accessibilityservice.AccessibilityService
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.*
import android.graphics.drawable.Icon
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.*
import android.telephony.*
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import androidx.compose.runtime.*
import java.io.File
import kotlin.math.hypot

/**
 * What the app is recording right now: one recording at a time, the screen reads this and nothing else. [startedAt] is
 * SystemClock.elapsedRealtime. [stopping]: Parar was accepted, the file is being closed; nothing new starts until it is.
 */
data class Live(val id: String, val kind: String, val startedAt: Long, val number: String?, val stopping: Boolean = false) {
    fun all() = mapOf("id" to id, "kind" to kind, "started_at" to startedAt, "number" to (number != null), "stopping" to stopping)
}

/** Hosts everything: call-state listener, floating bubble, recorder, notification. Decisions live in [Brain]. */
class GrabadorService : AccessibilityService() {
    companion object {
        @Volatile var instance: GrabadorService? = null
        /** Observed by the main screen: null = idle. Written on the main thread only. */
        var live by mutableStateOf<Live?>(null)
            private set
        /** A recording that was stopped and is being saved (call-log number, file export: up to ~20 s), shown on the main screen until it is in the list; null = none. Written on the main thread only. */
        var saving by mutableStateOf<Live?>(null)
            private set
        /** Bumped when a finished recording lands in the library or an attempt failed, so the list redraws. */
        var saved by mutableIntStateOf(0)
            private set
        /** The accessibility service is really running (enabled in Settings is not enough: Android may not have started it). */
        var connected by mutableStateOf(false)
            private set
        private const val CHANNEL = "rec_quiet" // "rec" was IMPORTANCE_LOW and a channel cannot be lowered after creation
        private const val NOTIF_ID = 1
        private const val DISC_DP = 40 // idle dot, Wispr-Flow small; recording widens into the time · ■ pill
        private const val PILL_W_DP = 120
        private const val LONG_PRESS_MS = 600L
        private const val QUIET_FALLBACK_MS = 8_000L
        private const val VOIP_END_GRACE_MS = 4_000L // a VoIP app may drop the audio mode for a moment inside one call
        private const val VOIP_FLICKER_MS = 1_500L // how long the mode can be off inside one call while its route changes (JemRec waits as long, Voip.java END_CONFIRM_MS)
        private const val VOIP_AGAIN_MS = 2_000L // a phone call's end and its audio mode's come one after the other
        private const val VOIP_APP_WINDOW_MS = 120_000L // a call notification this long before the recording (ringing) still names its app
        const val EXTRA_ID = "id"
        private val BLUETOOTH = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID)
        private val mainHandler = Handler(Looper.getMainLooper())

        /** Redraw the list from any thread (a text arrived, a transcription started or failed). */
        fun bump() { mainHandler.post { saved++ } }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { Prefs(this) }
    private val marks by lazy { Marks(this) }
    private val recs by lazy { Recs(this) }
    private val facts by lazy { Facts(this) }
    private val brain = Brain()
    private var recorder: Recorder? = null
    private var cancelled: String? = null // a stop that arrived while the start was still waiting for Android's foreground answer
    /** The recording whose second foreground try is queued ([promote]). */
    private var waiting: String? = null
    @Volatile private var callState = TelephonyManager.CALL_STATE_IDLE
    private var numberListening = false
    private var listening = false
    private var bubble: Bubble? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var forceBubble = false // set when Android refused the mic foreground start: a visible window may allow it
    private var fellBack = false // the headset microphone gave only silence: this recording stays on the phone's own
    private var earpieceMs = 0L // time the current call recording spent with the call on the earpiece
    private var onBluetooth = false // the call was on a Bluetooth headset at some point
    private var modeListening = false
    @Volatile private var mode = AudioManager.MODE_NORMAL // as Android last told
    private var netCall = false // an internet call is on, or ended less than the grace ago
    @Volatile private var callApp: Pair<String, Long>? = null // package and wall time of the last call-category notification outside a telephony call

    /** All it knows, for the log: memory only, so that the main thread can take it at the moment of a decision ([event]). */
    fun all(): Map<String, Any?> = mapOf(
        "call_state" to callName(callState), "mode" to modeName(mode), "phone_call" to phoneCall, "net_call" to netCall, "auto" to prefs.auto, "brain" to brain.all(), "live" to live?.all(), "saving" to saving?.all(), "connected" to connected, "cancelled" to cancelled,
        "listening" to mapOf("calls" to listening, "numbers" to numberListening, "modes" to modeListening), "bubble" to (bubble != null), "force_bubble" to forceBubble, "fell_back" to fellBack, "on_bluetooth" to onBluetooth, "on_earpiece" to onEarpiece, "earpiece_ms" to earpieceMs,
        "call_app" to callApp?.first, "call_app_at" to callApp?.second, "recorder" to (recorder != null), "uses_process" to usesProcess, "two_sided" to twoSided, "interrupted" to interrupted, "silenced" to silenced,
    )

    /** A line with what was known when it was decided, and [more], which is read a moment later. */
    private fun event(msg: String, more: () -> Map<String, Any?> = { emptyMap() }) { val now = tried { all() }; diag(msg) { mapOf("service" to now) + more() } }

    // API 31+ (the app's minimum): no permission, no polling.
    private val modeListener = AudioManager.OnModeChangedListener { mode ->
        event("audio mode ${modeName(mode)} auto=${prefs.auto}") { mapOf("audio" to tried { audio(this) }) } // «mode» there is still the one before
        this.mode = mode
        handler.removeCallbacks(voipEnded); handler.removeCallbacks(voipGone)
        if (mode == AudioManager.MODE_IN_COMMUNICATION) { netCall = true; act(brain.onVoip(true, prefs.auto)) } else {
            act(brain.voipEnding(SystemClock.elapsedRealtime() + VOIP_END_GRACE_MS, phone = mode == AudioManager.MODE_IN_CALL)) // the bubble and the notification count down to the stop
            handler.postDelayed(voipGone, VOIP_FLICKER_MS)
            handler.postDelayed(voipEnded, VOIP_END_GRACE_MS)
            syncBubble(); syncNotification()
        }
        syncSources()
    }
    /** An internet call that began inside a phone call and outlived it by a moment is a call of its own. */
    private val voipAgain = Runnable { if (mode == AudioManager.MODE_IN_COMMUNICATION && brain.voipWaits) act(brain.onVoip(true, prefs.auto)) }
    private val voipGone = Runnable { if (netCall) event("internet call: its audio mode has been off for $VOIP_FLICKER_MS ms"); brain.voipGone() }
    private val voipEnded = Runnable { if (netCall) event("internet call over: its audio mode has been off for $VOIP_END_GRACE_MS ms"); netCall = false; act(brain.onVoip(false, prefs.auto)); syncSources() }

    /** A phone call that the modem carries. One that Android plays like an app's (some internet calls are phone calls to Android, Meet's for one) has nothing in the phone call source: it is an internet call here. */
    private val phoneCall get() = callState == TelephonyManager.CALL_STATE_OFFHOOK && mode != AudioManager.MODE_IN_COMMUNICATION

    /** Tells the recording which calls are on: where the other side's sound is to be found. */
    private fun syncSources() { recorder?.let { it.inCall = phoneCall; it.netCall = netCall } }

    private val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
        override fun onCallStateChanged(state: Int) {
            event("call state ${callName(state)} auto=${prefs.auto}") { mapOf("audio" to tried { audio(this@GrabadorService) }) } // «call_state» there is still the one before
            callState = state
            act(brain.onCall(state, prefs.auto))
            syncSources() // after the stop, which takes the last of the call's audio
            if (state == TelephonyManager.CALL_STATE_IDLE && mode != AudioManager.MODE_IN_COMMUNICATION) { handler.removeCallbacks(voipEnded); handler.postDelayed(voipEnded, VOIP_END_GRACE_MS) } // an internet call that waited behind it and does not come back is over
        }
    }

    @Suppress("DEPRECATION") // the only call-state callback that carries the caller's number (needs READ_CALL_LOG)
    private val numberListener = object : PhoneStateListener() {
        override fun onCallStateChanged(state: Int, number: String?) = brain.onNumber(state, cleanNumber(number))
    }

    /** Level of the microphone, 0..1, for the main screen. */
    val level get() = recorder?.level ?: 0f
    /** Android is handing the recording silence right now (call audio policy, the mic privacy switch), for the live panel. */
    val silenced get() = recorder?.silenced == true
    /** The call is on the earpiece right now (the other side may not be heard), from the 2-second route check. */
    @Volatile var onEarpiece = false
        private set
    /** Both sides of the call are being recorded right now; null = no call, or the feature is off: nothing to say. */
    val twoSided get() = recorder?.takeIf { (it.inCall || it.netCall) && Both.on && (it.twoSided || !it.onCall) }?.twoSided // nor while the call's own audio is open and still silent: then it is neither
    /** The recording is reading the call audio process. */
    val usesProcess get() = recorder?.usesProcess == true
    /** The phone refuses the microphone: nothing is being recorded, though it is being tried. */
    val interrupted get() = recorder?.interrupted == true

    override fun onServiceConnected() {
        event("accessibility service connected") { mapOf("accessibility" to tried { serviceInfo?.all() }) }
        instance = this
        connected = true
        prefs.everConnected = true
        prefs.repairing = false // it runs: a switch-off from now on is the person's
        Alert.clear(this)
        getSystemService(NotificationManager::class.java).apply {
            deleteNotificationChannel("rec")
            // MIN: no sound, no heads-up, no status-bar icon; Android still requires the notification for a mic foreground service.
            createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.app_name), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
        }
        listenForVoip()
        Both.watch(); Both.kick("service") // after a boot this is the first the app hears
        recover()
        handler.postDelayed(::recover, 60_000) // a raw file a dying process left a moment ago, or one a full disk could not save
        refresh()
        diagState(this, "service connected")
    }

    private fun recover() = Thread {
        runCatching { Library.recoverOrphans(this) }.onFailure { diag("recovery failed", it) }
        handler.post { saved++ }
        Sync.kick(this)
        Tx.now(this)
    }.start()

    private fun listenForVoip() {
        if (modeListening) return
        val am = getSystemService(AudioManager::class.java)
        am.addOnModeChangedListener(mainExecutor, modeListener)
        modeListening = true
        event("audio-mode listener registered, mode ${modeName(am.mode)}")
        mode = am.mode
        if (mode == AudioManager.MODE_IN_COMMUNICATION) netCall = true
        if (netCall) act(brain.onVoip(true, prefs.auto)) // the service connected inside a VoIP call
    }

    /** Which app a VoIP call belongs to: Android's audio mode does not say, but the app's own call notification (category call) does. */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED || callState != TelephonyManager.CALL_STATE_IDLE) return
        val pkg = event.packageName?.toString()?.takeIf { it != packageName } ?: return
        val at = event.eventTime
        if ((event.parcelableData as? Notification)?.category != Notification.CATEGORY_CALL) return
        event("call notification from $pkg") { mapOf("package" to pkg, "app" to voipApp(pkg), "event_time" to at) }
        callApp = pkg to System.currentTimeMillis()
    }
    override fun onInterrupt() = event("accessibility service interrupted")
    override fun onUnbind(intent: Intent?): Boolean { event("accessibility service unbound"); return super.onUnbind(intent) }

    override fun onDestroy() {
        event("accessibility service destroyed")
        instance = null
        connected = false
        handler.removeCallbacksAndMessages(null)
        brain.id?.let { act(brain.userStop(it, "service_end")) } // the file is closed and saved by its own thread
        waiting?.let { waiting = null; abandon(it) } // its second foreground try left with the queue: nothing else would close that start
        if (modeListening) getSystemService(AudioManager::class.java).removeOnModeChangedListener(modeListener)
        modeListening = false
        if (listening) getSystemService(TelephonyManager::class.java).unregisterTelephonyCallback(callback)
        listening = false
        @Suppress("DEPRECATION")
        if (numberListening) getSystemService(TelephonyManager::class.java).listen(numberListener, PhoneStateListener.LISTEN_NONE)
        numberListening = false
        removeBubble()
        Both.unwatch()
        super.onDestroy()
    }

    /** Called when the app changes a permission or setting. */
    fun refresh() {
        if (!listening && checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
            getSystemService(TelephonyManager::class.java).registerTelephonyCallback(mainExecutor, callback)
            listening = true
            diag("call-state listener registered")
        }
        if (!numberListening && checkSelfPermission(android.Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
            && checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
            @Suppress("DEPRECATION") getSystemService(TelephonyManager::class.java).listen(numberListener, PhoneStateListener.LISTEN_CALL_STATE)
            numberListening = true
            diag("call-number listener registered")
        }
        syncBubble()
    }

    /** The big Grabar button: always a manual recording, never a toggle. */
    fun userStart() = act(brain.userStart())

    /** Parar for recording [id] only: a tap or notification action meant for an earlier recording does nothing. */
    fun userStop(id: String, by: String = "button") = act(brain.userStop(id, by))

    private fun act(a: Act) {
        if (a != Act.None) event(actLine(a))
        when (a) {
            is Act.Start -> begin(a)
            is Act.Stop -> end(a.id, a.by)
            Act.None -> {}
        }
        syncBubble()
        syncNotification()
        handler.removeCallbacks(voipAgain)
        if (brain.voipWaits) handler.postDelayed(voipAgain, VOIP_AGAIN_MS)
    }

    // --- recording ---

    private fun begin(a: Act.Start) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return fail(a, R.string.need_mic, "mic")
        Library.busy += a.id
        recs[a.id] = Meta(System.currentTimeMillis(), a.kind, a.number)
        promote(a, retried = false)
    }

    /**
     * Mic foreground start, BEFORE the microphone opens. Tried without any window first; if Android refuses, the bubble is shown
     * and it is retried once; a second refusal is a visible failure, never a silent "Grabando".
     * shortcut: from Android 14 a microphone foreground service cannot be created from the background even with exemptions, and the
     * docs do not say a visible bubble lifts that (https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start).
     * The retry is kept until a phone shows whether it works: a success is recorded on the recording ([Fact.fgs] = "bubble"), a failure is its row.
     */
    private fun promote(a: Act.Start, retried: Boolean) {
        if (retried) waiting = null
        if (cancelled == a.id) return abandon(a.id)
        val ok = try {
            startForeground(NOTIF_ID, notification(a.id), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE); true
        } catch (t: Throwable) {
            diag("foreground promotion refused (retried=$retried)", t); false
        }
        when {
            ok -> open(a, if (retried) "bubble" else "direct")
            !retried -> { forceBubble = true; syncBubble(); waiting = a.id; handler.postDelayed({ promote(a, retried = true) }, 500) } // the window needs a moment to count as visible
            else -> fail(a, R.string.fgs_refused, "fgs")
        }
    }

    /**
     * Opens the microphone and the encoder on their own thread (AudioRecord, MediaCodec and the file take about half a second on a call: measured 565 ms on the main thread, 21/12/2026),
     * then goes on on the main thread. A stop that arrives meanwhile ([cancelled]) closes the capture at once: nothing is kept, as before.
     */
    private fun open(a: Act.Start, fgs: String) {
        if (cancelled == a.id) return abandon(a.id)
        Thread({
            val r = runCatching { getSystemService(AudioManager::class.java).let { am -> Recorder(this, File(Library.pendingDir(this), "${a.id}.aac"), am, wantedInput(am), phoneCall, Both, dialling = a.kind == "saliente") } }
            handler.post {
                r.onFailure { diag("recorder start failed", it); fail(a, R.string.rec_failed, "rec") }.onSuccess { opened(a, fgs, it) }
            }
        }, "grabador-open").start()
    }

    private fun opened(a: Act.Start, fgs: String, r: Recorder) {
        if (cancelled == a.id) { r.stop(); Thread { r.join(); r.file.delete() }.start(); return abandon(a.id) }
        facts.put(a.id, Fact(SOURCE_MIC, fgs)) // the other side is noted once it has been heard
        event("recording started id=${a.id} kind=${a.kind} fgs=$fgs source=${if (r.onCall) SOURCE_CALL else SOURCE_MIC}") { recording(a.id, r) + ("audio" to tried { audio(this) }) }
        recorder = r
        syncSources() // they may have changed while it opened
        fellBack = false
        earpieceMs = 0
        onBluetooth = false
        onEarpiece = false
        shownGrace = null; shownInterrupted = false
        live = Live(a.id, a.kind, r.startedAt, if (a.kind == "entrante") a.number else null)
        noteRoute(a.id)
        watchdog(a.id)
    }

    /** Everything about recording [id], for the log. */
    private fun recording(id: String, r: Recorder) = mapOf("id" to id, "fact" to facts[id]?.all(), "meta" to recs[id]?.all(), "recorder" to tried { r.all() })

    private fun say(msg: Int) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    /** Nothing was recorded: say so on screen and in the list, free everything. */
    private fun fail(a: Act.Start, msg: Int, why: String) {
        event("recording ${a.id} not started: $why") { mapOf("permissions" to tried { permissions(this) }, "audio" to tried { audio(this) }) }
        say(msg)
        marks.add(Marks.FAILED, "${recs[a.id]?.start ?: System.currentTimeMillis()}|${a.kind}|$why")
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        forceBubble = false
        recs.remove(a.id)
        Library.busy -= a.id
        saved++
        act(brain.startFailed(a.id))
    }

    /** A stop arrived before the microphone opened. */
    private fun abandon(id: String) {
        event("recording $id stopped before the microphone opened")
        cancelled = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        forceBubble = false
        recs.remove(id)
        Library.busy -= id
        act(brain.closed(id))
    }

    /**
     * The microphone of the headset the call is on, else null (the phone's own). Whether a VOICE_RECOGNITION capture may use the SCO microphone
     * next to a call is not in the docs I could check: [noteRoute] reads back what the system really routed and falls back on silence.
     * shortcut: AudioRecord.setPreferredDevice is a request, not a guarantee (https://developer.android.com/reference/android/media/AudioRecord#setPreferredDevice(android.media.AudioDeviceInfo)).
     */
    private fun wantedInput(am: AudioManager): AudioDeviceInfo? = runCatching {
        if (fellBack) return@runCatching null
        val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()
        val comm = am.communicationDevice
        pickInput(comm?.let { it.type to it.address }, inputs.map { it.type to it.address })?.let(inputs::get)
    }.getOrNull()

    /**
     * Remembers a Bluetooth route and counts the time a call spends on the earpiece: in both the microphone cannot hear the far end (with the call's own audio it is not missing).
     * AudioManager.getCommunicationDevice: https://developer.android.com/reference/android/media/AudioManager#getCommunicationDevice()
     */
    private fun noteRoute(id: String) {
        val was = facts[id]
        runCatching { // a failed route read must never cost the recording
            val am = getSystemService(AudioManager::class.java)
            val comm = am.communicationDevice?.type
            val r = recorder
            val bt = r?.routedType in BLUETOOTH || comm in BLUETOOTH
            onBluetooth = onBluetooth || bt
            val label = if (bt) "bt" else routeLabel(comm)
            if (r != null) {
                if (!fellBack && r.preferred != null && r.route.micMs > QUIET_FALLBACK_MS && r.route.micPeak <= QUIET_PEAK) { fellBack = true; r.prefer(null) }
                wantedInput(am).let { if (it?.id != r.preferred?.id) r.prefer(it) } // a headset connected or removed mid-call
                routeLabel(r.routedType)?.let { got -> facts.update(id) { f -> if (f.input.substringAfterLast(',') == got) f else f.copy(input = if (f.input.isEmpty()) got else "${f.input},$got") } }
            }
            if (r?.otherHeard == true) facts.update(id) { if (it.source == r.source) it else it.copy(source = r.source) }
            if (label != null) facts.update(id) { f -> if (f.route.substringAfterLast(',') == label) f else f.copy(route = if (f.route.isEmpty()) label else "${f.route},$label") }
            r?.speaker = routeLabel(comm) == "speaker"
            onEarpiece = r?.twoSided != true && earpieceSample(live?.kind, comm)
            if (onEarpiece) earpieceMs += 2000
        }
        val r = recorder
        if (r != null && facts[id] != was) event("recording route id=$id") { recording(id, r) + ("audio" to tried { audio(this) }) }
    }

    /** Ends the session if the recorder thread died on its own (mic lost, codec or disk error); only for the recording it was set for. */
    private fun watchdog(id: String) {
        handler.postDelayed({
            val r = recorder
            if (brain.id != id || r == null) return@postDelayed
            if (!r.alive) act(brain.died(id)) else { noteRoute(id); syncNotification(); syncBubble(); watchdog(id) }
        }, 2000)
    }

    /**
     * Stop path: the writer is told to finish (never blocking the main thread); the microphone counts as busy until its thread
     * has closed the file and released mic and codec; only then is the file exported, named with the call log.
     */
    private fun end(id: String, by: String) {
        val r = recorder
        event("recording stop id=$id by=$by recorderOpen=${r != null}") { if (r == null) emptyMap() else recording(id, r) }
        if (r == null) { cancelled = id; return } // still waiting for the foreground answer: promote() abandons it
        val ambiguous = brain.ambiguous
        facts.update(id) { it.copy(stopBy = by) } // the saved line and the txrun record name who ended it
        if (!r.otherHeard) { // «solo se oye tu voz» is about the microphone alone: not for a recording that had the other side's own sound
            if (onBluetooth) marks.add(Marks.BT, id)
            if (earpieceMs >= EARPIECE_MARK_MS) marks.add(Marks.EARPIECE, id)
        }
        live = live?.copy(stopping = true)
        r.stop()
        Thread {
            r.join()
            handler.post {
                recorder = null
                saving = live
                live = null
                onEarpiece = false
                forceBubble = false
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                act(brain.closed(id))
            }
            finish(id, r, ambiguous, by)
        }.start()
    }

    /** Off the main thread: final metadata first (call log), then the .m4a under its final name; uploads only see published rows. */
    private fun finish(id: String, r: Recorder, ambiguous: Boolean, by: String) {
        try {
            val m = recs[id] ?: return
            if (r.broken || r.cut) marks.add(Marks.INTERRUPTED, id)
            facts.update(id) { it.copy(peak = r.peakMax, source = r.source) }
            Both.judged(r.route)
            r.silenceMark()?.let { marks.add(it, id) }
            val final = when {
                m.kind == "manual" -> m
                m.kind == "voip" -> m.with(number = voipApp(callApp?.takeIf { it.second >= m.start - VOIP_APP_WINDOW_MS }?.first))
                ambiguous -> m.with(kind = "llamada", number = null)
                else -> m.with(number = callLogNumber(m.kind, m.start) ?: m.number)
            }
            recs[id] = final
            val saved = Library.save(this, r.file, fileName(final.start, final.kind, final.number, id), id)
            diag("recording $id saved=$saved kind=${final.kind} numberKnown=${final.number != null} source=${r.source} call_s=${r.route.callMs / 1000} mic_s=${r.route.micMs / 1000} peak=${r.peakMax} broken=${r.broken} cut=${r.cut} silence=${r.silenceMark()} stop_by=$by") { recording(id, r) + mapOf("saved" to saved, "stop_by" to by, "was_ambiguous" to ambiguous, "final" to final.all(), "marks" to marks.all(id)) }
            Feed.add(Feed.SAVED, final.kind)
            if (saved == Library.Saved.Failed) {
                handler.post { say(R.string.save_failed) }
            }
        } catch (t: Throwable) {
            diag("finishing $id failed, the raw file stays for recovery", t)
            handler.post { say(R.string.save_failed) }
        } finally {
            Library.busy -= id
            handler.post { saved++; if (saving?.id == id) saving = null }
            Both.kick("recording over") // a process of an older version is not replaced under a recording
            Sync.kick(this)
            Tx.now(this) // hang-up to searchable: no scheduler in between
        }
    }

    /** The number of the one call-log row that is this call; the row is written a moment after hang-up, so retried up to ~15 s. */
    private fun callLogNumber(kind: String, start: Long): String? {
        if (checkSelfPermission(android.Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return null
        for (wait in longArrayOf(1500, 2500, 3000, 4000, 4000)) {
            Thread.sleep(wait)
            val found = runCatching { callCandidates(Library.callRows(this, start), kind, start) }.getOrDefault(emptyList())
            if (found.size == 1) return cleanNumber(found[0].number)
            if (found.size > 1) return null // two calls fit: no guessing
        }
        return null
    }

    /** [graceEnd] (elapsedRealtime) set = the VoIP call ended and the recording stops by itself then: the title says so and a countdown chronometer runs to it. */
    private fun notification(id: String, graceEnd: Long? = null): Notification {
        val stop = stopAction(this, id)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_rec).setContentTitle(getString(if (graceEnd != null) R.string.ending else if (interrupted) R.string.rec_interrupted else R.string.recording)).setOngoing(true)
            .apply { if (graceEnd != null) setWhen(System.currentTimeMillis() + graceEnd - SystemClock.elapsedRealtime()).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true) }
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this@GrabadorService, R.drawable.ic_rec), getString(R.string.stop), stop).build())
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private var shownGrace: Long? = null // the grace the posted notification shows
    private var shownInterrupted = false // and whether it says the microphone is gone

    /** Re-posts the recording notification only when the grace started or ended, or the microphone went or came back, since it was posted. */
    private fun syncNotification() {
        val l = live?.takeIf { !it.stopping } ?: return
        val g = brain.graceEnd
        if (g == shownGrace && interrupted == shownInterrupted) return
        shownGrace = g; shownInterrupted = interrupted
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(l.id, g)) }
    }

    // --- bubble ---

    private fun syncBubble() {
        val want = forceBubble || when (prefs.bubble) {
            "always" -> true
            "calls" -> callState != TelephonyManager.CALL_STATE_IDLE || recorder != null
            else -> false
        }
        if (!want) return removeBubble()
        val b = bubble ?: addBubble() ?: return
        b.session = live?.takeIf { !it.stopping }
        val p = bubbleParams ?: return
        val w = ((if (b.session != null) PILL_W_DP else DISC_DP) * resources.displayMetrics.density).toInt()
        if (p.width != w) {
            val sw = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds.width()
            val right = p.x + p.width / 2 >= sw / 2
            p.width = w
            p.x = if (right) sw - w else 0 // stays docked to its edge
            runCatching { getSystemService(WindowManager::class.java).updateViewLayout(b, p) }
        }
        b.invalidate()
    }

    private fun addBubble(): Bubble? {
        val wm = getSystemService(WindowManager::class.java)
        val dp = resources.displayMetrics.density
        val size = (DISC_DP * dp).toInt()
        fun screen() = wm.currentWindowMetrics.bounds // re-read on use: rotation changes it
        val p = WindowManager.LayoutParams(
            size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = if (prefs.bubbleX >= 0) prefs.bubbleX.coerceIn(0, screen().width() - size) else screen().width() - size
            y = if (prefs.bubbleY >= 0) prefs.bubbleY.coerceIn(0, screen().height() - size) else screen().height() / 3
        }
        val b = Bubble(this) { brain.graceLeft(SystemClock.elapsedRealtime())?.let { "${getString(R.string.ending)} $it…" } ?: if (interrupted) getString(R.string.rec_interrupted) else null }
        bubbleParams = p
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f
        var moved = false; var long = false
        val longPress = Runnable { long = true; b.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); openApp(); event("bubble long press: app opened") }
        var upX = 0f
        // the bubble acts on what it shows: Grabar when idle; while recording only the ■ button stops (a pocket tap on the time does nothing)
        b.setOnClickListener {
            val s = b.session ?: return@setOnClickListener run { event("bubble pressed: record"); userStart() }
            val stops = upX > b.width - b.height
            event("bubble pressed: ${if (stops) "stop" else "nothing there"}")
            if (stops) userStop(s.id, "bubble")
        }
        b.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = p.x; sy = p.y; tx = e.rawX; ty = e.rawY; moved = false; long = false
                    handler.postDelayed(longPress, LONG_PRESS_MS)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && hypot(e.rawX - tx, e.rawY - ty) > slop) { moved = true; handler.removeCallbacks(longPress) }
                    if (moved) {
                        p.x = (sx + (e.rawX - tx)).toInt().coerceIn(0, screen().width() - p.width)
                        p.y = (sy + (e.rawY - ty)).toInt().coerceIn(0, screen().height() - p.height)
                        runCatching { wm.updateViewLayout(v, p) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    if (moved) {
                        p.x = if (p.x + p.width / 2 < screen().width() / 2) 0 else screen().width() - p.width
                        runCatching { wm.updateViewLayout(v, p) }
                        prefs.bubbleX = if (p.x == 0) 0 else screen().width() - size; prefs.bubbleY = p.y
                        diag("bubble moved") { mapOf("x" to prefs.bubbleX, "y" to prefs.bubbleY) }
                    } else if (!long) { upX = e.x; v.performClick() }
                }
                MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longPress)
            }
            true
        }
        // a window token HyperOS withdrew must never take the recording down with it
        if (runCatching { wm.addView(b, p) }.onFailure { diag("bubble not shown", it) }.isFailure) return null
        bubble = b
        diag("bubble shown")
        return b
    }

    private fun removeBubble() {
        bubble?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        bubble = null
        bubbleParams = null
    }

    private fun openApp() = startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    /** Idle: small dark dot with the red record mark. Recording: dark pill with pulsing dot + mm:ss and a ■ stop button. */
    private class Bubble(c: Context, private val notice: () -> String?) : View(c) {
        var session: Live? = null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        init { contentDescription = c.getString(R.string.app_name) }

        override fun onDraw(canvas: Canvas) {
            val h = height.toFloat(); val r = h / 2f
            val dp = resources.displayMetrics.density
            paint.style = Paint.Style.FILL
            paint.color = 0xE62B2A2E.toInt(); canvas.drawRoundRect(0f, 0f, width.toFloat(), h, r, r, paint)
            val s0 = session
            if (s0 == null) {
                paint.color = RED; canvas.drawCircle(r, r, r * 0.38f, paint)
                return
            }
            val t = SystemClock.elapsedRealtime()
            // ■ stop on the right, on the app's accent; recordings are always kept, so there is no cancel
            val cx = width - r; val g = r * 0.26f
            paint.color = 0xFFE07A5F.toInt(); canvas.drawCircle(cx, r, r - 3 * dp, paint)
            paint.color = 0xFFFFFFFF.toInt(); canvas.drawRoundRect(cx - g, r - g, cx + g, r + g, 2 * dp, 2 * dp, paint)
            // the VoIP call ended and the recording stops by itself, or the microphone is gone: say so instead of the time
            notice()?.let { text ->
                paint.color = 0xFFFFFFFF.toInt(); paint.textAlign = Paint.Align.CENTER; paint.textSize = 14 * dp
                paint.textSize *= minOf(1f, (width - h - 8 * dp) / paint.measureText(text)) // the pill is only 120 dp wide
                canvas.drawText(text, (width - h) / 2f, r + paint.textSize * 0.35f, paint)
                postInvalidateDelayed(500)
                return
            }
            // middle: pulsing red dot + elapsed time
            val mid = (width - h) / 2f + 4 * dp // centre of the part left of ■
            paint.color = if (t / 500 % 2 == 0L) RED else 0x66E5484D
            canvas.drawCircle(mid - 18 * dp, r, 4 * dp, paint)
            val s = (t - s0.startedAt) / 1000
            paint.color = 0xFFFFFFFF.toInt(); paint.textSize = 14 * dp; paint.textAlign = Paint.Align.LEFT
            canvas.drawText("%d:%02d".format(s / 60, s % 60), mid - 9 * dp, r + 5 * dp, paint)
            postInvalidateDelayed(500)
        }

        private companion object { const val RED = 0xFFE5484D.toInt() }
    }
}

/** The audio mode as the log names it. */
internal fun modeName(mode: Int) = when (mode) { AudioManager.MODE_NORMAL -> "normal"; AudioManager.MODE_RINGTONE -> "ringtone"; AudioManager.MODE_IN_CALL -> "in_call"; AudioManager.MODE_IN_COMMUNICATION -> "in_communication"; AudioManager.MODE_CALL_SCREENING -> "call_screening"; else -> "unknown($mode)" }

/** The call state as the log names it. */
private fun callName(state: Int) = when (state) { TelephonyManager.CALL_STATE_IDLE -> "idle"; TelephonyManager.CALL_STATE_RINGING -> "ringing"; TelephonyManager.CALL_STATE_OFFHOOK -> "offhook"; else -> "unknown($state)" }

/** The Parar action of recording [id]'s notification. The id is in the intent's data, which is what tells PendingIntents apart: with one intent for every recording FLAG_UPDATE_CURRENT would rewrite an older action's id to the newest. */
internal fun stopAction(c: Context, id: String): PendingIntent = PendingIntent.getBroadcast(
    c, 0, Intent(c, StopReceiver::class.java).setData(android.net.Uri.parse("grabador://stop/$id")).putExtra(GrabadorService.EXTRA_ID, id),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
)

/** Parar in the notification: carries the id of the recording it was shown for. */
class StopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        intent.getStringExtra(GrabadorService.EXTRA_ID)?.let { diag("notification pressed: stop $it"); GrabadorService.instance?.userStop(it, "notification") }
    }
}
