package app.grabador

import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

/**
 * A model of server/receiver.py (the real one is run by ReceiverTest): whole PUTs and parts, never overwrites, 200 for the same bytes and 409 (no hash) for others,
 * parts assemble when the set is complete and the whole sha256 matches, HEAD says which parts it holds. With [chaos] on, a request can be refused,
 * answered 503, or executed and then lose its answer (the body is stored, the phone sees an IOException).
 */
class FakeReceiver(private val rng: Random, var chaos: Boolean = false, var tokenOk: Boolean = true) : Wire {
    val files = mutableMapOf<String, ByteArray>()
    val published = mutableMapOf<String, Int>()
    val staging = mutableMapOf<String, MutableMap<Int, ByteArray>>()
    var requests = 0

    private fun body(r: Req) = r.open!!().use { it.skipNBytes(r.skip); it.readNBytes(r.len.toInt()) }

    override fun send(r: Req): Reply {
        requests++
        if (!tokenOk) return Reply(401, "unauthorized")
        if (chaos && rng.nextInt(10) == 0) throw IOException("connection refused")
        if (chaos && rng.nextInt(12) == 0) return Reply(503, "busy")
        val out = handle(r)
        if (chaos && rng.nextInt(10) == 0) throw IOException("answer lost")
        return out
    }

    fun sweep() = staging.clear()

    private fun handle(r: Req): Reply {
        val key = (r.headers["X-Device"] ?: "") + "/" + r.path
        val whole = r.headers.getValue("X-Sha256")
        val stored = files[key]
        if (r.method == "HEAD") return if (stored == null) Reply(404, "", staging[key + whole]?.keys.orEmpty()) else if (sha(stored) == whole) Reply(200, whole) else Reply(409, "")
        val b = body(r)
        val part = r.headers["X-Part"]?.toInt()
        if (part == null) {
            if (sha(b) != whole) return Reply(422, "sha256 mismatch")
            return publish(key, b, r.headers["X-Replace"] == "1")
        }
        val n = r.headers.getValue("X-Parts").toInt()
        if (sha(b) != r.headers.getValue("X-Part-Sha256")) return Reply(422, "sha256 mismatch")
        if (stored != null) { staging.remove(key + whole); return if (sha(stored) == whole) Reply(200, whole) else Reply(409, "conflict") }
        val set = staging.getOrPut(key + whole) { mutableMapOf() }
        set[part] = b
        if (set.keys.toList().sorted() != (0 until n).toList()) return Reply(200, sha(b))
        val all = (0 until n).map { set.getValue(it) }.reduce { x, y -> x + y }
        staging.remove(key + whole)
        return if (sha(all) != whole) Reply(422, "sha256 mismatch") else publish(key, all)
    }

    /** Text versions the receiver moved aside because a PUT carried X-Replace. */
    val archive = mutableListOf<ByteArray>()

    private fun publish(key: String, b: ByteArray, replace: Boolean = false): Reply {
        val have = files[key]
        if (have != null && !have.contentEquals(b) && replace) { archive += have; files[key] = b; return Reply(200, sha(b)) }
        if (have != null) return if (have.contentEquals(b)) Reply(200, sha(have)) else Reply(409, "conflict")
        files[key] = b; published.merge(key, 1, Int::plus)
        return Reply(200, sha(b))
    }
}

class MapStore(val m: MutableMap<String, String> = mutableMapOf()) : Store {
    override fun get(key: String) = m[key]
    override fun set(key: String, v: String) { m[key] = v }
}

class TransferTest {
    private val url = "https://s.example"
    private val PART = 64L
    private val FROM = 100L

    private fun job(name: String, b: ByteArray) = Job(name, "audio/$name.m4a") { ByteArrayInputStream(b) }

    private fun pass(jobs: List<Job>, up: Store, wire: Wire, dev: String? = "phone-a1b2c3") = runPass(jobs, up, url, wire, dev, partBytes = PART, chunkFrom = FROM)

    @Test fun digestOfPartsAndWhole() {
        for (size in listOf(1, 63, 64, 65, 128, 129, 200, 1000)) {
            val b = Random(size).nextBytes(size)
            val d = digest({ ByteArrayInputStream(b) }, PART)
            assertEquals(sha(b), d.sha); assertEquals(size.toLong(), d.size)
            assertEquals(b.toList().chunked(PART.toInt()).map { sha(it.toByteArray()) }, d.parts) // exact multiples give no empty last part
        }
    }

