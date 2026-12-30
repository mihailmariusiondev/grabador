package app.grabador

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.*
import android.os.*
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.sqrt

/** The call audio process as the recorder needs it: is it there, and its sound (null = not there, or it refused). Not for the main thread. */
internal interface CallAudio {
    fun alive(): Boolean
    fun open(): CallLink?
    /** The other side of an internet call, to be mixed into the microphone. */
    fun far(): CallLink?
}

/**
 * Mic, or the call itself ([both], see [Route]) -> AAC-LC -> raw ADTS file, written frame by frame. ADTS survives a crash or a process kill
 * (an MP4 would lose its index); [Library.save] remuxes it into .m4a afterwards.
 * The microphone is opened as VOICE_RECOGNITION on purpose: VOICE_COMMUNICATION applies echo cancellation, which
 * would erase the far end coming out of the speaker. No length cap.
 * AudioRecord rather than MediaRecorder: it is the path proven to capture during calls on this phone.
 * [both] finds the call audio process (null = not there), asked only during a phone call ([inCall]): with it the file holds both sides, without it, or when it fails or goes
 * silent, the microphone goes on in the same file. The gap at a change is the time the other source takes to open.
 * Every failure is caught on its own thread ([broken]); [join] returns once the file is closed and the mic and codec released.
 */
