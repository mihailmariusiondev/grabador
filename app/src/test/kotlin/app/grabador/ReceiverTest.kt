package app.grabador

import app.grabador.ui.ServerResult
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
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
import org.robolectric.annotation.Config

/** The phone's real upload code ([HttpWire], [runPass]) against the real server/receiver.py on 127.0.0.1: the wire format both sides agree on. Skipped without python3. */
@RunWith(RobolectricTestRunner::class) // org.json is only real under Robolectric
@Config(sdk = [35])
class ReceiverTest {
    private val procs = mutableListOf<Process>()
    private lateinit var dir: File
    private lateinit var url: String
    private val script = File("../server/receiver.py")

    /** A receiver on a free port with [extra] in its environment; the keys of its owner are in there too, to prove they are never served. Returns its URL. */
    private fun launch(extra: Map<String, String> = emptyMap()): String {
        val port = ServerSocket(0).use { it.localPort }
        procs += ProcessBuilder("python3", script.path).redirectErrorStream(true).redirectOutput(File(dir, "log$port")).apply {
            val path = environment()["PATH"].orEmpty()
            environment().clear()
            environment().putAll(mapOf(
                "PATH" to path, "XDG_CONFIG_HOME" to dir.path,
                "GRABADOR_BIND" to "127.0.0.1:$port", "GRABADOR_DIR" to File(dir, "data$port").path, "GRABADOR_TOKEN" to "t0k",
                "CLOUDFLARE_ACCOUNT_ID" to "acct1", "CLOUDFLARE_WORKERS_AI_TOKEN" to "cftok", "CLOUDFLARE_API_TOKEN" to "BROAD-NEVER-SERVED", "GEMINI_API_KEY" to "gk1",
            ) + extra)
        }.start()
        repeat(100) { if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) return "http://127.0.0.1:$port"; Thread.sleep(50) }
        error("receiver did not start: " + File(dir, "log$port").readText())
    }

    @Before fun start() {
        assumeTrue(script.isFile && runCatching { ProcessBuilder("python3", "--version").start().waitFor() == 0 }.getOrDefault(false))
        dir = Files.createTempDirectory("recv").toFile()
        url = launch()
    }

    @After fun stop() { procs.forEach { it.destroy(); it.waitFor() } }

    private fun job(name: String, b: ByteArray) = Job(name, "audio/$name.m4a") { ByteArrayInputStream(b) }
    private fun pass(jobs: List<Job>, up: Store, dev: String?, wire: Wire = HttpWire(url, "t0k")) = runPass(jobs, up, url, wire, dev, partBytes = 50_000, chunkFrom = 100_000)
    private fun data(u: String = url) = File(dir, "data" + u.substringAfterLast(':'))
    private fun stored(dev: String?, name: String) = File(data(), (dev?.let { "$it/" } ?: "") + "audio/$name.m4a")

    @Test fun notificationsLandInTheirOwnFolder() {
        val q = NoticeQueue(File(dir, "phone"))
        q.add(org.json.JSONObject().put("type", "notification"))
        val f = q.cut().single()
        assertTrue(Notices.send(listOf(f), HttpWire(url, "t0k"), "phone-1"))
        assertEquals("{\"type\":\"notification\"}\n", File(data(), "phone-1/avisos/${f.name}").readText())
        assertTrue(!f.exists())
    }

    /** A sister app's files land under their own names, and its current one is replaced by the next copy. */
    @Test fun aSisterAppsLogsLandBesideThePhonesOwn() {
        var now = "uno\n"
        fun jobs() = listOf("sister.log" to now, "sister-2026-03-09.log" to "ayer\n").map { (n, t) -> Job(Uploads.LOG + n, "log/$n", replace = true) { ByteArrayInputStream(t.toByteArray()) } }
        val up = MapStore()
        assertEquals("ok", pass(jobs(), up, "phone-1")!!.last)
        now = "uno\ndos\n"
        assertEquals("ok", pass(jobs(), up, "phone-1")!!.last)
        assertEquals("uno\ndos\n", File(data(), "phone-1/log/sister.log").readText())
        assertEquals("ayer\n", File(data(), "phone-1/log/sister-2026-03-09.log").readText())
    }

    @Test fun smallAndPartedFilesLandWithTheSameHash() {
        val small = Random(1).nextBytes(10_000)
        val big = Random(2).nextBytes(230_000) // 5 parts of 50,000 bytes, the last 30,000
        val up = MapStore()
        val end = pass(listOf(job("2026-12-02_10-00-00_manual_0a1b2c3d4e5f", small), job("2026-12-02_11-00-00_manual_1a1b2c3d4e5f", big)), up, "Pixel-9-abc123")!!
        assertEquals("ok", end.last)
        assertEquals(sha(small), sha(stored("Pixel-9-abc123", "2026-12-02_10-00-00_manual_0a1b2c3d4e5f").readBytes()))
        assertEquals(sha(big), sha(stored("Pixel-9-abc123", "2026-12-02_11-00-00_manual_1a1b2c3d4e5f").readBytes()))
        assertEquals(sha(big), confirmed(up["2026-12-02_11-00-00_manual_1a1b2c3d4e5f"], url))
        assertTrue(File(data(), "parts").list()!!.isEmpty())
        assertTrue(File(data(), "incoming").list()!!.isEmpty())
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
        assertEquals(2, File(data(), "parts").listFiles()!!.single().list()!!.count { it.all(Char::isDigit) })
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
        assertEquals(setOf("p-a", "p-b"), data().list()!!.filter { it !in setOf("incoming", "parts") }.toSet())
        assertEquals("token", pass(listOf(job("x", b)), MapStore(), "p-a", HttpWire(url, "wrong"))!!.last)
    }

    private fun text(dev: String, name: String) = File(data(), "$dev/texto/$name.txt")

    @Test fun textsAreStoredWithTheirAudioAndASilentOneIsEmpty() {
        val audio = Random(5).nextBytes(20_000)
        val name = "2026-12-02_14-00-00_manual_4a1b2c3d4e5f"
        val words = "Hola, ¿qué tal? Ñandú"
        assertEquals("ok", pass(listOf(job(name, audio), Job("t", "texto/$name.txt") { ByteArrayInputStream(words.toByteArray()) }), MapStore(), "p-r")!!.last)
        assertEquals(words, text("p-r", name).readText())
        val silent = "2026-12-02_14-30-00_manual_6a1b2c3d4e5f"
        assertEquals("ok", pass(listOf(job(silent, audio), Job("t", "texto/$silent.txt") { ByteArrayInputStream(ByteArray(0)) }), MapStore(), "p-e")!!.last) // a silent call
        assertEquals("", text("p-e", silent).readText())
    }

    /** The phone's log files are mirrored: the changed file replaces the server's copy, nothing is archived, an unchanged one is not sent again, and a failing log never turns a pass into a failure. */
    @Test fun theLogIsMirroredNotArchived() {
        val up = MapStore()
        fun log(b: ByteArray) = Job("~log:grabador.log", "log/grabador.log", replace = true) { ByteArrayInputStream(b) }
        val v1 = "2026-12-07 10:00:00.000 app start\n".toByteArray(); val v2 = v1 + "2026-12-07 10:05:00.000 worker sync start\n".toByteArray()
        val stored = File(data(), "p-g/log/grabador.log")
        assertEquals("ok", pass(listOf(log(v1)), up, "p-g")!!.last)
        assertEquals(sha(v1), sha(stored.readBytes()))
        assertEquals("ok", pass(listOf(log(v2)), up, "p-g")!!.last) // grew: replaces
        assertEquals(sha(v2), sha(stored.readBytes())); assertEquals(sha(v2), confirmed(up["~log:grabador.log"], url))
        assertEquals(listOf("grabador.log"), stored.parentFile.list()!!.toList()) // no old/ copy
        var puts = 0
        pass(listOf(log(v2)), up, "p-g", HttpWire(url, "t0k").let { w -> Wire { if (it.method == "PUT") puts++; w.send(it) } })
        assertEquals(0, puts) // unchanged: nothing sent
    }

    @Test fun addPhoneMakesALinkTheAppDecodesAndTheReceiverAcceptsItAtOnce() {
        val p = ProcessBuilder("python3", script.path, "add-phone", "Test phone", "--url", "https://grabador.example.invalid:8443").apply {
            environment()["XDG_CONFIG_HOME"] = dir.path; environment()["GRABADOR_DIR"] = File(dir, "none").path
        }.start()
        val link = p.inputStream.bufferedReader().readText().trim()
        assertEquals(0, p.waitFor())
        val cfg = ConfigLink.decode(link)!! // the app's own decoder
        assertEquals("https://grabador.example.invalid:8443", cfg.server!!.url); assertTrue(cfg.gemini.isEmpty()) // the server only, no keys
        val tokens = File(dir, "grabador/tokens")
        assertEquals("Test phone ${cfg.server!!.token}\n", tokens.readText())
        assertEquals(ServerResult.Ok, Setup.check(url, cfg.server!!.token)) // a running receiver reads the file at every request
        assertEquals(ServerResult.Denied, Setup.check(url, cfg.server!!.token.drop(1)))
        tokens.writeText("") // the line is removed: that phone is out, the others are not
        assertEquals(ServerResult.Denied, Setup.check(url, cfg.server!!.token)); assertEquals(ServerResult.Ok, Setup.check(url, "t0k"))
    }

    /** A re-transcribed text goes up with X-Replace: the receiver keeps the old version under its own name and the newest takes the name. */
    @Test fun aReplacedTextKeepsTheOldVersionAndTheNewestComesBack() {
        val audio = Random(8).nextBytes(8_000)
        val name = "2026-12-02_16-00-00_manual_7a1b2c3d4e5f"
        val v1 = "Nu uitați să vă abonați la canal" // what Whisper made
        val v2 = "[00:00] Hola, ¿qué tal? Ñandú" // what Gemini made later
        val up = MapStore()
        fun textJob(t: String, replace: Boolean) = Job("t", "texto/$name.txt", replace) { ByteArrayInputStream(t.toByteArray()) }
        assertEquals("ok", pass(listOf(job(name, audio), textJob(v1, false)), up, "p-v")!!.last)
        val other = MapStore() // another pass without the flag: the old rule, 409 and the phone keeps its copy
        pass(listOf(textJob(v2, false)), other, "p-v")
        assertTrue(other["t"]!!.startsWith("conflict:"))
        assertEquals(v1, text("p-v", name).readText())
        assertEquals("ok", pass(listOf(textJob(v2, true)), MapStore().also { it["t"] = "replace" }, "p-v")!!.last)
        assertEquals(v2, text("p-v", name).readText()) // newest
        val old = File(data(), "p-v/texto/old").listFiles()!!.single()
        assertEquals(v1, old.readText()) // the old version is still on the server
        assertTrue(old.name.startsWith("$name.") && old.name.endsWith("Z.txt"))
        assertEquals("ok", pass(listOf(textJob(v2, true)), MapStore(), "p-v")!!.last) // sent again (lost receipt): same bytes, nothing more archived
        assertEquals(1, File(data(), "p-v/texto/old").list()!!.size)
    }

    @Test fun configSaysOnlyWhetherTheServerTranscribesAndHandsOutNoKey() { // the phone only checks that it is a receiver
        val c = request("$url/config", "t0k", 5_000)
        val body = c.inputStream.bufferedReader().readText()
        assertEquals("""{"transcribes": false}""", body.trim())
        assertTrue(listOf("acct1", "cftok", "gk1", "BROAD-NEVER-SERVED").none { it in body }) // whatever is in its environment
        assertEquals(ServerResult.Ok, Setup.check(url, "t0k"))
        assertEquals(ServerResult.Denied, Setup.check(url, "wrong"))
        assertEquals(ServerResult.Offline, Setup.check("http://127.0.0.1:1", "t0k")) // nothing listens
    }
}
