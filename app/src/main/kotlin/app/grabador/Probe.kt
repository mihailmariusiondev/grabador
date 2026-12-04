package app.grabador

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder.AudioSource
import android.os.Build
import android.os.SystemClock
import android.telephony.TelephonyManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

/**
 * Diagnostics only (nothing here changes how recordings pick their source): records a few seconds from every MediaRecorder.AudioSource
 * with AudioRecord, from the accessibility service, so a real call shows which routes carry the far end.
 */
object Probe {
    const val RATE = 16000
    private const val SECONDS = 4
    private const val FLOOR_DB = -120.0 // digital silence; JSON cannot hold -Infinity
    /** AudioPlaybackCaptureConfiguration is not tried: it needs a MediaProjection consent dialog. */
    const val PLAYBACK_NOTE = "Captura de reproducción no probada: pide el permiso de MediaProjection y Android excluye USAGE_VOICE_COMMUNICATION " +
        "(https://developer.android.com/media/platform/av-capture#capture_policy)"

    val SOURCES = listOf(
        "VOICE_CALL" to AudioSource.VOICE_CALL, "VOICE_DOWNLINK" to AudioSource.VOICE_DOWNLINK, "VOICE_UPLINK" to AudioSource.VOICE_UPLINK,
        "VOICE_COMMUNICATION" to AudioSource.VOICE_COMMUNICATION, "VOICE_RECOGNITION" to AudioSource.VOICE_RECOGNITION, "MIC" to AudioSource.MIC,
        "UNPROCESSED" to AudioSource.UNPROCESSED, "CAMCORDER" to AudioSource.CAMCORDER, "VOICE_PERFORMANCE" to AudioSource.VOICE_PERFORMANCE,
    )

    /** A probe is running: the screen disables Probar and the service ignores a second start. Written on the main thread only. */
    var running by mutableStateOf(false)

    fun dir(c: Context) = File(c.filesDir, "probe")
    fun zip(c: Context) = File(dir(c), "probe.zip")

    /** Lines of the last run, as written by [run]; empty before the first one. */
    fun lines(c: Context): List<String> = runCatching {
        val a = JSONObject(File(dir(c), "results.json").readText()).getJSONArray("lines")
        List(a.length()) { a.getString(it) }
    }.getOrDefault(emptyList())

    /** dBFS of the RMS over the first [n] samples; [FLOOR_DB] for silence, null for no samples. */
    fun rmsDb(pcm: ShortArray, n: Int): Double? {
        if (n == 0) return null
        var sum = 0.0
        for (i in 0 until n) sum += pcm[i].toDouble() * pcm[i]
        val rms = sqrt(sum / n) / 32768.0
        return if (rms == 0.0) FLOOR_DB else maxOf(FLOOR_DB, 20 * log10(rms))
    }

    fun peakOf(pcm: ShortArray, n: Int): Int {
        var p = 0
        for (i in 0 until n) p = maxOf(p, abs(pcm[i].toInt()))
        return p
    }

    /** 16-bit mono PCM in a canonical 44-byte-header WAV. */
    fun wav(pcm: ShortArray, n: Int, rate: Int): ByteArray {
        val b = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(n * 2)
        for (i in 0 until n) b.putShort(pcm[i])
        return b.array()
    }

    /** [error] null = the source opened and delivered [samples]; [silenced] = Android reported the client as silenced at the end. */
    class Result(val source: String, val id: Int, val error: String?, val samples: Int, val rmsDb: Double?, val peak: Int, val silenced: Boolean, val wav: String?) {
        fun line() = when {
            error != null && samples == 0 -> "$source: $error"
            else -> "$source: %.1f dBFS, pico %d, %d muestras".format(java.util.Locale.ROOT, rmsDb, peak, samples) +
                (if (silenced) ", silenciada por Android" else "") + (if (error != null) ", cortada: $error" else "")
        }

