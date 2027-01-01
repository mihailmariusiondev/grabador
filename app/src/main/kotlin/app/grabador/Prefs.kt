package app.grabador

import android.content.Context
import android.provider.Settings
import java.util.Locale
import org.json.JSONObject

class Prefs(private val c: Context) {
    private val sp = c.getSharedPreferences("grabador", Context.MODE_PRIVATE)

    /** The notice of a copy or a text that keeps failing; off until the computer turns it on (RedoReceiver): nothing new shows on a phone by itself. */
    var stuckNotices: Boolean
        get() = sp.getBoolean("stuck_notices", false)
        set(v) = sp.edit().putBoolean("stuck_notices", v).apply()
    var auto: Boolean
        get() = sp.getBoolean("auto", true)
        set(v) = sp.edit().putBoolean("auto", v).apply()
    /** "always" | "calls" | "hidden" */
    var bubble: String
        get() = sp.getString("bubble", "hidden")!!
        set(v) = sp.edit().putString("bubble", v).apply()
    /** "auto" (as the phone is) | "light" | "dark": Android keeps and applies the night mode, this is what the row says. */
    var mode: String
        get() = sp.getString("mode", "auto")!!
        set(v) = sp.edit().putString("mode", v).apply()
    var bubbleX: Int
        get() = sp.getInt("bx", -1)
        set(v) = sp.edit().putInt("bx", v).apply()
    var bubbleY: Int
        get() = sp.getInt("by", -1)
        set(v) = sp.edit().putInt("by", v).apply()
    /** The optional server the audio, the texts and the log are copied to; it never transcribes. */
    val backup: BackupConfig?
        get() = sp.all.let { backupConfig(it["url"] as? String, it["token"] as? String) }

    /** Changing or removing the server forgets nothing else: receipts are per server address, so a new server gets everything. */
    fun configureBackup(value: BackupConfig?) = synchronized(BACKUP_LOCK) {
        if (value != backup || value == null) sp.edit().putString("url", value?.url).putString("token", value?.token).apply()
    }

    private companion object { val BACKUP_LOCK = Any() }

