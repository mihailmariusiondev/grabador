package app.grabador

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The audio-source probe's pure parts: levels, WAV bytes and the results JSON (org.json is real under Robolectric). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProbeTest {
    @Test fun levelsInDbfs() {
        assertNull(Probe.rmsDb(ShortArray(0), 0))
        assertEquals(-120.0, Probe.rmsDb(ShortArray(100), 100)!!, 0.0) // digital silence has a floor, not -Infinity
        assertEquals(0.0, Probe.rmsDb(ShortArray(100) { if (it % 2 == 0) 32767 else -32768 }, 100)!!, 0.01) // full-scale square
        assertEquals(-6.02, Probe.rmsDb(ShortArray(100) { 16384 }, 100)!!, 0.01) // half scale
        assertEquals(-6.02, Probe.rmsDb(ShortArray(100) { 16384 }.also { it[99] = 32767 }, 99)!!, 0.01) // only the first n samples count
        assertEquals(32768, Probe.peakOf(shortArrayOf(5, -32768, 7), 3)) // abs of the most negative value must not overflow
        assertEquals(5, Probe.peakOf(shortArrayOf(5, -32768, 7), 1))
    }

    @Test fun wavIsCanonical() {
        val b = Probe.wav(shortArrayOf(1, -2, 3, 99), 3, 16000)
        assertEquals(44 + 6, b.size)
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(b, 0, 4)); assertEquals(36 + 6, bb.getInt(4)); assertEquals("WAVEfmt ", String(b, 8, 8))
        assertEquals(1, bb.getShort(20).toInt()); assertEquals(1, bb.getShort(22).toInt()); assertEquals(16000, bb.getInt(24)); assertEquals(32000, bb.getInt(28))
        assertEquals(16, bb.getShort(34).toInt()); assertEquals("data", String(b, 36, 4)); assertEquals(6, bb.getInt(40))
        assertEquals(listOf<Short>(1, -2, 3), List(3) { bb.getShort(44 + it * 2) })
    }

    @Test fun resultsJsonKeepsEverySourceAndNoNonFiniteNumber() {
        val ok = Probe.Result("MIC", 1, null, 64000, -31.456, 1200, silenced = false, wav = "MIC.wav")
        val refused = Probe.Result("VOICE_CALL", 4, "IllegalArgumentException: Error code -2", 0, null, 0, silenced = false, wav = null)
        val cut = Probe.Result("CAMCORDER", 5, "read devolvió -6", 800, -120.0, 0, silenced = true, wav = "CAMCORDER.wav")
        val j = Probe.json(JSONObject().put("summary", "Estado de llamada activa, altavoz sí"), listOf(ok, refused, cut))
        val r = j.getJSONArray("results")
        assertEquals(3, r.length())
        assertEquals(-31.456, r.getJSONObject(0).getDouble("rmsDbfs"), 0.0)
        assertTrue(r.getJSONObject(1).isNull("rmsDbfs")); assertTrue(r.getJSONObject(1).isNull("wav"))
        assertEquals("IllegalArgumentException: Error code -2", r.getJSONObject(1).getString("error"))
        assertTrue(r.getJSONObject(2).getBoolean("silenced"))
        assertFalse(j.toString().contains("Infinity") || j.toString().contains("NaN"))
        // the screen shows summary + one line per source + the playback-capture note
        val lines = j.getJSONArray("lines")
        assertEquals(5, lines.length())
        assertEquals("MIC: -31.5 dBFS, pico 1200, 64000 muestras", lines.getString(1))
        assertEquals("VOICE_CALL: IllegalArgumentException: Error code -2", lines.getString(2))
        assertEquals("CAMCORDER: -120.0 dBFS, pico 0, 800 muestras, silenciada por Android, cortada: read devolvió -6", lines.getString(3))
        assertTrue(lines.getString(4).contains("MediaProjection") && lines.getString(4).contains("capture_policy"))
    }

    @Test fun zipIsShareableThroughTheFileProvider() {
        val c = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        Probe.dir(c).mkdirs(); Probe.zip(c).writeText("x")
        val uri = androidx.core.content.FileProvider.getUriForFile(c, "${c.packageName}.files", Probe.zip(c)) // throws if file_paths.xml misses files/probe
        assertEquals("content://app.grabador.files/probe/probe.zip", uri.toString())
    }

    @Test fun probesAllNineSourcesOnceEach() {
        assertEquals(
            listOf("VOICE_CALL", "VOICE_DOWNLINK", "VOICE_UPLINK", "VOICE_COMMUNICATION", "VOICE_RECOGNITION", "MIC", "UNPROCESSED", "CAMCORDER", "VOICE_PERFORMANCE"),
            Probe.SOURCES.map { it.first },
        )
        assertEquals(9, Probe.SOURCES.map { it.second }.toSet().size)
    }
}
