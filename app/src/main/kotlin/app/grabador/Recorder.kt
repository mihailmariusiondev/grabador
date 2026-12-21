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

/** The AudioSource every recording uses (the name the detail screen shows). */
const val SOURCE_NAME = "VOICE_RECOGNITION"

/**
 * Mic -> AAC-LC -> raw ADTS file, written frame by frame. ADTS survives a crash or a process kill
 * (an MP4 would lose its index); [Library.save] remuxes it into .m4a afterwards.
 * Source is VOICE_RECOGNITION on purpose: VOICE_COMMUNICATION applies echo cancellation, which
 * would erase the far end coming out of the speaker. No length cap.
 * AudioRecord rather than MediaRecorder: it is the path proven to capture during calls on this phone.
 * Every failure is caught on its own thread ([broken]); [join] returns once the file is closed and the mic and codec released.
 */
class Recorder(context: Context, val file: File, private val am: AudioManager, input: AudioDeviceInfo? = null) {
    private companion object {
        // A call carries at most 16 kHz audio and Gemini hears 16 kbps (https://ai.google.dev/gemini-api/docs/audio.md.txt): measured 07/12/2026 on a 32-min call,
        // 16 kHz at 24 kbps changed the transcript less than two models do on the same audio and uploads 3.5x less than 44.1 kHz at 64 kbps.
        const val RATE = 16000
        /** The one rate Android guarantees on every device: used when [RATE] is refused. */
        const val SAFE_RATE = 44100
        const val BIT_RATE = 24000
        const val MIME = MediaFormat.MIMETYPE_AUDIO_AAC
    }

    val startedAt = SystemClock.elapsedRealtime()
    @Volatile private var running = true
    /** Capture ended on its own (read error such as ERROR_DEAD_OBJECT, codec or disk failure) instead of by [stop]. */
    @Volatile var broken = false
        private set
    private val out: FileOutputStream
    private val rec: AudioRecord
    private var rate = RATE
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
    val routedType get() = runCatching { rec.routedDevice?.type }.getOrNull()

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
        var r: AudioRecord? = null
        var c: MediaCodec? = null
        try {
            fun open(hz: Int) = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, hz, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(AudioRecord.getMinBufferSize(hz, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 16384))
            r = runCatching { open(rate) }.getOrNull()?.takeIf { it.state == AudioRecord.STATE_INITIALIZED || run { it.release(); false } } // a refused rate may throw or stay uninitialized
                ?: open(SAFE_RATE).also { rate = SAFE_RATE }
            check(r.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord not initialized" }
            input?.let { r.setPreferredDevice(it) } // false = the system keeps its own choice; routedType says what really happened
            c = MediaCodec.createEncoderByType(MIME)
            c.configure(
                MediaFormat.createAudioFormat(MIME, rate, 1).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
                },
                null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
            )
            c.start()
            r.startRecording()
            check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "AudioRecord not recording" }
        } catch (t: Throwable) {
            runCatching { r?.release() }; runCatching { c?.release() }; runCatching { out.close() }
            file.delete()
            throw t
        }
        rec = r
        codec = c
        am.registerAudioRecordingCallback(silenceCallback, Handler(Looper.getMainLooper()))
        checkSilenced(am.activeRecordingConfigurations)
        thread.start()
    }

    /** Asks the system to capture from [d] (null = back to the default); takes effect while recording. */
    fun prefer(d: AudioDeviceInfo?) { preferred = d; runCatching { rec.setPreferredDevice(d) } }

    /** Asks the writer to finish; never blocks (stopping the AudioRecord also releases a read stuck in the driver). */
    fun stop() {
        running = false
        runCatching { rec.stop() }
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
        val mine = configs.firstOrNull { it.clientAudioSessionId == rec.audioSessionId } ?: return
        val now = SystemClock.elapsedRealtime()
        if (mine.isClientSilenced && silencedSince == 0L) silencedSince = now
        if (!mine.isClientSilenced && silencedSince != 0L) { silencedMs += now - silencedSince; silencedSince = 0 }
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
                            val n = if (running) rec.read(pcm, 0, pcm.size) else 0
                            if (n > 0) {
                                val p = peak(pcm, n)
                                peakMax = maxOf(peakMax, p)
                                level = sqrt(p / 32768f)
                                codec.getInputBuffer(i)!!.put(pcm, 0, n)
                                codec.queueInputBuffer(i, 0, n, samples * 1_000_000 / rate, 0)
                                samples += n / 2
                            } else {
                                if (running) { broken = true; diag("recorder read ended with $n") } // not a stop: route change, mic lost
                                codec.queueInputBuffer(i, 0, 0, samples * 1_000_000 / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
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
                            out.write(adtsHeader(frame.size, rate, 1) + frame) // one write per frame: a full disk leaves whole frames behind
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
            synchronized(this) { endedAt = SystemClock.elapsedRealtime() }
            runCatching { am.unregisterAudioRecordingCallback(silenceCallback) }
            runCatching { rec.stop() }; runCatching { rec.release() }
            runCatching { codec.stop() }; runCatching { codec.release() }
        }
    }

    private fun peak(b: ByteArray, n: Int): Int {
        var p = 0
        for (i in 0 until n - 1 step 2) p = maxOf(p, abs((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xFF)))
        return p
    }
}