    @Test fun aReplacedTextIsPutOnlyWhereTheReceiverHoldsOtherBytesAndTheOldOneIsKept() {
        val rx = FakeReceiver(Random(1))
        val v1 = "primera".toByteArray(); val v2 = "segunda versión".toByteArray()
        fun put(b: ByteArray, replace: Boolean) = upload(rx, "texto/t.txt", "d", digest({ ByteArrayInputStream(b) }, PART), { ByteArrayInputStream(b) }, PART, FROM, replace)
        assertEquals(200 to sha(v1), put(v1, true)) // nothing stored yet: a plain upload, nothing archived
        assertTrue(rx.archive.isEmpty())
        assertEquals(409, put(v2, false).first) // without the flag: never replaced
        assertEquals(v1.toList(), rx.files["d/texto/t.txt"]!!.toList())
        assertEquals(200 to sha(v2), put(v2, true))
        assertEquals(v2.toList(), rx.files["d/texto/t.txt"]!!.toList())
        assertEquals(listOf(v1.toList()), rx.archive.map { it.toList() }) // the old version is kept
        rx.requests = 0
        assertEquals(200 to sha(v2), put(v2, true)) // already the newest: HEAD answers, nothing sent
        assertEquals(1, rx.requests); assertEquals(1, rx.archive.size)
    }

    // --- a text of the phone is always a replacement (the sync builds its jobs with replace = true, see textJob); a conflict of an audio stays one ---

    private fun text(b: String, replace: Boolean = false) = Job("t:k", "texto/k.txt", replace) { ByteArrayInputStream(b.toByteArray()) }

    /** A text receipt vouches for the bytes it confirmed, not for the name: a rewritten text is sent again with no marker written anywhere. */
    @Test fun aTextReceiptCountsOnlyForTheBytesItConfirmed() {
        val rx = FakeReceiver(Random(1)); val up = MapStore()
        assertEquals("ok", pass(listOf(text("v1")), up, rx)!!.last)
        rx.requests = 0
        pass(listOf(text("v1")), up, rx)
        assertEquals(0, rx.requests) // same bytes as confirmed: not even a HEAD
        assertEquals("ok", pass(listOf(text("v2", replace = true)), up, rx)!!.last) // the phone rewrote it (a copy of v1 is in texto/old)
        assertTrue(up["t:k"]!!.startsWith("ok:" + sha("v2".toByteArray())))
        assertEquals(listOf("v1"), rx.archive.map { String(it) })
        up["t:k"] = "replace 7" // a 1.9.x marker: just a pending receipt now
        assertEquals("ok", pass(listOf(text("v3", replace = true)), up, rx)!!.last)
        assertEquals(listOf("v1", "v2"), rx.archive.map { String(it) })
    }

    @Test fun aJobThatDoesNotReplaceStaysAConflict() {
        val rx = FakeReceiver(Random(1)); val up = MapStore()
        rx.files["phone-a1b2c3/texto/k.txt"] = "other".toByteArray()
        assertEquals("ok", pass(listOf(text("mine")), up, rx)!!.last)
        assertEquals("conflict:" + sha("mine".toByteArray()), up["t:k"])
        rx.requests = 0
        pass(listOf(text("mine")), up, rx)
        assertEquals(0, rx.requests) // never retried
        assertTrue(rx.archive.isEmpty())
    }

    @Test fun aConflictOnATextHealsOnTheNextPassAndTheServersTextIsKept() {
        val rx = FakeReceiver(Random(1)); val up = MapStore()
        rx.files["phone-a1b2c3/texto/k.txt"] = "old server text".toByteArray()
        up["t:k"] = "conflict:" + sha("new".toByteArray()) // what 1.9.0 and a server that transcribed first left behind
        assertEquals("ok", pass(listOf(text("new", replace = true)), up, rx)!!.last)
        assertTrue(up["t:k"]!!.startsWith("ok:" + sha("new".toByteArray())))
        assertEquals(listOf("old server text"), rx.archive.map { String(it) })
    }

    @Test fun smallFileIsOnePutAndLargeIsParts() {
        val rx = FakeReceiver(Random(1))
        val small = Random(2).nextBytes(100)
        val big = Random(3).nextBytes(450)
        val ds = digest({ ByteArrayInputStream(small) }, PART)
        assertEquals(200 to sha(small), upload(rx, "audio/a.m4a", "d", ds, { ByteArrayInputStream(small) }, PART, FROM))
        assertEquals(2, rx.requests) // HEAD, then one PUT: no parts
        rx.requests = 0
        val d = digest({ ByteArrayInputStream(big) }, PART)
        assertEquals(200 to sha(big), upload(rx, "audio/b.m4a", "d", d, { ByteArrayInputStream(big) }, PART, FROM))
        assertEquals(1 + 8, rx.requests) // HEAD + 8 parts of 64 (the last is 2 bytes)
        assertTrue(rx.staging.isEmpty()); assertEquals(1, rx.published["d/audio/b.m4a"])
        rx.requests = 0
        assertEquals(200 to sha(big), upload(rx, "audio/b.m4a", "d", d, { ByteArrayInputStream(big) }, PART, FROM)) // already there: HEAD answers, no body sent
        assertEquals(1, rx.requests)
        assertEquals(1, rx.published["d/audio/b.m4a"])
    }

