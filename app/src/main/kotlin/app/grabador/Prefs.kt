package app.grabador

import android.content.Context
import android.provider.Settings
import org.json.JSONObject

/** Where the person said the recordings go ([Prefs.storage]): only this phone, or also their server. */
const val STORAGE_LOCAL = "local"
const val STORAGE_SERVER = "server"

class Prefs(private val c: Context) {
    private val sp = c.getSharedPreferences("grabador", Context.MODE_PRIVATE)

    var auto: Boolean
        get() = sp.getBoolean("auto", true)
        set(v) = sp.edit().putBoolean("auto", v).apply()
    /** "always" | "calls" | "hidden" */
    var bubble: String
        get() = sp.getString("bubble", "hidden")!!
        set(v) = sp.edit().putString("bubble", v).apply()
    var bubbleX: Int
        get() = sp.getInt("bx", -1)
        set(v) = sp.edit().putInt("bx", v).apply()
    var bubbleY: Int
        get() = sp.getInt("by", -1)
        set(v) = sp.edit().putInt("by", v).apply()
    /** [STORAGE_LOCAL] / [STORAGE_SERVER], null = not asked yet (a fresh install or a reinstall). */
    var storage: String?
        get() = sp.getString("storage", null)
        set(v) = sp.edit().putString("storage", v).apply()
    val backup: BackupConfig?
        get() = sp.all.let { backupConfig(it["url"] as? String, it["token"] as? String) }

    /** Changing or removing the server drops only what the old one handed out; the keys typed in the app stay. */
    fun configureBackup(value: BackupConfig?) = synchronized(BACKUP_LOCK) {
        if (value != backup || value == null) {
            sp.edit().putString("url", value?.url).putString("token", value?.token)
                .remove("cf").remove("gemini").remove("retx_daily").apply()
        }
    }

    /** Apply a response only if it still belongs to the configured receiver. */
    fun refreshBackupKeys(target: BackupConfig, keys: Keys): Boolean = synchronized(BACKUP_LOCK) {
        if (backup != target) return@synchronized false
        Setup.apply(this, keys)
        true
    }

    private companion object { val BACKUP_LOCK = Any() }

    /** Keys the receiver handed out (its /config, [Setup]); they live and die with the server. Never in the APK or the repo. */
    var serverCf: List<CfKey>
        get() = parseCf(sp.getString("cf", ""))
        set(v) = sp.edit().putString("cf", cfLines(v)).apply()
    /** Stored one per line. */
    var serverGemini: List<String>
        get() = lines(sp.getString("gemini", ""))
        set(v) = sp.edit().putString("gemini", v.joinToString("\n") { it.trim() }).apply()
    /** Keys typed in the app or imported from a configuration link: no server refresh ever touches them. */
    var manualCf: List<CfKey>
        get() = parseCf(sp.getString("mcf", ""))
        set(v) = sp.edit().putString("mcf", cfLines(v)).apply()
    var manualGemini: List<String>
        get() = lines(sp.getString("mgemini", ""))
        set(v) = sp.edit().putString("mgemini", v.joinToString("\n") { it.trim() }).apply()
    /** "Usar las claves del servidor": on until the person turns it off. */
    var useServerKeys: Boolean
        get() = sp.getBoolean("server_keys", true)
        set(v) = sp.edit().putBoolean("server_keys", v).apply()
    /** Gemini API keys the transcriber rotates over (the first engine) and the Workers AI accounts tried after them: manual ones first, then the server's, no repeats. */
    val geminiKeys: List<String> get() = mergeKeys(manualGemini, serverGemini, useServerKeys)
    val cfKeys: List<CfKey> get() = mergeKeys(manualCf, serverCf, useServerKeys)
    /** Gemini requests a day this phone may spend re-transcribing old texts: the receiver divides the quota among the phones it sees ([RETX_DAILY] until it says). */
    var retxDaily: Int
        get() = sp.getInt("retx_daily", RETX_DAILY)
        set(v) = sp.edit().putInt("retx_daily", v).apply()
    /** What a configuration link carries, added to what the phone has: a server is taken only when none is configured (or it has the same origin), keys are added, nothing is wiped. */
    fun merge(link: SharedConfig) {
        val c = link.forCurrent(backup) // a server of another origin is refused here too, whoever calls
        c.server?.let(::configureBackup)
        manualGemini = (manualGemini + c.gemini).distinct()
        manualCf = (manualCf + c.cf).distinct()
    }
    private fun lines(s: String?) = s.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
    private fun parseCf(s: String?) = s.orEmpty().lines().mapNotNull { l -> l.split(' ').takeIf { it.size == 2 }?.let { CfKey(it[0], it[1]) } }
    private fun cfLines(v: List<CfKey>) = v.joinToString("\n") { "${it.account} ${it.token}" }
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