    /** The person's own transcription keys, typed in the app or taken from a configuration link; the phone always transcribes with them. Never in the APK or the repo. Stored one per line. */
    var geminiKeys: List<String>
        get() = lines(sp.getString("mgemini", ""))
        set(v) = sp.edit().putString("mgemini", v.joinToString("\n") { it.trim() }).apply()
    /** The person has picked their languages (a migrated or fresh phone has not: it sends the phone's language and the main screen asks once). */
    val languagesChosen: Boolean get() = sp.contains("languages")
    /** The languages of the person's calls ([cleanLanguages]); the phone's language until they choose. */
    var languages: List<String>
        get() = cleanLanguages(sp.getString("languages", "").orEmpty().split(','))
        set(v) = sp.edit().putString("languages", cleanLanguages(v).joinToString(",")).apply()
    /** How the person who records is named in the transcripts («Tu nombre»): told to Gemini when set, empty by default ([cleanName]). */
    var ownName: String
        get() = sp.getString("own_name", "").orEmpty()
        set(v) = sp.edit().putString("own_name", cleanName(v)).apply()
    /** «Texto mientras hablas»: the recording is written while it is made ([LiveText]). */
    var liveText: Boolean
        get() = sp.getBoolean("live_text", false)
        set(v) = sp.edit().putBoolean("live_text", v).apply()
    /** What a configuration link carries, added to what the phone has: a server is taken only when none is configured (or it has the same origin), keys are added, nothing is wiped. */
    fun merge(link: SharedConfig) {
        val c = link.forCurrent(backup) // a server of another origin is refused here too, whoever calls
        c.server?.let(::configureBackup)
        geminiKeys = (geminiKeys + c.gemini).distinct()
    }
    private fun lines(s: String?) = s.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
    /**
     * Two phones of one model get two folders on the server. 6 hex of sha256(ANDROID_ID): Android makes that value per app-signing key, user and
     * device, so it survives an uninstall and the reinstalled phone finds its own server folder again (a factory reset changes it).
     * Random, kept in the preferences, where Android gives none.
     */
    private val installId: String
        get() = Settings.Secure.getString(c.contentResolver, Settings.Secure.ANDROID_ID)?.takeIf { it.isNotEmpty() }
            ?.let { java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) }.take(6) }
            ?: sp.getString("install_id", null) ?: java.util.UUID.randomUUID().toString().take(6).also { sp.edit().putString("install_id", it).apply() }
    /** `X-Device` of every upload. */
    val device: String get() = deviceName(android.os.Build.MODEL, installId)

    /** Every setting as it is, for the log: of what is stored as text only what is named here, so a key an old version left behind never shows. */
    fun all(): Map<String, Any?> = sp.all.filterValues { it is Boolean || it is Number } + mapOf(
        "auto" to auto, "bubble" to bubble, "languages" to languages, "languages_chosen" to languagesChosen, "own_name" to ownName.isNotEmpty(), "gemini_keys" to geminiKeys.map(::mask), "server" to backup?.url?.removePrefix("https://"), "device" to device, "refused" to refused,
    )

    /** Permissions the person refused at their last answer: a second refusal of one of them is the one that opens the app's settings. */
    var refused: Set<String>
        get() = sp.getStringSet("refused", emptySet())!!
        set(v) = sp.edit().putStringSet("refused", v).apply()
    /** The accessibility service has run at least once: from then on, its loss is worth one notification. */
    var everConnected: Boolean
        get() = sp.getBoolean("ever_connected", false)
        set(v) = sp.edit().putBoolean("ever_connected", v).apply()
    /** The one "recording is off" notification is out; cleared when the service runs again. */
    var alerted: Boolean
        get() = sp.getBoolean("alerted", false)
        set(v) = sp.edit().putBoolean("alerted", v).apply()
    /** Copy the phone's notifications to the server ([NoticeService]); never on by itself, and not part of a shared configuration. */
    var notices: Boolean
        get() = sp.getBoolean("notices", false)
        set(v) = sp.edit().putBoolean("notices", v).apply()
    /** The switch of each kind of [Copy]; off until the person turns it on, and never part of a shared configuration. */
    fun copies(k: Copy) = if (k == Copy.Notices) notices else sp.getBoolean("copy_${k.name.lowercase()}", false)
    fun copy(k: Copy, on: Boolean) { if (k == Copy.Notices) notices = on else sp.edit().putBoolean("copy_${k.name.lowercase()}", on).apply() }
    /** When [k] was last switched on: what was on the phone then is its past. Unknown (switched on by an older version): all there is at its first look. */
    fun copySince(k: Copy) = sp.getLong("since_${k.name.lowercase()}", Long.MAX_VALUE)
    fun copySince(k: Copy, at: Long) = sp.edit().putLong("since_${k.name.lowercase()}", at).apply()
    /** Android's number of the last SMS or call already told. */
    fun lastRow(k: Copy) = sp.getLong("row_${k.name.lowercase()}", 0)
    fun lastRow(k: Copy, id: Long) = sp.edit().putLong("row_${k.name.lowercase()}", id).apply()
    /** The one "notifications are not being copied" notification is out. */
    var noticesAlerted: Boolean
        get() = sp.getBoolean("notices_alerted", false)
        set(v) = sp.edit().putBoolean("notices_alerted", v).apply()
    /** [Repair] took the service out of the enabled list and has not put it back yet. On disk before the list changes: the process may be killed in between. */
    var repairing: Boolean
        get() = sp.getBoolean("repairing", false)
        set(v) { sp.edit().putBoolean("repairing", v).commit() }
    /** Time of the newest process end already written to the log ([logExits]). */
    var lastExit: Long
        get() = sp.getLong("last_exit", 0)
        set(v) = sp.edit().putLong("last_exit", v).apply()
}

/**
 * Facts about a recording that its file name cannot hold, keyed by its id (names before 0.6: the first 19 characters, date and
 * time). [FAILED] holds "<epoch ms>|<kind>|<why>" (no reason before it was stored) of attempts that recorded nothing. shortcut: sets only grow, a few bytes per entry; prune if it ever matters.
 */
class Marks(c: Context) {
    private val sp = c.getSharedPreferences("marks", Context.MODE_PRIVATE)
    operator fun get(kind: String): Set<String> = sp.getStringSet(kind, emptySet())!!
    fun add(kind: String, stamp: String) = synchronized(LOCK) { sp.edit().putStringSet(kind, get(kind) + stamp).apply() }
    /** The kinds [stamp] is marked with. */
    fun all(stamp: String) = sp.all.keys.filter { stamp in get(it) }
    /** Drops [stamp] from every kind; [FAILED] holds attempts, not recordings. */
    fun forget(stamp: String) = synchronized(LOCK) { sp.edit().apply { for (k in sp.all.keys - FAILED) putStringSet(k, get(k) - stamp) }.apply() }