    @Test fun interruptedPartsResumeWithoutResendingWhatIsStored() {
        val rx = FakeReceiver(Random(1))
        val big = Random(3).nextBytes(450)
        val d = digest({ ByteArrayInputStream(big) }, PART)
        var sent = 0
        val flaky = Wire { r -> if (r.method == "PUT" && ++sent == 4) throw IOException("cut") else rx.send(r) } // 3 parts arrive, the 4th is cut
        runCatching { upload(flaky, "audio/b.m4a", "d", d, { ByteArrayInputStream(big) }, PART, FROM) }
        assertEquals(3, rx.staging.values.single().size)
        rx.requests = 0
        assertEquals(200 to sha(big), upload(rx, "audio/b.m4a", "d", d, { ByteArrayInputStream(big) }, PART, FROM))
        assertEquals(1 + 5, rx.requests) // HEAD + the 5 missing parts, not 8
        assertEquals(sha(big), sha(rx.files.getValue("d/audio/b.m4a")))
    }

    @Test fun everyPartStoredButNotAssembledIsFinishedByTheLastPart() {
        val rx = FakeReceiver(Random(1))
        val big = Random(3).nextBytes(200)
        val d = digest({ ByteArrayInputStream(big) }, PART)
        var n = 0
        // the answer to the completing part is lost: everything is stored and assembled on the receiver, the phone saw nothing
        val lost = Wire { r -> rx.send(r).also { if (r.method == "PUT" && ++n == d.parts.size) throw IOException("answer lost") } }
        assertTrue(runCatching { upload(lost, "audio/b.m4a", "d", d, { ByteArrayInputStream(big) }, PART, FROM) }.isFailure)
        assertEquals(200 to sha(big), upload(rx, "audio/b.m4a", "d", d, { ByteArrayInputStream(big) }, PART, FROM)) // HEAD finds the file
        // the receiver kept every part but never assembled (it restarted at the wrong moment): the last part is sent again and assembles
        val rx2 = FakeReceiver(Random(1))
        for (i in 0 until d.parts.size - 1) rx2.send(Req("PUT", "audio/b.m4a", mapOf("X-Sha256" to d.sha, "X-Device" to "d", "X-Part" to "$i", "X-Parts" to "${d.parts.size}", "X-Part-Sha256" to d.parts[i]), { ByteArrayInputStream(big) }, i * PART, PART))
        rx2.requests = 0
        assertEquals(200 to sha(big), upload(rx2, "audio/b.m4a", "d", d, { ByteArrayInputStream(big) }, PART, FROM))
        assertEquals(2, rx2.requests) // HEAD + only the missing last part
        // every part is staged and the file is not there (the receiver died while assembling): the last part is sent once more to finish it
        val rx3 = FakeReceiver(Random(1))
        rx3.staging["d/audio/b.m4a" + d.sha] = d.parts.indices.associateWith { big.copyOfRange((it * PART).toInt(), minOf(big.size, ((it + 1) * PART).toInt())) }.toMutableMap()
        assertEquals(200 to sha(big), upload(rx3, "audio/b.m4a", "d", d, { ByteArrayInputStream(big) }, PART, FROM))
        assertEquals(2, rx3.requests) // HEAD + the last part, the other parts are not sent again
    }

    @Test fun reinstalledPhoneSendsNothingTheServerAlreadyHolds() {
        val rx = FakeReceiver(Random(1))
        val a = Random(1).nextBytes(50); val big = Random(3).nextBytes(300)
        val first = MapStore()
        pass(listOf(job("a", a), job("b", big)), first, rx, "phone") // before the reinstall
        assertEquals(1, rx.published["phone/audio/a.m4a"])
        rx.requests = 0
        val fresh = MapStore() // after it: no receipts, the same device folder (ANDROID_ID), the same bytes read back from the old files
        val end = pass(listOf(job("a", a), job("b", big)), fresh, rx, "phone")!!
        assertEquals("ok", end.last)
        assertEquals(2, rx.requests) // one HEAD per file, no body, no part
        assertEquals(sha(a), confirmed(fresh["a"], url)); assertEquals(sha(big), confirmed(fresh["b"], url))
        assertEquals(1, rx.published["phone/audio/a.m4a"]); assertEquals(1, rx.published["phone/audio/b.m4a"])
    }

