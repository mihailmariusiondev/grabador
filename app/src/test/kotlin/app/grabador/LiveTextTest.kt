package app.grabador

import android.accessibilityservice.AccessibilityService
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Messenger
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import app.grabador.ui.latest
import app.grabador.ui.turns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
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

/** «Texto mientras hablas»: a dictation app made here, which hears what it is given and says what each test tells it, and what the recording and the app do around it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-port-xxhdpi")
class LiveTextTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val mic = Recorder.newMic

    @Before fun ready() { AppLog.flush(60); File(c.filesDir, "logs").deleteRecursively(); AppLog.init(c) }
    @After fun clear() { ShadowAudioRecord.clearSource(); ShadowMediaCodec.clearCodecs(); Recorder.newMic = mic }

    /** One session of the other app. [stuck]: it reads nothing until the latch opens; [full]: its pipe has no room, as the app's when it is frozen. */
    private class Far(val from: Long = 0, val stuck: CountDownLatch? = null, val full: Boolean = false) {
        val heard = ByteArrayOutputStream()
        @Volatile private var dead = false
        private val lines = LinkedBlockingQueue<ByteArray>()
        val sound = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) { stuck?.await(); if (dead) throw IOException("Broken pipe"); synchronized(heard) { heard.write(b, off, len) } }
            override fun close() { lines.add(ByteArray(0)) } // the end of the sound: it ends its words
        }
        private val words = object : InputStream() {
            private var now = ByteArray(0); private var at = 0; private var ended = false
            override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                while (at >= now.size) { if (ended) return -1; now = lines.take(); at = 0; ended = now.isEmpty() }
                return minOf(len, now.size - at).also { now.copyInto(b, off, at, at + it); at += it }
            }
        }
        fun say(line: String) = lines.add("$line\n".toByteArray())
        fun die() { dead = true; lines.add(ByteArray(0)) }
        fun size() = synchronized(heard) { heard.size() }
        val ear = Ear(sound, words, room = { !full })
    }

    private val texts = CopyOnWriteArrayList<String>()
    private val sent = CopyOnWriteArrayList<String>()
    private fun until(what: () -> Boolean) { val end = System.nanoTime() + 20_000_000_000; while (!what()) { assertTrue("too slow: ${texts.lastOrNull()}", System.nanoTime() < end); shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) } }
    private fun live(everyMs: Long = 3_000, connect: (Long) -> Ear?) = LiveText(connect, { texts += it }, { sent += it }, everyMs)
    private fun LiveText.end() { close(); join(20_000) }
    private fun block(v: Int, n: Int = 3_200) = ByteArray(n) { v.toByte() }
    private fun logged() = run { AppLog.flush(60); File(c.filesDir, "logs").listFiles().orEmpty().flatMap { it.readLines() }.filter { "live text" in it } }

    @Test fun aFullQueueDropsAndTheAudioLoopNeverWaits() {
        val open = CountDownLatch(1); val far = Far(stuck = open)
        val t = live { far.ear }
        val began = System.nanoTime()
        for (i in 0 until 20_000) t.hear(block(1, 320), null, 320, i * 160L)
        assertTrue("waited", System.nanoTime() - began < 5_000_000_000)
        open.countDown()
        until { far.size() >= 256 * 320 }
        Thread.sleep(200)
        val kept = synchronized(far.heard) { far.heard.toByteArray() }.count { it != 0.toByte() } / 320
        assertTrue("$kept blocks", kept <= 258) // the rest was dropped, not kept
        t.hear(block(2, 320), null, 320, 20_000 * 160L)
        until { far.size() == 20_001 * 320 } // what was dropped goes as silence: the minutes of the text stay those of the recording
        t.end()
    }

    @Test fun twoSidesComeInTimeOrderWithTheirNames() {
        val fars = CopyOnWriteArrayList<Far>()
        val t = live { Far(it).also(fars::add).ear }
        t.hear(block(1), block(2), 3_200, 0)
        until { fars.size == 2 && fars[1].size() == 3_200 }
        assertArrayEquals(block(1), fars[0].heard.toByteArray()); assertArrayEquals(block(2), fars[1].heard.toByteArray())
        val (me, them) = fars
        them.say("L\t65000\tbuenos días"); me.say("L\t1000\thola"); me.say("O\t70000\ty entonces")
        until { texts.lastOrNull() == "[00:01] Yo: hola\n[01:05] Otro: buenos días\n[01:10] Yo: ~ y entonces" }
        me.say("A\t1000"); me.say("L\t1000\thola a todos") // heard again from there: the old words go
        until { texts.lastOrNull() == "[00:01] Yo: hola a todos\n[01:05] Otro: buenos días" }
        them.say("O\t80000\thasta luego")
        until { texts.last().endsWith("Otro: ~ hasta luego") }
        t.end()
        assertEquals("[00:01] Yo: hola a todos\n[01:05] Otro: buenos días\n[01:20] Otro: hasta luego", texts.last()) // what was open was heard: it stays
        until { sent.lastOrNull() == texts.last() } // whole at the end (the send has a thread of its own)
        assertEquals("", sent.first()) // there from the start
        assertEquals(listOf("[00:01] Yo: hola a todos", "hasta luego"), listOf(turns(texts.last())[0].let { "[00:01] ${it.speaker}: ${it.text}" }, turns(texts.last())[2].text))
    }

    @Test fun oneStreamHasNoNamesAndIsSentOnlyWhenItChanges() {
        val far = Far()
        val t = live(everyMs = 400) { far.ear }
        t.hear(block(1), null, 3_200, 0)
        until { far.size() == 3_200 && sent.size == 1 }
        far.say("L\t2000\tuno")
        until { sent.size == 2 }
        Thread.sleep(1_200)
        assertEquals(listOf("", "[00:02] uno"), sent.toList())
        t.end()
        assertEquals(2, sent.size)
    }

    @Test fun aSendThatFailsIsTriedAgainAndTheLastOneMoreThanOnce() {
        val far = Far(); val fail = java.util.concurrent.atomic.AtomicInteger(1); val there = CopyOnWriteArrayList<String>()
        val t = LiveText({ far.ear }, { texts += it }, { if (fail.getAndDecrement() > 0) error("off"); there += it }, sendEveryMs = 200)
        until { there.lastOrNull() == "" } // the first one failed: it goes again with nothing new said
        t.hear(block(1), null, 3_200, 0)
        until { far.size() == 3_200 }
        fail.set(2); far.say("L\t2000\tuno")
        until { texts.lastOrNull() == "[00:02] uno" }
        t.end()
        until { there.lastOrNull() == "[00:02] uno" }
    }

    @Test fun withoutTheOtherAppItAsksAFewTimesAndSaysSoOnce() {
        var asked = 0
        val t = live { asked++; null }
        for (s in 0 until 600) { t.hear(block(1, 2), null, 2, s * 16_000L); if (s % 100 == 99) Thread.sleep(100) }
        t.end()
        assertTrue("$asked", asked in 2..4)
        assertEquals(1, logged().size); assertTrue(logged()[0], "no app to write it" in logged()[0])
    }

    @Test fun anAppThatDiesInTheCallIsOpenedAgainAFewTimesAndWhatItWroteStays() {
        val fars = CopyOnWriteArrayList<Far>()
        val t = live { Far(it).also(fars::add).ear }
        var at = 0L
        fun talk() { t.hear(block(1), null, 3_200, at); at += 16_000 } // a second apart
        talk(); until { fars.size == 1 && fars[0].size() == 3_200 }
        fars[0].say("L\t500\tantes"); fars[0].say("O\t900\ta medias")
        until { texts.lastOrNull()?.endsWith("~ a medias") == true }
        fars[0].die()
        until { talk(); Thread.sleep(20); fars.size == 2 }
        assertTrue("${fars[1].from}", fars[1].from >= 5_000)
        fars[1].say("L\t${fars[1].from}\tdespués")
        until { texts.lastOrNull()?.endsWith("después") == true }
        assertEquals("[00:00] antes\n[00:00] a medias\n[00:%02d] después".format(fars[1].from / 1000), texts.last())
        repeat(100) { talk(); fars.lastOrNull()?.die(); Thread.sleep(10) }
        t.end()
        assertTrue("${fars.size}", fars.size <= 4)
    }

    /** The file of a recording of [N] blocks, each with its own sound, with [text] beside it. */
    private fun record(text: LiveText?, fail: () -> Unit = {}): ByteArray {
        val given = java.util.concurrent.atomic.AtomicInteger()
        val go = CountDownLatch(1)
        ShadowAudioRecord.setSourceProvider { object : ShadowAudioRecord.AudioRecordSource {
            override fun readInByteArray(b: ByteArray, off: Int, size: Int, blocking: Boolean): Int {
                if (given.get() >= N) { go.await(); return 0 }
                if (given.get() == N / 2) fail()
                b.fill(given.incrementAndGet().toByte(), off, off + size)
                return size
            }
        } }
        val f = File(Library.pendingDir(c), newId() + ".aac")
        val r = Recorder(c, f, c.getSystemService(AudioManager::class.java), null, live = text)
        val end = System.nanoTime() + 20_000_000_000
        while (given.get() < N) { assertTrue("too slow", System.nanoTime() < end); Thread.sleep(5) }
        r.stop(); go.countDown(); r.join()
        assertFalse(r.broken)
        return f.readBytes()
    }

    @Test fun theRecordingIsByteForByteTheSameWhateverBecomesOfTheText() {
        ShadowMediaCodec.addEncoder("audio/mp4a-latm", ShadowMediaCodec.CodecConfig(16384, 16384) { i, o -> o.put(i) })
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        val alone = record(null)
        assertTrue("${alone.size}", alone.size > 100_000)
        val frozen = CountDownLatch(1)
        val well = Far(); val dying = Far(); val stuck = Far(stuck = frozen, full = true)
        for ((what, text, fail) in listOf(
            Triple("well", live { well.ear }, {}), Triple("frozen", live { stuck.ear }, {}), Triple("missing", live { null }, {}),
            Triple("dies", live { dying.ear }, { dying.die() }), Triple("throws", live { error("no") }, {}), Triple("its file fails", LiveText({ Far().ear }, { error("full") }, { error("off") }), {}),
        )) {
            assertArrayEquals(what, alone, record(text, fail))
            assertTrue("$what: the end of the call must not hang", text.join(20_000))
        }
        assertTrue(well.size() > 0)
        frozen.countDown()
    }

    private fun service(): GrabadorService {
        ShadowMediaCodec.addEncoder("audio/mp4a-latm", ShadowMediaCodec.CodecConfig(16384, 16384) { i, o -> o.put(i) })
        ShadowAudioRecord.setSourceProvider { object : ShadowAudioRecord.AudioRecordSource { override fun readInByteArray(b: ByteArray, off: Int, size: Int, blocking: Boolean): Int { Thread.sleep(20); b.fill(1, off, off + size); return size } } }
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        runCatching { WorkManager.initialize(c, Configuration.Builder().setExecutor { }.build()) }
        val s = Robolectric.buildService(GrabadorService::class.java).create().get()
        AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(s)
        return s
    }

    @Test fun theRecordingHasItsTextFromTheStartAndWithTheSwitchOffNothingIsMade() {
        val s = service()
        fun writers() = Thread.getAllStackTraces().keys.filter { it.name == "grabador-live" }.toSet()
        val before = writers()
        for (on in listOf(false, true)) {
            Prefs(c).liveText = on
            s.userStart()
            until { GrabadorService.live != null }
            val id = GrabadorService.live!!.id
            if (on) {
                assertEquals(id to "", GrabadorService.said) // at the same moment as the recording
                until { LiveText.file(c, id).isFile }
            } else {
                assertNull(GrabadorService.said)
                Thread.sleep(200)
                assertFalse(File(c.filesDir, "en-directo").exists()); assertEquals(before, writers())
            }
            s.userStop(id)
            until { GrabadorService.live == null && GrabadorService.saving == null }
        }
        s.onDestroy()
    }

    @Test fun itsFileGoesWhenABetterTextIsSavedOrTheRecordingIsDeleted() {
        Prefs(c).configureBackup(backupConfig("https://receiver.example.invalid", "ab12cd34".repeat(4)))
        fun name(id: String) = "2026-03-10_10-00-00_+34915000000_entrante_$id"
        fun there(id: String) = LiveText.file(c, id).apply { parentFile!!.mkdirs(); writeText("[00:01] hola") }
        for ((id, better) in listOf<Pair<String, (String) -> Unit>>(
            "a00000000001" to { n -> Tx.save(c, n, "[00:01] Tú: hola", kick = false) },
            "a00000000002" to { n -> assertTrue(Drafts.fetch(c, "a00000000002", n, ask = { _, _, _, _ -> "[00:01] hola." })) },
            "a00000000003" to { n -> Library.forget(c, n) },
        )) {
            val f = there(id)
            better(name(id))
            assertFalse(id, f.exists())
            LiveText.start(c, id).apply { hear(block(1), null, 3_200, 0); end() } // a writer still at work does not bring it back
            assertFalse(id, f.exists())
        }
    }

    @Test fun theWholeTextIsPutOnTheServer() {
        val seen = CopyOnWriteArrayList<Seen>()
        fakeHttp { seen += it; 200 to "ok" }.use { server ->
            LiveText.upload(c, "a00000000001", "[00:01] hola", BackupConfig("http://127.0.0.1:${server.localPort}", "tok"))
        }
        val put = seen.single()
        assertEquals("PUT /en-directo/a00000000001.txt HTTP/1.1", put.line)
        assertEquals("Bearer tok", put.headers["authorization"]); assertEquals(Prefs(c).device, put.headers["x-device"])
        assertEquals(digest("[00:01] hola".toByteArray()::inputStream).sha, put.headers["x-sha256"]); assertEquals("[00:01] hola", put.body.decodeToString())
        LiveText.upload(c, "a00000000001", "x") // no server set up: nothing, and no failure
    }

    @Test fun theSoundGoesOnlyToAnAppSignedWithOurKey() {
        val pm = shadowOf(c.packageManager)
        pm.getInternalMutablePackageInfo(c.packageName).signatures = arrayOf(Signature("aa"))
        fun install(app: String, key: String) = ComponentName(app, "$app.Live").also {
            pm.installPackage(PackageInfo().apply { packageName = app; signatures = arrayOf(Signature(key)); applicationInfo = ApplicationInfo().also { a -> a.packageName = app } })
            pm.addServiceIfNotPresent(it).exported = true
            pm.addIntentFilterForService(it, IntentFilter("app.grabador.action.LIVE"))
        }
        fun open(): Ear? {
            var ear: Result<Ear?>? = null
            Thread { ear = runCatching { LiveText.connect(c, 7_000) } }.start()
            until { ear != null }
            return ear!!.getOrThrow()
        }
        assertNull(open()) // no such app
        install("com.example.other", "bb")
        assertNull(open())
        val ours = install("com.example.writer", "aa")
        var got: Bundle? = null
        val app = shadowOf(c as Application)
        app.setComponentNameAndServiceForBindService(ours, Messenger(Handler(Looper.getMainLooper()) { got = Bundle(it.data); true }).binder)
        val ear = open()!!
        until { got != null }
        assertEquals(ours, app.peekNextStartedService()?.component ?: ours)
        assertEquals(7_000L, got!!.getLong("from"))
        assertNotNull(got!!.getParcelable("sound", ParcelFileDescriptor::class.java)); assertNotNull(got!!.getParcelable("words", ParcelFileDescriptor::class.java))
        ear.release()
        assertEquals(1, app.unboundServiceConnections.size)
    }

    @Test fun theLatestWordsAreTheEndOfTheText() {
        assertEquals("", latest("", 30))
        assertEquals("hola buenas", latest("[00:01] Yo: hola\n[00:02] Otro: ~ buenas", 30))
        val long = (1..400).joinToString("\n") { "[%02d:00] frase número %d".format(it, it) }
        assertEquals("…número 399 frase número 400", latest(long, 30))
    }

    private companion object { const val N = 60 }
}
