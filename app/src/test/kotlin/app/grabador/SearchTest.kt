package app.grabador

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTest {
    private val dir = Files.createTempDirectory("idx").toFile()

    @Test fun accentsAndCaseFold() {
        Index(File(dir, "a.db").path).use { idx ->
            idx.put("2026-12-01_10-00-00_+34976123456_entrante_0a1b2c3d4e5f", "Te llamó la Agencia Tributaria por la declaración")
            idx.put("2026-12-01_11-00-00_manual_1a1b2c3d4e5f", "Hablamos del camion de mudanzas")
            for (q in listOf("llamo", "LLAMÓ", "declaracion", "tributaría")) assertEquals(q, 1, idx.search(q).size)
            assertEquals("2026-12-01_11-00-00_manual_1a1b2c3d4e5f", idx.search("camión").single().name)
            val hit = idx.search("declaracion").single()
            assertTrue(hit.snippet, hit.snippet.contains("${HIT_ON}declaración$HIT_OFF"))
            assertEquals(1, idx.search("zaragoza").size) // place of the number
            assertEquals(1, idx.search("976123456").size) // number without +34
            assertEquals(1, idx.search("decla").size) // prefix while typing
        }
    }

    @Test fun queryNeverBreaks() {
        assertNull(ftsQuery("  ¿?! "))
        assertEquals("\"a\" \"AND\" \"b\"*", ftsQuery("a AND b")) // operators become plain words
        Index(File(dir, "b.db").path).use { idx ->
            idx.put("x", "hola")
            for (q in listOf("\"", "a OR", "NEAR(", "*", "-x", "col:hola", "hola\"")) idx.search(q) // no syntax error escapes
        }
    }

    @Test fun stampsStayInTheTextButNotInTheIndex() {
        val text = "[00:00] Alo, bună ziua.\n[00:31] ¿Con quién hablo?\n[74:12] Hasta luego"
        Index(File(dir, "c.db").path).use { idx ->
            idx.put("x", text)
            assertEquals(1, idx.search("quien hablo").size)
            assertTrue(idx.search("quien").single().snippet, !idx.search("quien").single().snippet.contains("31"))
            assertEquals(0, idx.search("74").size) // a stamp is not a word to find
            assertEquals(1, idx.search("buna ziua").size)
        }
    }

    @Test fun spacedStampsAndNonSpeechTagsAreNotInTheIndexAndAnOldIndexIsRebuilt() {
        Index(File(dir, "d.db").path).use { idx ->
            idx.put("x", "[ 00:00 ] [MUSIC] Alo [ 00:08 ] buna ziua <noise> prieten")
            assertEquals("Alo buna ziua prieten", idx.search("alo").single().snippet.replace(HIT_ON.toString(), "").replace(HIT_OFF.toString(), "").replace(Regex("\\s+"), " ").trim())
            assertEquals(0, idx.search("music").size)
            assertEquals(0, idx.version()) // rows written outside rebuild() carry no version: an index of 1.9.0 or before is rebuilt on the next start
            val texts = Files.createTempDirectory("tx").toFile().also { File(it, "x.txt").writeText("[00:00] hola") }
            idx.rebuild(texts)
            assertEquals(INDEX_VERSION, idx.version())
        }
    }
}