        fun json() = JSONObject().put("source", source).put("id", id).put("error", error ?: JSONObject.NULL).put("samples", samples)
            .put("rmsDbfs", rmsDb ?: JSONObject.NULL).put("peak", peak).put("silenced", silenced).put("wav", wav ?: JSONObject.NULL)
            .put("line", line())
    }

    /** The JSON file: [header] (device, call and audio state) + every result + the lines the screen shows. */
    fun json(header: JSONObject, results: List<Result>): JSONObject {
        val lines = listOf(header.optString("summary")) + results.map { it.line() } + PLAYBACK_NOTE
        return header.put("results", JSONArray(results.map { it.json() })).put("playbackCapture", PLAYBACK_NOTE).put("lines", JSONArray(lines))
    }

    private fun capture(am: AudioManager, name: String, source: Int, dir: File): Result {
        val pcm = ShortArray(RATE * SECONDS)
        var n = 0
        var error: String? = null
        var silenced = false
        var r: AudioRecord? = null
        try {
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            @Suppress("MissingPermission") // checked by GrabadorService.startProbe
            r = AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 16384))
            check(r.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord no inicializado" }
            r.startRecording()
            check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "AudioRecord no graba" }
            // non-blocking reads against a wall-clock deadline: a driver that stalls ends the source instead of the whole probe
            val end = SystemClock.elapsedRealtime() + SECONDS * 1000L
            while (n < pcm.size && SystemClock.elapsedRealtime() < end) {
                val got = r.read(pcm, n, minOf(2048, pcm.size - n), AudioRecord.READ_NON_BLOCKING)
                if (got < 0) { error = "read devolvió $got"; break }
                if (got == 0) Thread.sleep(20) else n += got
            }
            if (n == 0 && error == null) error = "sin muestras en $SECONDS s" // opened but silent-by-absence: say so, not "null dBFS"
            silenced = am.activeRecordingConfigurations.any { it.clientAudioSessionId == r.audioSessionId && it.isClientSilenced }
        } catch (t: Throwable) {
            error = "${t.javaClass.simpleName}: ${t.message}"
        } finally {
            runCatching { r?.stop() }; runCatching { r?.release() }
        }
        val file = if (n > 0) "$name.wav" else null
        if (file != null) File(dir, file).writeBytes(wav(pcm, n, RATE))
        return Result(name, source, error, n, rmsDb(pcm, n), peakOf(pcm, n), silenced, file)
    }

    /** Blocking, ~40 s: call from a worker thread; [call] is the TelephonyManager call state the service tracks. Replaces the previous run's files and returns the written JSON. */
    fun run(c: Context, call: Int): JSONObject {
        val dir = dir(c).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val am = c.getSystemService(AudioManager::class.java)
        val header = JSONObject().put("app", c.packageManager.getPackageInfo(c.packageName, 0).versionName)
            .put("device", "${Build.MANUFACTURER} ${Build.MODEL}").put("sdk", Build.VERSION.SDK_INT).put("build", Build.DISPLAY)
            .put("at", java.time.Instant.now().toString()).put("callState", call).put("audioMode", am.mode)
            .put("speakerphone", am.isSpeakerphoneOn).put("communicationDevice", am.communicationDevice?.type ?: JSONObject.NULL)
        header.put("summary", "Estado de llamada ${if (call == TelephonyManager.CALL_STATE_OFFHOOK) "activa" else "NO activa ($call)"}, altavoz ${if (am.isSpeakerphoneOn) "sí" else "no"}")
        val out = json(header, SOURCES.map { (name, id) -> capture(am, name, id, dir) })
        File(dir, "results.json").writeText(out.toString(2))
        ZipOutputStream(zip(c).outputStream()).use { z ->
            for (f in dir.listFiles()!!.sorted()) if (f.name != "probe.zip") { z.putNextEntry(ZipEntry(f.name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
        }
        return out
    }
}
