package app.grabador

import app.grabador.ui.Turn
import app.grabador.ui.turns
import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptTest {
    @Test fun aGeminiLineSplitsIntoTimeSpeakerAndWords() {
        assertEquals(listOf(Turn(9_000, "Operadora", "Ah sí, ya está listo.", 0)), turns("[00:09] Operadora: Ah sí, ya está listo."))
    }

    @Test fun eachVoiceKeepsItsInkInOrderOfFirstAppearanceAndARepeatedSpeakerIsMarked() {
        val t = turns("[00:00] Operadora: Hola.\n[00:04] Tú: Hola.\n[00:06] Tú: Llamaba por el coche.\n[01:10] Operadora: Vale.")
        assertEquals(listOf(0, 1, 1, 0), t.map { it.voice })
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

    @Test fun namesWithNumbersAndAccentsAreSpeakers() {
        assertEquals(listOf("Hombre 1", "Ana Gómez"), turns("[00:00] Hombre 1: sí\n[00:02] Ana Gómez: no").map { it.speaker })
    }

    @Test fun anHourLongStampIsMinutesPastSixty() {
        assertEquals(3_725_000L, turns("[62:05] Tú: fin").single().ms)
    }
}