@android.annotation.SuppressLint("MissingPermission") // checked before the first microphone is opened
class Recorder internal constructor(
    private val context: Context, val file: File, private val am: AudioManager, input: AudioDeviceInfo? = null, @Volatile var inCall: Boolean = false, private val both: CallAudio? = null,
    /** The call is being dialled: silence can mean that nobody has answered yet ([Route]). */
    dialling: Boolean = false,
    /** Gets a copy of what is recorded, to write it while it is said. */
    private val live: LiveText? = null,
) {
    internal companion object {
        /** The microphone as Android makes it; the tests put one here that refuses. */
        var newMic: (hz: Int, bytes: Int) -> AudioRecord = { hz, bytes -> AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, hz, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bytes) }

        // A call carries at most 16 kHz audio and Gemini hears 16 kbps (https://ai.google.dev/gemini-api/docs/audio.md.txt): measured 07/12/2026 on a 32-min call,
        // 16 kHz at 24 kbps changed the transcript less than two models do on the same audio and uploads 3.5x less than 44.1 kHz at 64 kbps.
        const val RATE = CallWire.RATE
        const val BIT_RATE = 24000
        const val MIME = MediaFormat.MIMETYPE_AUDIO_AAC
    }

    val startedAt = SystemClock.elapsedRealtime()
    @Volatile private var running = true
    /** Capture ended on its own (read error such as ERROR_DEAD_OBJECT, codec or disk failure) instead of by [stop]. */
    @Volatile var broken = false
        private set
    private val out: FileOutputStream
    // exactly one of the two is open while recording; only the constructor and then the recording thread change them
    @Volatile private var mic: AudioRecord? = null
    @Volatile private var call: CallLink? = null
    val route = Route(dialling)
    private val far = both?.let { b -> FarSide { b.far() } }
    /** An internet call is on (Android's audio mode says so). */
    @Volatile var netCall = false
        set(v) { field = v; far?.want(v) }
    /** The call is on the loudspeaker. */
    @Volatile var speaker = false
    /** Both sides are being recorded right now: only once the other side was heard, a phone or an app may give silence. */
    val twoSided get() = (call != null && route.heard) || far?.run { linked && heard } == true
    /** The call's own audio is open instead of the microphone, heard or not. */
    val onCall get() = call != null
    val usesProcess get() = call != null || far?.linked == true
    /** The call's own sound, or the other side of an internet call, was heard at least once. */
    val otherHeard get() = route.heard || far?.heard == true
    val source get() = sourceOf(route, far?.heard == true, far?.ms ?: 0)
    /** The phone has refused the microphone for over three seconds: nothing is being recorded, and it is still being tried. */
    @Volatile var interrupted = false
        private set
    /** It happened at some point: a piece is missing. */
    @Volatile var cut = false
        private set
    private val codec: MediaCodec
    private val thread = Thread(::loop, "grabador-rec")
    val alive get() = thread.isAlive
    /** 0..1, loudness of the last block read (square root, so quiet speech still moves the bar). */
    @Volatile var level = 0f
        private set
    /** Loudest 16-bit sample of the whole recording: a capture that stayed at digital zero is marked silent ([silence]). */
    @Volatile var peakMax = 0
        private set
    /** The input the capture is asked to use, null = the system's default (the phone's microphone). */
    @Volatile var preferred: AudioDeviceInfo? = input
        private set
    /** AudioDeviceInfo type the microphone is routed through right now, null while unknown. */
    val routedType get() = runCatching { mic?.routedDevice?.type }.getOrNull()

    // Android may hand a running AudioRecord zeros (call audio policy, mic privacy toggle): those spans are counted here.
    @Volatile private var silencedSince = 0L
    private var silencedMs = 0L
    private var endedAt = 0L
    /** Android is handing this capture silence right now ([AudioRecordingConfiguration.isClientSilenced]). */
    val silenced get() = silencedSince != 0L
    private val silenceCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) = checkSilenced(configs)
    }

    init {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Microphone permission is required")
        }
        check(file.createNewFile()) { "raw file exists" } // exclusive: nothing else can be writing or truncating it
        out = FileOutputStream(file)
        var c: MediaCodec? = null
        try {
            call = if (inCall && both?.alive() == true) both.open() else null // asked first, shortly: the microphone waits for this
            if (call == null) {
                mic = openMic(RATE)
                if (mic == null && inCall && both?.alive() == true) mic = patiently() // the process may be giving back a capture it was slow to open
                checkNotNull(mic) { "AudioRecord not recording" }
            }
            c = MediaCodec.createEncoderByType(MIME)
            c.configure(
                MediaFormat.createAudioFormat(MIME, RATE, 1).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
                },
                null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
            )
            c.start()
        } catch (t: Throwable) {
            runCatching { mic?.release() }; runCatching { call?.close() }; runCatching { c?.release() }; runCatching { out.close() }
            file.delete()
            throw t
        }
        codec = c
        am.registerAudioRecordingCallback(silenceCallback, Handler(Looper.getMainLooper()))
        checkSilenced(am.activeRecordingConfigurations)
        thread.start()
    }

    /** The microphone, recording, or null when this rate is refused (it may throw or stay uninitialized). */
    private fun openMic(hz: Int): AudioRecord? {
        var r: AudioRecord? = null
        return runCatching {
            r = newMic(hz, maxOf(AudioRecord.getMinBufferSize(hz, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 32768)) // a second at 16 kHz: looking for the call audio process must not lose any
            check(r!!.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord not initialized" }
            preferred?.let { r!!.setPreferredDevice(it) } // false = the system keeps its own choice; routedType says what really happened
            r!!.startRecording()
            check(r!!.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "AudioRecord not recording" }
            r
        }.onFailure { if (!interrupted) diag("microphone at $hz Hz refused: ${AppLog.why(it)}"); runCatching { r?.release() } }.getOrNull() // tried every 2 s for as long as a call lasts: once it counts as interrupted, that line says it
    }

    /** All it knows of its recording, for the log: read from the log's thread, so a number can be a block old. */
    fun all() = mapOf(
        "source" to source, "on_call" to onCall, "two_sided" to twoSided, "other_heard" to otherHeard, "uses_process" to usesProcess, "in_call" to inCall, "net_call" to netCall, "speaker" to speaker, "hz" to RATE, "peak" to peakMax, "bytes" to file.length(),
        "ms" to SystemClock.elapsedRealtime() - startedAt, "wants_input" to preferred?.let { routeLabel(it.type) }, "input" to routeLabel(routedType), "silenced" to silenced, "silenced_ms" to silencedMs, "silence" to silenceMark(),
        "interrupted" to interrupted, "cut" to cut, "broken" to broken, "alive" to alive, "route" to route.all(), "far" to far?.all(),
    )

    /** Asks the system to capture from [d] (null = back to the default); takes effect while recording. */
    fun prefer(d: AudioDeviceInfo?) { preferred = d; runCatching { mic?.setPreferredDevice(d) } }

    /** Asks the writer to finish; never blocks (stopping the AudioRecord also releases a read stuck in the driver). */
    fun stop() {
        running = false
        runCatching { mic?.stop() } // the call source is asked by the recording thread: a socket is not for the main one
    }

    /** Waits, off the main thread, until the file is closed and the microphone and codec are released. */
    fun join() = thread.join()

    /** SILENT_ALL / SILENT_PART / null, once [join] returned. */
    @Synchronized fun silenceMark(): String? {
        val until = if (endedAt != 0L) endedAt else SystemClock.elapsedRealtime()
        val open = if (silencedSince != 0L) until - silencedSince else 0
        return silence(until - startedAt, silencedMs + open, peakMax)
    }

    @Synchronized private fun checkSilenced(configs: List<AudioRecordingConfiguration>) {
        val mine = configs.firstOrNull { it.clientAudioSessionId == mic?.audioSessionId } ?: return
        val now = SystemClock.elapsedRealtime()
        if (mine.isClientSilenced == silenced) return
        if (!silenced) silencedSince = now else { silencedMs += now - silencedSince; silencedSince = 0 }
        diag("recording silenced by Android=$silenced", ::all)
    }

    /** Milliseconds in [n] bytes of sound. */
    private fun ms(n: Int) = n / 2 * 1000L / RATE

    private var stopAt = 0L
    private var callSeen = inCall
    // for [live]: the two sides of an internet call apart, and whether the last block came so
    private val own = if (live != null) ByteArray(4096) else null
    private val theirs = if (live != null) ByteArray(4096) else null
    private var split = false
    val writes get() = live != null

    /** The next block from whichever source is on, changing source when [route] or a failure says so. 0 or less = the end: a stop, or no source left. */
    private fun next(pcm: ByteArray): Int {
        while (true) {
            split = false
            val c = call
            if (c == null) {
                val m = mic
                if (!running || m == null) return 0
                val n = m.read(pcm, 0, pcm.size)
                val mine = if (n > 0) peak(pcm, n) else 0
                split = n > 0 && far?.mix(pcm, n, speaker, own, theirs) == true
                if (inCall != callSeen) { callSeen = inCall; if (callSeen) route.began() } // a call that comes during a recording by hand is tried at once
                if (n > 0 && route.mic(ms(n), mine) && callSeen && both?.alive() == true) tryCall(both, m) // asked with the microphone still open: with no process nothing changes
                return n
            }
            if (!running) { // what the process had already captured still comes, for a moment
                val now = SystemClock.elapsedRealtime()
                if (stopAt == 0L) { stopAt = now; c.stop() } else if (now - stopAt > 2_000) return 0
            }
            val over = running && !inCall // the call ended and a recording by hand goes on
            val n = if (over) 0 else c.read(pcm)
            if (n > 0 && !(running && route.call(ms(n), peak(pcm, n)))) return n
            if (!running) return 0
            toMic(c, if (over) "call over" else if (n > 0) "silence" else c.why)
            if (n > 0) return n
        }
    }

    private fun toMic(c: CallLink, why: String) {
        c.end(1_000) // the driver may serve one capture only: the microphone waits until this one is over
        call = null
        route.toMic()
        mic = patiently()
        diag("both sides off, microphone on: $why heard=${route.heard} call=${route.callMs / 1000}s mic=${route.micMs / 1000}s opened=${mic != null}", ::all)
    }

    /**
     * The microphone again after the call source: a refusal is tried again, soon and then every two seconds, because the driver may still be busy. For as long as the call lasts (a recording that
     * waits is better than one that ends), and for ten seconds outside one. Always at [RATE], which the encoder is set to; 16 kHz is one every phone with a microphone must capture (Android CDD 5.4.1).
     */
    private fun patiently(): AudioRecord? {
        val since = SystemClock.elapsedRealtime()
        var pause = 250L
        while (running) {
            openMic(RATE)?.let { interrupted = false; return it }
            if (SystemClock.elapsedRealtime() - since > 3_000 && !interrupted) { interrupted = true; cut = true; diag("microphone refused for over 3 s", ::all) }
            val most = if (!thread.isAlive) 3_000 else if (inCall) Long.MAX_VALUE else 10_000 // not alive yet: still starting, a failure has to be said soon
            if (SystemClock.elapsedRealtime() - since > most) break
            Thread.sleep(pause)
            pause = minOf(pause * 2, 2_000)
        }
        return null
    }

    /** From the microphone back to the call, one closed before the other opens. */
    private fun tryCall(both: CallAudio, m: AudioRecord) {
        route.opening()
        closeMic(m)
        call = both.open()
        if (call == null) mic = patiently()
        diag("both sides tried again: ${if (call != null) "on" else "no"}", ::all)
    }

    @Synchronized private fun closeMic(m: AudioRecord) {
        mic = null
        runCatching { m.stop() }; runCatching { m.release() }
        if (silencedSince != 0L) { silencedMs += SystemClock.elapsedRealtime() - silencedSince; silencedSince = 0 }
    }

    private fun loop() {
        val info = MediaCodec.BufferInfo()
        val pcm = ByteArray(4096)
        var samples = 0L
        var eosSent = false
        var done = false
        try {
            out.use { out ->
                while (!done) {
                    if (!eosSent) {
                        val i = codec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val n = next(pcm)
                            if (n > 0) {
                                val p = peak(pcm, n)
                                peakMax = maxOf(peakMax, p)
                                level = sqrt(p / 32768f)
                                codec.getInputBuffer(i)!!.put(pcm, 0, n)
                                codec.queueInputBuffer(i, 0, n, samples * 1_000_000 / RATE, 0)
                                live?.hear(if (split) own!! else pcm, theirs.takeIf { split }, n, samples)
                                samples += n / 2
                            } else {
                                if (running) { broken = true; diag("recorder read ended with $n", ::all) } // not a stop: mic lost
                                codec.queueInputBuffer(i, 0, 0, samples * 1_000_000 / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                eosSent = true
                            }
                        }
                    }
                    while (true) {
                        val o = codec.dequeueOutputBuffer(info, if (eosSent) 10_000 else 0)
                        if (o < 0) break
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                            val buf = codec.getOutputBuffer(o)!!.apply { position(info.offset); limit(info.offset + info.size) }
                            val frame = ByteArray(info.size).also { buf.get(it) }
                            out.write(adtsHeader(frame.size, RATE, 1) + frame) // one write per frame: a full disk leaves whole frames behind
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
                    }
                }
            }
        } catch (t: Throwable) {
            broken = true
            diag("recorder failed, keeping what was written", t)
        } finally {
            level = 0f
            live?.close()
            synchronized(this) { endedAt = SystemClock.elapsedRealtime() }
            runCatching { am.unregisterAudioRecordingCallback(silenceCallback) }
            far?.close(); interrupted = false
            runCatching { call?.close() }; runCatching { mic?.stop() }; runCatching { mic?.release() }
            runCatching { codec.stop() }; runCatching { codec.release() }
            diag("recorder closed", ::all)
        }
    }

    private fun peak(b: ByteArray, n: Int): Int {
        var p = 0
        for (i in 0 until n - 1 step 2) p = maxOf(p, abs((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xFF)))
        return p
    }
}
