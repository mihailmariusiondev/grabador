package app.grabador

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.widget.Toast
import java.io.File
import kotlin.math.hypot

/**
 * What the app is recording right now: one recording at a time, the screen reads this and nothing else. [startedAt] is
 * SystemClock.elapsedRealtime. [stopping]: Parar was accepted, the file is being closed; nothing new starts until it is.
 */
data class Live(val id: String, val kind: String, val startedAt: Long, val number: String?, val stopping: Boolean = false)

/** Hosts everything: call-state listener, floating bubble, recorder, notification. Decisions live in [Brain]. */
class GrabadorService : AccessibilityService() {
    companion object {
        @Volatile var instance: GrabadorService? = null
        /** Observed by the main screen: null = idle. Written on the main thread only. */
        var live by mutableStateOf<Live?>(null)
            private set
        /** String resource of the last failure (could not record, could not save), shown on the main screen until the next start works. */
        var error by mutableStateOf<Int?>(null)
        /** Bumped when a finished recording lands in the library or an attempt failed, so the list redraws. */
        var saved by mutableIntStateOf(0)
            private set
        /** The accessibility service is really running (enabled in Settings is not enough: Android may not have started it). */
        var connected by mutableStateOf(false)
            private set
        private const val TAG = "Grabador"
        private const val CHANNEL = "rec_quiet" // "rec" was IMPORTANCE_LOW and a channel cannot be lowered after creation
        private const val NOTIF_ID = 1
        private const val DISC_DP = 40 // idle dot, Wispr-Flow small; recording widens into the time · ■ pill
        private const val PILL_W_DP = 120
        private const val LONG_PRESS_MS = 600L
        private const val QUIET_FALLBACK_MS = 8_000L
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
    private var callState = TelephonyManager.CALL_STATE_IDLE // for the bubble only
    private var numberListening = false
    private var listening = false
    private var bubble: Bubble? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var forceBubble = false // set when Android refused the mic foreground start: a visible window may allow it
    private var fellBack = false // the headset microphone gave only silence: this recording stays on the phone's own
    private var earpieceMs = 0L // time the current call recording spent with the call on the earpiece

    private val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
        override fun onCallStateChanged(state: Int) { callState = state; act(brain.onCall(state, prefs.auto)) }
    }

    @Suppress("DEPRECATION") // the only call-state callback that carries the caller's number (needs READ_CALL_LOG)
    private val numberListener = object : PhoneStateListener() {
        override fun onCallStateChanged(state: Int, number: String?) = brain.onNumber(state, cleanNumber(number))
    }

    /** Level of the microphone, 0..1, for the main screen. */
    val level get() = recorder?.level ?: 0f

