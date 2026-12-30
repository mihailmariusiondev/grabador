package app.grabador

import android.content.Context
import app.grabador.ui.parseName
import java.io.File
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

// Search is a scan over the folded texts, held in memory: a few thousand calls take milliseconds, so there is no index on disk to keep in step.

/** Around the matched words in the snippets of [app.grabador.ui.moments]. */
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
    /** [who] and [text] are folded with a space on each side, so a whole word is " word ". */
    private class Row(val who: String, val text: String)

    private val rows = ConcurrentHashMap<String, Row>()

    @Synchronized private fun load() {
        dir?.listFiles { f -> f.extension == "txt" && !rows.containsKey(f.nameWithoutExtension) }?.forEach { f -> runCatching { add(f.nameWithoutExtension, f.readText()) }.onFailure { diag("search: a text cannot be read", it) } }
        dir = null
    }

    private fun add(name: String, body: String) { rows[name] = Row(" ${fold(composed(who(name)))} ", " ${fold(composed(spoken(body)))} ") }

    @Synchronized fun put(name: String, body: String) = add(name, body)

    @Synchronized fun remove(name: String) { rows.remove(name) }

    /** Names of the recordings holding every word of [input], the last one as the start of a word so results come while typing: those with more hits first, then the newest. */
    fun search(input: String, limit: Int = 50): List<String> {
        val typed = searchWords(input)
        if (typed.isEmpty()) return emptyList()
        load()
        val words = typed.mapIndexed { i, w -> if (i == typed.lastIndex) " $w" else " $w " }.distinct()
        return rows.entries.mapNotNull { (name, row) ->
            var n = 0
            for (w in words) n += (count(row.who, w) + count(row.text, w)).also { if (it == 0) return@mapNotNull null }
            name to n
        }.sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenByDescending { it.first }) // names start with the date
            .take(limit).map { it.first }
    }

    /** Places of [w] in [s]; the space that closes one word opens the next. */
    private fun count(s: String, w: String): Int { var n = 0; var i = s.indexOf(w); while (i >= 0) { n++; i = s.indexOf(w, i + w.length - 1) }; return n }

    /** Searchable caller: the number in the forms people type (+34 915…, 915…) and its place. */
    private fun who(name: String): String {
        val n = parseName(name, 0).number ?: return ""
        val national = n.removePrefix("+34").takeIf { n.startsWith("+34") }
        return listOfNotNull(n, national, place(n)).joinToString(" ")
    }
}

object Search {
    @Volatile private var index: Index? = null

    /** The app's index: it reads the texts at the first search, so this never waits for them. */
    fun get(c: Context): Index = index ?: synchronized(this) {
        index ?: Index(Tx.dir(c)).also { index = it }
    }

    fun put(c: Context, name: String, text: String) = get(c).put(name, text)
}