    companion object {
        private val LOCK = Any() // read-modify-write from the service, the workers and the screen: instances differ, the lock is shared
        const val BT = "bt"
        const val EARPIECE = "earpiece"
        const val RECOVERED = "recovered"
        const val INTERRUPTED = "interrupted"
        const val FAILED = "failed"
    }
}

/** What a recording is, from its start until its .m4a is published: lets a crash recovery name it and find its MediaStore row. */
class Meta(val start: Long, val kind: String, val number: String?, val uri: String? = null) {
    fun all() = mapOf("start" to start, "kind" to kind, "number" to (number != null), "row" to uri?.substringAfterLast('/')?.toLongOrNull())
    fun with(kind: String = this.kind, number: String? = this.number, uri: String? = this.uri) = Meta(start, kind, number, uri)
}

class Recs(c: Context) {
    private val sp = c.getSharedPreferences("recs", Context.MODE_PRIVATE)
    operator fun get(id: String): Meta? = sp.getString(id, null)?.let {
        val o = JSONObject(it)
        Meta(o.getLong("start"), o.getString("kind"), o.optString("number").ifEmpty { null }, o.optString("uri").ifEmpty { null })
    }
    operator fun set(id: String, m: Meta) {
        sp.edit().putString(id, JSONObject().put("start", m.start).put("kind", m.kind).put("number", m.number ?: "").put("uri", m.uri ?: "").toString()).apply()
    }
    // apply(), not commit(): these are written on the main thread at the start of a call; the in-memory value is there at once and Android writes it to disk before the process may be stopped
    fun remove(id: String) = sp.edit().remove(id).apply()
}

/**
 * What was true while recording [id], for its detail screen (recordings made before 1.5.0 have none). [source] = [SOURCE_CALL] (both sides), [SOURCE_MIC] or the two joined by +,
 * [route] = output routes heard, in order, comma-separated (speaker | earpiece | bt | wired | other), [peak] = loudest 16-bit sample (-1 = unknown),
 * [input] = the microphone AudioRecord was really routed to, in order (mic | bt | wired | other): "bt,mic" = it fell back to the phone's own.
 */
data class Fact(val source: String, val route: String = "", val peak: Int = -1, val input: String = "", val stopBy: String = "") {
    fun all() = mapOf("source" to source, "route" to route, "peak" to peak, "input" to input, "stop_by" to stopBy)
}

class Facts(c: Context) {
    private val sp = c.getSharedPreferences("facts", Context.MODE_PRIVATE)
    operator fun get(id: String): Fact? = sp.getString(id, null)?.let { JSONObject(it).run { Fact(getString("src"), optString("route"), optInt("peak", -1), optString("input"), optString("stop_by")) } }
    @Synchronized fun put(id: String, f: Fact) = sp.edit().putString(id, JSONObject().put("src", f.source).put("route", f.route).put("peak", f.peak).put("input", f.input).put("stop_by", f.stopBy).toString()).apply()
    @Synchronized fun update(id: String, f: (Fact) -> Fact) { get(id)?.let { put(id, f(it)) } }
    fun forget(id: String) = sp.edit().remove(id).apply()
}

/** Who transcribed a recording: [used] = "<provider>:<model>" of every chunk's engine, [lang] = what the provider reported (null = not reported), [at] epoch ms. */
class TxInfo(val used: List<String>, val lang: String?, val at: Long)

/** Whisper (Workers AI; Groq in texts before 1.9.2) wrote some of the text: it may hold invented phrases. */
val TxInfo.whisper get() = used.any { it.startsWith("cloudflare:") || it.startsWith("groq:") }

class TxInfos(c: Context) {
    private val sp = c.getSharedPreferences("txinfo", Context.MODE_PRIVATE)
    operator fun get(key: String): TxInfo? = sp.getString(key, null)?.let { JSONObject(it).run { TxInfo(getJSONArray("used").let { a -> (0 until a.length()).map(a::getString) }, optString("lang").ifEmpty { null }, getLong("at")) } }
    operator fun set(key: String, i: TxInfo) = sp.edit().putString(key, JSONObject().put("used", org.json.JSONArray(i.used)).put("lang", i.lang ?: "").put("at", i.at).toString()).apply()
    fun forget(key: String) = sp.edit().remove(key).apply()
}

