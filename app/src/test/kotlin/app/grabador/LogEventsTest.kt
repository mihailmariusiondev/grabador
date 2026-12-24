package app.grabador

import android.accessibilityservice.AccessibilityService
import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.os.Looper
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowMediaCodec

/** The real call service through a call, from its start to its end: every event with everything it was decided from, and every object valid. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LogEventsTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val dir get() = File(c.filesDir, "logs")
    private fun lines() = AppLog.files(c).flatMap { it.readLines() }
    /** Each event with an object: its text and the object, whichever brace it begins at. */
    private fun events() = lines().filter { it.endsWith("}") }.map { it.drop(24) }.mapNotNull { l ->
        if (l.startsWith("txrun ")) null
        else Regex(" \\{").findAll(l).firstNotNullOfOrNull { m -> runCatching { JSONObject(l.substring(m.range.first + 1)) }.getOrNull()?.takeIf { it.length() > 0 }?.let { l.take(m.range.first) to it } } ?: throw AssertionError("not JSON: $l")
    }
    private fun List<Pair<String, JSONObject>>.of(text: String) = first { it.first.startsWith(text) }.second
    private fun until(what: () -> Boolean) { val end = System.nanoTime() + 20_000_000_000; while (!what()) { assertTrue("too slow:\n" + lines().joinToString("\n") { it.take(160) }, System.nanoTime() < end); shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) } }

    @Before fun mic() {
        AppLog.flush(60); dir.deleteRecursively(); AppLog.init(c)
        ShadowMediaCodec.addEncoder("audio/mp4a-latm", ShadowMediaCodec.CodecConfig(16384, 16384) { i, o -> o.put(i) })
        ShadowAudioRecord.setSourceProvider { object : ShadowAudioRecord.AudioRecordSource { override fun readInByteArray(b: ByteArray, off: Int, size: Int, blocking: Boolean): Int { Thread.sleep(1); b.fill(1, off, off + size); return size } } }
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.READ_PHONE_STATE, android.Manifest.permission.READ_CALL_LOG, android.Manifest.permission.POST_NOTIFICATIONS)
        noWorkManager()
        androidx.work.WorkManager.initialize(c, androidx.work.Configuration.Builder().build())
    }
    /** It is one for the whole process: each test needs its own, and the next class none. */
    private fun noWorkManager() { for (f in listOf("sDelegatedInstance", "sDefaultInstance")) org.robolectric.util.ReflectionHelpers.setStaticField(androidx.work.impl.WorkManagerImpl::class.java, f, null) }
    @After fun clear() { noWorkManager(); ShadowAudioRecord.clearSource(); ShadowMediaCodec.clearCodecs() }

    class Probe(c: Context, p: androidx.work.WorkerParameters) : androidx.work.Worker(c, p) { override fun doWork() = traced("probe") { Result.success() } }

    @Test fun aWorkerTellsHowItWasAskedForAndHowItEnded() {
        val wm = androidx.work.WorkManager.getInstance(c)
        wm.enqueue(androidx.work.OneTimeWorkRequestBuilder<Probe>().addTag("mine").setConstraints(androidx.work.Constraints.Builder().setRequiresBatteryNotLow(false).build()).build())
        until { lines().any { "worker probe end" in it } }
        val e = events()
        e.of("worker probe start attempt=0").let { o ->
            assertEquals(36, o.getString("id").length); assertTrue(o.getJSONArray("tags").toString(), "mine" in o.getJSONArray("tags").toString()); assertTrue(o.has("stop_reason"))
            assertEquals("NOT_REQUIRED", o.getJSONObject("work").getJSONObject("constraints").getString("network"))
        }
        e.of("worker probe end Success").let { assertTrue(it.getLong("ms") >= 0); assertTrue(it.getString("result").startsWith("Success")) }
        sample()
    }

    @Test fun anUploadIsLoggedWithoutItsPassword() {
        val s = java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())
        Thread { runCatching { s.accept().use { k -> val r = k.getInputStream().bufferedReader(); while (!r.readLine().isNullOrEmpty()) Unit; k.getOutputStream().apply { write("HTTP/1.1 404 X\r\nX-Have: 0,2\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); flush() } } } }.apply { isDaemon = true; start() }
        val path = "audio/2026-03-10_12-00-00_+34600123123_entrante_0a1b2c3d4e5f.m4a"
        val wire = HttpWire("http://127.0.0.1:${s.localPort}", "s3cr3t-Token_0123456789")
        wire.send(Req("HEAD", path, mapOf("X-Sha256" to "ab".repeat(32), "X-Device" to "phone-0a1b2c"))); s.close()
        runCatching { wire.send(Req("PUT", path, emptyMap(), { ByteArray(5).inputStream() }, 0, 5)) }
        val e = events()
        e.of("http HEAD audio").let { assertEquals("0a1b2c3d4e5f", it.getString("file")); assertEquals(404, it.getInt("code")); assertEquals("[0,2]", it.getJSONArray("have").toString()); assertEquals("ab".repeat(32), it.getJSONObject("headers").getString("X-Sha256")) }
        e.of("http PUT audio").let { assertTrue("ConnectException" in it.getString("error")); assertEquals(5, it.getInt("bytes")) }
        assertFalse(lines().any { "s3cr3t" in it || "600123123" in it })
        sample()
    }

    @Test fun anAlertIsLoggedWithTheWholeState() {
        Prefs(c).everConnected = true
        Alert.check(c, enabled = false, running = false)
        val e = events()
        e.of("calls are not being recorded: ").let { o -> assertTrue(listOf("permissions", "settings", "both", "device").all(o::has)); assertTrue(o.getJSONObject("permissions").getBoolean("record_audio")) }
        assertEquals(Alert.ID, e.of("alert notification posted").getInt("id"))
        Both.begin(); Both.off(); AppLog.flush()
        assertTrue(events().of("both: switched on").getJSONObject("facts").has("paired"))
        sample()
    }

    /** With LOG_SAMPLE set, the lines of these tests: made-up data, to look at. */
    private fun sample() { System.getenv("LOG_SAMPLE")?.let { File(it).appendText(lines().joinToString("\n") + "\n") } }

    @Test fun aCallFromItsStartToItsEnd() {
        val s = Robolectric.buildService(GrabadorService::class.java).create().get()
        AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(s)
        val phone = shadowOf(c.getSystemService(TelephonyManager::class.java)); val am = c.getSystemService(AudioManager::class.java)
        shadowOf(Looper.getMainLooper()).idle()
        phone.setCallState(TelephonyManager.CALL_STATE_RINGING, "+34600123123"); shadowOf(Looper.getMainLooper()).idle()
        phone.setCallState(TelephonyManager.CALL_STATE_OFFHOOK); shadowOf(Looper.getMainLooper()).idle()
        am.mode = AudioManager.MODE_IN_CALL
        until { GrabadorService.live != null }
        val id = GrabadorService.live!!.id
        phone.setCallState(TelephonyManager.CALL_STATE_IDLE)
        until { lines().any { "recording $id saved=" in it } }
        s.onDestroy()
        uiLog("stop pressed", "x" to 1)
        AppLog.flush(60)

        val e = events()
        assertEquals("phone call, answered: ", "ringing", e.of("call state offhook").getJSONObject("service").getString("call_state")) // what it was before, which decides the kind
        e.of("act ").getJSONObject("service").getJSONObject("brain").let { assertEquals(id, it.getString("id")); assertTrue(it.getBoolean("ring_number")); assertTrue(it.getBoolean("auto")) }
        e.of("recording started id=$id kind=entrante").let { assertEquals("direct", it.getJSONObject("fact").getString("fgs")); assertEquals(16000, it.getJSONObject("recorder").getInt("hz")); assertTrue(it.getJSONObject("meta").getBoolean("number")); assertTrue(it.has("audio")) }
        e.of("recording $id saved=").let { assertEquals("call_end", it.getString("stop_by")); assertEquals("call_end", it.getJSONObject("fact").getString("stop_by")); assertEquals(257, it.getJSONObject("recorder").getInt("peak")); assertTrue(it.getJSONObject("recorder").getJSONObject("route").getLong("mic_ms") > 0) }
        assertEquals(257, e.of("recorder closed").getInt("peak"))
        assertTrue(e.of("accessibility service connected").has("accessibility")); e.of("accessibility service destroyed"); e.of("save $id raw="); e.of("recording stop id=$id"); e.of("ui stop pressed").let { assertEquals(1, it.getInt("x")) }
        assertFalse(lines().any { "600123123" in it })
        assertEquals(emptyList<String>(), lines().filter { "not_built" in it || "failed: java.lang.NoS" in it })
        sample()
    }
}
