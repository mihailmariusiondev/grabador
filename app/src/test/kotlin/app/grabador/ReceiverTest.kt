package app.grabador

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The phone's real upload code ([HttpWire], [runPass]) against the real server/receiver.py on 127.0.0.1: the wire format both sides agree on. Skipped without python3. */
@RunWith(RobolectricTestRunner::class) // org.json is only real under Robolectric
@Config(sdk = [35])
class ReceiverTest {
    private var proc: Process? = null
    private lateinit var dir: File
    private lateinit var url: String

    @Before fun start() {
        val script = File("../server/receiver.py")
        assumeTrue(script.isFile && runCatching { ProcessBuilder("python3", "--version").start().waitFor() == 0 }.getOrDefault(false))
        dir = Files.createTempDirectory("recv").toFile()
        val port = ServerSocket(0).use { it.localPort }
        url = "http://127.0.0.1:$port"
        proc = ProcessBuilder("python3", script.path).redirectErrorStream(true).redirectOutput(File(dir, "log")).apply {
            val path = environment()["PATH"].orEmpty()
            environment().clear()
            environment().putAll(mapOf(
                "PATH" to path, "XDG_CONFIG_HOME" to dir.path,
                "GRABADOR_BIND" to "127.0.0.1:$port", "GRABADOR_DIR" to File(dir, "data").path, "GRABADOR_TOKEN" to "t0k",
                "CLOUDFLARE_ACCOUNT_ID" to "acct1", "CLOUDFLARE_WORKERS_AI_TOKEN" to "cftok", "CLOUDFLARE_API_TOKEN" to "BROAD-NEVER-SERVED", "TRANSCRIBE_GROQ_KEYS" to "FG_A,FG_B", "FG_A" to "ga", "FG_B" to "gb", "GEMINI_API_KEY" to "gk1", "TRANSCRIBE_GEMINI_KEYS" to "FK_A,FK_B", "FK_A" to "g1", "FK_B" to "g2",
            ))
        }.start()
        repeat(100) { if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) return; Thread.sleep(50) }
        error("receiver did not start: " + File(dir, "log").readText())
    }

    @After fun stop() { proc?.destroy(); proc?.waitFor() }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun job(name: String, b: ByteArray) = Job(name, "audio/$name.m4a") { ByteArrayInputStream(b) }
    private fun pass(jobs: List<Job>, up: Store, dev: String?, wire: Wire = HttpWire(url, "t0k")) = runPass(jobs, up, url, wire, dev, partBytes = 50_000, chunkFrom = 100_000)
    private fun stored(dev: String?, name: String) = File(dir, "data/" + (dev?.let { "$it/" } ?: "") + "audio/$name.m4a")

    @Test fun smallAndPartedFilesLandWithTheSameHash() {
        val small = Random(1).nextBytes(10_000)
        val big = Random(2).nextBytes(230_000) // 5 parts of 50,000 bytes, the last 30,000
        val up = MapStore()
        val end = pass(listOf(job("2026-12-02_10-00-00_manual_0a1b2c3d4e5f", small), job("2026-12-02_11-00-00_manual_1a1b2c3d4e5f", big)), up, "Pixel-9-abc123")!!
        assertEquals("ok", end.last)
        assertEquals(sha(small), sha(stored("Pixel-9-abc123", "2026-12-02_10-00-00_manual_0a1b2c3d4e5f").readBytes()))
        assertEquals(sha(big), sha(stored("Pixel-9-abc123", "2026-12-02_11-00-00_manual_1a1b2c3d4e5f").readBytes()))
        assertEquals(sha(big), confirmed(up["2026-12-02_11-00-00_manual_1a1b2c3d4e5f"], url))
        assertTrue(File(dir, "data/parts").list()!!.isEmpty())
        assertTrue(File(dir, "data/incoming").list()!!.isEmpty())
        // the same pass again: every receipt stands, nothing is sent
        var sent = 0
        pass(listOf(job("2026-12-02_11-00-00_manual_1a1b2c3d4e5f", big)), up, "Pixel-9-abc123", HttpWire(url, "t0k").let { w -> Wire { sent++; w.send(it) } })
        assertEquals(0, sent)
        // forgotten receipts (preferences lost): HEAD finds the file, no part is sent, no second copy
        sent = 0
        pass(listOf(job("2026-12-02_11-00-00_manual_1a1b2c3d4e5f", big)), MapStore(), "Pixel-9-abc123", HttpWire(url, "t0k").let { w -> Wire { sent++; w.send(it) } })
        assertEquals(1, sent)
    }

    @Test fun interruptedUploadResumesFromTheStoredParts() {
        val big = Random(3).nextBytes(230_000)
        val name = "2026-12-02_12-00-00_manual_2a1b2c3d4e5f"
        val up = MapStore()
        var puts = 0
        val real = HttpWire(url, "t0k")
        val cut = Wire { r -> if (r.method == "PUT" && ++puts == 3) throw IOException("cut") else real.send(r) }
        val first = pass(listOf(job(name, big)), up, "p1", cut)!!
        assertEquals("error", first.last) // a plain IOException is an error, not "offline"
        assertNull(confirmed(up[name], url))
        assertEquals(2, File(dir, "data/parts").listFiles()!!.single().list()!!.count { it.all(Char::isDigit) })
        var sent = 0
        val again = pass(listOf(job(name, big)), up, "p1", Wire { r -> if (r.method == "PUT") sent++; real.send(r) })!!
        assertEquals("ok", again.last)
        assertEquals(3, sent) // parts 2, 3 and 4: the two stored ones were not sent again
        assertEquals(sha(big), sha(stored("p1", name).readBytes()))
    }

    @Test fun phonesStayApartAndNoHeaderIsRefused() {
        val b = Random(4).nextBytes(5_000)
        val name = "2026-12-02_13-00-00_manual_3a1b2c3d4e5f"
        for (dev in listOf("p-a", "p-b")) assertEquals("ok", pass(listOf(job(name, b)), MapStore(), dev)!!.last)
        assertTrue(stored("p-a", name).isFile && stored("p-b", name).isFile)
        val up = MapStore()
        pass(listOf(job(name, b)), up, null) // every phone sends X-Device; the old root is gone
        assertTrue(up[name]!!.startsWith("err:HTTP 400"))
        assertEquals(setOf("p-a", "p-b"), File(dir, "data").list()!!.filter { it !in setOf("incoming", "parts") }.toSet())
        assertEquals("token", pass(listOf(job("x", b)), MapStore(), "p-a", HttpWire(url, "wrong"))!!.last)
    }

    @Test fun aLostTranscriptComesBackOnlyToWhoHoldsTheAudio() {
        val audio = Random(5).nextBytes(20_000)
        val name = "2026-12-02_14-00-00_manual_4a1b2c3d4e5f"
        val text = "Hola, ¿qué tal? Ñandú"
        assertEquals("ok", pass(listOf(job(name, audio), Job("t", "texto/$name.txt") { ByteArrayInputStream(text.toByteArray()) }), MapStore(), "p-r")!!.last)
        val sha = sha(audio)
        assertEquals(text, Setup.fetchText(url, "t0k", "p-r", name, sha))
        assertNull(Setup.fetchText(url, "t0k", "p-r", name, sha("other".toByteArray()))) // wrong proof: the receiver has no such text for this caller
        assertNull(Setup.fetchText(url, "t0k", "p-x", name, sha)) // another phone's folder
        assertNull(Setup.fetchText(url, "t0k", "p-r", "2026-12-02_14-00-00_manual_ffffffffffff", sha))
        assertTrue(runCatching { Setup.fetchText(url, "wrong", "p-r", name, sha) }.exceptionOrNull() is IOException) // 401 is a refusal, not "no text": the caller waits, never pays
        assertTrue(runCatching { Setup.fetchText("http://127.0.0.1:1", "t0k", "p-r", name, sha) }.exceptionOrNull() is IOException) // unreachable: the caller waits, never re-transcribes
    }

    @Test fun anEmptyTranscriptIsBackedUpAndComesBack() {
        val name = "2026-12-02_14-30-00_manual_6a1b2c3d4e5f"
        val audio = Random(7).nextBytes(8_000)
        assertEquals("ok", pass(listOf(job(name, audio), Job("t", "texto/$name.txt") { ByteArrayInputStream(ByteArray(0)) }), MapStore(), "p-e")!!.last) // a silent call
        assertEquals("", Setup.fetchText(url, "t0k", "p-e", name, sha(audio)))
    }

    /** After a reinstall Sync's HEAD match writes the audio receipt at once; the text must still be asked for before any provider is paid. */
    @Test fun aReinstalledPhoneGetsItsTextBackEvenWithAnAudioReceipt() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = Prefs(ctx)
        val audio = Random(6).nextBytes(20_000)
        val name = "2026-12-02_15-00-00_manual_5a1b2c3d4e5f"
        val text = "Hola, ¿qué tal?"
        assertEquals("ok", pass(listOf(job(name, audio), Job("t", "texto/$name.txt") { ByteArrayInputStream(text.toByteArray()) }), MapStore(), prefs.device)!!.last)
        Uploads(ctx)["5a1b2c3d4e5f"] = receipt(sha(audio), url)
        val uri = Uri.parse("content://media/external/audio/media/1")
        shadowOf(ctx.contentResolver).registerInputStream(uri, ByteArrayInputStream(audio))
        assertEquals(text, Tx.restored(ctx, BackupConfig(url, "t0k"), prefs.device, Library.Rec(uri, name, 0, 0)))
    }

    /** A re-transcribed text goes up with X-Replace: the receiver keeps the old version under its own name and GET (the reinstall restore) gives the newest. */
    @Test fun aReplacedTextKeepsTheOldVersionAndTheNewestComesBack() {
        val audio = Random(8).nextBytes(8_000)
        val name = "2026-12-02_16-00-00_manual_7a1b2c3d4e5f"
        val v1 = "Nu uitați să vă abonați la canal" // what Whisper made
        val v2 = "[00:00] Hola, ¿qué tal? Ñandú" // what Gemini made later
        val up = MapStore()
        fun text(t: String, replace: Boolean) = Job("t", "texto/$name.txt", replace) { ByteArrayInputStream(t.toByteArray()) }
        assertEquals("ok", pass(listOf(job(name, audio), text(v1, false)), up, "p-v")!!.last)
        val other = MapStore() // another pass without the flag: the old rule, 409 and the phone keeps its copy
        pass(listOf(text(v2, false)), other, "p-v")
        assertTrue(other["t"]!!.startsWith("conflict:"))
        assertEquals(v1, Setup.fetchText(url, "t0k", "p-v", name, sha(audio)))
        assertEquals("ok", pass(listOf(text(v2, true)), MapStore().also { it["t"] = "replace" }, "p-v")!!.last)
        assertEquals(v2, Setup.fetchText(url, "t0k", "p-v", name, sha(audio))) // newest
        val old = File(dir, "data/p-v/texto/old").listFiles()!!.single()
        assertEquals(v1, old.readText()) // the old version is still on the server
        assertTrue(old.name.startsWith("$name.") && old.name.endsWith("Z.txt"))
        assertEquals("ok", pass(listOf(text(v2, true)), MapStore(), "p-v")!!.last) // sent again (lost receipt): same bytes, nothing more archived
        assertEquals(1, File(dir, "data/p-v/texto/old").list()!!.size)
    }

    @Test fun keysComeFromConfig() {
        val k = Setup.fetch(url, "t0k")!!
        assertEquals(listOf(CfKey("acct1", "cftok")), k.cf)
        assertEquals(600, k.retxDaily) // 2 keys x 300 requests, shared by the phones that uploaded this week (none yet: counted as one)
        assertEquals(listOf("g1", "g2"), k.gemini) // several keys: the receiver's list
        assertNull(Setup.fetch(url, "wrong"))
        assertNull(Setup.fetch("http://127.0.0.1:1", "t0k")) // nothing listens: null, never an exception
    }
}