// The languages of the person's calls: a setting of the phone, told to Gemini.

/** Most languages one person can pick. */
const val MAX_LANGUAGES = 5

private val CODE = Regex("[a-z]{2,3}")

/** Codes offered in the picker (ISO 639); the names come from the phone, so nothing here is a translation table. A language already chosen is always offered too. */
val LANGUAGE_CHOICES = listOf(
    "es", "en", "ro", "ca", "gl", "eu", "pt", "fr", "it", "de", "nl", "pl", "ru", "uk", "bg", "sq", "ar", "tr", "zh", "hi", "ur", "bn", "ja", "ko", "hu", "cs", "el", "sv", "da", "no", "fi", "lt", "lv", "hr", "sr",
)

/** What the person gets until they choose: the language of the phone. */
fun phoneLanguage(locale: Locale = Locale.getDefault()): String = locale.language.takeIf(CODE::matches) ?: "es"

/** Valid codes only, no repeats, at most [MAX_LANGUAGES]; never empty (the phone's language when nothing is left). */
fun cleanLanguages(codes: List<String>, fallback: String = phoneLanguage()): List<String> =
    codes.map { it.trim().lowercase() }.filter(CODE::matches).distinct().take(MAX_LANGUAGES).ifEmpty { listOf(fallback) }

/** "Español", "Rumano": the name in Spanish, from the phone's own locale data. */
fun languageName(code: String, inLocale: Locale = Locale.forLanguageTag("es")): String =
    Locale.forLanguageTag(code).getDisplayLanguage(inLocale).takeIf { it.isNotEmpty() && it != code }?.replaceFirstChar { it.titlecase(inLocale) } ?: code

/** A name as the prompt may hold it: one line, no quotes or brackets (a name is never an instruction), at most 40 characters. */
fun cleanName(v: String) = v.replace(Regex("[\\p{Cntrl}\"«»\\[\\]{}<>]"), " ").replace(Regex("\\s+"), " ").trim().take(40)

/** "Español, Rumano". */
fun languagesText(codes: List<String>) = codes.joinToString(", ") { languageName(it) }

/** "Spanish and Romanian", "Spanish, Romanian and English": the names in English for the model. */
private fun englishNames(codes: List<String>): String {
    val names = codes.map { languageName(it, Locale.ENGLISH) }
    return if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " and " + names.last()
}

/**
 * What Gemini is asked: no language is built in, the ones the person speaks are told (measured: this hint stops invented text and garbled mixed phrases), as the usual ones: any other is written too.
 * [context] is how the piece before ended (its last lines), given to every piece after the first of a recording over an hour.
 */
fun geminiPrompt(languages: List<String>, context: String = "", ownName: String = "", other: String? = null): String =
    "Transcribe this entire phone call verbatim, from the first second to the last, in the original language(s) as spoken. " +
        "Write every line as [mm:ss] Speaker: text. Start a new line at every change of speaker and at least every 30 seconds. " +
        "Label each speaker, in this order: by name only when the audio makes it clear (someone says it, or greets the other by it); else by their role in the call " +
        "(for example the organisation that answers, \"Operadora\", \"Asesor\"); else by the voice as \"Hombre 1\", \"Mujer 1\", \"Hombre 2\". " +
        "Never guess a name, and keep the same label for the same voice throughout. Do not skip, summarize or translate anything; continue until the audio ends. " +
        "If there is no intelligible speech, output nothing at all; never invent text for silence, music or noise. " +
        "The speakers usually use ${englishNames(languages)}" + (if (languages.size > 1) ", possibly mixed in the same sentence." else ".") +
        " Any other language they speak is written as it is spoken, in its own script." +
        cleanName(ownName).let { if (it.isEmpty()) "" else " The person who made this recording is $it." } +
        cleanName(other.orEmpty()).let { if (it.isEmpty()) "" else " The other party is saved in contacts as $it." } +
        (if (context.isEmpty()) "" else " This is the next part of the same call, starting at 00:00; keep the speaker names or labels the lines before use. The part before it ended with these lines, which you must not repeat:\n$context")