    override fun onServiceConnected() {
        instance = this
        connected = true
        prefs.everConnected = true
        Alert.clear(this)
        getSystemService(NotificationManager::class.java).apply {
            deleteNotificationChannel("rec")
            // MIN: no sound, no heads-up, no status-bar icon; Android still requires the notification for a mic foreground service.
            createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.app_name), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
        }
        recover()
        handler.postDelayed(::recover, 60_000) // a raw file a dying process left a moment ago, or one a full disk could not save
        refresh()
    }

    private fun recover() = Thread {
        runCatching { Library.recoverOrphans(this) }.onFailure { Log.e(TAG, "recovery failed", it) }
        handler.post { saved++ }
        Sync.kick(this)
        Tx.now(this)
    }.start()

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        connected = false
        handler.removeCallbacksAndMessages(null)
        brain.id?.let { act(brain.userStop(it)) } // the file is closed and saved by its own thread
        if (listening) getSystemService(TelephonyManager::class.java).unregisterTelephonyCallback(callback)
        listening = false
        @Suppress("DEPRECATION")
        if (numberListening) getSystemService(TelephonyManager::class.java).listen(numberListener, PhoneStateListener.LISTEN_NONE)
        numberListening = false
        removeBubble()
        super.onDestroy()
    }

    /** Called when the app changes a permission or setting. */
    fun refresh() {
        if (!listening && checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
            getSystemService(TelephonyManager::class.java).registerTelephonyCallback(mainExecutor, callback)
            listening = true
        }
        if (!numberListening && checkSelfPermission(android.Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
            && checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
            @Suppress("DEPRECATION") getSystemService(TelephonyManager::class.java).listen(numberListener, PhoneStateListener.LISTEN_CALL_STATE)
            numberListening = true
        }
        syncBubble()
    }

    /** The big Grabar button: always a manual recording, never a toggle. */
    fun userStart() = act(brain.userStart())

    /**
     * Settings, Probar fuentes de audio: diagnostics on a worker thread, from this service's context (that is what lets it capture in the background).
     * Returns the string resource of why it did not start, null when it did. One mic user at a time: refused while a recording runs.
     */
    fun startProbe(): Int? {
        if (Probe.running) return null
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return R.string.need_mic
        if (live != null || recorder != null || brain.id != null) return R.string.probe_stop_first // brain.id covers a recording still waiting for its foreground answer
        Probe.running = true
        // best effort: the app is on screen while it runs, so a refusal still lets the capture work
        runCatching { startForeground(NOTIF_ID, notification(null, R.string.probing), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }.onFailure { Log.w(TAG, "probe foreground refused", it) }
        val call = callState
        Thread {
            runCatching { Probe.run(this, call) }.onFailure { Log.e(TAG, "probe failed", it) }
            mainHandler.post { // not `handler`: onDestroy clears it, which would leave Probar disabled for good
                Probe.running = false
                if (live == null) runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            }
        }.start()
        return null
    }

    /** Parar for recording [id] only: a tap or notification action meant for an earlier recording does nothing. */
    fun userStop(id: String) = act(brain.userStop(id))

    private fun act(a: Act) {
        when (a) {
            is Act.Start -> begin(a)
            is Act.Stop -> end(a.id)
            Act.None -> {}
        }
        syncBubble()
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
        if (cancelled == a.id) return abandon(a.id)
        val ok = try {
            startForeground(NOTIF_ID, notification(a.id), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE); true
        } catch (t: Throwable) {
            Log.w(TAG, "foreground promotion refused (retried=$retried)", t); false
        }
        when {
            ok -> open(a, if (retried) "bubble" else "direct")
            !retried -> { forceBubble = true; syncBubble(); handler.postDelayed({ promote(a, retried = true) }, 500) } // the window needs a moment to count as visible
            else -> fail(a, R.string.fgs_refused, "fgs")
        }
    }

    private fun open(a: Act.Start, fgs: String) {
        if (cancelled == a.id) return abandon(a.id)
        val r = try {
            getSystemService(AudioManager::class.java).let { am -> Recorder(this, File(Library.pendingDir(this), "${a.id}.aac"), am, wantedInput(am)) }
        } catch (t: Throwable) {
            Log.e(TAG, "recorder start failed", t)
            return fail(a, R.string.rec_failed, "rec")
        }
        facts.put(a.id, Fact(SOURCE_NAME, fgs))
        recorder = r
        fellBack = false
        error = null
        earpieceMs = 0
        live = Live(a.id, a.kind, r.startedAt, if (a.kind == "entrante") a.number else null)
        noteRoute(a.id)
        watchdog(a.id)
    }

    /** Nothing was recorded: say so on screen and in the list, free everything. */
    private fun fail(a: Act.Start, msg: Int, why: String) {
        error = msg
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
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
     * Remembers a Bluetooth route and counts the time a call spends on the earpiece: in both the far end cannot be heard.
     * AudioManager.getCommunicationDevice: https://developer.android.com/reference/android/media/AudioManager#getCommunicationDevice()
     */
    private fun noteRoute(id: String) {
        runCatching { // a failed route read must never cost the recording
            val am = getSystemService(AudioManager::class.java)
            val comm = am.communicationDevice?.type
            if (recorder?.routedType in BLUETOOTH || comm in BLUETOOTH) marks.add(Marks.BT, id)
            val label = if (recorder?.routedType in BLUETOOTH || comm in BLUETOOTH) "bt" else routeLabel(comm)
            val r = recorder
            if (r != null) {
                if (!fellBack && r.preferred != null && SystemClock.elapsedRealtime() - r.startedAt > QUIET_FALLBACK_MS && r.peakMax <= QUIET_PEAK) { fellBack = true; r.prefer(null) }
                wantedInput(am).let { if (it?.id != r.preferred?.id) r.prefer(it) } // a headset connected or removed mid-call
                routeLabel(r.routedType)?.let { got -> facts.update(id) { f -> if (f.input.substringAfterLast(',') == got) f else f.copy(input = if (f.input.isEmpty()) got else "${f.input},$got") } }
            }
            if (label != null) facts.update(id) { f -> if (f.route.substringAfterLast(',') == label) f else f.copy(route = if (f.route.isEmpty()) label else "${f.route},$label") }
            if (earpieceSample(live?.kind, comm)) earpieceMs += 2000
        }
    }

    /** Ends the session if the recorder thread died on its own (mic lost, codec or disk error); only for the recording it was set for. */
    private fun watchdog(id: String) {
        handler.postDelayed({
            val r = recorder
            if (brain.id != id || r == null) return@postDelayed
            if (!r.alive) act(brain.died(id)) else { noteRoute(id); watchdog(id) }
        }, 2000)
    }

    /**
     * Stop path: the writer is told to finish (never blocking the main thread); the microphone counts as busy until its thread
     * has closed the file and released mic and codec; only then is the file exported, named with the call log.
     */
    private fun end(id: String) {
        val r = recorder
        if (r == null) { cancelled = id; return } // still waiting for the foreground answer: promote() abandons it
        val ambiguous = brain.ambiguous
        if (earpieceMs >= EARPIECE_MARK_MS) marks.add(Marks.EARPIECE, id)
        live = live?.copy(stopping = true)
        r.stop()
        Thread {
            r.join()
            handler.post {
                recorder = null
                live = null
                forceBubble = false
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                act(brain.closed(id))
            }
            finish(id, r, ambiguous)
        }.start()
    }

    /** Off the main thread: final metadata first (call log), then the .m4a under its final name; uploads only see published rows. */
    private fun finish(id: String, r: Recorder, ambiguous: Boolean) {
        try {
            val m = recs[id] ?: return
            if (r.broken) marks.add(Marks.INTERRUPTED, id)
            facts.update(id) { it.copy(peak = r.peakMax) }
            r.silenceMark()?.let { marks.add(it, id) }
            val final = when {
                m.kind == "manual" -> m
                ambiguous -> m.with(kind = "llamada", number = null)
                else -> m.with(number = callLogNumber(m.kind, m.start) ?: m.number)
            }
            recs[id] = final
            if (Library.save(this, r.file, fileName(final.start, final.kind, final.number, id), id) == Library.Saved.Failed) {
                handler.post { error = R.string.save_failed }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "finishing $id failed, the raw file stays for recovery", t)
            handler.post { error = R.string.save_failed }
        } finally {
            Library.busy -= id
            handler.post { saved++ }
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

    /** [id] null = no Parar action (the probe). */
    private fun notification(id: String?, title: Int = R.string.recording): Notification {
        val stop = id?.let { stopAction(this, it) }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_rec).setContentTitle(getString(title)).setOngoing(true)
            .setContentIntent(open)
            .apply { if (stop != null) addAction(Notification.Action.Builder(Icon.createWithResource(this@GrabadorService, R.drawable.ic_rec), getString(R.string.stop), stop).build()) }
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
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
        val b = Bubble(this)
        bubbleParams = p
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f
        var moved = false; var long = false
        val longPress = Runnable { long = true; b.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); openApp() }
        var upX = 0f
        // the bubble acts on what it shows: Grabar when idle; while recording only the ■ button stops (a pocket tap on the time does nothing)
        b.setOnClickListener {
            val s = b.session ?: return@setOnClickListener userStart()
            if (upX > b.width - b.height) userStop(s.id)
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
                    } else if (!long) { upX = e.x; v.performClick() }
                }
                MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longPress)
            }
            true
        }
        // a window token HyperOS withdrew must never take the recording down with it
        if (runCatching { wm.addView(b, p) }.onFailure { Log.w(TAG, "bubble not shown", it) }.isFailure) return null
        bubble = b
        return b
    }

    private fun removeBubble() {
        bubble?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        bubble = null
        bubbleParams = null
    }

    private fun openApp() = startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    /** Idle: small dark dot with the red record mark. Recording: dark pill with pulsing dot + mm:ss and a ■ stop button. */
    private class Bubble(c: Context) : View(c) {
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
            // middle: pulsing red dot + elapsed time
            paint.style = Paint.Style.FILL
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

/** The Parar action of recording [id]'s notification. The id is in the intent's data, which is what tells PendingIntents apart: with one intent for every recording FLAG_UPDATE_CURRENT would rewrite an older action's id to the newest. */
internal fun stopAction(c: Context, id: String): PendingIntent = PendingIntent.getBroadcast(
    c, 0, Intent(c, StopReceiver::class.java).setData(android.net.Uri.parse("grabador://stop/$id")).putExtra(GrabadorService.EXTRA_ID, id),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
)

/** Parar in the notification: carries the id of the recording it was shown for. */
class StopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        intent.getStringExtra(GrabadorService.EXTRA_ID)?.let { GrabadorService.instance?.userStop(it) }
    }
}
