package app.grabador

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.net.ServerSocket
import java.util.Base64
import java.util.Collections
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The audio of a Gemini request, as sent. */
private val Seen.audio get() = Base64.getDecoder().decode(JSONObject(body.decodeToString()).getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData").getString("data"))
/** The frames as they are in the M4A: the content of `mdat`, its last box. */
private val Seen.heard get() = audio.let { a -> a.copyOfRange(a.box("mdat"), a.size) }
/** Where the content of the first box [type] starts. */
private fun ByteArray.box(type: String) = String(this, Charsets.ISO_8859_1).indexOf(type).also { require(it >= 0) { type } } + 4
/** What the M4A says it lasts: `mvhd`'s duration over its time scale. */
private val Seen.seconds get() = audio.let { a -> java.nio.ByteBuffer.wrap(a, a.box("mvhd") + 12, 8).let { val scale = it.int; it.int.toDouble() / scale } }
/** First payload byte of the first frame: the marker the tests put in each piece. */
private val Seen.marker get() = heard[0].toInt()
private val Seen.path get() = line.split(' ')[1]

/** Gemini only: whole recording on one model, pieces, stamps, validity, retries and the model chain against a local fake of Gemini (never the network). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GeminiTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private var server: ServerSocket? = null
    private val seen = Collections.synchronizedList(mutableListOf<Seen>())

    @After fun stop() { server?.close() }

    /** A fake of Gemini whose requests land in [seen]. Returns the base URL. */
    private fun fake(answer: (Seen) -> Pair<Int, String>) = fakeHttp { seen += it; answer(it) }.also { server = it }.let { "http://127.0.0.1:${it.localPort}" }

    private fun reply(text: String, finish: String = "STOP") = 200 to JSONObject().put("candidates", org.json.JSONArray().put(JSONObject().put("finishReason", finish)
        .put("content", JSONObject().put("parts", org.json.JSONArray().put(JSONObject().put("text", text)))))).toString()
    private fun ledger() = Ledger(c.getSharedPreferences("l${System.nanoTime()}", Context.MODE_PRIVATE)) { "2026-12-02" }
    private val rate = 44100
    private val frameUs = 1024L * 1_000_000 / rate

    /** [minutes] of 44.1 kHz mono AAC frames of 20 bytes; every frame of piece n carries payload byte n, so the fake can tell the pieces apart. */
    private fun frames(minutes: Int, seconds: Int = 0, maxUs: Long = TEN, wholeUs: Long = 0): Sequence<Frame> {
        return framePieces(raw(minutes * 60 + seconds), rate, maxUs, wholeUs).flatMapIndexed { n, p -> p.frames.map { Frame(ByteArray(20) { n.toByte() }, it.us) } }
    }
    /** Most tests cut in 10-min pieces whatever the length (wholeUs 0), to tell the pieces apart; the real defaults (whole up to an hour, then 30 min) have their own tests. */
    private val TEN = 600_000_000L
    private val M = GEMINI_MODELS.first() // the one model of the older tests: the chain has its own tests below
    private val LANGS = listOf("es", "ro")
    /** Three tries (two waits of 0 ms) and no waiting out of a cooldown, so a test never sleeps. */
    private fun gem(api: String, l: Ledger, gap: Long = 0, keys: List<String> = listOf("gk"), models: List<String> = listOf(M), languages: List<String> = LANGS, coolWaitMs: Long = 0) =
        Gemini(keys, l, languages, models, "$api/v1beta", { gap }, listOf(0L, 0L), coolWaitMs)
    private fun busy() = 503 to """{"error":{"code":503,"status":"UNAVAILABLE","message":"high demand"}}"""
    private fun recording(w: Transcriber, minutes: Int, seconds: Int = 0, store: FilePieces = emptyPieces(), model: String? = null) =
        w.transcribeRecording(frames(minutes, seconds), rate, 1, 2, store, model, maxUs = TEN, wholeUs = 0)
    private fun failure(block: () -> Unit) = try { block(); null } catch (e: TxFail) { e }
    private fun lines(from: Int, to: Int) = (from..to step 30).joinToString("\n") { "[%02d:%02d] línea número $it del tramo con palabras distintas $it".format(it / 60, it % 60) }
    private val full = lines(0, 598) // 0:00 ... 9:58

    // --- pieces ---

    private fun raw(sec: Int) = (0 until (sec * 1_000_000L / frameUs).toInt()).asSequence().map { i -> Frame(ByteArray(0), i * frameUs) }

    @Test fun piecesAreConsecutiveWithNoOverlapAndNoFrameLost() {
        val all = frames(25).toList()
        val ps = framePieces(all.asSequence(), rate, TEN, 0).toList()
        assertEquals(listOf(600.0, 600.0, 300.0), ps.map { Math.round(it.seconds).toDouble() })
        assertEquals(listOf(0.0, 600.0, 1200.0), ps.map { Math.round(it.startS).toDouble() })
        assertTrue(ps.all { it.seconds <= 600.0 })
        assertEquals(all.size, ps.sumOf { it.frames.size })
        assertTrue(ps.flatMap { it.frames }.zip(all).all { (a, b) -> a === b }) // same frames, same order, none repeated
        assertEquals(0, framePieces(emptySequence(), rate).count())
    }

    @Test fun aShortLastPieceJoinsThePreviousOne() {
        val one = framePieces(raw(620), rate, TEN, 0).toList()
        assertEquals(listOf(620.0), one.map { Math.round(it.seconds).toDouble() }) // 20 s is not worth a request of its own
        assertEquals(raw(620).count(), one.sumOf { it.frames.size })
        assertEquals(listOf(600.0, 40.0), framePieces(raw(640), rate, TEN, 0).map { Math.round(it.seconds).toDouble() }.toList()) // 40 s stays apart
        assertEquals(listOf(5.0), framePieces(raw(5), rate, TEN, 0).map { Math.round(it.seconds).toDouble() }.toList()) // a short call is its own piece
    }

    @Test fun aRecordingUpToAnHourIsOnePieceAndALongerOneIs30MinutePieces() {
        fun cut(sec: Int) = framePieces(raw(sec), rate).map { Math.round(it.seconds).toDouble() }.toList()
        assertEquals(listOf(5.0), cut(5)); assertEquals(listOf(3590.0), cut(3590)); assertEquals(listOf(1800.0, 1810.0), cut(3610)) // over the hour: 30 min, and the 10 s tail joins
        assertEquals(listOf(1800.0, 1800.0, 1800.0, 1800.0, 1800.0, 1200.0), cut(170 * 60)) // the 2 h 50 call: six pieces, one model
    }

    // --- a long call is never asked twice for what it has ---

    /** A 3-hour call, cut as the app cuts it into six 30-min pieces: the first model is busy at the third one, the phone kills the app before the fifth, and the next start goes on. */
    @Test fun aLongCallIsNeverAskedAgainForAPieceItHas() {
        class Killed : Error()
        val answered = Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
        var alive = true
        var killAfter = 3
        fun said(n: Int) = (0..1_770 step 30).joinToString("\n") { "[%02d:%02d] trozo $n, línea número $it con palabras distintas $it".format(it / 60, it % 60) }
        val api = fake { r ->
            if (modelOf(r) == "m-top" && r.marker == 2) busy() else {
                answered += modelOf(r) to r.marker
                if (r.marker == killAfter) alive = false
                reply(said(r.marker))
            }
        }
        val store = emptyPieces() // the folder on the phone: all that outlives the process
        var w = Transcriber()
        fun start(): String {
            w = Transcriber(Gemini(listOf("gk"), ledger(), LANGS, chain, "$api/v1beta", { if (alive) 0L else throw Killed() }, listOf(0L, 0L), 0L))
            return Tx.overModels(chain, store) { m -> w.transcribeRecording(frames(180, 0, PIECE_US, WHOLE_US), rate, 1, 2, store, m) }
        }
        assertTrue(runCatching { start() }.exceptionOrNull() is Killed)
        assertEquals(listOf("m-top" to 0, "m-top" to 1, "m-mid" to 2, "m-mid" to 3), answered.toList())
        alive = true; killAfter = -1
        val text = start()
        assertEquals(listOf("m-top" to 0, "m-top" to 1, "m-mid" to 2, "m-mid" to 3, "m-top" to 4, "m-top" to 5), answered.toList())
        assertEquals((0..5).flatMap { n -> List(60) { n } }, text.lines().map { it.substringAfter("trozo ").substringBefore(',').toInt() }) // whole and in order
        val stamps = text.lines().map { it.substringAfter('[').substringBefore(']').split(':').fold(0) { a, b -> a * 60 + b.toInt() } }
        assertEquals((0 until 10_800 step 30).toList(), stamps) // on the call's clock
        assertEquals(setOf("gemini:m-top", "gemini:m-mid"), w.used)
    }

    /** A model that heard nothing in a piece has not written it: another one that gets the recording is asked for it. */
    @Test fun nothingHeardIsOneModelsAnswerNotAWrittenPiece() {
        val api = fake { r -> if (modelOf(r) == "m-top") { if (r.marker == 0) reply("") else busy() } else reply(full) }
        val store = emptyPieces()
        val w = Transcriber(gem(api, ledger(), models = chain))
        Tx.overModels(chain, store) { m -> recording(w, 20, store = store, model = m) }
        assertEquals(listOf("m-top" to 0, "m-top" to 1, "m-mid" to 0, "m-mid" to 1), seen.map { modelOf(it) to it.marker })
    }

    /** The notification says which piece is being asked and, when it is another try, that it is one. */
    @Test fun theNoticeSaysThePieceAndThatItRetries() {
        fun said(p: TxProgress) = TxNotice.info(c, p).notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()
        assertEquals("Trozo 3 de 6", said(TxProgress("k", 2, 6)))
        assertEquals("Trozo 3 de 6 · reintentando", said(TxProgress("k", 2, 6, retry = true)))
        assertEquals("Reintentando", said(TxProgress("k", 0, 1, retry = true)))
        assertNull(said(TxProgress("k", 0, 1)))
        val run = TxRun(Library.Rec(android.net.Uri.parse("content://x/1"), "2026-12-01_10-00-00_manual_0a1b2c3d4e5f", 0, 7_200_000), "new", "auto")
        run.attempt("m", "k", 1, "http_503", 503); assertTrue(run.retry)
        run.attempt("m", null, 1, "cooling"); assertTrue(run.retry)
        run.attempt("m", "k", 1, "ok", 200); assertEquals(false, run.retry)
    }

    // --- the request: the audio exactly as recorded ---

    @Test fun requestCarriesTheRecordedAacUntouchedWithTheKeyInAHeader() {
        val api = fake { reply(full) }
        val fr = frames(9, 58).toList()
        assertEquals(full, Transcriber(gem(api, ledger())).transcribeRecording(fr.asSequence(), rate, 1, 2, emptyPieces()))
        val r = seen.single()
        assertEquals("/v1beta/models/$M:generateContent", r.path) // the key is not in the URL
        assertEquals("gk", r.headers["x-goog-api-key"]); assertNull(r.headers["authorization"])
        assertEquals("application/json", r.headers["content-type"])
        assertArrayEquals(fr.fold(ByteArray(0)) { all, f -> all + f.data }, r.heard) // no gain, filter, resample or trim: the frames as they were
        assertEquals(fr.size * 1024.0 / rate, r.seconds, 0.0001) // and the file says how long they last, all of them
        val o = JSONObject(r.body.decodeToString())
        val parts = o.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals("audio/mp4", parts.getJSONObject(0).getJSONObject("inlineData").getString("mimeType"))
        assertEquals(geminiPrompt(LANGS), parts.getJSONObject(1).getString("text"))
        assertEquals(0.0, o.getJSONObject("generationConfig").getDouble("temperature"), 0.0)
        assertEquals(65536, o.getJSONObject("generationConfig").getInt("maxOutputTokens"))
        val prompt = parts.getJSONObject(1).getString("text")
        assertTrue(prompt, prompt.contains("[mm:ss]") && prompt.endsWith("The speakers usually use Spanish and Romanian, possibly mixed in the same sentence. Any other language they speak is written as it is spoken, in its own script.")) // the languages come from the setting
        assertFalse(prompt.contains("Spanish, Romanian or English")) // none is built in
    }

    /** Raw ADTS carries no length and Gemini guessed a short one: every piece of a long call says its own, to the frame. */
    @Test fun eachThirtyMinutePieceSaysItsWholeLength() {
        val api = fake { reply("") }
        val rate = 16000
        val frames = (0 until (61 * 60 * rate / 1024)).map { Frame(ByteArray(4), it * 64_000L) }
        Transcriber(gem(api, ledger())).transcribeRecording(frames.asSequence(), rate, 1, 2, emptyPieces())
        assertEquals(3, seen.size)
        assertEquals(listOf(1800L, 1800L, 60L), seen.map { Math.round(it.seconds) })
        assertEquals(frames.size * 4, seen.sumOf { it.heard.size })
    }

    // --- stamps ---

    @Test fun spacedStampsAreNormalisedAndNonSpeechTagsDropped() {
        assertEquals("[00:00] Aló? [00:02] Aló? [00:03] dumneavoastră", shiftStamps("[ 00:00 ] Aló? [00:02] Aló? [ 0:03 ] dumneavoastră", 0.0))
        assertEquals("[10:00] a [10:03]", shiftStamps("[ 00:00 ] a [ 0:03 ]", 600.0))
        assertEquals("[00:00] Aló?\n[00:08] O persoană", tidy("[ 00:00 ] [MUSIC] Aló?\n[00:04] [Music]\n[00:08] <noise> O  persoană (risas)"))
        assertEquals("sin cambios [a] (y esto)", tidy("sin cambios [a] (y esto)")) // only listed or ALL-CAPS tags go
        assertEquals("[00:00] Aló? Sí", tidy("[00:00] [beep] Aló? [Beep] (pitido) <BEEP> Sí")) // a beep is not speech, whatever its case or brackets
        assertEquals("[00:05] dije [bueno] y (pitido de la radio)", tidy("[00:05] dije [bueno] y (pitido de la radio)")) // words around or inside the brackets are speech
        assertEquals(listOf("Aló?", "O", "persoană"), spoken("[ 00:00 ] [MUSIC] Aló? [00:08] O persoană").trim().split(Regex("\\s+"))) // callers fold the spaces
        assertEquals("", tidy("[00:00] [MUSIC]\n[00:30] [NOISE]")) // a piece that is only music has no text, like an empty one
    }

    @Test fun stampsShiftByThePieceStartAndPiecesJoinOnOneClock() {
        assertEquals("[10:00] a\n[10:30] b [14:12]", shiftStamps("[00:00] a\n[00:30] b [04:12]", 600.0)) // second piece of a call
        assertEquals("[74:12]", shiftStamps("[04:12]", 4200.0)) // minutes are not capped
        assertEquals("[19:17:76] [61:02]", shiftStamps("[19:17:76] [1:01:02]", 0.0)) // garbled stamp untouched, h:mm:ss normalised
        assertEquals("sin marcas", shiftStamps("sin marcas", 600.0))
        val api = fake { r -> if (r.marker == 0) reply(lines(0, 598)) else reply(lines(0, 238)) }
        val w = Transcriber(gem(api, ledger()))
        val ls = recording(w, 14).lines()
        assertEquals(20 + 8, ls.size)
        assertTrue(ls[0].startsWith("[00:00] ") && ls[19].startsWith("[09:30] ") && ls[20].startsWith("[10:00] ") && ls.last().startsWith("[13:30] "))
        assertEquals(setOf("gemini:$M"), w.used)
    }

    // --- validity ---

    @Test fun validityChecksFinishCoverageLoopsAndEmpty() {
        assertNull(geminiProblem(full, "STOP", 599.0))
        assertTrue(geminiProblem(full, "MAX_TOKENS", 599.0)!!.contains("MAX_TOKENS"))
        assertTrue(geminiProblem(full, null, 599.0)!!.contains("finishReason"))
        assertEquals("empty", geminiProblem("  ", "STOP", 599.0))
        assertNull(geminiProblem(lines(0, 300), "STOP", 599.0)) // stops 5 min early: a quiet tail, accepted
        assertNull(geminiProblem(lines(0, 540), "STOP", 599.0)) // 59 s short of the end: fine
        assertTrue(geminiProblem("sin marcas de tiempo ninguna", "STOP", 599.0)!!.contains("no stamps"))
        assertNull(geminiProblem("hola qué tal", "STOP", 60.0)) // short piece: no coverage rule
        assertNull(geminiProblem("[00:01] solo una frase corta", "STOP", 90.0))
        assertTrue(geminiProblem(lines(0, 598) + "\n[12:00] x", "STOP", 599.0)!!.contains("past the end"))
        val hold = (0..2).joinToString("\n") { "[0$it:00] no uitați să vă abonați la canal" }
        assertNull(geminiProblem(hold + "\n" + lines(180, 598), "STOP", 599.0)) // a hold message said three times is a real call
        val loop = (0..3).joinToString("\n") { "[0$it:00] no uitați să vă abonați la canal" }
        assertTrue(geminiProblem(loop + "\n" + lines(240, 598), "STOP", 599.0)!!.contains("repeated")) // four in a row
        val spread = (0..4).joinToString("\n") { "[0$it:00] no uitați să vă abonați la canal\n[0$it:15] otra frase distinta número $it" }
        assertTrue(geminiProblem(spread + "\n" + lines(480, 598), "STOP", 599.0)!!.contains("repeated")) // 5 of the 14 lines come back, never in a row: over a third of the call
        val few = lines(0, 598).lines().mapIndexed { i, l -> if (i % 5 == 1) l.substringBefore(' ') + " no uitați să vă abonați la canal" else l }.joinToString("\n")
        assertNull(geminiProblem(few, "STOP", 599.0)) // 4 of 20 lines, apart: an IVR menu, not a loop
        val short = (0..4).joinToString("\n") { "[00:0$it] sí, sí, vale" } // four words or fewer: never a loop
        assertNull(geminiProblem(short + "\n" + lines(30, 598), "STOP", 599.0))
        assertEquals("", parseGemini("not json").text); assertNull(parseGemini("{}").finish)
        assertEquals("a b", parseGemini("""{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"a "},{"text":"b"},{"text":"secret","thought":true}]}}]}""").text)
    }

    // --- Gemini failing: wait, keep what is done ---

    @Test fun bareStampsAtLineStartCountAsStamps() {
        val body = """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"00:00 - Hola\n- Sí\n09:41 Adiós, a las 12:30 te llamo"}]}}]}"""
        val r = parseGemini(body)
        assertEquals("[00:00] - Hola\n- Sí\n[09:41] Adiós, a las 12:30 te llamo", r.text) // a clock time inside a sentence is not a stamp
        assertNull(geminiProblem(r.text, r.finish, 600.0))
        assertEquals("[00:00] Hola\n12:30 te llamo", parseGemini(body.replace("00:00 - Hola\\n- Sí\\n09:41 Adiós, a las ", "[00:00] Hola\\n")).text) // brackets used: a time at a line start is speech
    }

    @Test fun aBurstOf503KeepsTheDonePiecesAndTheNextPassResumesOnTheSameModel() {
        var down = true
        val api = fake { r -> if (r.marker == 0 || !down) reply(if (r.marker == 2) lines(0, 238) else lines(0, 598)) else busy() }
        val store = emptyPieces()
        val w = Transcriber(gem(api, ledger()))
        val e = failure { recording(w, 24, store = store) } // 10 + 10 + 4 min, in order; piece 1 gets 503 through every try
        assertEquals(TxFail.MODEL, e!!.kind) // the next model's turn
        assertEquals(1, seen.count { it.marker == 0 }); assertEquals(3, seen.count { it.marker == 1 }); assertEquals(0, seen.count { it.marker == 2 }) // pieces go one after the other: piece 2 was never asked
        assertEquals("[00:00] línea número 0 del tramo con palabras distintas 0", store["${M}_0_600"]!!.lines().first()) // the done piece is kept, under its model
        down = false; seen.clear()
        val text = recording(w, 24, store = store)
        assertEquals(0, seen.count { it.marker == 0 }) // the persisted piece is not requested again
        assertEquals(listOf(1, 2), seen.map { it.marker })
        assertEquals(20 + 20 + 8, text.lines().size)
        assertTrue(text.lines()[20].startsWith("[10:00] ") && text.lines()[40].startsWith("[20:00] "))
        assertEquals(setOf("gemini:$M"), w.used)
    }

    @Test fun aRecordingOverAnHourGoesInOrderOnOneModelEachPieceToldHowTheOneBeforeEnded() {
        val api = fake { r -> if (r.marker == 0) reply("[00:00] Ana: hola\n[00:30] Bob: qué tal\n[29:50] Ana: adiós") else reply("[00:00] Bob: sigo\n[29:50] Bob: fin") }
        val w = Transcriber(gem(api, ledger()))
        val text = w.transcribeRecording(frames(60, 10, 1_800_000_000L, 3_600_000_000L), rate, 1, 2, emptyPieces()).lines()
        assertEquals(listOf(0, 1), seen.map { it.marker }) // two 30-min pieces, one request each, in order
        assertEquals(setOf(M), seen.map(modelOf).toSet())
        assertEquals("[30:00] Bob: sigo", text[text.size - 2]); assertEquals("[59:50] Bob: fin", text.last()) // the second piece on the call's clock
        val prompts = seen.map { JSONObject(it.body.decodeToString()).getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(1).getString("text") }
        assertEquals(geminiPrompt(LANGS), prompts[0]) // nothing before the first piece
        assertTrue(prompts[1], prompts[1].contains("next part") && prompts[1].contains("Speakers so far: Ana, Bob") && prompts[1].endsWith("Ana: adiós")) // its last lines, no stamps, and who spoke
        assertEquals(setOf("gemini:$M"), w.used)
    }

    @Test fun aWholeRecordingUnderAnHourIsOneRequestOnTheBestModel() {
        val hour = lines(0, 3470)
        val api = fake { reply(hour) }
        val w = Transcriber(gem(api, ledger(), models = chain))
        assertEquals(hour, w.transcribeRecording(frames(58, 0, TEN, 3_600_000_000L), rate, 1, 2, emptyPieces())) // 58 min, defaults: no cutting
        assertEquals(listOf("m-top"), seen.map(modelOf)); assertEquals(1, seen.size)
    }

    @Test fun contextIsTheLastLinesWithoutStampsAndTheNamesThatSpoke() {
        val text = (1..12).joinToString("\n") { "[00:%02d] ${if (it % 2 == 0) "Ana" else "Bob Smith"}: línea $it".format(it) }
        val ctx = contextOf(text)
        assertEquals("Speakers so far: Bob Smith, Ana", ctx.lines().first())
        assertEquals(8, ctx.lines().size - 1); assertTrue(ctx.lines().last() == "Ana: línea 12" && !ctx.contains("["))
        assertEquals("", contextOf(""))
    }

    @Test fun networkErrorsAreWaitedOutLikeBusy() {
        var n = 0
        val api = fake { r -> if (++n == 1) { server!!.close(); 500 to "" } else reply(full) }
        // first answer 500, then the server goes away: every try fails
        assertFalse(failure { recording(Transcriber(gem(api, ledger())), 9, 58) }!!.bad) // unreachable, not a bad answer
    }

    @Test fun anAnswerThatFailsTheChecksIsRetriedThenThisModelCannotFinish() {
        val api = fake { reply(lines(0, 100), "MAX_TOKENS") }
        val e = failure { recording(Transcriber(gem(api, ledger())), 9, 58) }!!
        assertEquals(TxFail.MODEL, e.kind); assertTrue(e.bad) // the same answer would come tomorrow: the next model gets the whole recording
        assertEquals(3, seen.size) // three tries on this model first
        val last = failure { Tx.overModels(listOf(M), emptyPieces()) { m -> recording(Transcriber(gem(api, ledger())), 9, 58, model = m) } }!!
        assertEquals(TxFail.BUSY, last.kind); assertTrue(last.bad) // no model left: the redo loop leaves it for the day
    }

    /** Re-doing a text that has words: an empty answer for a long piece would silently drop its old text. */
    @Test fun anEmptyLongPieceOfARedoThatHasOldTextIsAFailureNotAnAnswer() {
        val api = fake { reply("") }
        val w = Transcriber(gem(api, ledger()))
        fun redo(m: Int, s: Int = 0, keep: Boolean = true) = w.transcribeRecording(frames(m, s), rate, 1, 2, emptyPieces(), keepOld = keep, maxUs = TEN, wholeUs = 0)
        val e = failure { redo(3) }!!
        assertEquals(TxFail.MODEL, e.kind); assertTrue(e.bad) // the next model's turn
        assertEquals("", redo(1)) // 60 s: Gemini hearing nothing where Whisper invented words is the point of re-doing it
        assertEquals("", redo(3, keep = false)) // the old text was empty too: a silent call
        seen.clear(); server?.close()
        val music = fake { reply("[00:00] [MUSIC]\n[00:30] [NOISE]") }
        val w2 = Transcriber(gem(music, ledger()))
        assertTrue(failure { w2.transcribeRecording(frames(3), rate, 1, 2, emptyPieces(), keepOld = true, maxUs = TEN, wholeUs = 0) }!!.bad) // only tags: nothing of what was said
    }

    @Test fun aBusyModelHandsTheWholeRecordingToTheNextInTheSamePassAndIsAskedAgainInTheNextOne() {
        var up = setOf("m-mid")
        val api = fake { r -> if (modelOf(r) in up) reply(full) else busy() }
        val w = Transcriber(gem(api, ledger(), models = chain))
        fun pass(store: FilePieces) = Tx.overModels(chain, emptyPieces()) { m -> recording(w, 9, 58, store, m) }
        assertEquals(full, pass(emptyPieces()))
        assertEquals(listOf("m-top", "m-mid"), seen.map(modelOf))
        up = emptySet()
        val store = emptyPieces()
        val e = failure { pass(store) }!!
        assertEquals(TxFail.BUSY, e.kind); assertFalse(e.bad); assertNull(e.retryMs) // all busy: WorkManager asks for another pass
        up = setOf("m-top"); seen.clear()
        assertEquals(full, pass(store))
        assertEquals(listOf("m-top"), seen.map(modelOf)) // nobody was ruled out for the day
    }

    @Test fun aModelThatDoesNotAnswerInTimeIsAskedOnce() {
        val api = fake { r -> if (modelOf(r) == "m-top") Thread.sleep(700); reply(full) }
        val w = Transcriber(Gemini(listOf("k1", "k2"), ledger(), LANGS, chain, "$api/v1beta", { 0L }, listOf(0L, 0L), 0L, hearMs = 500))
        val store = emptyPieces()
        assertEquals(full, Tx.overModels(chain, emptyPieces()) { m -> recording(w, 9, 58, store, m) })
        assertEquals(listOf("m-top", "m-mid"), seen.map(modelOf))
        assertNull(store["gone_m-top"]) // the next pass asks it again
    }

    /** 29/12/2026: a text began with a sentence of the model's own. Only that goes: a line with a stamp, one without the word, and a text without stamps are what was said. */
    @Test fun whatTheModelSaysAboutItsOwnTextStaysOut() {
        var answer = ""
        val api = fake { reply(answer) }
        fun text(a: String): String { answer = a; return Transcriber(gem(api, ledger())).transcribeRecording(frames(0, 58), rate, 1, 2, emptyPieces()) }
        val said = "[00:00] Ana: Muchas gracias.\n[00:02] Mujer 1: mándame la transcripción"
        assertEquals(said, text("The following transcript has been compiled through careful listening to each section of the video recording.\n$said"))
        assertEquals(said, text("Aquí tienes la transcripción de la llamada:\n\n$said"))
        assertEquals("Hola, buenas.\n$said", text("Hola, buenas.\n$said"))
        assertEquals("te paso la transcripción mañana", text("te paso la transcripción mañana"))
        // said before the first stamp: speech that only names a transcript stays
        for (spoken in listOf("Hi, this call will be recorded and transcribed.", "esta llamada se graba y se transcribe para mejorar el servicio", "¿Me mandas la transcripción del juzgado?"))
            assertEquals("$spoken\n$said", text("$spoken\n$said"))
    }

    /** Waiting is for the last one that can write it: the others may be out for today, or their answers were no good for this recording. */
    @Test fun aModelIsHurriedOnlyWhileAnotherIsFree() {
        var out = emptySet<String>()
        val api = fake { r -> if (modelOf(r) in out) dailyLimit else busy() }
        fun asked(store: FilePieces = emptyPieces(), seconds: Int = 598, l: Ledger = ledger()): List<String> {
            seen.clear(); val w = Transcriber(gem(api, l, models = chain))
            failure { Tx.overModels(chain, emptyPieces()) { m -> w.transcribeRecording(frames(0, seconds, wholeUs = WHOLE_US), rate, 1, 2, store, m) } }
            return seen.map(modelOf)
        }
        val top = "m-top"; val mid = "m-mid"; val lite = "m-lite"
        assertEquals(listOf(top, mid, lite, lite, lite), asked())
        assertEquals(listOf(top, mid, mid, mid), asked(emptyPieces().apply { set("gone_$lite", System.currentTimeMillis().toString()) }))
        val l = ledger(); for (m in listOf(mid, lite)) l.cool(GKey("gk"), m, System.currentTimeMillis() + 9 * 3_600_000)
        assertEquals(listOf(top, top, top), asked(l = l))
        assertEquals(listOf(top, top, top, mid, mid, mid, lite, lite, lite), asked(seconds = 1_260)) // 21 min: its text alone may take three minutes
        out = setOf(mid, lite); assertEquals(listOf(top, mid, lite), asked()) // nobody knew they were out
    }

    /** The same recording got a good answer from the same model two minutes after a bad one (measured): one bad answer in a hurry does not rule it out for the day, three do. */
    @Test fun oneBadAnswerInAHurryDoesNotRuleAModelOut() {
        var good = false
        val api = fake { if (good) reply(full) else reply("[00:01] Hola.") }
        val w = Transcriber(gem(api, ledger(), models = chain)); val store = emptyPieces()
        fun pass() = Tx.overModels(chain, emptyPieces()) { m -> recording(w, 9, 58, store, m) }
        assertTrue(failure { pass() }!!.bad); assertEquals(listOf("m-top", "m-mid", "m-lite", "m-lite", "m-lite"), seen.map(modelOf))
        assertNull(store["gone_m-top"]); assertNull(store["gone_m-mid"]); assertTrue(store["gone_m-lite"] != null)
        good = true; assertEquals(full, pass())
        good = false; val never = emptyPieces(); seen.clear()
        repeat(20) { failure { Tx.overModels(chain, emptyPieces()) { m -> recording(w, 9, 58, never, m) } } }
        assertEquals(12, seen.size) // then all three are ruled out: no request more today
    }

    /** A minute's limit: the next model is asked at once, the last one is waited for. */
    @Test fun aModelThatRestsForAMomentIsNotWaitedForWhileAnotherIsFree() {
        val api = fake { reply(full) }; val l = ledger()
        fun pass(): Long { val t0 = System.currentTimeMillis(); assertEquals(full, Tx.overModels(chain, emptyPieces()) { m -> recording(Transcriber(gem(api, l, models = chain, coolWaitMs = 60_000)), 9, 58, emptyPieces(), m) }); return System.currentTimeMillis() - t0 }
        l.cool(GKey("gk"), "m-top", System.currentTimeMillis() + 4_000)
        assertTrue(pass() < 3_000); assertEquals(listOf("m-mid"), seen.map(modelOf))
        for (m in chain) l.cool(GKey("gk"), m, System.currentTimeMillis() + if (m == "m-top") 2_000 else 9 * 3_600_000)
        seen.clear(); pass(); assertEquals(listOf("m-top"), seen.map(modelOf))
    }

    @Test fun theLastFreeModelIsGivenLongerToAnswer() {
        val api = fake { Thread.sleep(700); reply(full) }
        fun pass(models: List<String>, seconds: Int = 598) = Tx.overModels(models, emptyPieces()) { m -> Transcriber(Gemini(listOf("k1"), ledger(), LANGS, models, "$api/v1beta", { 0L }, listOf(0L, 0L), 0L, hearMs = 300)).transcribeRecording(frames(0, seconds, wholeUs = WHOLE_US), rate, 1, 2, emptyPieces(), model = m) }
        assertEquals(full, pass(chain)); assertEquals(chain, seen.map(modelOf)) // two are cut short, the last one writes it
        seen.clear(); assertEquals(full, pass(listOf("m-top"))); assertEquals(1, seen.size)
        seen.clear(); val long = lines(0, 1_258); server?.close()
        val slow = fake { Thread.sleep(700); reply(long) }
        assertEquals(long, Tx.overModels(chain, emptyPieces()) { m -> Transcriber(Gemini(listOf("k1"), ledger(), LANGS, chain, "$slow/v1beta", { 0L }, listOf(0L, 0L), 0L, hearMs = 300)).transcribeRecording(frames(21, 0, wholeUs = WHOLE_US), rate, 1, 2, emptyPieces(), model = m) })
        assertEquals(listOf("m-top"), seen.map(modelOf))
    }

    /** Every pass begins with the newest: one that no model takes must not keep the older ones waiting for ever. */
    @Test fun aRecordingThatEveryModelRefusesDoesNotHoldTheRest() {
        fun rec(key: String) = Library.Rec(android.net.Uri.parse("content://x/$key"), "2026-12-05_10-00-00_manual_$key", 0, 598_000)
        val dead = rec("aaaaaaaaaaab"); val fine = rec("bbbbbbbbbbbc")
        var now = dead
        val api = fake { if (now === dead) 400 to """{"error":{"code":400,"status":"INVALID_ARGUMENT","message":"bad request"}}""" else reply(full) }
        val w = Transcriber(gem(api, ledger(), models = chain))
        val store = emptyPieces()
        repeat(20) { Tx.transcribePending(c, listOf(dead, fine), TxStates(c)) { r -> now = r; Tx.overModels(chain, emptyPieces()) { m -> recording(w, 9, 58, if (r === dead) store else emptyPieces(), m) } to TxInfo(w.used.toList(), null, 0) } }
        assertEquals(full, Tx.text(c, fine.name))
        assertNull(Tx.text(c, dead.name))
    }

    @Test fun aModelThatRestsForLongerThanTheWaitIsNotWaitedFor() {
        val api = fake { busy() }
        val g = Gemini(listOf("k1", "k2"), ledger(), LANGS, listOf(M), "$api/v1beta", { 0L }, listOf(4_000L), 0L)
        val t0 = System.nanoTime()
        assertEquals("HTTP 503", (g.transcribe(ByteArray(8), 60.0) as Gem.Later).why)
        assertEquals(2, seen.size) // both keys: the model rests ten minutes
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 3_000)
    }

    @Test fun anAnswerThatStopsEarlyWithSoundAfterItRulesTheModelOutForGood() {
        val api = fake { r -> if (modelOf(r) == "m-top") reply("[00:00] hola\n[00:10] adios") else reply(full) } // m-top says nothing for the last 3 min of a 3 min 20 s piece
        val store = emptyPieces(); val l = ledger()
        for (m in listOf("m-mid", "m-lite")) l.cool(GKey("gk"), m, System.currentTimeMillis() + 60_000) // nobody else is free: three tries
        val w = Transcriber(gem(api, l, models = chain))
        val e = failure { recording(w, 3, 20, store, "m-top") }!!
        assertEquals(TxFail.MODEL, e.kind); assertTrue(e.bad); assertEquals(3, seen.size)
        assertTrue(store["gone_m-top"]!!.toLong() > 0) // three bad answers: not retried on a later pass
        seen.clear()
        assertEquals(TxFail.MODEL, failure { recording(w, 3, 20, store, "m-top") }!!.kind)
        assertEquals(0, seen.size) // and not asked again for this recording
    }

    @Test fun anEarlyStopIsFineWhenTheRestOfThePieceIsQuiet() {
        assertNull(geminiProblem(lines(0, 90), "STOP", 600.0))
        assertEquals("stops at 90 s of 600 s with sound after it", geminiProblem(lines(0, 90), "STOP", 600.0) { false })
        assertNull(geminiProblem(lines(0, 90), "STOP", 600.0) { true }) // a quiet end of a call
        assertNull(geminiProblem(lines(0, 480), "STOP", 600.0) { false }) // 2 minutes uncovered at most
    }

    @Test fun aRuledOutModelIsAskedAgainAfterADayAndWithoutAnyAudioTheTailIsQuiet() {
        assertTrue(tailQuiet(ByteArray(0), 1.0)); assertTrue(tailQuiet(ByteArray(2), 0.0)); assertTrue(tailQuiet(ByteArray(6) { 0xFF.toByte() }, 0.0)) // too short for a header: no crash
        val api = fake { reply(full) }
        val store = emptyPieces()
        val w = Transcriber(gem(api, ledger()))
        store["gone_$M"] = (System.currentTimeMillis() - GONE_MS + 60_000).toString() // ruled out 23 h 59 min ago
        assertEquals(TxFail.MODEL, failure { recording(w, 9, 58, store) }!!.kind); assertEquals(0, seen.size)
        store["gone_$M"] = (System.currentTimeMillis() - GONE_MS - 1_000).toString() // a day and a second ago: the marker is spent
        assertEquals(full, recording(w, 9, 58, store)); assertEquals(1, seen.size)
        assertEquals("0", store["gone_$M"]) // and cleared
    }

    @Test fun aRecordingWithNoUsableModelIsSkippedAndTheRestOfThePassGoesOn() {
        val api = fake { reply(full) }
        val g = gem(api, ledger(), models = chain)
        val w = Transcriber(g)
        fun rec(key: String) = Library.Rec(android.net.Uri.parse("content://x/$key"), "2026-12-05_10-00-00_manual_$key", 0, 598_000)
        val dead = rec("aaaaaaaaaaaa"); val fine = rec("bbbbbbbbbbbb")
        val now = System.currentTimeMillis().toString()
        val store = emptyPieces(); chain.forEach { store["gone_$it"] = now } // every model ruled out for the first recording
        val states = TxStates(c)
        val failed = Tx.transcribePending(c, listOf(dead, fine), states) { r ->
            (if (r === dead) Tx.overModels(chain, emptyPieces()) { m -> recording(w, 9, 58, store, m) } else Tx.overModels(chain, emptyPieces()) { m -> recording(w, 9, 58, emptyPieces(), m) }) to TxInfo(w.used.toList(), null, 0)
        }
        assertEquals(TxFail.BUSY, failed!!.kind); assertTrue(failed.bad) // reported, so a later pass is queued
        assertEquals(full, Tx.text(c, fine.name)) // the second recording was done in the same pass
        assertNull(Tx.text(c, dead.name))
        assertEquals(TxFail.BUSY, states[dead.key])
        assertEquals(listOf("m-top"), seen.map(modelOf)) // and the dead one asked nobody
    }

    @Test fun aTailOfSmallAacFramesIsQuiet() {
        val rate = 16000
        val frameUs = 1024L * 1_000_000 / rate
        val frames = (0 until 600).map { i -> Frame(ByteArray(if (i < 200) 180 else 10), i * frameUs) } // 12.8 s of speech-sized frames, then 25.6 s of near-empty ones
        val aac = adtsChunk(frames, rate, 1)
        assertTrue(tailQuiet(aac, 14.0)); assertFalse(tailQuiet(aac, 2.0)); assertTrue(tailQuiet(aac, 500.0)) // from inside the quiet part, inside the speech, past the end
    }

    @Test fun oneOutputNeverMixesModels() {
        val api = fake { r -> if (modelOf(r) == "m-top" && r.marker == 1) dailyLimit else if (modelOf(r) == "m-top") reply("[00:00] DE-TOP\n" + lines(30, 598)) else reply(if (r.marker == 0) "[00:00] de-mid uno\n" + lines(30, 598) else "[00:00] de-mid dos\n" + lines(30, 238)) }
        val w = Transcriber(gem(api, ledger(), models = chain))
        val text = Tx.overModels(chain, emptyPieces()) { m -> recording(w, 14, model = m) } // piece 0 works on m-top, piece 1 hits its daily quota
        assertTrue(text.startsWith("[00:00] de-mid uno\n") && text.contains("[10:00] de-mid dos\n") && !text.contains("DE-TOP")) // nothing of m-top survives: the whole recording was redone on m-mid
        assertEquals(setOf("gemini:m-mid"), w.used)
        assertEquals(listOf("m-top", "m-top", "m-mid", "m-mid"), seen.map(modelOf))
    }

    @Test fun thePiecesFolderKeepsEntriesAcrossPasses() {
        val dir = java.nio.file.Files.createTempDirectory("pieces").toFile()
        val a = FilePieces(dir)
        assertNull(a["m_0_600"]); a["m_0_600"] = "[00:00] hola"; assertEquals("[00:00] hola", FilePieces(dir)["m_0_600"]) // a later pass reads the same piece
        a["m_10_5"] = ""; assertEquals("", a["m_10_5"]) // an empty piece (silence) is an answer too
        a["busy_m"] = "3"; assertEquals("3", FilePieces(dir)["busy_m"])
    }

    @Test fun rateLimitCoolsTheKeyAndLaterPiecesDoNotHitGemini() {
        val l = ledger()
        val api = fake { 429 to """{"error":{"code":429,"status":"RESOURCE_EXHAUSTED","details":[{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"34s"}]}}""" }
        val w = Transcriber(gem(api, l))
        assertEquals(TxFail.MODEL, failure { recording(w, 9, 58) }!!.kind) // a minute's cooldown: the next model's turn
        val until = l.coolUntil(GKey("gk"), M)
        assertTrue(until in System.currentTimeMillis() + 30_000..System.currentTimeMillis() + 40_000) // retryDelay 34 s + 1 s
        assertEquals(1, seen.size) // no second request while it cools
        seen.clear()
        assertEquals(TxFail.MODEL, failure { recording(w, 9, 58) }!!.kind)
        assertEquals(0, seen.size)
        // a daily limit cools until midnight Pacific and is "out for today": this model cannot finish, and with no model left the day's quota is the answer
        val l2 = ledger(); seen.clear(); server?.close()
        val daily = fake { dailyLimit }
        val w2 = Transcriber(gem(daily, l2))
        val e = failure { recording(w2, 1) }!!
        assertEquals(TxFail.MODEL, e.kind); assertTrue(e.retryMs!! > 60 * 60_000)
        assertTrue(l2.coolUntil(GKey("gk"), M) > System.currentTimeMillis() + 60 * 60_000)
        seen.clear()
        val last = failure { Tx.overModels(listOf(M), emptyPieces()) { m -> recording(w2, 1, model = m) } }!!
        assertEquals(TxFail.QUOTA, last.kind); assertTrue(last.retryMs!! > 60 * 60_000); assertEquals(0, seen.size) // no request at all: nothing else answers for it
    }

    @Test fun refusedKeyIsCooledUntilTomorrowAndNobodyElseAnswers() {
        val l = ledger()
        val api = fake { 400 to """{"error":{"code":400,"message":"API key not valid","details":[{"reason":"API_KEY_INVALID"}]}}""" }
        val e = failure { recording(Transcriber(gem(api, l)), 1) }!!
        assertEquals(TxFail.MODEL, e.kind); assertTrue(e.retryMs!! > 60_000) // retried after the cooldown
        assertTrue(l.refusedUntil(GKey("gk")) > System.currentTimeMillis() + 60_000) // until midnight Pacific, not for good
        assertEquals(1, seen.size)
        assertEquals(TxFail.QUOTA, failure { Tx.overModels(listOf(M), emptyPieces()) { m -> recording(Transcriber(gem(api, l)), 1, model = m) } }!!.kind)
        assertEquals(1, seen.size)
        seen.clear(); server?.close()
        val bad = fake { 400 to """{"error":{"code":400,"message":"bad request"}}""" }
        val l2 = ledger()
        assertEquals(TxFail.MODEL, failure { recording(Transcriber(gem(bad, l2)), 1) }!!.kind) // a 400 that is not the key: tried again, key kept
        assertEquals(0L, l2.coolUntil(GKey("gk"), M)); assertEquals(0L, l2.refusedUntil(GKey("gk"))); assertEquals(3, seen.size)
    }

    @Test fun aRefusedGeminiKeyIsADailyWaitNotAMissingKeyAndShowsAsRefused() {
        val l = ledger()
        val api = fake { 403 to """{"error":{"code":403}}""" }
        val e = failure { Tx.overModels(listOf(M), emptyPieces()) { m -> recording(Transcriber(gem(api, l)), 1, model = m) } }!!
        assertEquals(TxFail.QUOTA, e.kind); assertTrue(e.retryMs!! > 60 * 60_000) // Gemini's next day, not "no keys"
        assertEquals(KeyStatus.Refused, geminiStatus(l, "gk", models = listOf(M))) // and not a daily quota
        seen.clear(); server?.close()
        val ok = fake { reply("[00:00] hola") }
        val l2 = ledger()
        assertEquals(KeyStatus.Untested, geminiStatus(l2, "gk", models = listOf(M)))
        recording(Transcriber(gem(ok, l2)), 1)
        assertEquals(KeyStatus.Works, geminiStatus(l2, "gk", models = listOf(M)))
    }

    @Test fun silenceIsGeminisEmptyAnswerAndNobodyElseIsAsked() {
        val api = fake { reply("") }
        val w = Transcriber(gem(api, ledger()))
        assertEquals("", recording(w, 1))
        assertEquals(1, seen.size) // empty is not retried and no other engine is asked
        assertEquals(setOf("gemini:$M"), w.used)
    }

    /** A model that hears no words in a recording with sound may be wrong: another wrote them from the same audio (measured). */
    @Test fun anEmptyAnswerGoesToTheNextModelAndTheSecondOneIsTheText() {
        val says = mutableMapOf<String, () -> Pair<Int, String>>()
        val api = fake { r -> says.getValue(modelOf(r))() }
        val nothing = { reply("") }; val words = { reply("[00:01] Hola.") }; val out = { dailyLimit }; val down = { busy() }
        val top = "m-top"; val mid = "m-mid"; val lite = "m-lite"
        var l = ledger(); var store = emptyPieces(); var used = emptySet<String>()
        fun pass(vararg a: () -> Pair<Int, String>, keep: Boolean = false, silent: Boolean = false, seconds: Int = 38): String {
            seen.clear(); chain.zip(a).toMap(says)
            val w = Transcriber(gem(api, l, models = chain))
            return Tx.overModels(chain, store) { m -> w.transcribeRecording(frames(0, seconds, wholeUs = WHOLE_US), rate, 1, 2, store, m, keepOld = keep, silent = silent) }.also { used = w.used.toSet() }
        }
        fun case(vararg asked: String, gone: List<String> = emptyList()) { assertEquals(asked.toList(), seen.map(modelOf)); assertEquals(gone, chain.filter { store["gone_$it"] != null }); l = ledger(); store = emptyPieces() }

        assertEquals("[00:01] Hola.", pass(nothing, words, words)); assertEquals(setOf("gemini:$mid"), used); case(top, mid)
        assertEquals("[00:01] Hola.", pass({ reply("[00:00] [NOISE]") }, words, words)); case(top, mid) // only a tag: no words either
        assertEquals("", pass(nothing, nothing, words)); assertEquals(setOf("gemini:$mid"), used); case(top, mid) // two agree
        assertEquals("", pass(nothing, down, nothing)); case(top, mid, lite)
        assertEquals("", pass(nothing, out, out)); assertEquals(setOf("gemini:$top"), used); case(top, mid, lite) // nobody else today: the text, and who wrote it
        assertEquals("", pass(nothing, words, words, silent = true)); case() // no sound: still nobody is asked
        assertEquals("[00:01] Hola.", pass(nothing, words, words, keep = true, seconds = 100)); case(top, mid, gone = listOf(top)) // made again by hand
        assertTrue(failure { pass(nothing, nothing, nothing, keep = true, seconds = 100) }!!.bad); case(top, mid, lite, gone = chain) // the old text stays
    }

    /** The others are only busy: a later pass asks them, never again the one that heard nothing, and not for more than a day. */
    @Test fun anEmptyAnswerWaitsForABusyModelADayAtMost() {
        var mid = busy(); var lite = busy()
        val api = fake { r -> when (modelOf(r)) { "m-top" -> reply(""); "m-mid" -> mid; else -> lite } }
        val w = Transcriber(gem(api, ledger(), models = chain)); var store = emptyPieces()
        fun pass(): String { seen.clear(); return Tx.overModels(chain, store) { m -> recording(w, 0, 38, store, m) } }
        val e = failure { pass() }!!
        assertEquals(TxFail.BUSY, e.kind); assertTrue(e.again); assertTrue(e.bad) // Gemini is not down: the recordings behind it go on
        assertEquals(listOf("m-top", "m-mid", "m-lite", "m-lite", "m-lite"), seen.map(modelOf))
        mid = reply("[00:01] Hola."); assertEquals("[00:01] Hola.", pass()); assertEquals(listOf("m-mid"), seen.map(modelOf))
        store = emptyPieces(); mid = busy(); failure { pass() }
        store["empty"] = (System.currentTimeMillis() - GONE_MS - 1_000).toString()
        assertEquals("", pass()); assertEquals(setOf("gemini:m-top"), w.used); assertFalse("m-top" in seen.map(modelOf))
        store = emptyPieces().apply { set("empty", "") }; assertTrue(failure { pass() }!!.again) // a stamp cut short by a power loss: the day starts again
        // one bad answer in a hurry may be words badly written: that model gets its three tries before nothing is the text
        store = emptyPieces(); mid = reply("[30:00] x"); lite = dailyLimit
        val hurried = failure { pass() }!!; assertEquals(TxFail.BUSY, hurried.kind); assertTrue(hurried.again); assertNull(hurried.retryMs) // m-mid can get it on the next pass: not a wait for m-lite's midnight
        assertEquals(listOf("m-top", "m-mid", "m-lite"), seen.map(modelOf))
        assertEquals("", pass()); assertEquals(listOf("m-mid", "m-mid", "m-mid"), seen.map(modelOf))
    }

    /** The day passes with the phone offline: a lost connection asks nobody, so it never makes "nothing" the text; a model that answers "busy" does. */
    @Test fun aLostConnectionNeverMakesAnEmptyAnswerTheText() {
        val api = fake { r -> if (modelOf(r) == "m-top") reply("") else busy() }
        val store = emptyPieces()
        fun pass(url: String): String { seen.clear(); val w = Transcriber(gem(url, ledger(), models = chain)); return Tx.overModels(chain, store) { m -> recording(w, 0, 38, store, m) } }
        failure { pass(api) }
        store["empty"] = (System.currentTimeMillis() - GONE_MS - 1_000).toString()
        val e = failure { pass("http://127.0.0.1:1") }!! // nobody listens there
        assertEquals("network", e.reason); assertTrue(e.again)
        assertEquals("", pass(api)); assertEquals("m-mid", seen.map(modelOf).first())
    }

    /** A later model that already heard nothing is not one to hand over to: the model before it gets its three tries. */
    @Test fun aModelThatHeardNothingDoesNotHurryTheOneBeforeIt() {
        var top = listOf("[30:00] x")
        val api = fake { r -> when (modelOf(r)) { "m-top" -> reply(top.getOrElse(seen.count { modelOf(it) == "m-top" } - 1) { top.last() }); "m-mid" -> reply(""); else -> dailyLimit } }
        for ((answers, text) in listOf(listOf("[30:00] x") to "", listOf("[30:00] x", "[30:00] x", "[00:01] Hola.") to "[00:01] Hola.")) {
            val w = Transcriber(gem(api, ledger(), models = chain)); val store = emptyPieces()
            fun pass(): String { seen.clear(); return Tx.overModels(chain, store) { m -> recording(w, 0, 38, store, m) } }
            top = listOf("[30:00] x"); assertTrue(failure { pass() }!!.again); assertEquals(chain, seen.map(modelOf))
            top = answers; assertEquals(text, pass()); assertEquals(listOf("m-top", "m-top", "m-top"), seen.map(modelOf))
        }
    }

    /** Made again by hand: two models had a single try in a hurry and the last one failed or is out. The request stays and the pass asks for another, until each had its three. */
    @Test fun aRedoIsNotDroppedAfterASingleHurriedTry() {
        for (last in listOf(reply("[30:00] x"), dailyLimit)) {
            val api = fake { r -> if (modelOf(r) == "m-lite") last else reply("[30:00] x") }
            val states = TxStates(c); val name = "2026-12-02_13-00-00_manual_9a1b2c3d4e5f"; Tx.file(c, name).writeText("old words")
            val r = Library.Rec(android.net.Uri.parse("content://x/9"), name, 9L, 38_000L); val store = emptyPieces(); val w = Transcriber(gem(api, ledger(), models = chain))
            fun pass(): TxFail? { seen.clear(); return Tx.redoAll(c, listOf(r), states, { false }, kick = false) { Tx.overModels(chain, store) { m -> recording(w, 0, 38, store, m) } to TxInfo(emptyList(), null, 0) } }
            states[r.key] = "redo"
            assertTrue(pass()!!.again); assertEquals("redo", states[r.key])
            repeat(2) { pass() }
            assertEquals(listOf("m-top", "m-mid"), chain.filter { it != "m-lite" && store["gone_$it"] != null }); assertEquals("old words", Tx.text(c, name))
            seen.clear(); pass(); assertEquals(0, seen.size) // three bad answers each: nobody is asked again
            server?.close()
        }
    }

    /** Made again by hand: a model that heard nothing is asked once, not on every pass that waits for the others, and a redo that ended leaves no old "nothing" behind for the next one. */
    @Test fun aRedoAsksAnEmptyModelOnceAndTheNextRedoStartsClean() {
        var top = reply(""); var rest = busy()
        val api = fake { r -> if (modelOf(r) == "m-top") top else rest }
        val states = TxStates(c)
        for ((seconds, other) in listOf(100 to busy(), 100 to dailyLimit, 60 to busy())) {
            val name = "2026-12-02_11-00-00_manual_7a1b2c3d4e5f"; Tx.file(c, name).writeText("old words")
            val r = Library.Rec(android.net.Uri.parse("content://x/7"), name, 7L, seconds * 1000L)
            val dir = Tx.pieces(c, r.key); val store = FilePieces(dir)
            fun pass() { val w = Transcriber(gem(api, ledger(), models = chain)); Tx.redoAll(c, listOf(r), states, { false }, kick = false) { Tx.overModels(chain, store) { m -> w.transcribeRecording(frames(0, seconds, wholeUs = WHOLE_US), rate, 1, 2, store, m, keepOld = true) } to TxInfo(emptyList(), null, 0) } }
            seen.clear(); top = reply(""); rest = other; states[r.key] = "redo"
            repeat(4) { pass() }
            assertEquals(1, seen.count { modelOf(it) == "m-top" }); assertEquals("redo", states[r.key]); assertEquals("old words", Tx.text(c, name))
            rest = reply("[30:00] x"); pass(); assertEquals("redo", states[r.key]) // m-mid had a single try
            pass() // now three, and nobody is left
            assertNull(states[r.key]); assertEquals(if (seconds > 90) "old words" else "", Tx.text(c, name)) // over 90 s an answer without words never replaces one that has them
            dir.deleteRecursively()
        }
        val name = "2026-12-02_12-00-00_manual_8a1b2c3d4e5f"; Tx.file(c, name).writeText("old words")
        val r = Library.Rec(android.net.Uri.parse("content://x/8"), name, 8L, 60_000L); val store = FilePieces(Tx.pieces(c, r.key))
        fun pass() { states[r.key] = "redo"; seen.clear(); val w = Transcriber(gem(api, ledger(), models = chain)); Tx.redoAll(c, listOf(r), states, { false }, kick = false) { Tx.overModels(chain, store) { m -> w.transcribeRecording(frames(0, 60, wholeUs = WHOLE_US), rate, 1, 2, store, m, keepOld = true) } to TxInfo(emptyList(), null, 0) } }
        top = reply(""); rest = reply("[30:00] x"); pass(); pass()
        assertNull(states[r.key]); assertEquals("", Tx.text(c, name)); assertNull(store["empty"]); assertNull(store["m-top_0_60"])
        top = reply("[00:01] Hola."); rest = busy(); pass()
        assertEquals(listOf("m-top"), seen.map(modelOf)); assertEquals("[00:01] Hola.", Tx.text(c, name))
    }

    @Test fun aRecordingWithNoSoundAsksNobodyAndIsKeptAsEmpty() {
        val api = fake { reply("[00:00] Las matemáticas son muy difíciles.") }
        val w = Transcriber(gem(api, ledger()))
        assertEquals("", w.transcribeRecording(frames(0, 5), rate, 1, 2, emptyPieces(), silent = true))
        assertTrue(seen.isEmpty()) // nobody is asked
        assertEquals(setOf("silence:"), w.used)
        assertEquals("[00:00] Las matemáticas son muy difíciles.", recording(w, 0, 5)) // the same audio, not marked silent: asked as before
        assertEquals(1, seen.size)
    }

    @Test fun soundlessIsTheRecordedPeakAtTheNoiseFloorForThreeSecondsOrMore() {
        fun rec(key: String, ms: Long) = Library.Rec(android.net.Uri.parse("content://x/$key"), "2026-12-05_10-00-00_manual_$key", 0, ms)
        val f = Facts(c)
        f.put("aaaaaaaaaaaa", Fact("MIC", peak = 0)); assertTrue(Tx.soundless(c, rec("aaaaaaaaaaaa", 5_000))) // digital silence
        f.put("bbbbbbbbbbbb", Fact("MIC", peak = QUIET_PEAK)); assertTrue(Tx.soundless(c, rec("bbbbbbbbbbbb", 5_000)))
        f.put("cccccccccccc", Fact("MIC", peak = QUIET_PEAK + 1)); assertFalse(Tx.soundless(c, rec("cccccccccccc", 5_000)))
        f.put("dddddddddddd", Fact("MIC", peak = 0)); assertFalse(Tx.soundless(c, rec("dddddddddddd", 2_000))) // too short to judge
        f.put("eeeeeeeeeeee", Fact("MIC")); assertFalse(Tx.soundless(c, rec("eeeeeeeeeeee", 5_000))) // peak unknown (-1)
        assertFalse(Tx.soundless(c, rec("ffffffffffff", 5_000))) // no facts at all
    }

    @Test fun anInvalidAnswerGetsASecondTryThatMayWork() {
        var n = 0
        val api = fake { if (++n == 1) reply(lines(0, 100) + "\n[30:00] x") else reply(full) }
        assertEquals(full, recording(Transcriber(gem(api, ledger())), 9, 58)) // the first has a stamp past the end of 9:58
        assertEquals(2, seen.size)
    }

    @Test fun aBriefBusyIsWaitedOutAndThePieceIsGemini() {
        var n = 0
        val api = fake { if (++n == 1) busy() else reply(full) }
        assertEquals(full, recording(Transcriber(gem(api, ledger())), 9, 58)) // asked again on the same model
        assertEquals(2, seen.size)
    }

    // --- several keys ---

    private val tokenOf = { r: Seen -> r.headers["x-goog-api-key"] }

    @Test fun aLimitedKeyHandsTheRequestToTheNextKeyAtOnceAndStaysCooling() {
        val l = ledger()
        val api = fake { r -> if (tokenOf(r) == "k1") 429 to """{"error":{"details":[{"retryDelay":"50s"}]}}""" else reply(full) }
        val w = Transcriber(gem(api, l, keys = listOf("k1", "k2")))
        assertEquals(full, recording(w, 9, 58))
        assertEquals(listOf("k1", "k2"), seen.map(tokenOf)) // one 429, then the other key in the same turn: no wait was needed
        assertTrue(l.coolUntil(GKey("k1"), M) > System.currentTimeMillis() && l.coolUntil(GKey("k2"), M) == 0L)
        seen.clear()
        assertEquals(full, recording(w, 9, 58))
        assertEquals(listOf("k2"), seen.map(tokenOf)) // k1 cools: not tried
    }

    @Test fun aRefusedKeyIsSkippedUntilTomorrowAndTheOthersWork() {
        val l = ledger()
        val api = fake { r -> if (tokenOf(r) == "k1") 403 to """{"error":{"code":403}}""" else reply(full) }
        assertEquals(full, recording(Transcriber(gem(api, l, keys = listOf("k1", "k2"))), 9, 58))
        assertTrue(l.refusedUntil(GKey("k1")) > System.currentTimeMillis() && l.refusedUntil(GKey("k2")) == 0L)
        seen.clear()
        assertEquals(full, recording(Transcriber(gem(api, l, keys = listOf("k1", "k2"))), 9, 58))
        assertEquals(listOf("k2"), seen.map(tokenOf))
    }

    @Test fun aBusyModelIsAskedOnTwoKeysAtMostPerTurnThenTheWaitStarts() {
        val api = fake { busy() }
        val e = failure { recording(Transcriber(gem(api, ledger(), keys = listOf("k1", "k2", "k3"))), 1) }!!
        assertEquals(TxFail.MODEL, e.kind)
        val keys = seen.map(tokenOf)
        assertEquals(2, keys.size) // two keys, then the model rests for every key and piece: the audio is not uploaded again into a busy model (this test waits out no rest)
        assertEquals(2, keys.toSet().size)
    }

    @Test fun aBusyTopModelIsAskedOnTwoKeysThenGeminiCanStillStepDownInsideOneCall() {
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        val api = fake { r -> asked += modelOf(r) + ":" + tokenOf(r); if (modelOf(r) == GEMINI_MODELS[0]) busy() else reply(full) }
        val g = Gemini(listOf("k1", "k2", "k3"), ledger(), LANGS, GEMINI_MODELS, "$api/v1beta", { 0L }, listOf(60_000L), 0L) // a minute of waiting would fail the test
        val t0 = System.currentTimeMillis()
        val r = g.transcribe(ByteArray(10), 598.0) // the app passes one model per recording; the class keeps its own chain
        assertTrue(System.currentTimeMillis() - t0 < 10_000)
        assertTrue(r is Gem.Text && r.model == GEMINI_MODELS[1])
        assertEquals(listOf("${GEMINI_MODELS[0]}:k1", "${GEMINI_MODELS[0]}:k2", "${GEMINI_MODELS[1]}:k1"), asked) // not the third key of the busy model
    }

    /** A 503 from one key does not cost the wait: the next key is asked at once (a real log: 503 on key 1, then 37 s later a 200 on key 2 in 12 s). */
    @Test fun aBusyKeyIsFollowedByTheNextKeyAtOnceNotAfterTheWait() {
        val api = fake { r -> if (tokenOf(r) == "k1") busy() else reply(full) }
        val l = ledger()
        val g = Gemini(listOf("k1", "k2"), l, LANGS, listOf(M), "$api/v1beta", { 0L }, listOf(60_000L), 0L) // a wait of a minute: sleeping once would fail the test
        val t0 = System.currentTimeMillis()
        val r = g.transcribe(ByteArray(10), 598.0)
        assertTrue(System.currentTimeMillis() - t0 < 10_000)
        assertTrue(r is Gem.Text && r.model == M)
        assertEquals(listOf("k1", "k2"), seen.map(tokenOf))
        assertEquals(0L, l.coolUntil(GKey("k1"), M)) // nothing is stored: k1 is free again at the next piece
    }

    @Test fun theModelOrderIsKeptWhenAKeyIsBusy() {
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        val api = fake { r -> asked += modelOf(r) + ":" + tokenOf(r); if (tokenOf(r) == "k1" && modelOf(r) == GEMINI_MODELS[0]) busy() else reply(full) }
        val g = Gemini(listOf("k1", "k2"), ledger(), LANGS, GEMINI_MODELS, "$api/v1beta", { 0L }, listOf(60_000L), 0L)
        assertTrue(g.transcribe(ByteArray(10), 598.0) is Gem.Text)
        assertEquals(listOf("${GEMINI_MODELS[0]}:k1", "${GEMINI_MODELS[0]}:k2"), asked) // the top model's second key before any other model
    }

    @Test fun piecesSpreadOverTheKeysAndEveryKeyOutForTheDayEndsThisModel() {
        val api = fake { r -> reply(if (r.marker == 3) lines(0, 238) else full) }
        recording(Transcriber(gem(api, ledger(), gap = 100, keys = listOf("k1", "k2"))), 34) // 4 pieces: the key whose slot comes first takes each
        assertEquals(setOf("k1", "k2"), seen.map(tokenOf).toSet()); assertEquals(2, seen.count { tokenOf(it) == "k1" })
        seen.clear(); server?.close()
        val daily = fake { dailyLimit }
        val l = ledger()
        assertEquals(TxFail.MODEL, failure { recording(Transcriber(gem(daily, l, keys = listOf("k1", "k2"))), 1) }!!.kind)
        assertEquals(2, seen.size) // each key answered 429 once; then both are out until tomorrow
        assertTrue(listOf("k1", "k2").all { l.coolUntil(GKey(it), M) > System.currentTimeMillis() + 60 * 60_000 })
    }

    // --- the model chain: cooldowns are per (key, model) ---

    private val chain = listOf("m-top", "m-mid", "m-lite")
    private val modelOf = { r: Seen -> r.path.substringAfter("/models/").substringBefore(":") }
    private val dailyLimit = 429 to """{"error":{"details":[{"violations":[{"quotaId":"GenerateRequestsPerDayPerProjectPerModel"}]}]}}"""

    @Test fun theBestModelAnswersAndTheOthersAreNotAsked() {
        val api = fake { reply(full) }
        val g = gem(api, ledger(), models = chain)
        assertEquals(full, Tx.overModels(chain, emptyPieces()) { m -> Transcriber(g).transcribeRecording(frames(9, 58), rate, 1, 2, emptyPieces(), model = m) })
        assertEquals(listOf("m-top"), seen.map(modelOf))
    }

    @Test fun aDailyLimitOnOneModelLeavesTheKeyFreeForTheNextAndIsKept() {
        val l = ledger()
        val k = GKey("gk")
        val api = fake { r -> if (modelOf(r) == "m-top") dailyLimit else reply(full) }
        val w = Transcriber(gem(api, l, models = chain))
        fun run() = Tx.overModels(chain, emptyPieces()) { m -> w.transcribeRecording(frames(9, 58), rate, 1, 2, emptyPieces(), model = m) }
        assertEquals(full, run())
        assertEquals(listOf("m-top", "m-mid"), seen.map(modelOf)) // 429 on the best one: this model cannot finish, the whole recording goes to the next
        assertEquals(setOf("gemini:m-mid"), w.used) // the text says which model wrote it
        assertTrue(l.coolUntil(k, "m-top") > System.currentTimeMillis() + 60 * 60_000) // until midnight Pacific
        assertEquals(0L, l.coolUntil(k, "m-mid")); assertEquals(0L, l.refusedUntil(k)) // the key is not cooled for the other models
        assertEquals(KeyStatus.Works, geminiStatus(l, "gk", models = chain)) // and shows as working: one model still has room
        seen.clear()
        assertEquals(full, run())
        assertEquals(listOf("m-mid"), seen.map(modelOf)) // the exhausted model is not tried again today
    }

    @Test fun aKeyIsCoolingOnlyWhenEveryModelIsAndTheCooldownSurvivesARestart() {
        val sp = c.getSharedPreferences("shared-ledger", Context.MODE_PRIVATE)
        fun ledgerOn() = Ledger(sp) { "2026-12-02" }
        val api = fake { dailyLimit }
        val e = failure { Tx.overModels(chain, emptyPieces()) { m -> Transcriber(gem(api, ledgerOn(), models = chain)).transcribeRecording(frames(1), rate, 1, 2, emptyPieces(), model = m) } }!!
        assertEquals(TxFail.QUOTA, e.kind); assertEquals(chain, seen.map(modelOf)) // each model once, then out for the day
        val back = Ledger(sp) { "2026-12-02" } // a new process reads the same file
        assertTrue(chain.all { back.coolUntil(GKey("gk"), it) > System.currentTimeMillis() + 60 * 60_000 })
        val status = geminiStatus(back, "gk", models = chain)
        assertTrue(status is KeyStatus.Cooling && status.untilMs > System.currentTimeMillis())
        sp.edit().remove("cool:${"gk".hashCode()}:m-lite").apply() // one model has room again
        assertEquals(KeyStatus.Untested, geminiStatus(Ledger(sp) { "2026-12-02" }, "gk", models = chain))
    }

    @Test fun aModelThatDoesNotExistIsSkippedForTheDay() {
        val l = ledger()
        val api = fake { r -> if (modelOf(r) == "m-top") 404 to """{"error":{"code":404,"status":"NOT_FOUND"}}""" else reply(full) }
        val w = Transcriber(gem(api, l, models = chain))
        assertEquals(full, Tx.overModels(chain, emptyPieces()) { m -> w.transcribeRecording(frames(9, 58), rate, 1, 2, emptyPieces(), model = m) })
        assertEquals(listOf("m-top", "m-mid"), seen.map(modelOf))
        assertTrue(l.coolUntil(GKey("gk"), "m-top") > System.currentTimeMillis() + 60 * 60_000)
    }

    /** Re-transcribing goes through the same list and the same one-model-per-recording rule as a new call: Transcribe.kt has no other list, and no lite model exists any more. */
    @Test fun reTranscribingUsesTheModelsOfNewCallsAndNeverALiteOne() {
        val main = java.io.File("src/main/kotlin/app/grabador")
        assertTrue(GEMINI_MODELS.none { "lite" in it })
        val tx = main.resolve("Transcribe.kt").readLines()
        assertEquals(1, tx.count { "overModels(models, " in it }) // new calls and re-transcription: one call, each recording whole on one of them
        assertEquals(0, tx.count { "overModels(GEMINI" in it })
    }

    @Test fun theLanguagesOfTheSettingReachTheRequest() {
        val api = fake { reply(full) }
        Transcriber(gem(api, ledger(), languages = listOf("ca", "es", "en"))).transcribeRecording(frames(9, 58), rate, 1, 2, emptyPieces())
        val text = JSONObject(seen.single().body.decodeToString()).getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(1).getString("text")
        assertTrue(text, text.endsWith("The speakers usually use Catalan, Spanish and English, possibly mixed in the same sentence. Any other language they speak is written as it is spoken, in its own script."))
        assertEquals("Transcribe this entire phone call verbatim, from the first second to the last, in the original language(s) as spoken. " +
            "Write every line as [mm:ss] Speaker: text. Start a new line at every change of speaker and at least every 30 seconds. " +
            "Label each speaker, in this order: by name only when the audio makes it clear (someone says it, or greets the other by it); else by their role in the call " +
            "(for example the organisation that answers, \"Operadora\", \"Asesor\"); else by the voice as \"Hombre 1\", \"Mujer 1\", \"Hombre 2\". " +
            "Never guess a name, and keep the same label for the same voice throughout. Do not skip, summarize or translate anything; continue until the audio ends. " +
            "If there is no intelligible speech, output nothing at all; never invent text for silence, music or noise. The speakers usually use Romanian. Any other language they speak is written as it is spoken, in its own script.", geminiPrompt(listOf("ro")))
    }

    // --- pacing and the order of the models ---

    @Test fun requestsStartAtLeastTheGapApart() {
        val api = fake { r -> reply(if (r.marker == 3) lines(0, 238) else full) }
        recording(Transcriber(gem(api, ledger(), gap = 250)), 34) // 4 pieces
        val at = seen.map { it.at }.sorted()
        assertEquals(4, at.size)
        assertTrue(at.zipWithNext().all { (a, b) -> (b - a) / 1_000_000 >= 200 }) // 250 ms gap, measured on the receiving side
    }

    /** The order is the contract: hydrogen, 3.6, 3.8; gemini-3-flash (404 on the API) and a lite model is in no list. */
    @Test fun theModelsAreTriedInTheAgreedOrderOneWholeRecordingEach() {
        assertEquals(listOf("gemini-4-hydrogen", "gemini-3.6-flash", "gemini-3.8-flash"), GEMINI_MODELS)
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        val api = fake { r -> asked += modelOf(r); if (modelOf(r) == GEMINI_MODELS[0] || modelOf(r) == GEMINI_MODELS[1]) dailyLimit else reply(full) }
        val g = Gemini(listOf("gk"), ledger(), LANGS, GEMINI_MODELS, "$api/v1beta", { 0L }, listOf(0L, 0L), 0L)
        val w = Transcriber(g)
        assertEquals(full, Tx.overModels(GEMINI_MODELS, emptyPieces()) { m -> w.transcribeRecording(frames(9, 58), rate, 1, 2, emptyPieces(), model = m) }) // the top two are over their day: the third answers
        assertEquals(GEMINI_MODELS, asked) // in that order, each once
        assertEquals(setOf("gemini:${GEMINI_MODELS[2]}"), w.used)
    }

    @Test fun theGapIsTheFreeLimitOfTheModelsAndEachKeyAndModelHasItsOwnClock() {
        assertEquals(12_000L, GEMINI_GAP_MS) // 5 requests a minute on every model of the list
        val api = fake { reply(full) }
        val l = ledger()
        val slow = GEMINI_MODELS[0]; val other = GEMINI_MODELS[1]
        val g = Gemini(listOf("gk"), l, LANGS, listOf(slow), "$api/v1beta", waitsMs = listOf(0L, 0L), coolWaitMs = 0L) // the default gap
        val before = System.currentTimeMillis()
        recording(Transcriber(g), 9, 58)
        val k = GKey("gk")
        assertTrue(l.nextSlot(k, slow) >= before + 11_900) // 12 s reserved after the request
        assertEquals(0L, l.nextSlot(k, other)) // the other model's clock is untouched: its quota is separate
        assertTrue(l.slot(k, other, GEMINI_GAP_MS) <= System.currentTimeMillis()) // and its first request does not wait
    }

    @Test fun theNextSlotIsKeptInTheLedgerSoTwoCallsShareOneClockPerKey() {
        val api = fake { reply(full) }
        val l = ledger()
        val k = GKey("gk")
        assertTrue(l.slot(k, M, 5_000) <= System.currentTimeMillis() && l.nextSlot(k, M) > System.currentTimeMillis() + 4_000)
        assertTrue(l.slot(k, M, 5_000) >= System.currentTimeMillis() + 4_000) // a second asker (another pass, another instance) waits behind the first
        val other = ledger()
        assertTrue(other.slot(k, M, 5_000) <= System.currentTimeMillis()) // a ledger of its own: no wait
        val shared = ledger()
        recording(Transcriber(gem(api, shared, gap = 250)), 9, 58); recording(Transcriber(gem(api, shared, gap = 250)), 9, 58) // two instances, one ledger
        val at = seen.map { it.at }.sorted()
        assertTrue(at.zipWithNext().all { (a, b) -> (b - a) / 1_000_000 >= 200 })
    }

    // --- the debug record: one `txrun` line per recording ---

    private val rec = Library.Rec(android.net.Uri.parse("content://x/1"), "2026-12-02_10-00-00_manual_0a1b2c3d4e5f", 1, 120_000, 4321)
    private fun withUsage(r: Pair<Int, String>) = r.first to JSONObject(r.second).put("usageMetadata", JSONObject().put("promptTokenCount", 1200).put("candidatesTokenCount", 340).put("thoughtsTokenCount", 55)).toString()

    @Test fun theRecordOfARecordingThatWentThroughHasTheModelTheTimeAndTheTokens() {
        val text = lines(0, 90)
        Prefs(c).languages = LANGS
        var n = 0
        val api = fake { if (n++ == 0) busy() else withUsage(reply(text)) }
        val run = TxRun(rec, "new", "auto")
        val out = Transcriber(gem(api, ledger())).transcribeRecording(frames(2), rate, 1, 2, emptyPieces(), run = run)
        val j = run.json(c, out, null)
        assertEquals("ok", j.getString("outcome")); assertEquals("gemini", j.getString("family")); assertEquals(M, j.getString("model"))
        assertEquals("grabador", j.getString("tool")); assertEquals("new", j.getString("kind")); assertEquals("auto", j.getString("trigger"))
        assertEquals(rec.name, j.getString("audio")); assertEquals(120.0, j.getDouble("audio_s"), 0.0); assertEquals(4321, j.getInt("bytes")); assertEquals("es,ro", j.getString("lang_hint"))
        assertEquals(out.length, j.getInt("chars")); assertEquals(1, j.getInt("pieces")); assertEquals(listOf(M), (0 until j.getJSONArray("models_tried").length()).map { j.getJSONArray("models_tried").getString(it) })
        assertTrue(j.isNull("error")); assertTrue(j.getLong("total_ms") >= 0)
        val a = j.getJSONArray("attempts")
        assertEquals(listOf("http_503", "ok"), (0 until a.length()).map { a.getJSONObject(it).getString("result") })
        assertEquals(503, a.getJSONObject(0).getInt("http")); assertTrue(a.getJSONObject(0).isNull("tokens_in")) // an error answer has no usage
        a.getJSONObject(1).let { assertEquals(M, it.getString("model")); assertEquals("…", it.getString("key")); assertEquals(0, it.getInt("piece")); assertEquals(1200, it.getInt("tokens_in")); assertEquals(340, it.getInt("tokens_out")); assertEquals(55, it.getInt("tokens_thinking")) }
        assertFalse("línea número" in j.toString()) // never the text
    }

    @Test fun theRecordOfAFailedRecordingHasTheErrorAndEveryAttempt() {
        var n = 0
        val api = fake { if (n++ == 0) 429 to """{"error":{"code":429,"status":"RESOURCE_EXHAUSTED","details":[{"retryDelay":"0s"}]}}""" else busy() }
        val run = TxRun(rec, "redo", "manual")
        val e = failure { Transcriber(gem(api, ledger())).transcribeRecording(frames(2), rate, 1, 2, emptyPieces(), run = run) }!!
        val j = run.json(c, null, e)
        assertEquals("error", j.getString("outcome")); assertTrue(j.getString("error").startsWith("${e.kind}: Gemini")); assertTrue(j.isNull("model"))
        assertEquals("redo", j.getString("kind")); assertEquals("manual", j.getString("trigger")); assertEquals(0, j.getInt("chars"))
        val a = j.getJSONArray("attempts")
        assertEquals(listOf("http_429", "cooling"), (0 until a.length()).map { a.getJSONObject(it).getString("result") }) // the key rests a second after the 429 and the test allows no wait
        assertTrue(a.getJSONObject(1).isNull("key"))
    }

    @Test fun theRecordHasNoPhoneNumber() {
        val r = Library.Rec(android.net.Uri.parse("content://x/1"), "2026-12-02_10-00-00_+34600123123_entrante_0a1b2c3d4e5f", 1, 120_000, 4321)
        assertEquals("2026-12-02_10-00-00_#_entrante_0a1b2c3d4e5f", TxRun(r, "new", "auto").json(c, "x", null).getString("audio"))
    }

    @Test fun theRecordNamesWhoStoppedTheRecording() {
        assertTrue(TxRun(rec, "new", "auto").json(c, "x", null).isNull("stop_by")) // no fact (old recording)
        Facts(c).put(rec.key, Fact("MIC", stopBy = "voip_end"))
        assertEquals("voip_end", TxRun(rec, "new", "auto").json(c, "x", null).getString("stop_by"))
    }

    @Test fun theEndOfARecordingWritesOneTxrunLineWithoutItsText() {
        val name = "2026-12-02_10-00-00_manual_0a1b2c3d4e5f"
        Tx.file(c, name).writeText("old")
        org.robolectric.shadows.ShadowLog.clear()
        TxStates(c)[rec.key] = "redo"
        assertNull(Tx.redoAll(c, listOf(rec), TxStates(c), { false }, kick = false) { "new text" to TxInfo(listOf("gemini:$M"), null, 0) })
        val line = org.robolectric.shadows.ShadowLog.getLogsForTag("Grabador").map { it.msg }.single { it.startsWith("txrun ") }
        val j = JSONObject(line.removePrefix("txrun "))
        assertEquals("redo", j.getString("kind")); assertEquals("manual", j.getString("trigger")); assertEquals("ok", j.getString("outcome")); assertEquals(8, j.getInt("chars"))
        assertFalse("new text" in line)
    }
}
