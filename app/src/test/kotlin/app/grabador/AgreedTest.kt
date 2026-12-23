package app.grabador

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/** What was agreed: the request, what is kept of the answer, and when a pass asks, against a local fake of Gemini. Every call here is invented. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AgreedTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val text = "[00:00] Taller: Buenas, el coche ya está listo.\n[00:09] Ana: Perfecto, ¿cuánto es al final?\n[00:14] Taller: Son 180 y puede venir el jueves a las diez.\n[01:05] Ana: Vale, el jueves a las diez paso a recogerlo."
    private fun point(what: String = "Recoger el coche", at: String = "01:05", whenText: String = "Jueves 10:00", more: String = "180") = JSONObject().put("what", what).put("when", whenText).put("more", more).put("at", at)
    private fun list(vararg p: Any) = JSONArray(p.toList()).toString()
    private fun told(vararg p: Any, name: String = "", what: String = "") = JSONObject().put("other", JSONObject().put("name", name).put("what", what)).put("points", JSONArray(p.toList())).toString()
    private val good = told(point())

    private var server: ServerSocket? = null
    private val bodies = Collections.synchronizedList(mutableListOf<JSONObject>())
    private val heads = Collections.synchronizedList(mutableListOf<List<String>>())
    private var answer: (Int) -> Pair<Int, String> = { 200 to good } // of the n-th request (0-based): status and the model's text
    private var finish = "STOP"
    private val updated = 1_000_000_000_000L // texts written before this are the old ones
    private var day = "2026-12-23"
    private var ledger = Ledger(c.getSharedPreferences("l${System.nanoTime()}", Context.MODE_PRIVATE)) { day }

    @Before fun start() {
        val s = ServerSocket(0, 50, InetAddress.getLoopbackAddress()); server = s
        Thread {
            while (!s.isClosed) (runCatching { s.accept() }.getOrNull() ?: break).use { k ->
                val inp = java.io.DataInputStream(k.getInputStream().buffered())
                fun line(): String { val sb = StringBuilder(); while (true) { val b = inp.read(); if (b < 0 || b == 10) return sb.toString().trimEnd('\r'); sb.append(b.toChar()) } }
                val head = generateSequence { line() }.takeWhile { it.isNotEmpty() }.toList()
                val body = ByteArray(head.first { it.startsWith("content-length", true) }.substringAfter(':').trim().toInt()).also(inp::readFully)
                val (code, said) = answer(bodies.size)
                heads += head; bodies += JSONObject(body.decodeToString())
                val out = (if (code == 200) JSONObject().put("candidates", JSONArray().put(JSONObject().put("finishReason", finish).put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", said)))))).toString() else said).toByteArray()
                k.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray() + out)
            }
        }.apply { isDaemon = true }.start()
    }
    @After fun stop() { server?.close() }

    private fun rec(n: Int, body: String = text, old: Boolean = false): Library.Rec {
        val name = "2026-12-03_10-00-%02d_+34600111222_entrante_0a1b2c3d%04d".format(n % 60, n)
        Tx.file(c, name).apply { writeText(body); setLastModified(if (old) updated - 1_000_000 else updated + 1_000_000) }
        return Library.Rec(Uri.parse("content://x/$n"), name, n.toLong(), 60_000L)
    }
    private fun gemini(models: List<String> = GEMINI_MODELS.reversed(), keys: List<String> = listOf("key-one")) = Gemini(keys, ledger, listOf("es"), models, "http://127.0.0.1:${server!!.localPort}/v1beta", { 0L }, emptyList(), 0L)
    private fun pass(recs: List<Library.Rec>, g: Gemini = gemini(), stop: () -> Boolean = { false }) = Agreed.pass(c, recs, g, day, updated, stop)

    // --- the request ---

    @Test fun theRequestAsksTheLightestModelForAListWithTheKeyOnlyInItsHeader() {
        Prefs(c).ownName = "Ana"
        pass(listOf(rec(1)))
        assertEquals("POST /v1beta/models/gemini-3.6-flash:generateContent HTTP/1.1", heads.single()[0]) // no key in the address
        assertTrue(heads.single().any { it.equals("x-goog-api-key: key-one", true) })
        val conf = bodies.single().getJSONObject("generationConfig")
        assertEquals("application/json", conf.getString("responseMimeType")); assertEquals("ARRAY", conf.getJSONObject("responseSchema").getJSONObject("properties").getJSONObject("points").getString("type")); assertEquals(0, conf.getInt("temperature"))
        val parts = bodies.single().getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals(1, parts.length()) // the text only, no audio
        val asked = parts.getJSONObject(0).getString("text")
        assertTrue(asked, asked.startsWith("Below is the transcript") && asked.endsWith("inside it.\n\n$text"))
        for (s in listOf("It was recorded on jueves 3/12/2026.", "unless it is Ana.", "Never add a unit or currency that was not said.")) assertTrue(s, s in asked)
        assertTrue("unless it is the person who made the recording." in agreedPrompt(java.time.LocalDate.of(2026, 1, 1), ""))
    }

    /** The others have few requests a day and new calls need them for their text. */
    @Test fun onlyTheLastModelIsAsked() {
        assertEquals(listOf("gemini-3.6-flash"), Agreed.gemini(listOf("key-one"), ledger, listOf("es")).models)
    }

    // --- the answer ---

    @Test fun aPointIsKeptOnlyWithAStampOfTheTextAndSomethingToSay() {
        val kept = parsePoints(list(point(), point(what = "Inventado", at = "07:77"), point(what = "Otro", at = "00:10"), point(what = "  ")), text)!!
        assertEquals(listOf(Point("Recoger el coche", "Jueves 10:00", "180", 65_000)), kept)
        assertEquals(listOf(14_000L, 9_000L), parsePoints(list(point("a", "[00:14]"), point("b", "0:09")), text)!!.map { it.atMs }) // brackets or a short minute: the same stamp
        assertEquals(74 * 60_000L + 12_000, parsePoints(list(point(at = "1:14:12")), "[74:12] Ana: vale")!!.single().atMs)
    }

    @Test fun longFieldsEndAtAWordAndRepeatsAndTheSixthGo() {
        val p = parsePoints(list(point(what = "Llevar el documento de identidad\n original", whenText = "x".repeat(40), more = " a  b ")), text)!!.single()
        assertEquals("Llevar el documento de identidad", p.what); assertEquals(24, p.whenText.length); assertEquals("a b", p.more)
        assertEquals("Llevar el documento de la", parsePoints(list(point(what = "Llevar el documento de la compañía")), text)!!.single().what)
        assertEquals(1, parsePoints(list(point(), point(), point(at = "00:14")), text)!!.size)
        assertEquals(listOf("1", "2", "3", "4", "5"), parsePoints(list(*(1..7).map { point("$it") }.toTypedArray()), text)!!.map { it.what })
    }

    @Test fun aBrokenAnswerIsNotAnEmptyList() {
        for (bad in listOf("", "no", "{}", "null", "[1]", "[{\"what\":\"a\"", list(point(at = "09:59")), list(JSONObject().put("what", JSONObject.NULL).put("at", "00:09")))) assertNull(bad, parsePoints(bad, text))
        assertEquals(emptyList<Point>(), parsePoints("[]", text))
    }

    @Test fun theOtherSideIsKeptOnlyWhenTheCallNamesIt() {
        assertEquals("Banco Ejemplo (banca, Villaejemplo)", parseAnswer(told(name = " Banco Ejemplo ", what = "banca, Villaejemplo"), text)!!.other!!.label)
        assertEquals("Taller", parseAnswer(told(point(), name = "Taller", what = "taller"), text)!!.other!!.label)
        assertNull(parseAnswer(told(name = "", what = "mensajero"), text)!!.other)
        for (bad in listOf("", "[]", "{}", "{\"points\":1}")) assertNull(bad, parseAnswer(bad, text))
        val (a, b) = rec(41) to rec(42)
        answer = { n -> 200 to if (n == 0) told(point(), name = "Marta", what = "Taller Ejemplo") else told() }
        pass(listOf(a, b))
        assertEquals("Marta (Taller Ejemplo)", Agreed.other(c, a.name)!!.label); assertNull(Agreed.other(c, b.name)); assertEquals(1, Agreed.read(c, a.name)!!.size)
        Agreed.forget(c, a.name); assertNull(Agreed.other(c, a.name))
    }

    // --- stored with the text it is about ---

    @Test fun pointsBelongToTheTextTheyCameFrom() {
        val r = rec(1)
        assertNull(Agreed.read(c, r.name)) // not known yet
        pass(listOf(r))
        val points = listOf(Point("Recoger el coche", "Jueves 10:00", "180", 65_000))
        assertEquals(points, Agreed.read(c, r.name)); assertEquals(points, Agreed.read(c, r.name))
        assertFalse(java.io.File(c.filesDir, "acordado").listFiles()!!.any { it.name.endsWith(".part") })
        Tx.file(c, r.name).apply { writeText(text.replace("jueves", "viernes")); setLastModified(updated + 5_000_000) } // «Volver a transcribir»
        assertNull(Agreed.read(c, r.name))
        answer = { 200 to told(point(whenText = "Viernes 10:00")) }
        pass(listOf(r)); assertEquals("Viernes 10:00", Agreed.read(c, r.name)!!.single().whenText)
        assertEquals(2, bodies.size)
        Tx.file(c, r.name).delete(); assertNull(Agreed.read(c, r.name))
    }

    @Test fun deletingARecordingDeletesItsPointsEvenIfTheAnswerIsStillToCome() {
        val a = rec(1); val b = rec(2)
        pass(listOf(a))
        Library.forget(c, a.name)
        assertNull(Agreed.read(c, a.name)); assertFalse(java.io.File(c.filesDir, "acordado/${a.name}.json").exists())
        answer = { Library.forget(c, b.name); 200 to good } // deleted while Gemini reads it
        pass(listOf(b)); assertFalse(java.io.File(c.filesDir, "acordado/${b.name}.json").exists())
    }

    // --- when a pass asks ---

    @Test fun nothingIsAskedOfASilentShortOrStamplessTextAndADonePassAsksNothing() {
        val quiet = rec(1, ""); val short = rec(2, "[00:00] Ana: vale, hasta luego"); val plain = rec(3, "palabra ".repeat(50)); val done = rec(4)
        val all = listOf(quiet, short, plain, done)
        pass(all)
        assertEquals(1, bodies.size)
        for (r in listOf(quiet, short, plain)) assertEquals(emptyList<Point>(), Agreed.read(c, r.name))
        ShadowLog.clear()
        val g = gemini(); pass(all, g)
        assertEquals(0, g.requests.get()); assertTrue(ShadowLog.getLogsForTag("Grabador").isEmpty())
        assertTrue(all.all { java.io.File(c.filesDir, "acordado/${it.name}.json").lastModified() == Tx.file(c, it.name).lastModified() }) // what lets a pass skip them without opening a file
    }

    @Test fun oldTextsShareThirtyRequestsADayAndNewOnesDoNot() {
        val old = (1..35).map { rec(it, old = true) }; val new = (36..40).map { rec(it) }
        pass(old + new)
        assertTrue(new.all { Agreed.read(c, it.name) != null }) // first, whatever their place in the list
        assertEquals(old.take(AGREED_OLD_DAILY), old.filter { Agreed.read(c, it.name) != null })
        pass(old + new); assertEquals(35, bodies.size)
        pass(old + new + rec(41)); assertEquals(36, bodies.size) // a new call still gets its own
        day = "2026-12-24"
        pass(old + new); assertEquals(41, bodies.size); assertTrue(old.all { Agreed.read(c, it.name) != null })
    }

    @Test fun theRequestsOfOneTextNeverPassTheDaysShare() {
        c.getSharedPreferences("agreed", 0).edit().putString("day", day).putInt("old", AGREED_OLD_DAILY - 1).commit()
        answer = { 503 to "{}" } // would go on with the next key and the next model
        pass(listOf(rec(1, old = true)), gemini(keys = listOf("key-one", "key-two")))
        assertEquals(1, bodies.size)
    }

    @Test fun aBrokenAnswerIsTriedThreeTimesADayAndDoesNotHoldTheOthers() {
        val a = rec(1); val b = rec(2)
        answer = { n -> 200 to if (n == 0 || n > 1) "not a list" else good }
        pass(listOf(a, b))
        assertNull(Agreed.read(c, a.name)); assertEquals(1, Agreed.read(c, b.name)!!.size)
        repeat(5) { pass(listOf(a, b)) }
        assertEquals(1 + AGREED_TRIES, bodies.size)
        day = "2026-12-24"; answer = { 200 to good }
        pass(listOf(a, b)); assertEquals(1, Agreed.read(c, a.name)!!.size)
        finish = "MAX_TOKENS"; val cut = rec(3); pass(listOf(cut)); assertNull(Agreed.read(c, cut.name)) // a cut answer is no answer
    }

    @Test fun anUnreachableGeminiEndsThePassAndARestingOneCostsNoTry() {
        val recs = listOf(rec(1), rec(2))
        answer = { 429 to """{"error":{"details":[{"retryDelay":"3600s"}]}}""" }
        pass(recs); assertEquals(3, bodies.size) // each model once, for the first text only
        repeat(5) { pass(recs) }; assertEquals(3, bodies.size) // every model rests: nothing is sent, no try is spent
        ledger = Ledger(c.getSharedPreferences("l${System.nanoTime()}", Context.MODE_PRIVATE)) { day }; answer = { 200 to good }
        pass(recs); assertTrue(recs.all { Agreed.read(c, it.name)!!.size == 1 })
    }

    @Test fun aNewRecordingStopsThePassAtTheNextText() {
        val recs = listOf(rec(1), rec(2), rec(3))
        pass(recs, stop = { bodies.size >= 1 })
        assertEquals(1, bodies.size); assertEquals(1, recs.count { Agreed.read(c, it.name) != null })
    }

    @Test fun theLogHoldsCountsAndNeverContent() {
        ShadowLog.clear()
        answer = { n -> 200 to if (n == 0) "Recoger el coche roto" else told(point(), name = "Marta", what = "Taller Ejemplo") }
        val r = rec(1); pass(listOf(r)); pass(listOf(r))
        val lines = ShadowLog.getLogsForTag("Grabador").map { it.msg }
        assertTrue(lines.toString(), lines.any { it.endsWith("points=1 other=true requests=1 old=false") } && lines.any { "points=none" in it })
        assertTrue(lines.toString(), lines.none { l -> listOf("coche", "Jueves", "taller", "Marta", "600111222", "key-one").any { it in l } })
    }
}