    @Test fun conflictTokenAndReceiptsInOnePass() {
        val rx = FakeReceiver(Random(1))
        val a = Random(1).nextBytes(50); val other = Random(2).nextBytes(50); val big = Random(3).nextBytes(300)
        rx.files["phone/audio/a.m4a"] = other // the receiver holds other bytes under this name
        val up = MapStore()
        val end = pass(listOf(job("a", a), job("b", big)), up, rx, "phone")!!
        assertEquals("ok", end.last); assertFalse(end.retry)
        assertEquals("conflict:" + sha(a), up["a"]) // our own bytes' hash: kept, never retried, never overwritten
        assertEquals(sha(big), confirmed(up["b"], url)); assertTrue(confirmedAt(up["b"], url)!! > 0)
        rx.requests = 0
        pass(listOf(job("a", a), job("b", big)), up, rx, "phone")
        assertEquals(0, rx.requests) // nothing confirmed or conflicting is sent again
        rx.tokenOk = false
        val bad = pass(listOf(job("c", a)), up, rx, "phone")!!
        assertEquals("token", bad.last); assertFalse(bad.retry); assertNull(up["c"])
    }

    @Test fun aHeadAnswerWithoutTheHashIsNotAConflict() {
        val a = Random(1).nextBytes(50)
        val up = MapStore()
        val end = pass(listOf(job("a", a)), up, Wire { r -> check(r.method == "HEAD"); Reply(200, "") }, "phone")!! // a proxy that dropped X-Sha256
        assertTrue(end.retry); assertTrue(up["a"]!!.startsWith("err:"))
    }

    @Test fun stoppedPassRecordsNothingMore() {
        val up = MapStore()
        assertNull(runPass(listOf(job("a", ByteArray(5) { 1 })), up, url, FakeReceiver(Random(1)), "d", stopped = { true }))
        assertNull(up["a"])
    }

    /**
     * Random lives of a phone: files appear, requests fail in every way, receipts and staging get lost, the token is wrong for a while.
     * Always: a receipt means the receiver holds those exact bytes; nothing is stored twice or replaced. Once the faults stop: every file
     * is on the receiver with the same sha256, exactly one publication each, a receipt for each, no leftovers.
     */
    @Test fun everyFileEndsOnTheReceiverOnceWhateverHappens() {
        for (seed in 1L..4000L) {
            val rng = Random(seed)
            val rx = FakeReceiver(rng, chaos = true)
            val up = MapStore()
            val local = linkedMapOf<String, ByteArray>()
            val dev = "phone-${rng.nextInt(3)}"
            fun jobs() = local.map { (n, b) -> job(n, b) }
            fun addFile() { local["f${local.size}"] = rng.nextBytes(1 + rng.nextInt(450)) }
            fun invariants(where: String) {
                for ((n, b) in local) {
                    val sh = confirmed(up[n], url) ?: continue
                    assertEquals("seed=$seed $where: receipt for $n without those bytes on the receiver", sh, rx.files["$dev/audio/$n.m4a"]?.let(::sha))
                    assertEquals("seed=$seed $where: the receipt is not our hash", sha(b), sh)
                }
                for ((k, c) in rx.published) assertEquals("seed=$seed $where: $k published $c times", 1, c)
            }
            addFile()
            repeat(3 + rng.nextInt(12)) {
                when (rng.nextInt(6)) {
                    0 -> addFile()
                    1 -> up.m.keys.firstOrNull { rng.nextBoolean() }?.let { up.m.remove(it) } // preferences lost
                    2 -> rx.sweep()
                    3 -> rx.tokenOk = rng.nextInt(3) > 0
                }
                pass(jobs(), up, rx, dev)
                invariants("mid-run")
            }
            rx.chaos = false; rx.tokenOk = true
            repeat(2) { pass(jobs(), up, rx, dev) }
            invariants("end")
            for ((n, b) in local) {
                assertEquals("seed=$seed: $n not on the receiver", sha(b), rx.files["$dev/audio/$n.m4a"]?.let(::sha))
                assertEquals("seed=$seed: $n receipt", sha(b), confirmed(up[n], url))
                assertEquals("seed=$seed: $n published", 1, rx.published["$dev/audio/$n.m4a"])
            }
            assertTrue("seed=$seed: staging left over", rx.staging.isEmpty())
        }
    }
}
