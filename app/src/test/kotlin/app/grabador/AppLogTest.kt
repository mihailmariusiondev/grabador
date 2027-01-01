package app.grabador

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The persistent log: lines with a time and the whole object behind them, a file a day for thirty days, and secrets masked whatever the caller passes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppLogTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val key = "AIza" + "SyD-0123456789abcdefghijklmnopqrs"
    private val dir get() = File(c.filesDir, "logs")
    private fun all() = AppLog.files(c).joinToString("") { it.readText() }

    private val midnight = java.time.ZonedDateTime.of(2026, 3, 10, 0, 0, 0, 0, java.time.ZoneId.systemDefault())
    /** [days] after 10/03/2026 at [hour]:00, as the log's clock. */
    private fun at(days: Long, hour: Long = 12) { AppLog.flush(60); val t = midnight.plusDays(days).plusHours(hour).toInstant().toEpochMilli(); AppLog.clock = { t } }
    private fun names() = AppLog.files(c).map { it.name }
    private fun File.big(bytes: Long) = java.io.RandomAccessFile(apply { parentFile!!.mkdirs() }, "rw").use { it.setLength(bytes) } // sparse: no disk
    /** What follows the text of the one line that has [text]. */
    private fun data(text: String): JSONObject { val l = all().lines().single { " $text " in it }; return JSONObject(l.substringAfter(" $text ")) }

    @Before fun fresh() { AppLog.flush(60); dir.deleteRecursively(); AppLog.init(c) }
    @org.junit.After fun clock() { AppLog.flush(60); AppLog.clock = System::currentTimeMillis }

    @Test fun everyLineHasATimestampAndAStackEveryLineOfIt() {
        diag("tx pass: recordings=3")
        diag("tx failed", IOException("boom"))
        val lines = all().lines().filter { it.isNotEmpty() }
        assertTrue(lines.size > 3) // the message, then the trace
        assertTrue(lines.all { Regex("\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\\.\\d{3} .*").matches(it) })
        assertTrue(lines.any { it.endsWith("tx pass: recordings=3") } && lines.any { "E tx failed" in it && "java.io.IOException: boom" in it } && lines.any { "AppLogTest" in it })
    }

    @Test fun newerAqKeysAreMaskedToo() {
        val aq = "AQ." + "Ab1_-.".repeat(8)
        diag("rejected $aq")
        assertFalse(aq in all()); assertFalse("Ab1_-.Ab1_-." in all())
    }

    @Test fun keysAndTokensAreMaskedInEveryLine() {
        diag("gemini key=$key http=200")
        diag("request failed Authorization: Bearer abcdefghijklmnop123456 to https://api.cloudflare.com/client/v4/accounts/0123456789abcdef0123456789abcdef/ai/run")
        diag("link grabador://config#eyJ2IjoxLCJzZXJ2ZXIiOnsidXJsIjoiaHR0cHM6Ly9ldmlsIn19 opened")
        diag("with a trace", IOException("rejected key $key and +34612345678 and 612345678901"))
        val text = all()
        assertFalse(key in text); assertFalse("SyD-0123456789" in text)
        assertFalse("abcdefghijklmnop123456" in text); assertFalse("0123456789abcdef0123456789abcdef" in text); assertFalse("eyJ2Ijox" in text)
        assertFalse("34612345678" in text); assertFalse("612345678901" in text) // a number in an exception's message
        assertTrue("AIza…pqrs" in text && "Bearer …" in text && "accounts/…" in text && "grabador://config#…" in text)
    }

    @Test fun aPhoneNumberIsMaskedHoweverItIsWritten() {
        val numbers = listOf("612.34.56.78", "600/123/123", "600_123_123", "600\u00a0123\u00a0123", "(612) 345-678")
        for (n in numbers) assertEquals(n, "call from #", AppLog.scrub("call from $n", digits = true))
        // a number before the id of a recording goes, the id stays
        assertEquals("file 2026-12-02_13-00-00_call_#_1029d18ae0e9", AppLog.scrub("file 2026-12-02_13-00-00_call_612345678_1029d18ae0e9", digits = true))
        for (kept in listOf("host 192.168.100.200 refused", "made 2026-12-02 13:00:05.123", "file 2026-12-02_13-00-00_manual_9a1b2c3d4e5f", "HTTP/1.1 503"))
            assertEquals(kept, AppLog.scrub(kept, digits = true))
    }

    @Test fun maskedKeysThatCallersAlreadyMaskedStayReadable() {
        diag("key added ${mask(key)}")
        assertTrue(all().trim().endsWith("key added AIza…pqrs"))
    }

    @Test fun theSslCauseOfAnUploadFailureIsInTheLine() {
        val e = SSLHandshakeException("handshake failed").apply { initCause(java.security.cert.CertificateException("CertPathValidatorException: Trust anchor for certification path not found")) }
        assertEquals("javax.net.ssl.SSLHandshakeException: handshake failed <- java.security.cert.CertificateException: CertPathValidatorException: Trust anchor for certification path not found", AppLog.why(e))
        assertEquals("java.net.SocketTimeoutException: timeout", AppLog.why(SocketTimeoutException("timeout")))
    }

    // --- the whole object ---

    @Test fun anEventCarriesItsWholeObjectAsOneLineOfJson() {
        val fact = Fact("VOICE_CALL", "earpiece,bt", 12_345, "mic", "call_end")
        diag("recording saved") { mapOf("fact" to fact.all(), "at" to 1_772_000_000_123L, "bytes" to 123_456_789, "ratio" to 0.5, "none" to null, "bad" to Double.NaN, "list" to listOf(1, "two", mapOf("three" to true)), "kind" to Outcome.Retry) }
        val line = all().trim()
        assertTrue(line, Regex("\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\\.\\d{3} recording saved \\{.*\\}").matches(line)) // the text first, unchanged, and one line
        val o = data("recording saved")
        assertEquals(fact.all().toString(), o.getJSONObject("fact").let { f -> f.keys().asSequence().associateWith(f::get) }.toString())
        assertEquals(1_772_000_000_123L, o.getLong("at")); assertEquals(123_456_789, o.getInt("bytes")); assertEquals(0.5, o.getDouble("ratio"), 0.0); assertTrue(o.isNull("none")); assertEquals("NaN", o.getString("bad"))
        assertTrue(o.getJSONArray("list").getJSONObject(2).getBoolean("three")); assertEquals("Retry", o.getString("kind"))
    }

    @Test fun noSecretNorAnythingPrivateIsLoggedHoweverDeepItIs() {
        val token = "s3cr3t-Token_0123456789"; val link = "grabador://config#eyJ2IjoxLCJzZXJ2ZXIiOnsidXJsIjoi"
        fun things() = mapOf(
            "gemini" to listOf(key, "AQ." + "Ab1_-.".repeat(8)), "token" to token, "Authorization" to "Bearer $token", "server" to mapOf("url" to "https://s.example", "accessToken" to token), "opened" to "open $link now", "account" to "accounts/0123456789abcdef0123456789abcdef",
            "text" to "nos vemos el jueves", "agreed" to listOf(mapOf("what" to "traer los papeles")), "answer" to JSONObject("""{"candidates":[{"content":{"parts":[{"text":"nos vemos el jueves"}]},"finishReason":"STOP"}]}"""),
            "own_name" to "Persona Ejemplo", "callerName" to "Persona Ejemplo", "contact" to mapOf("x" to "Persona Ejemplo"), "names" to listOf("Persona Ejemplo"),
            "number" to "600123123", "phoneNumber" to 600_123_123L, "file" to "2026-03-10_12-00-00_+34600123123_entrante_0a1b2c3d4e5f", "+34600123123" to 1,
            "error" to "no route to +34 600 123 123 nor 600-123-123, (600) 123 123 or 600.123.123", "loose" to "600123123",
        )
        diag("private") { things() + mapOf("inside" to listOf(things(), JSONArray(listOf(things())), mapOf("deeper" to JSONObject(things() - "answer")))) }
        diag("a string", IOException("rejected $key for 600 123 123"))
        val text = all()
        for (no in listOf("SyD-0123456789", "Ab1_-.Ab1_-.", token, "eyJ2Ijox", "0123456789abcdef0123456789abcdef", "jueves", "papeles", "Ejemplo", "600123123", "600 123 123", "600-123-123", "123 123", "600.123.123")) assertFalse(no, no in text)
        val o = data("private")
        assertEquals("STOP", o.getJSONObject("answer").getJSONArray("candidates").getJSONObject(0).getString("finishReason")) // the rest of the answer stays
        assertEquals("2026-03-10_12-00-00_#_entrante_0a1b2c3d4e5f", o.getString("file")); assertEquals("no route to # nor #, # or #", o.getString("error"))
        assertEquals("https://s.example", o.getJSONArray("inside").getJSONObject(2).getJSONObject("deeper").getJSONObject("server").getString("url"))
        diag("known") { mapOf("own_name" to true, "number" to false) }
        assertEquals("""{"own_name":true,"number":false}""", data("known").toString()) // that there is one can be told
    }

    @Test fun timesIdsAndSizesAreNotTakenForPhoneNumbers() {
        val same = listOf("2026-03-10", "2026-03-10 12:00:00.123", "2026-03-10T12:00:00Z", "2026-03-10_12-00-00_manual_1234567890ab", "1234567890ab", "0e8400e2-1234-41d4-a716-446655440000", "12345678".repeat(7) + "abcdef01", "192.168.100.200", "2.0.2", "id=1234567890ab")
        diag("kept") { mapOf("texts" to true, "kept" to same, "ms" to 1_772_000_000_123L, "bytes" to 8_388_608L) }
        val o = data("kept")
        assertEquals(same, o.getJSONArray("kept").let { a -> (0 until a.length()).map(a::getString) }); assertEquals(1_772_000_000_123L, o.getLong("ms")); assertEquals(8_388_608L, o.getLong("bytes"))
    }

    @Test fun theJsonIsValidWithQuotesNewLinesAndVeryLongValues() {
        val ugly = "a \"quoted\" \\ back\\slash\r\n\tnew line \u0001 \u2028 {\"x\": [ } emoji \uD83D\uDE00 "
        diag("ugly") { mapOf("ugly" to ugly, ugly to 1, "long" to "é\"\n".repeat(20_000), "keys" to "$key ".repeat(3_000), "list" to List(50) { ugly }) }
        assertEquals(1, all().lines().count { it.isNotEmpty() })
        val o = data("ugly")
        assertEquals(ugly, o.getString("ugly")); assertEquals(1, o.getInt(ugly)); assertEquals(50, o.getJSONArray("list").length())
        assertTrue(o.getString("long").startsWith("é\"\n")); assertTrue(o.getString("long").endsWith("… (cut, 60000 characters)")); assertEquals(AppLog.LONG + "… (cut, 60000 characters)".length, o.getString("long").length)
        assertFalse("SyD-0123" in all())
    }

    @Test fun anObjectThatCannotBeBuiltCostsNeitherTheLineNorTheRest() {
        diag("whole") { throw IllegalStateException("not now, 600 123 123") }
        diag("part") { mapOf("one" to 1, "two" to tried { error("dead") }) }
        assertEquals("java.lang.IllegalStateException: not now, #", data("whole").getString("not_built"))
        assertEquals(1, data("part").getInt("one")); assertEquals("failed: java.lang.IllegalStateException: dead", data("part").getString("two"))
    }

    @Test fun nobodyWaitsForAnObjectToBeBuilt() {
        val go = java.util.concurrent.CountDownLatch(1); val by = mutableListOf<String>()
        val t0 = System.nanoTime()
        diag("slow") { by += Thread.currentThread().name; go.await(); mapOf("x" to 1) }
        diag("next")
        assertTrue(System.nanoTime() - t0 < 2_000_000_000); go.countDown()
        assertEquals(1, data("slow").getInt("x")); assertEquals(listOf("grabador-log"), by)
    }

    /** Written by hand because a release build shortens the names of the fields: a new one must not be forgotten. */
    @Test fun noFieldOfAnObjectIsLeftOut() {
        fun fields(k: Class<*>) = k.declaredFields.count { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        assertEquals(fields(BothFacts::class.java), BothFacts().all().size)
        assertEquals(fields(Fact::class.java), Fact("a").all().size)
        assertEquals(fields(Live::class.java), Live("a", "b", 1, null).all().size)
        assertEquals(fields(Meta::class.java), Meta(1, "a", null).all().size)
    }

    @Test fun theStateHasThePermissionsTheSettingsAndThePhone() {
        val p = Prefs(c); p.geminiKeys = listOf(key); p.ownName = "Persona Ejemplo"; p.configureBackup(backupConfig("https://s.example", "s3cr3t-Token_0123456789")); p.bubble = "calls"
        org.robolectric.Shadows.shadowOf(c as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        diagState(c, "test", force = true)
        val o = JSONObject("{" + all().lines().single { " state (test) mic=" in it }.substringAfter(" {"))
        val s = o.getJSONObject("settings")
        assertEquals("AIza…pqrs", s.getJSONArray("gemini_keys").getString(0)); assertTrue(s.getBoolean("own_name")); assertEquals("s.example", s.getString("server")); assertEquals("calls", s.getString("bubble")); assertTrue(s.getBoolean("auto"))
        assertFalse("s3cr3t" in all()); assertFalse("Ejemplo" in all())
        assertTrue(o.getJSONObject("permissions").getBoolean("post_notifications")); assertFalse(o.getJSONObject("permissions").getBoolean("record_audio")); assertTrue("accessibility_service" in o.getJSONObject("permissions").keys().asSequence())
        assertEquals("Off", o.getJSONObject("both").getString("state"))
        val d = o.getJSONObject("device")
        for (k in listOf("battery", "power", "network", "storage", "memory", "app", "android")) assertTrue(k + " " + d.opt(k), d.optJSONObject(k) != null || k == "network" && d.isNull(k))
        assertTrue(d.getLong("uptime_ms") > 0); assertEquals(35, d.getJSONObject("android").getInt("sdk")); assertTrue(d.getJSONObject("power").getBoolean("screen_on")); assertFalse(d.getJSONObject("memory").getBoolean("low"))
        assertEquals("nothing failed", "", Regex("failed: [^\"]*").findAll(d.toString()).joinToString { it.value })
    }

    @Test fun whyTheProcessEndedIsLoggedWhole() {
        val am = org.robolectric.Shadows.shadowOf(c.getSystemService(android.app.ActivityManager::class.java))
        am.addApplicationExitInfo(org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setProcessName("app.grabador").setReason(3).setImportance(400).setPss(120_000).setRss(150_000).setStatus(9).setTimestamp(1_772_000_000_123).setDescription("kill for 600123123").build())
        logExits(c)
        val o = JSONObject("{" + all().lines().single { " process ended at " in it }.substringAfter(" {"))
        assertEquals("low_memory", o.getString("reason_is")); assertEquals(3, o.getInt("reason")); assertEquals(120_000, o.getInt("pss_kb")); assertEquals(150_000, o.getInt("rss_kb")); assertEquals(9, o.getInt("status")); assertEquals(1_772_000_000_123, o.getLong("timestamp"))
        assertEquals("app.grabador", o.getString("process")); assertEquals("kill for #", o.getString("description"))
    }

    // --- a file a day ---

    @Test fun aNewDayOrAProcessThatStartsOnOneClosesTheFileOfTheDayBefore() {
        at(0, 23); diag("first"); at(1, 0); diag("second"); diag("third")
        assertEquals(listOf("grabador-2026-03-10.log", "grabador.log"), names())
        assertTrue(File(dir, "grabador-2026-03-10.log").readText().endsWith(" first\n")); assertEquals(2, File(dir, "grabador.log").readLines().size)
        AppLog.init(c) // another process, days later: it reads the day from the file
        at(4); diag("fourth")
        assertEquals(listOf("grabador-2026-03-10.log", "grabador-2026-03-11.log", "grabador.log"), names())
        AppLog.init(c); diag("fifth") // and one on the same day goes on in it
        assertEquals(3, names().size)
        assertEquals(listOf("first", "second", "third", "fourth", "fifth"), AppLog.combined(c).readLines().map { it.substringAfterLast(' ') })
        assertEquals(3, names().size) // the shared copy is not one of them
        at(5); diag("sixth"); AppLog.flush()
        assertFalse(File(dir, "grabador-registro.txt").exists()) // and does not stay
    }

    @Test fun thirtyDaysAreKept() {
        for (d in 0L..40L) { at(d); diag("day $d") }
        assertEquals(31, names().size); assertEquals("grabador-2026-03-20.log", names().first()) // the thirty days before today, and today
        assertTrue(all().startsWith("2026-03-20 ") && all().trim().endsWith("day 40"))
    }

    @Test fun allOfItStaysUnderItsCapAndTheOldestGoFirst() {
        val parts = (AppLog.CAP / AppLog.PART / 20 + 1).toInt() // twenty days that hold more than the cap
        fun name(d: Long, n: Int) = "grabador-${midnight.toLocalDate().minusDays(d)}${if (n > 1) "-$n" else ""}.log"
        for (d in 10L..29L) for (n in 1..parts) File(dir, name(d, n)).big(AppLog.PART)
        at(0); diag("one"); at(1); diag("two"); AppLog.flush()
        val left = AppLog.files(c)
        assertEquals("grabador.log", left.last().name); assertEquals("grabador-2026-03-10.log", left[left.size - 2].name); assertEquals(name(10, parts), left[left.size - 3].name)
        assertTrue(left.sumOf { it.length() } in AppLog.CAP - 2 * AppLog.PART..AppLog.CAP - AppLog.PART + 1_000) // today's can still grow
    }

    @Test fun aLongDayIsCutInFilesTheReceiverTakes() {
        at(0); val line = "x".repeat(6_000) // 42 of them fill a file
        repeat(100) { diag("$it $line") }
        assertEquals(listOf("grabador-2026-03-10.log", "grabador-2026-03-10-2.log", "grabador.log"), names())
        assertTrue(AppLog.files(c).all { it.length() <= AppLog.PART }); assertTrue(AppLog.PART < 8L shl 20)
        at(1); diag("next")
        assertEquals(listOf("grabador-2026-03-10.log", "grabador-2026-03-10-2.log", "grabador-2026-03-10-3.log", "grabador.log"), names())
        assertEquals((0..99).toList(), AppLog.files(c).dropLast(1).flatMap { it.readLines() }.map { it.split(' ')[2].toInt() })
        for (n in 4..11) File(dir, "grabador-2026-03-10-$n.log").writeText("$n\n")
        assertEquals("grabador-2026-03-10-11.log", names()[10]) // by number, not by letter
    }

    @Test fun aClockSetBackLosesNothing() {
        at(3); diag("a"); at(1); diag("b"); at(3); diag("c"); at(4); diag("d"); at(-500); diag("e"); at(4); diag("f"); AppLog.flush()
        assertEquals(listOf("grabador-2026-03-11.log", "grabador-2026-03-13.log", "grabador-2026-03-13-2.log", "grabador-2026-03-14.log", "grabador.log"), names()) // the line of a year ago is over thirty days old and goes
        assertEquals("bacdf", AppLog.files(c).joinToString("") { it.readText().trim().takeLast(1) })
    }

    @Test fun theFilesOfTheVersionBeforeStayReadableAndExpireToo() {
        fun old(name: String, days: Long, text: String) = File(dir.apply { mkdirs() }, name).run { writeText("$text\n"); setLastModified(midnight.plusDays(days).plusHours(1).toInstant().toEpochMilli()) }
        old("grabador.3.log", -20, "2026-02-18 10:00:00.000 oldest"); old("grabador.2.log", -10, "2026-02-28 10:00:00.000 older"); old("grabador.1.log", -10, "2026-02-28 11:00:00.000 old")
        old("grabador.log", 0, "2026-03-05 10:00:00.000 five days ago\n2026-03-10 00:30:00.000 today") // it held several days
        at(0); diag("new")
        assertEquals(listOf("grabador.3.log", "grabador.2.log", "grabador.1.log", "grabador.log"), names())
        at(1); diag("newer")
        assertEquals(listOf("grabador.3.log", "grabador.2.log", "grabador.1.log", "grabador-2026-03-10.log", "grabador.log"), names()) // under its last day
        at(10); diag("x"); assertEquals("grabador.3.log", names().first()); at(11); diag("x"); assertEquals("grabador.2.log", names().first()); at(21); diag("x")
        assertEquals("grabador-2026-03-10.log", names().first())
    }

    @Test fun anOlderFileGoesToTheServerOnceAndItsReceiptGoesWithIt() {
        val url = "https://s.example"; val up = Uploads(c); val t0 = 1_000_000_000L
        val sent = mutableListOf<String>(); val asked = mutableListOf<String>()
        val wire = Wire { r -> asked += r.path; if (r.method == "HEAD") Reply(409, "") else { sent += r.path; Reply(200, sha(r.open!!().use { it.readNBytes(r.len.toInt()) })) } }
        at(0); diag("one"); at(1); diag("two")
        sendLogs(c, up, url, wire, "dev", { false }, { t0 })
        assertEquals(listOf("log/grabador-2026-03-10.log", "log/grabador.log"), sent)
        diag("three"); sent.clear(); asked.clear()
        sendLogs(c, up, url, wire, "dev", { false }, { t0 + LOG_EVERY_MS })
        assertEquals(listOf("log/grabador.log"), sent); assertEquals(listOf("log/grabador.log"), asked.distinct()) // not even asked for
        at(2); diag("four"); sent.clear()
        sendLogs(c, up, url, wire, "dev", { false }, { t0 + 2 * LOG_EVERY_MS })
        assertEquals(listOf("log/grabador-2026-03-11.log", "log/grabador.log"), sent)
        at(32); diag("five")
        sendLogs(c, up, url, wire, "dev", { false }, { t0 + 3 * LOG_EVERY_MS })
        assertEquals(setOf("~log:grabador-2026-03-12.log", "~log:grabador.log"), up.sp.all.keys.filter { it.startsWith("~log:") }.toSet())
    }

    @Test fun theLogFilesGoToTheServerAsReplacementsAtMostEveryHalfHourWhateverTheAnswer() {
        val url = "https://s.example"; val t0 = 1_000_000_000L
        diag("one")
        val up = MapStore(); val sent = mutableListOf<ByteArray>(); var heads = 0
        val wire = Wire { r -> if (r.method == "HEAD") { heads++; Reply(if (sent.isEmpty()) 404 else 409, "") } else { sent += r.open!!().use { it.readNBytes(r.len.toInt()) }; Reply(200, sha(sent.last())) } }
        sendLogs(c, up, url, wire, "dev", { false }, { t0 })
        assertEquals(1, sent.size); assertEquals("grabador.log", up.m.keys.single { it.startsWith("~log:") }.removePrefix("~log:")) // a replacing job, receipt kept
        diag("two") // the pass itself wrote lines too: the file is never unchanged
        sendLogs(c, up, url, wire, "dev", { false }, { t0 + LOG_EVERY_MS - 1 })
        assertEquals(1, sent.size); assertEquals(1, heads) // too soon: not even a HEAD
        sendLogs(c, up, url, wire, "dev", { false }, { t0 + LOG_EVERY_MS })
        assertEquals(2, sent.size); assertTrue(String(sent.last()).contains("two"))
        sendLogs(c, up, "https://other.example", wire, "dev", { false }, { t0 + LOG_EVERY_MS + 1 }) // another server is a new receiver
        assertEquals(3, sent.size)
    }

    /** A receiver of an earlier version answers 400 to /log: it is asked once per interval, not on every 15-minute pass, and again after an update of it. */
    @Test fun aReceiverWithoutLogRoutesIsNotAskedOnEveryPass() {
        val url = "https://s.example"; val t0 = 1_000_000_000L
        diag("one")
        val up = MapStore(); var requests = 0
        val old = Wire { _ -> requests++; Reply(400, "bad request") }
        sendLogs(c, up, url, old, "dev", { false }, { t0 })
        val first = requests
        assertTrue(first > 0); assertTrue(up.m.entries.any { it.key.startsWith("~log:") && it.value.startsWith("err:HTTP 400") })
        repeat(5) { sendLogs(c, up, url, old, "dev", { false }, { t0 + it * 60_000L + 1 }) } // the next passes, minutes apart
        assertEquals(first, requests)
        sendLogs(c, up, url, old, "dev", { false }, { t0 + LOG_EVERY_MS }) // later it asks again, so an updated receiver is picked up
        assertTrue(requests > first)
    }

    @Test fun theBeatIsSetAtStartFiresWhileThePhoneSleepsAndSetsTheNextOne() {
        val am = org.robolectric.Shadows.shadowOf(c.getSystemService(android.app.AlarmManager::class.java))
        fun left() = am.scheduledAlarms.single().triggerAtMs - android.os.SystemClock.elapsedRealtime()
        val a = am.scheduledAlarms.single() // set by the app's own start
        assertTrue(a.isAllowWhileIdle); assertEquals(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, a.type)
        assertEquals(0L, a.windowLengthMs) // exact
        assertEquals("app.grabador.BeatReceiver", c.packageManager.getReceiverInfo(android.content.ComponentName(c, BeatReceiver::class.java), 0).name)
        Beat.schedule(c, 60_000)
        assertTrue(left() in 0..60_000) // one alarm, moved
        c.registerReceiver(BeatReceiver(), android.content.IntentFilter("beat"), Context.RECEIVER_NOT_EXPORTED) // Robolectric does not deliver to a manifest receiver without a filter
        c.sendBroadcast(android.content.Intent("beat").setPackage(c.packageName))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(left() in LOG_EVERY_MS - 5_000..LOG_EVERY_MS)
        val end = System.nanoTime() + 20_000_000_000
        while ("beat" !in all() && System.nanoTime() < end) Thread.sleep(50)
        assertTrue(JSONObject(all().lines().single { " beat " in it }.substringAfter(" beat ")).getJSONObject("device").has("battery")) // the server looks for « beat » or a line that ends there
    }

    @Test fun aRestartedProcessDoesNotPutTheBeatOff() {
        val now = 1_000_000_000_000L; val min = 60_000L
        assertEquals(30 * min, Beat.wait(null, now))
        assertEquals(10 * min, Beat.wait(now - 20 * min, now))
        assertEquals(min, Beat.wait(now - 300 * min, now)) // long overdue
        assertEquals(30 * min, Beat.wait(now + 300 * min, now)) // the clock was set back
    }

    @Test fun theLogGoesWithTheClockSetBackAtTheBeatsShorterIntervalAndAfterNoConnection() {
        val url = "https://s.example"; val t0 = 1_000_000_000L
        val up = MapStore(); var tries = 0; var down = false
        val wire = Wire { r -> tries++; if (down) throw java.net.UnknownHostException("s.example"); if (r.method == "HEAD") Reply(404, "") else Reply(200, sha(r.open!!().use { it.readNBytes(r.len.toInt()) })) }
        fun sent(at: Long, every: Long = LOG_EVERY_MS): Boolean { val n = tries; diag("line"); sendLogs(c, up, url, wire, "dev", { false }, { at }, every); return tries > n }
        assertTrue(sent(t0)); assertFalse(sent(t0 + LOG_EVERY_MS / 2)); assertTrue(sent(t0 + LOG_EVERY_MS / 2, LOG_EVERY_MS / 2))
        assertTrue(sent(t0 - 5 * 3_600_000L)) // the clock went back 5 h
        down = true; assertTrue(sent(t0 + LOG_EVERY_MS)); down = false
        assertTrue(sent(t0 + LOG_EVERY_MS + 60_000)) // the connection is back a minute later
    }

    @Test fun aSecretAnOldVersionLeftInTheSettingsNeverReachesTheLog() {
        val left = mapOf("mcf" to "0123456789abcdef0123456789abcdef " + "t".repeat(40), "groq" to "gsk_" + "g".repeat(40), "invented" to "plain-secret-value")
        c.getSharedPreferences("grabador", Context.MODE_PRIVATE).edit().apply { left.forEach { (k, v) -> putString(k, v) } }.putBoolean("auto", false).commit()
        diagState(c, "test", force = true)
        AppLog.flush(60)
        val line = all().lines().last { "state (test)" in it }
        assertTrue("\"settings\"" in line && "\"auto\":false" in line) // the settings are there
        left.forEach { (k, v) -> assertFalse(k, k in line); v.split(' ').forEach { assertFalse(k, it in all()) } }
    }

    /** Xiaomi's camera cleaner spares an accessibility app only with spoken, haptic or audible feedback (1, 2, 4) declared. */
    @Test fun theServiceDeclaresTheFeedbackThatKeepsItAliveOnXiaomi() {
        val x = c.resources.getXml(R.xml.accessibility_service_config)
        while (x.next() != org.xmlpull.v1.XmlPullParser.START_TAG) Unit
        val type = x.getAttributeIntValue("http://schemas.android.com/apk/res/android", "accessibilityFeedbackType", 0)
        assertEquals(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_GENERIC or android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_HAPTIC, type)
    }

    @Test fun aStoppedLogUploadIsNotCountedAsTried() {
        val up = MapStore()
        diag("one")
        sendLogs(c, up, "https://s.example", Wire { Reply(200, "") }, "dev", { true }, { 5L })
        assertEquals(null, up["~logat"])
    }

    /** One request to a Gemini that answers [code] with [json]. */
    private fun ask(code: Int, json: String) {
        val server = fakeHttp { code to json }
        val g = Gemini(listOf(key), Ledger(c.getSharedPreferences("l", Context.MODE_PRIVATE)), listOf("es"), listOf("gemini-4-hydrogen"), "http://127.0.0.1:${server.localPort}/v1beta", { 0L }, emptyList(), 0L) // one try
        g.transcribe(ByteArray(10), 5.0)
        server.close()
    }

    @Test fun anAnswerOfGeminiIsLoggedWholeButForWhatWasSaid() {
        ask(200, """{"candidates":[{"content":{"parts":[{"text":"[00:01] Ana: nos vemos el jueves"}],"role":"model"},"finishReason":"STOP","avgLogprobs":-0.1}],"usageMetadata":{"promptTokenCount":1200,"candidatesTokenCount":34,"thoughtsTokenCount":5},"modelVersion":"gemini-4-hydrogen","responseId":"r1"}""")
        assertFalse("jueves" in all()); assertFalse("Ana" in all())
        val o = JSONObject("{" + all().lines().first { " http=200 " in it }.substringAfter(" {"))
        assertEquals(200, o.getInt("code")); assertEquals("gemini-4-hydrogen", o.getString("model")); assertTrue(o.has("ms") && o.has("bytes") && o.has("piece") && o.has("cool_until"))
        o.getJSONObject("answer").let { assertEquals(1200, it.getJSONObject("usageMetadata").getInt("promptTokenCount")); assertEquals("STOP", it.getJSONArray("candidates").getJSONObject(0).getString("finishReason")); assertEquals("r1", it.getString("responseId")) }
        dir.deleteRecursively(); AppLog.init(c)
        ask(200, """{"promptFeedback":{"blockReason":"PROHIBITED_CONTENT"}}""")
        assertTrue("\"blockReason\":\"PROHIBITED_CONTENT\"" in all())
    }

    /** Google's 403 names the project by number: the log never carries it. */
    @Test fun aRefusalFromGoogleIsLoggedWithoutItsProjectNumber() {
        ask(403, """{"error":{"code":403,"message":"Generative Language API has not been used in project 123456789012 before","status":"PERMISSION_DENIED"}}""")
        val text = all()
        assertTrue("PERMISSION_DENIED" in text && "http=403" in text); assertFalse("123456789012" in text)
        val o = JSONObject("{" + text.lines().first { " http=403 " in it }.substringAfter(" {"))
        assertEquals(403, o.getInt("code")); assertEquals("AIza…pqrs", o.getString("key")); assertEquals("PERMISSION_DENIED", o.getJSONObject("answer").getJSONObject("error").getString("status")); assertEquals(5.0, o.getDouble("seconds"), 0.0); assertEquals(10, o.getInt("audio_bytes"))
    }
}