    /** The accessibility service has run at least once: from then on, its loss is worth one notification. */
    var everConnected: Boolean
        get() = sp.getBoolean("ever_connected", false)
        set(v) = sp.edit().putBoolean("ever_connected", v).apply()
    /** The one "recording is off" notification is out; cleared when the service runs again. */
    var alerted: Boolean
        get() = sp.getBoolean("alerted", false)
        set(v) = sp.edit().putBoolean("alerted", v).apply()
}

/**
 * Facts about a recording that its file name cannot hold, keyed by its id (names before 0.6: the first 19 characters, date and
 * time). [FAILED] holds "<epoch ms>|<kind>" of attempts that recorded nothing. shortcut: sets only grow, a few bytes per entry; prune if it ever matters.
 */
class Marks(c: Context) {
    private val sp = c.getSharedPreferences("marks", Context.MODE_PRIVATE)
    operator fun get(kind: String): Set<String> = sp.getStringSet(kind, emptySet())!!
    fun add(kind: String, stamp: String) = synchronized(LOCK) { sp.edit().putStringSet(kind, get(kind) + stamp).apply() }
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
    fun with(kind: String = this.kind, number: String? = this.number, uri: String? = this.uri) = Meta(start, kind, number, uri)
}

class Recs(c: Context) {
    private val sp = c.getSharedPreferences("recs", Context.MODE_PRIVATE)
    operator fun get(id: String): Meta? = sp.getString(id, null)?.let {
        val o = JSONObject(it)
        Meta(o.getLong("start"), o.getString("kind"), o.optString("number").ifEmpty { null }, o.optString("uri").ifEmpty { null })
    }
    operator fun set(id: String, m: Meta) {
        sp.edit().putString(id, JSONObject().put("start", m.start).put("kind", m.kind).put("number", m.number ?: "").put("uri", m.uri ?: "").toString()).commit()
    }
    fun remove(id: String) = sp.edit().remove(id).commit()
}

/**
 * What was true while recording [id], for its detail screen (recordings made before 1.5.0 have none). [source] = the AudioSource name,
 * [fgs] = how the microphone service started ("direct", or "bubble" when Android refused it until the bubble was visible),
 * [route] = output routes heard, in order, comma-separated (speaker | earpiece | bt | wired | other), [peak] = loudest 16-bit sample (-1 = unknown),
 * [input] = the microphone AudioRecord was really routed to, in order (mic | bt | wired | other): "bt,mic" = it fell back to the phone's own.
 */
data class Fact(val source: String, val fgs: String, val route: String = "", val peak: Int = -1, val input: String = "")

class Facts(c: Context) {
    private val sp = c.getSharedPreferences("facts", Context.MODE_PRIVATE)
    operator fun get(id: String): Fact? = sp.getString(id, null)?.let { JSONObject(it).run { Fact(getString("src"), getString("fgs"), optString("route"), optInt("peak", -1), optString("input")) } }
    @Synchronized fun put(id: String, f: Fact) = sp.edit().putString(id, JSONObject().put("src", f.source).put("fgs", f.fgs).put("route", f.route).put("peak", f.peak).put("input", f.input).toString()).apply()
    @Synchronized fun update(id: String, f: (Fact) -> Fact) { get(id)?.let { put(id, f(it)) } }
    fun forget(id: String) = sp.edit().remove(id).apply()
}

/** Who transcribed a recording: [used] = "<provider>:<model>" of every chunk's engine, [lang] = what the provider reported (null = not reported), [at] epoch ms. */
class TxInfo(val used: List<String>, val lang: String?, val at: Long)

/** Whisper (Workers AI; Groq in texts before 1.9.2) wrote some of the text: it may hold invented phrases. */
val TxInfo.whisper get() = used.any { it.startsWith("cloudflare:") || it.startsWith("groq:") }

/** Every piece of the text came from Gemini. No record (made before 1.7), a text restored from the server (its engine is unknown) or Whisper in it = not, so it is queued for Gemini. */
fun TxInfo?.byGemini() = this != null && used.isNotEmpty() && used.all { it.startsWith("gemini:") }

class TxInfos(c: Context) {
    private val sp = c.getSharedPreferences("txinfo", Context.MODE_PRIVATE)
    operator fun get(key: String): TxInfo? = sp.getString(key, null)?.let { JSONObject(it).run { TxInfo(getJSONArray("used").let { a -> (0 until a.length()).map(a::getString) }, optString("lang").ifEmpty { null }, getLong("at")) } }
    operator fun set(key: String, i: TxInfo) = sp.edit().putString(key, JSONObject().put("used", org.json.JSONArray(i.used)).put("lang", i.lang ?: "").put("at", i.at).toString()).apply()
    fun forget(key: String) = sp.edit().remove(key).apply()
}
