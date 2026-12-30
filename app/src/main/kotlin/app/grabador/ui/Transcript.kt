package app.grabador.ui

import app.grabador.HIT_OFF
import app.grabador.HIT_ON
import java.text.Normalizer

/** One line of a transcript as Gemini writes it, `[mm:ss] Speaker: text`: [ms] where it starts (null = a line without a stamp), [speaker] (null = none named), what was said, and [same] = the speaker of the line before, so the name is not repeated. */
data class Turn(val ms: Long?, val speaker: String?, val text: String, val same: Boolean = false)

// a label is a name or a role of one to three words ("Operadora", "Hombre 1", "Ana Gómez"), never a sentence with a colon in it
private val LINE = Regex("""^\s*\[(\d{1,3}):([0-5]\d)]\s*(?:([\p{L}][\p{L}\p{N}.'\- ]{0,30}?):\s+)?(.*)$""")
private val SENTENCE = Regex("(?<=[.?!…])\\s+")
/** A line without a stamp longer than this (old texts are one long line) is cut into paragraphs of whole sentences of about this size. */
private const val PARAGRAPH = 280

/** The lines of [text] as turns; blank lines are dropped. A text with no stamps comes back as paragraphs. */
fun turns(text: String): List<Turn> {
    var last: String? = null
    return text.lines().filter { it.isNotBlank() }.flatMap { line ->
        val m = LINE.matchEntire(line) ?: return@flatMap paragraphs(line.trim()).map { Turn(null, null, it) }.also { last = null }
        val label = m.groupValues[3].trim()
        val who = label.takeIf { it.isNotEmpty() && it.split(' ').size <= 3 }
        val said = if (who == null && label.isNotEmpty()) m.groupValues[3] + ": " + m.groupValues[4] else m.groupValues[4] // a "label" that is a sentence stays in the text
        listOf(Turn((m.groupValues[1].toLong() * 60 + m.groupValues[2].toLong()) * 1000, who, said.trim(), who != null && who == last)).also { last = who }
    }
}

private fun paragraphs(line: String): List<String> {
    if (line.length <= PARAGRAPH) return listOf(line)
    val out = mutableListOf(StringBuilder())
    for (s in line.split(SENTENCE)) { if (out.last().length >= PARAGRAPH / 2 && out.last().length + s.length > PARAGRAPH) out += StringBuilder(); if (out.last().isNotEmpty()) out.last().append(' '); out.last().append(s) }
    return out.map { it.toString() }
}

/** The latest words of a live text, about [most] characters of them from a whole word on; "" while nothing is said. */
fun latest(text: String, most: Int): String {
    val end = if (text.length > 4 * most) text.takeLast(4 * most).substringAfter('\n') else text // an hour of text is not read through twice a second
    val all = turns(end).joinToString(" ") { it.text.removePrefix(OPEN) }
    return if (all.length <= most) all else "…" + all.substring(all.indexOf(' ', all.length - most) + 1)
}

/** What a live text writes before words that are not final yet. */
const val OPEN = "~ "

/** The turn being heard at [ms]: the last one that has begun; -1 before the first, or in a text without stamps. */
fun turnAt(turns: List<Turn>, ms: Long): Int = turns.indexOfLast { it.ms != null && it.ms <= ms }

/** Lower case and without accents, one character for each one, so a place found here is the same place in the text. */
internal fun plain(s: String) = String(CharArray(s.length) { i -> s[i].let { c -> (if (c < '\u0080') c else Normalizer.normalize(c.toString(), Normalizer.Form.NFD)[0]).lowercaseChar() } })

/** [speaker] is the person who records: their name as they wrote it, or its first word. */
fun isMe(speaker: String?, ownName: String): Boolean {
    val s = plain(speaker ?: return false); val me = plain(ownName.trim())
    return s == "tu" || (me.isNotEmpty() && (s == me || s == me.substringBefore(' ')))
}

private val WORD = Regex("[\\p{L}\\p{N}]+")

/** A moment of a recording that answers a search: where it is ([ms], null in a text without stamps), who says it and the words around the hit, marked with [HIT_ON] and [HIT_OFF]. */
data class Moment(val ms: Long?, val speaker: String?, val snippet: String)

/** The turns where the words of [query] are said, with the search's own rules (accents and case aside, whole words, the last one may be half typed). With several words, the turns that hold most of them. */
fun moments(turns: List<Turn>, query: String): List<Moment> {
    val words = WORD.findAll(plain(query)).map { it.value }.toList().ifEmpty { return emptyList() }
    val found = turns.mapNotNull { t ->
        val hits = WORD.findAll(plain(t.text)).mapNotNull { w -> words.withIndex().firstOrNull { (i, q) -> w.value == q || (i == words.lastIndex && w.value.startsWith(q)) }?.let { it.index to w.range } }.toList()
        if (hits.isEmpty()) null else Triple(hits.distinctBy { it.first }.size, t, hits.map { it.second })
    }
    val most = found.maxOfOrNull { it.first }
    return found.filter { it.first == most }.map { (_, t, hits) -> Moment(t.ms, t.speaker, around(t.text, hits)) }
}

/** [text] from the sentence of the first hit on, or from a few words before it when the sentence is long: the hit is always in sight. */
private fun around(text: String, hits: List<IntRange>): String {
    val at = hits.first().first
    val sentence = SENTENCE.findAll(text).lastOrNull { it.range.last < at }?.let { it.range.last + 1 } ?: 0
    val from = if (at - sentence <= 24) sentence else text.indexOf(' ', at - 18).let { if (it in 0 until at) it + 1 else at }
    val out = StringBuilder(if (from > sentence) "…" else "")
    var i = from
    for (h in hits) { out.append(text, i, h.first).append(HIT_ON).append(text, h.first, h.last + 1).append(HIT_OFF); i = h.last + 1 }
    return out.append(text, i, text.length).toString()
}
