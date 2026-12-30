package app.grabador

import java.io.File
import java.nio.file.Files
import java.text.Normalizer
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTest {
    private val idx = Index()
    @Test fun accentsAndCaseFold() {
        idx.put("2026-12-01_10-00-00_+34915123456_entrante_0a1b2c3d4e5f", "Te llamó el taller por la revisión")
        idx.put("2026-12-01_11-00-00_manual_1a1b2c3d4e5f", "Hablamos del camion de mudanzas")
        for (q in listOf("llamo", "LLAMÓ", "revision", "tallér", "llamo\u0301")) assertEquals(q, 1, idx.search(q).size)
        assertEquals("2026-12-01_11-00-00_manual_1a1b2c3d4e5f", idx.search("camión").single())
        assertEquals(1, idx.search("madrid").size) // place of the number
        assertEquals(1, idx.search("915123456").size) // number without +34
        assertEquals(1, idx.search("revis").size) // prefix while typing
        assertEquals(1, idx.search("madrid taller").size) // one word in the caller, one in the text
    }

    @Test fun wordsAreWholeExceptTheLast() {
        idx.put("x", "La llamada del banco. ¿Banco? Sí: banco-hipoteca")
        assertEquals(0, idx.search("llama banco").size) // not the last word: whole
        assertEquals(1, idx.search("banco llama").size)
        assertEquals(0, idx.search("amada").size) // never the middle of a word
        assertEquals(1, idx.search("hipoteca banco").size)
        assertEquals(1, idx.search("llam").size)
    }

    @Test fun otherScriptsKeepTheirLetters() {
        idx.put("ko", "한국어 전화"); idx.put("hi", "नमस्ते दुनिया"); idx.put("ru", "Добрый вечер"); idx.put("ro", "Bună ziua, mulțumesc"); idx.put("emoji", "vale 😀hola❤\uFE0Fadiós")
        assertEquals(listOf("ko"), idx.search("한국어")); assertEquals(0, idx.search("하").size) // no decomposed syllable
        assertEquals(listOf("hi"), idx.search("नमस्ते"))
        assertEquals(listOf("ru"), idx.search("ДОБРЫЙ"))
        assertEquals(listOf("ro"), idx.search("multumesc"))
        assertEquals(1, idx.search("hola").size); assertEquals(1, idx.search("adios").size)
    }

    @Test fun queryNeverBreaks() {
        idx.put("x", "hola"); idx.put("empty", ""); idx.put("long", "a".repeat(500) + " hola " + "b".repeat(500))
        for (q in listOf("", "  ¿?! ", "\"", "*")) assertTrue(idx.search(q).isEmpty())
        for (q in listOf("a OR", "NEAR(", "-x", "col:hola", "hola\"", "aaa", "bbb", "\uD83D", "\u0301")) idx.search(q)
        assertEquals(2, idx.search("\"hola\"*").size)
    }

    @Test fun stampsAndNonSpeechTagsAreNotSearched() {
        idx.put("x", "[00:00] Alo, bună ziua.\n[00:31] ¿Con quién hablo?\n[74:12] Hasta luego")
        assertEquals(1, idx.search("quien hablo").size)
        assertEquals(0, idx.search("31").size)
        assertEquals(0, idx.search("74").size) // a stamp is not a word to find
        idx.put("x", "[ 00:00 ] [MUSIC] Alo [ 00:08 ] buna ziua <noise> prieten")
        assertEquals(1, idx.search("alo buna ziua prieten").size)
        assertEquals(0, idx.search("music").size); assertEquals(0, idx.search("quien").size) // the text that was replaced is gone
    }

    @Test fun mostHitsFirstThenTheNewest() {
        idx.put("2026-12-01_a", "pan"); idx.put("2026-12-03_b", "pan"); idx.put("2026-12-02_c", "pan y más pan")
        assertEquals(listOf("2026-12-02_c", "2026-12-03_b", "2026-12-01_a"), idx.search("pan"))
        assertEquals(2, idx.search("pan", limit = 2).size)
        idx.remove("2026-12-02_c"); assertEquals(listOf("2026-12-03_b", "2026-12-01_a"), idx.search("pan"))
    }

    @Test fun theTextsOfTheFolderAreReadAtTheFirstSearchAndLaterChangesWin() {
        val dir = Files.createTempDirectory("tx").toFile()
        File(dir, "a.txt").writeText("la cita del médico"); File(dir, "b.txt").writeText("comprar pan"); File(dir, "c.txt.part").writeText("medico")
        val live = Index(dir)
        File(dir, "b.txt").writeText("otro médico"); live.put("b", "otro médico") // before anything was read
        assertEquals(setOf("a", "b"), live.search("medico").toSet())
        File(dir, "a.txt").delete(); live.remove("a")
        assertEquals(listOf("b"), live.search("medico"))
    }

    @Test fun manyThreadsNeverBreakItAndTheLastWriteStays() {
        val errors = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        (0 until 8).map { t -> Thread { runCatching { repeat(300) { i -> idx.put("$t-${i % 20}", "hola número $i"); idx.search("hola num"); if (i % 3 == 0) idx.remove("$t-${i % 20}") } }.onFailure { errors += it } }.apply { start() } }.forEach { it.join() }
        assertTrue(errors.toString(), errors.isEmpty())
        for (t in 0 until 8) for (k in 0 until 20) assertEquals(if ((280 + k) % 3 == 0) 0 else 1, idx.search("hola número ${280 + k}", 500).count { it == "$t-$k" })
    }

    /** Against the plainest reading of the rules: split into words, take the accents off, compare. */
    @Test fun sameAnswersAsANaiveSearch() {
        fun words(s: String) = Regex("[\\p{L}\\p{N}]+").findAll(Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").lowercase()).map { it.value }.toList()
        val rnd = Random(11)
        val pool = listOf("a", "al", "ala", "ál", "Alá", "n", "ñ", "Año", "ano", "anos", "ș", "Și", "1", "12", "121", "él", "El", "elă", "e\u0301l")
        val gaps = listOf(" ", "  ", ", ", ". ", "-", "\n", " ¿", "… ", "'", "/")
        fun phrase(n: Int) = (1..n).joinToString("") { pool.random(rnd) + gaps.random(rnd) }
        val texts = (0 until 60).associate { "2026-%03d".format(it) to phrase(rnd.nextInt(0, 14)) }.toMutableMap()
        texts.forEach { (n, t) -> idx.put(n, t) }
        repeat(1500) { round ->
            if (round % 10 == 0) texts.keys.random(rnd).let { n -> if (rnd.nextBoolean()) { texts[n] = phrase(8); idx.put(n, texts[n]!!) } else if (texts.size > 30) { texts.remove(n); idx.remove(n) } }
            val q = phrase(rnd.nextInt(1, 4))
            val w = words(q)
            fun match(k: Int, word: String) = if (k == w.lastIndex) word.startsWith(w[k]) else word == w[k]
            val expected = texts.filterValues { t -> words(t).let { said -> w.indices.all { k -> said.any { match(k, it) } } } }.keys
            assertEquals(q, expected, idx.search(q, 1000).toSet())
        }
    }
}
