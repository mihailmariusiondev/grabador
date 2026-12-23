package app.grabador

import android.content.Context
import app.grabador.ui.parseName
import java.io.File
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

// Search is a scan over the folded texts, held in memory: a few thousand calls take milliseconds, so there is no index on disk to keep in step.

/** One result: [snippet] has the matched words between [HIT_ON] and [HIT_OFF]. */
class Hit(val name: String, val snippet: String)

const val HIT_ON = '\u0002'
const val HIT_OFF = '\u0003'

private val ACCENTS = '\u0300'..'\u036f'
private val STRAY_ACCENTS = Regex("[\u0300-\u036f]")

/** [s] with each accented letter as one character: what [fold] needs to keep places. */
private fun composed(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).replace(STRAY_ACCENTS, "")

/** [composed] text in lower case, without diacritics and with a space for everything that is not part of a word; the same length, so a place in one is the same place in the other. */
private fun fold(s: String): String {
    val out = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val ch = s[i]
        val cp = s.codePointAt(i)
        val word = Character.isLetterOrDigit(cp) || when (Character.getType(cp).toByte()) {
            Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
            Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK -> i > 0 && out[i - 1] != ' ' // the vowel signs of Hindi and others belong to their word
            else -> false
        }
        when {
            cp > 0xFFFF -> { if (word) out.append(ch).append(s[i + 1]) else out.append("  "); i++ }
            !word -> out.append(' ')
            ch < '\u0080' -> out.append(ch.lowercaseChar())
            else -> { // only a Latin-style accent comes off: a Korean syllable or a Japanese voiced kana also decomposes, into other letters
                val d = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
                out.append((if (d.length > 1 && d[1] in ACCENTS) d[0] else ch).lowercaseChar())
            }
        }
        i++
    }
    return out.toString()
}

/** The words of [input] as the search compares them. */
internal fun searchWords(input: String): List<String> = fold(composed(input)).split(' ').filter { it.isNotEmpty() }

/** The texts of [dir] (<name>.txt; null = none), read at the first search. Every call but the constructor may read files: never on the main thread. */
class Index(private var dir: File? = null) {
    /** [who] and [text] are folded with a space on each side, so a whole word is " word "; [body] is the text people see, as UTF-8 (half the memory of a String with accents). */
    private class Row(val who: String, val text: String, val body: ByteArray)

    private val rows = ConcurrentHashMap<String, Row>()

    @Synchronized private fun load() {
        dir?.listFiles { f -> f.extension == "txt" && !rows.containsKey(f.nameWithoutExtension) }?.forEach { f -> runCatching { add(f.nameWithoutExtension, f.readText()) }.onFailure { diag("search: a text cannot be read", it) } }
        dir = null
    }

    private fun add(name: String, body: String) {
        val said = composed(spoken(body))
        rows[name] = Row(" ${fold(composed(who(name)))} ", " ${fold(said)} ", said.toByteArray())
    }

    @Synchronized fun put(name: String, body: String) = add(name, body)

    @Synchronized fun remove(name: String) { rows.remove(name) }

    /** Recordings holding every word of [input], the last one as the start of a word so results come while typing: those with more hits first, then the newest. */
    fun search(input: String, limit: Int = 50): List<Hit> {
        val typed = searchWords(input)
        if (typed.isEmpty()) return emptyList()
        load()
        val words = typed.mapIndexed { i, w -> if (i == typed.lastIndex) " $w" else " $w " }.distinct()
        return rows.entries.mapNotNull { (name, row) ->
            var n = 0
            for (w in words) n += (count(row.who, w) + count(row.text, w)).also { if (it == 0) return@mapNotNull null }
            Triple(name, row, n)
        }.sortedWith(compareByDescending<Triple<String, Row, Int>> { it.third }.thenByDescending { it.first }) // names start with the date
            .take(limit).map { (name, row) -> Hit(name, snippet(row, words)) }
    }

    /** Places of [w] in [s]; the space that closes one word opens the next. */
    private inline fun each(s: String, w: String, at: (Int) -> Unit) { var i = s.indexOf(w); while (i >= 0) { at(i); i = s.indexOf(w, i + w.length - 1) } }
    private fun count(s: String, w: String): Int { var n = 0; each(s, w) { n++ }; return n }

    /** About [SNIPPET] characters of the text around the hits, where most of the [words] are together; the beginning when only the caller matched. */
    private fun snippet(row: Row, words: List<String>): String {
        val body = row.body.decodeToString()
        val hits = ArrayList<Triple<Int, Int, Int>>() // start and end in the body, and which word
        // place i + 1 of the folded text is place i of the body
        words.forEachIndexed { k, w -> each(row.text, w) { i -> hits += Triple(i, row.text.indexOf(' ', i + 1) - 1, k) } }
        hits.sortBy { it.first }
        val first = hits.indices.maxByOrNull { i -> hits.subList(i, hits.size).asSequence().takeWhile { it.second <= hits[i].first + SNIPPET - LEAD }.distinctBy { it.third }.count() }?.let { hits[it].first } ?: 0
        val from = if (first <= LEAD) 0 else row.text.indexOf(' ', first - LEAD + 1).coerceAtMost(first)
        val to = if (from + SNIPPET >= body.length) body.length else maxOf(row.text.lastIndexOf(' ', from + SNIPPET + 1) - 1, hits.firstOrNull { it.first == first }?.second ?: 0)
        val out = StringBuilder(if (from > 0) "…" else "")
        var at = from
        for ((s, e) in hits) if (s >= at && e <= to) { out.append(body, at, s).append(HIT_ON).append(body, s, e).append(HIT_OFF); at = e }
        return out.append(body, at, to).append(if (to < body.length) "…" else "").toString()
    }

    /** Searchable caller: the number in the forms people type (+34 915…, 915…) and its place. */
    private fun who(name: String): String {
        val n = parseName(name, 0).number ?: return ""
        val national = n.removePrefix("+34").takeIf { n.startsWith("+34") }
        return listOfNotNull(n, national, place(n)).joinToString(" ")
    }
}

private const val SNIPPET = 110
/** Characters of a snippet before its first hit. */
private const val LEAD = 35

object Search {
    @Volatile private var index: Index? = null

    /** The app's index: it reads the texts at the first search, so this never waits for them. */
    fun get(c: Context): Index = index ?: synchronized(this) {
        index ?: Index(Tx.dir(c)).also {
            index = it
            for (old in listOf("search.db", "search.db-wal", "search.db-shm")) File(c.filesDir, old).delete() // the SQLite index of 1.x, a copy of the texts
        }
    }

    fun put(c: Context, name: String, text: String) = get(c).put(name, text)
}
