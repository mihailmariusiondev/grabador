package app.grabador

import android.content.Context
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import app.grabador.ui.parseName
import java.io.File

// Full-text search with SQLite FTS5 (https://sqlite.org/fts5.html). Android's own SQLite is built without FTS5 (AOSP
// external/sqlite/dist/Android.bp enables FTS3/FTS4 only), so the app bundles SQLite through androidx.sqlite:sqlite-bundled,
// whose build enables SQLITE_ENABLE_FTS5 (https://developer.android.com/kotlin/multiplatform/sqlite#driver-implementations).

/** One result: [snippet] has the matched words between [HIT_ON] and [HIT_OFF]. */
class Hit(val name: String, val snippet: String)

const val HIT_ON = '\u0002'
const val HIT_OFF = '\u0003'
/** 2 = rows without spaced stamps and non-speech tags (1.9.1). */
const val INDEX_VERSION = 2

/**
 * The words of what was typed, each as an FTS5 string (so no character is an operator; a '"' is doubled), joined by
 * implicit AND, the last one as a prefix so results come while typing. Null when nothing searchable is left.
 * Syntax: https://sqlite.org/fts5.html#fts5_strings and #fts5_prefix_queries.
 */
fun ftsQuery(input: String): String? {
    val words = Regex("[\\p{L}\\p{N}]+").findAll(input).map { it.value }.toList()
    if (words.isEmpty()) return null
    return words.mapIndexed { i, w -> "\"${w.replace("\"", "\"\"")}\"" + if (i == words.lastIndex) "*" else "" }.joinToString(" ")
}

/**
 * The index: table t(name, who, body). `unicode61 remove_diacritics 2` folds case and removes diacritics from every Latin
 * character (https://sqlite.org/fts5.html#unicode61_tokenizer), so "llamó" = "llamo" = "LLAMO"; bm25() orders best first
 * (lower is better, https://sqlite.org/fts5.html#the_bm25_function); snippet() cuts the matched fragment
 * (https://sqlite.org/fts5.html#the_snippet_function). It holds only copies of the texts in filesDir/texto: deleting it
 * loses nothing, [rebuild] makes it again. One connection, used by one thread at a time (SQLITE_THREADSAFE=2).
 */
class Index(path: String) : AutoCloseable {
    private val db: SQLiteConnection = BundledSQLiteDriver().open(path)

    init {
        db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS t USING fts5(name UNINDEXED, who, body, tokenize = 'unicode61 remove_diacritics 2')")
    }

    @Synchronized fun put(name: String, body: String) {
        db.prepare("DELETE FROM t WHERE name = ?").use { it.bindText(1, name); it.step() }
        db.prepare("INSERT INTO t(name, who, body) VALUES (?, ?, ?)").use {
            it.bindText(1, name); it.bindText(2, who(name)); it.bindText(3, spoken(body)); it.step()
        }
    }

    @Synchronized fun remove(name: String) = db.prepare("DELETE FROM t WHERE name = ?").use { it.bindText(1, name); it.step() }

    @Synchronized fun count(): Int = db.prepare("SELECT count(*) FROM t").use { it.step(); it.getInt(0) }

    @Synchronized fun search(input: String, limit: Int = 50): List<Hit> {
        val q = ftsQuery(input) ?: return emptyList()
        return db.prepare(
            "SELECT name, snippet(t, 2, '$HIT_ON', '$HIT_OFF', '…', 16) FROM t WHERE t MATCH ? ORDER BY bm25(t) LIMIT ?",
        ).use { s ->
            s.bindText(1, q); s.bindInt(2, limit)
            buildList { while (s.step()) add(Hit(s.getText(0), s.getText(1))) }
        }
    }

    /** Which cleaning built the rows (PRAGMA user_version): an index from an older one is rebuilt, its rows still hold spaced stamps and tags in their snippets. */
    @Synchronized fun version(): Int = db.prepare("PRAGMA user_version").use { it.step(); it.getInt(0) }

    /** Empties the index and fills it from the texts in [dir] (<name>.txt), in one transaction. */
    @Synchronized fun rebuild(dir: File) {
        db.execSQL("BEGIN IMMEDIATE")
        try {
            db.execSQL("DELETE FROM t")
            dir.listFiles { f -> f.extension == "txt" }?.forEach { put(it.nameWithoutExtension, it.readText()) }
            db.execSQL("PRAGMA user_version = $INDEX_VERSION")
            db.execSQL("COMMIT")
        } catch (t: Throwable) {
            db.execSQL("ROLLBACK"); throw t
        }
    }

    override fun close() = db.close()

    /** Searchable caller: the number in the forms people type (+34 976…, 976…) and its place. */
    private fun who(name: String): String {
        val n = parseName(name, 0).number ?: return ""
        val national = n.removePrefix("+34").takeIf { n.startsWith("+34") }
        return listOfNotNull(n, national, place(n)).joinToString(" ")
    }
}

object Search {
    @Volatile private var index: Index? = null

    /** The app's index, rebuilt from the texts when it is missing, unreadable or out of step with them. */
    @Synchronized fun get(c: Context): Index {
        index?.let { return it }
        val path = File(c.filesDir, "search.db")
        val texts = Tx.dir(c)
        val n = texts.listFiles { f -> f.extension == "txt" }?.size ?: 0
        val idx = runCatching { Index(path.path).also { if (it.count() != n || it.version() != INDEX_VERSION) it.rebuild(texts) } }.getOrElse {
            listOf(path, File("${path.path}-wal"), File("${path.path}-shm")).forEach(File::delete) // a copy: safe to drop
            Index(path.path).also { it.rebuild(texts) }
        }
        index = idx
        return idx
    }

    fun put(c: Context, name: String, text: String) = get(c).put(name, text)
}
