package app.grabador

import app.grabador.ui.Moment
import app.grabador.ui.Turn
import app.grabador.ui.isMe
import app.grabador.ui.moments
import app.grabador.ui.turnAt
import app.grabador.ui.turns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptTest {
    @Test fun aGeminiLineSplitsIntoTimeSpeakerAndWords() {
        assertEquals(listOf(Turn(9_000, "Operadora", "Ah sí, ya está listo.")), turns("[00:09] Operadora: Ah sí, ya está listo."))
    }

    @Test fun aRepeatedSpeakerIsMarked() {
        val t = turns("[00:00] Operadora: Hola.\n[00:04] Tú: Hola.\n[00:06] Tú: Llamaba por el coche.\n[01:10] Operadora: Vale.")
        assertEquals(listOf(false, false, true, false), t.map { it.same })
        assertEquals(70_000L, t[3].ms)
    }

    @Test fun aLabelOfMoreThanThreeWordsIsPartOfWhatWasSaid() {
        val t = turns("[00:03] Y entonces le dije a ella: no.").single()
        assertEquals(null, t.speaker); assertEquals("Y entonces le dije a ella: no.", t.text); assertEquals(3_000L, t.ms)
    }

    @Test fun aLineWithoutSpeakerOrStampStaysAsItIs() {
        assertEquals(listOf(Turn(5_000, null, "texto sin nombre"), Turn(null, null, "Una nota sin marcas.")), turns("[00:05] texto sin nombre\n\n  Una nota sin marcas.  "))
    }

    /** The oldest texts are one line of thousands of characters: they read in paragraphs, with every word in its place. */
    @Test fun anOldTextInOneLineReadsInParagraphs() {
        val one = (1..40).joinToString(" ") { "Esta es la frase número $it de la llamada." }
        val t = turns(one)
        assertTrue(t.size in 4..12); assertTrue(t.all { it.text.length <= 330 && it.text.endsWith(".") && it.ms == null })
        assertEquals(one, t.joinToString(" ") { it.text })
        val unbroken = "palabra ".repeat(200).trim()
        assertEquals(unbroken, turns(unbroken).joinToString(" ") { it.text }) // no sentence to cut at: nothing is lost
    }

    @Test fun namesWithNumbersAndAccentsAreSpeakers() {
        assertEquals(listOf("Hombre 1", "Ana Gómez"), turns("[00:00] Hombre 1: sí\n[00:02] Ana Gómez: no").map { it.speaker })
    }

    @Test fun anHourLongStampIsMinutesPastSixty() {
        assertEquals(3_725_000L, turns("[62:05] Tú: fin").single().ms)
    }

    @Test fun theTurnBeingHeardIsTheLastThatHasBegun() {
        val t = turns("[00:02] A: uno\n[00:10] B: dos\n[00:20] A: tres")
        assertEquals(listOf(-1, 0, 0, 1, 2), listOf(0L, 2_000L, 9_999L, 10_000L, 600_000L).map { turnAt(t, it) })
        assertEquals(-1, turnAt(turns("sin marcas"), 5_000))
    }

    @Test fun thePersonWhoRecordsIsTu() {
        for (label in listOf("Ana Gómez", "ana gomez", "Ana", "Tú")) assertTrue(label, isMe(label, "Ana Gómez"))
        for (label in listOf("Gómez", "Anabel", "Operadora", null)) assertFalse("$label", isMe(label, "Ana Gómez"))
        assertFalse(isMe("Operadora", "")); assertFalse(isMe("", ""))
    }

    // --- where a search is said ---

    private fun Moment.plain() = snippet.replace(HIT_ON, '<').replace(HIT_OFF, '>')

    @Test fun aSearchFindsEveryLineThatSaysItFromItsSentence() {
        val got = moments(turns(Sample.TEXT), "jueves")
        assertEquals(listOf(21_000L, 34_000L, 52_000L, 170_000L), got.map { it.ms })
        assertEquals(listOf("¿Le viene bien el <jueves>?", "Sí, el <jueves> por la mañana me va bien.", "Entonces quedamos el <jueves> a las diez.", "Hasta el <jueves>."), got.map { it.plain() })
    }

    @Test fun accentsAndCaseDoNotMatterAndOnlyTheLastWordMayBeHalfTyped() {
        val t = turns("[00:01] A: Llamó Íñigo.\n[00:05] A: Llamónos.")
        assertEquals(listOf("<Llamó> Íñigo."), moments(t, "llamo i").take(1).map { it.plain() }.map { it.replace("<Íñigo>", "Íñigo") })
        assertEquals(1, moments(t, "llamo x").size) // «llamo» is a whole word here, not the start of «Llamónos»
        assertEquals(2, moments(t, "LLAM").size)
        assertTrue(moments(t, "amó").isEmpty()) // never the middle of a word
        assertTrue(moments(t, "¿?").isEmpty())
    }

    @Test fun ofSeveralWordsTheLinesThatHoldMostOfThem() {
        val t = turns("[00:01] A: El taller abre.\n[00:05] A: El taller abre el jueves.\n[00:09] A: El jueves no.")
        assertEquals(listOf("El <taller> abre el <jueves>."), moments(t, "taller jueves").map { it.plain() })
        assertEquals(2, moments(turns("[00:01] A: El taller.\n[00:09] A: El jueves."), "taller jueves").size) // no line has both
    }

    @Test fun aHitFarInsideALongSentenceIsStillInSight() {
        val s = moments(turns("[00:01] A: Mira que te lo tengo dicho muchas veces y otra más que el fontanero viene el lunes por la tarde"), "lunes").single().plain()
        assertTrue(s, s.startsWith("…") && s.indexOf("<lunes>") in 1..24)
    }
}
