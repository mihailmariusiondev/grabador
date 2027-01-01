package app.grabador

import android.accessibilityservice.AccessibilityService
import android.app.Application
import android.app.Notification
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.content.pm.Signature
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.provider.CallLog
import android.provider.MediaStore
import android.service.notification.StatusBarNotification
import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.time.Duration
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowMediaCodec

/** What the app spends, counted: redraws, passes, requests, bytes, reads and memory. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CostTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private fun server() = Prefs(c).configureBackup(backupConfig("https://receiver.example.invalid", "ab12cd34".repeat(4)))
    private fun noWorkManager() { for (f in listOf("sDelegatedInstance", "sDefaultInstance")) org.robolectric.util.ReflectionHelpers.setStaticField(androidx.work.impl.WorkManagerImpl::class.java, f, null) }
    private fun workManager() { noWorkManager(); WorkManager.initialize(c, Configuration.Builder().build()) }
    @After fun clear() { noWorkManager(); ShadowAudioRecord.clearSource(); ShadowMediaCodec.clearCodecs() }
    private fun until(what: () -> Boolean) { val end = System.nanoTime() + 20_000_000_000; while (!what()) { assertTrue("too slow", System.nanoTime() < end); shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) } }

    /** Counts the queries it gets; answers each with the columns asked and no row. */
    class Counting(private val queries: AtomicInteger, private vararg val rows: Array<Any>) : ContentProvider() {
        override fun onCreate() = true
        override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = MatrixCursor(p ?: arrayOf("_id", "text")).also { queries.incrementAndGet(); for (r in rows) it.addRow(r) }
        override fun getType(u: Uri) = null
        override fun insert(u: Uri, v: ContentValues?) = null
        override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
        override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }
    private fun counting(authority: String) = AtomicInteger().also { ShadowContentResolver.registerProviderInternal(authority, Counting(it)) }

    private fun dictationApp(): AtomicInteger {
        shadowOf(c.packageManager).installPackage(PackageInfo().apply {
            packageName = "com.example.dictation"; signatures = arrayOf(Signature("cafe"))
            applicationInfo = ApplicationInfo().also { it.packageName = packageName }
            providers = arrayOf(ProviderInfo().also { it.packageName = packageName; it.name = "Texts"; it.authority = Dictations.URI.authority; it.applicationInfo = applicationInfo; it.exported = true })
        })
        shadowOf(c.packageManager).getInternalMutablePackageInfo(c.packageName).signatures = arrayOf(Signature("cafe"))
        return counting(Dictations.URI.authority!!)
    }

    @Test fun theServiceAsksAndroidForNotificationsAlone() {
        val x = c.resources.getXml(R.xml.accessibility_service_config)
        while (x.next() != org.xmlpull.v1.XmlPullParser.START_TAG) Unit
        assertEquals(AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED, x.getAttributeIntValue("http://schemas.android.com/apk/res/android", "accessibilityEventTypes", 0))
    }

    @Test fun theBubbleRedrawsTwiceASecondHoweverLongTheRecording() {
        ShadowMediaCodec.addEncoder("audio/mp4a-latm", ShadowMediaCodec.CodecConfig(16384, 16384) { i, o -> o.put(i) })
        ShadowAudioRecord.setSourceProvider { object : ShadowAudioRecord.AudioRecordSource { override fun readInByteArray(b: ByteArray, off: Int, size: Int, blocking: Boolean): Int { Thread.sleep(50); b.fill(1, off, off + size); return size } } }
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        workManager()
        Prefs(c).bubble = "always"
        val s = Robolectric.buildService(GrabadorService::class.java).create().get()
        AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(s)
        s.userStart()
        until { GrabadorService.live != null }
        val bubble = GrabadorService::class.java.getDeclaredField("bubble").apply { isAccessible = true }.get(s)!!
        val field = bubble.javaClass.getDeclaredField("notice").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val notice = field.get(bubble) as () -> String?
        var drawn = 0
        field.set(bubble, { drawn++; notice() }) // asked once at every redraw of a recording
        // Robolectric attaches the window and draws nothing: the test is the screen, 120 frames a second, and draws the bubble in each frame in which it asked to be drawn
        val v = bubble as android.view.View
        val canvas = android.graphics.Canvas(android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888))
        repeat(3 * 60 * 125) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(8)); if (v.isDirty) v.draw(canvas) }
        println("COST bubble redraws in 3 min: $drawn")
        s.userStop(GrabadorService.live!!.id)
        until { GrabadorService.live == null && GrabadorService.saving == null }
        s.onDestroy()
        assertTrue("$drawn", drawn in 300..460) // 2 a second, and one at each of the 2-second looks
    }

    @Test fun aDictaTakeQueuesAPassOfItsOwn() {
        workManager(); server(); dictationApp()
        PhoneCopy.watch(c)
        c.contentResolver.notifyChange(Dictations.URI, null)
        fun queued(name: String) = WorkManager.getInstance(c).getWorkInfosForUniqueWork(name).get().size
        until { queued("dictations") + queued("sync") > 0 }
        assertEquals("dictations 1, sync 0", "dictations ${queued("dictations")}, sync ${queued("sync")}")
    }

    @Test fun thatPassReadsNoRecordingAndNothingOfThePhone() {
        workManager(); server()
        val texts = dictationApp(); val media = counting(MediaStore.AUTHORITY)
        Uploads(c)[Uploads.LAST] = "error https://receiver.example.invalid" // what a whole pass said of a recording
        val w = OneTimeWorkRequestBuilder<SyncWorker>().addTag("dictations").build()
        WorkManager.getInstance(c).enqueue(w)
        until { WorkManager.getInstance(c).getWorkInfoById(w.id).get()!!.let { it.state.isFinished || it.state == androidx.work.WorkInfo.State.ENQUEUED && it.runAttemptCount > 0 } }
        println("COST dictation pass: media queries ${media.get()}, dictation queries ${texts.get()}")
        assertEquals(1, texts.get())
        assertEquals(0, media.get())
        assertEquals("error", Uploads(c).last("https://receiver.example.invalid"))
    }

    @Test fun aPassOfDictationsThatFailsHandsOverToAWholeOne() {
        workManager(); Prefs(c).configureBackup(backupConfig("https://127.0.0.1:1", "ab12cd34".repeat(4))); dictationApp()
        ShadowContentResolver.registerProviderInternal(Dictations.URI.authority!!, Counting(AtomicInteger(), arrayOf(Long.MAX_VALUE, "hola")))
        val w = OneTimeWorkRequestBuilder<SyncWorker>().addTag("dictations").build()
        WorkManager.getInstance(c).enqueue(w)
        fun state() = WorkManager.getInstance(c).getWorkInfoById(w.id).get()!!
        until { WorkManager.getInstance(c).getWorkInfosForUniqueWork("sync").get().isNotEmpty() && state().let { it.state.isFinished || it.state == androidx.work.WorkInfo.State.ENQUEUED && it.runAttemptCount > 0 } }
        assertEquals("and ends: one retries, not two", androidx.work.WorkInfo.State.SUCCEEDED, state().state)
    }

    @Test fun aWholePassThatFailsIsCounted() {
        workManager(); Prefs(c).configureBackup(backupConfig("https://127.0.0.1:1", "ab12cd34".repeat(4))); dictationApp()
        ShadowContentResolver.registerProviderInternal(Dictations.URI.authority!!, Counting(AtomicInteger(), arrayOf(Long.MAX_VALUE, "hola")))
        val w = OneTimeWorkRequestBuilder<SyncWorker>().build()
        WorkManager.getInstance(c).enqueue(w)
        until { WorkManager.getInstance(c).getWorkInfoById(w.id).get()!!.let { it.state == androidx.work.WorkInfo.State.ENQUEUED && it.runAttemptCount > 0 } }
        assertEquals(1, c.getSharedPreferences("alert", 0).getInt(Alert.Stuck.COPY.name, 0))
    }

    @Test fun aTranscriptionPassWithNothingToDoLeavesTheCallLogAlone() {
        val calls = counting(CallLog.AUTHORITY); counting(MediaStore.AUTHORITY); workManager()
        assertEquals(null, Tx.runAll(c))
        println("COST call-log queries of an empty tx pass: ${calls.get()}")
        assertEquals(0, calls.get())
    }

    @Test fun theSecondUploadOfTheLogIsSmall() {
        AppLog.flush(60); File(c.filesDir, "logs").deleteRecursively(); AppLog.init(c)
        var sent = 0L
        val wire = Wire { r -> if (r.method == "HEAD") Reply(404, "") else { sent += r.len; Reply(200, r.headers.getValue("X-Sha256")) } }
        val up = Uploads(c).apply { sp.edit().clear().commit() }
        repeat(1_000) { diag("$it " + "x".repeat(1_000)) }
        sendLogs(c, up, "https://x.example", wire, "dev", { false }, { 0L })
        val first = sent; sent = 0
        repeat(20) { diag("more $it " + "x".repeat(1_000)) }
        sendLogs(c, up, "https://x.example", wire, "dev", { false }, { LOG_EVERY_MS })
        println("COST log bytes: first upload $first, half an hour later $sent")
        assertTrue("$sent", sent in 1..300_000)
    }

    @Test fun aBatchOfNoticesIsOneRequest() {
        val q = NoticeQueue(java.nio.file.Files.createTempDirectory("n").toFile()).apply { add(JSONObject().put("n", 1)) }
        val asked = mutableListOf<String>()
        assertTrue(Notices.send(q.cut(), { r -> asked += r.method; if (r.method == "HEAD") Reply(404, "") else Reply(200, r.headers.getValue("X-Sha256")) }, "dev"))
        println("COST requests for one batch of notices: $asked")
        assertEquals(listOf("PUT"), asked)
    }

    @Test fun aNotificationIsReadOffTheMainThreadAndOnlyWhenItIsCopied() {
        val onMain = mutableListOf<Boolean>()
        class Title(val s: String) : CharSequence by s { override fun toString() = s.also { onMain += Looper.myLooper() == Looper.getMainLooper() } }
        val s = Robolectric.buildService(NoticeService::class.java).create().get()
        val work = (NoticeService::class.java.getDeclaredField("work").apply { isAccessible = true }.get(s) as android.os.Handler).looper
        fun post() {
            val n = Notification.Builder(c, "x").setSmallIcon(R.drawable.ic_rec).build().apply { extras.putCharSequence(Notification.EXTRA_TITLE, Title("Ana")) }
            @Suppress("DEPRECATION") s.onNotificationPosted(StatusBarNotification("com.example.chat", "com.example.chat", 1, null, 0, 0, 0, n, android.os.Process.myUserHandle(), 1_800_000_000_000))
            shadowOf(work).idle()
        }
        post()
        println("COST reads with the copy off: ${onMain.size}")
        assertEquals(emptyList<Boolean>(), onMain)
        server(); Prefs(c).notices = true
        post()
        assertEquals(listOf(false), onMain)
        assertEquals(1, Notices.queue(c).cut().flatMap { it.readLines() }.size)
    }

    private fun allocated(): Long {
        val bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        return Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType).invoke(bean, Thread.currentThread().id) as Long
    }

    @Test fun theAudioOfAPieceIsBuiltOnce() {
        val frames = List(20_000) { Frame(ByteArray(500) { i -> i.toByte() }, it * 64_000L) }
        val size = 20_000 * 507
        val before = allocated()
        val out = adtsChunk(frames, 16000, 1)
        val spent = allocated() - before
        println("COST adtsChunk of $size bytes allocates $spent")
        assertEquals(size, out.size)
        assertArrayEquals(adtsHeader(500, 16000, 1) + frames[0].data, out.copyOfRange(0, 507))
        assertTrue("$spent", spent < size * 1.2)
    }

    @Test fun aStoredTextIsTidiedWithoutAPatternPerLine() {
        val text = (0 until 2_000).joinToString("\n") { "[%02d:%02d] Ana: hola  %d".format(it / 60, it % 60, it) }
        tidy(text) // classes loaded
        val before = allocated()
        val out = tidy(text)
        val spent = allocated() - before
        println("COST tidy of 2000 lines allocates $spent")
        assertEquals("[00:00] Ana: hola 0", out.substringBefore('\n'))
        assertTrue("$spent", spent < TIDY_MOST)
    }

    @Test fun theRawFileIsWalkedWithoutAReadPerFrame() {
        val frame = adtsHeader(200, 16000, 1) + ByteArray(200)
        val f = File.createTempFile("raw", ".aac").apply { outputStream().buffered().use { o -> repeat(20_000) { o.write(frame) }; o.write(frame, 0, 100) } }
        fun reads() = File("/proc/self/io").readLines().first { it.startsWith("syscr:") }.substringAfter(' ').toLong()
        val before = reads()
        assertEquals(20_000L * frame.size, adtsEnd(f))
        val spent = reads() - before
        println("COST read calls of adtsEnd on 20000 frames: $spent")
        assertTrue("$spent", spent < 2_000)
        for (cut in listOf(0, 1, 6, 7, 206, 207, 208, 414, 500)) { // whole frames only, wherever a crash cut it
            f.writeBytes((frame + frame + frame).copyOf(cut))
            assertEquals("$cut", (cut / frame.size * frame.size).toLong(), adtsEnd(f))
        }
    }

    /** A receiver of one request that keeps nothing of the body but its hash, and looks at the heap while the sender waits. */
    @Test fun theAudioIsNotHeldTwiceWhileGeminiIsAwaited() {
        val frame = adtsHeader(8000, 16000, 1) + ByteArray(8000).also { Random(1).nextBytes(it) }
        val aac = ByteArray(frame.size * 3_145) { frame[it % frame.size] } // 24 MiB of frames
        fun used() = Runtime.getRuntime().run { repeat(3) { System.gc() }; totalMemory() - freeMemory() }
        val s = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        var waiting = 0L; var sha = ""; var length = 0L
        val t = Thread {
            s.accept().use { k ->
                val inp = k.getInputStream().buffered()
                fun line(): String { val sb = StringBuilder(); while (true) { val b = inp.read(); if (b < 0 || b == '\n'.code) return sb.toString().trimEnd('\r'); sb.append(b.toChar()) } }
                generateSequence { line() }.takeWhile { it.isNotEmpty() }.forEach { if (it.startsWith("content-length", true)) length = it.substringAfter(':').trim().toLong() }
                val d = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(1 shl 16); var left = length
                while (left > 0) { val n = inp.read(buf, 0, minOf(left, buf.size.toLong()).toInt()); if (n < 0) break; d.update(buf, 0, n); left -= n }
                waiting = used()
                sha = d.digest().joinToString("") { "%02x".format(it) }
                val body = """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"[00:00] a"}]}}]}"""
                k.getOutputStream().write("HTTP/1.1 200 X\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
            }
        }.apply { isDaemon = true; start() }
        val g = Gemini(listOf("k"), Ledger(c.getSharedPreferences("cost", Context.MODE_PRIVATE)) { "2026-12-02" }, listOf("es"), listOf("m"), "http://127.0.0.1:${s.localPort}/v1beta", { 0L }, emptyList(), 0L)
        val before = used()
        assertTrue(g.transcribe(aac, 10.0) is Gem.Text)
        t.join()
        println("COST heap held while waiting for the answer of ${aac.size} bytes of audio: ${waiting - before}")
        val expected = MessageDigest.getInstance("SHA-256").run {
            update("{\"contents\":[{\"parts\":[{\"inlineData\":{\"mimeType\":\"audio/mp4\",\"data\":\"".toByteArray())
            update(Base64.getEncoder().encode(java.io.ByteArrayOutputStream().also { M4a(aac).write(it) }.toByteArray()))
            digest(("\"}},{\"text\":" + JSONObject.quote(geminiPrompt(listOf("es"))) + "}]}],\"generationConfig\":{\"temperature\":0,\"maxOutputTokens\":65536}}").toByteArray()).joinToString("") { "%02x".format(it) }
        }
        assertEquals("the same bytes on the wire", expected, sha)
        assertTrue("${waiting - before}", waiting - before < 8 shl 20)
    }

    private companion object { const val TIDY_MOST = 5_500_000L }
}
