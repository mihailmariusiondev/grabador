package app.grabador.ui

/**
 * One line of a transcript as Gemini writes it, `[mm:ss] Speaker: text`: [ms] where it starts (null = a line without a stamp), [speaker] (null = none named) and what was said.
 * [voice] is the speaker's place in order of first appearance (0, 1, …; -1 without a speaker), which picks its ink; [same] = the speaker of the line before, so the name is not repeated.
 */
data class Turn(val ms: Long?, val speaker: String?, val text: String, val voice: Int = -1, val same: Boolean = false)

// a label is a name or a role of one to three words ("Operadora", "Hombre 1", "Ana Gómez"), never a sentence with a colon in it
private val LINE = Regex("""^\s*\[(\d{1,3}):([0-5]\d)]\s*(?:([\p{L}][\p{L}\p{N}.'\- ]{0,30}?):\s+)?(.*)$""")

/** The lines of [text] as turns; blank lines are dropped. A text with no stamps comes back as one turn per paragraph, unchanged. */
fun turns(text: String): List<Turn> {
    val voices = mutableListOf<String>()
    var last: String? = null
    return text.lines().filter { it.isNotBlank() }.map { line ->
        val m = LINE.matchEntire(line)
        val ms = m?.let { (it.groupValues[1].toLong() * 60 + it.groupValues[2].toLong()) * 1000 }
        val who = m?.groupValues?.get(3)?.trim()?.takeIf { it.isNotEmpty() && it.split(' ').size <= 3 }
        val said = when {
            m == null -> line.trim()
            who == null && m.groupValues[3].isNotEmpty() -> (m.groupValues[3] + ": " + m.groupValues[4]).trim() // a "label" that is a sentence stays in the text
            else -> m.groupValues[4].trim()
        }
        val voice = who?.let { w -> voices.indexOf(w).takeIf { it >= 0 } ?: voices.size.also { voices += w } } ?: -1
        Turn(ms, who, said, voice, who != null && who == last).also { last = who }
    }
}
