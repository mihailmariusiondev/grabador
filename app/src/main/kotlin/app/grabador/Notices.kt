package app.grabador

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject

// The copy of the phone's notifications to the person's server (Avanzado, «Notificaciones»; off by default): one JSON line when a notification appears and one when it goes away,
// written on the phone at once, already masked ([Mask]), and sent in small files, `PUT <url>/avisos/<time>.jsonl`. Without network the files wait.

/** What a notification shows, without Android's objects. [ongoing] = it stays while something runs (a call, music, a download); [progress] = it carries a bar. */
internal class Shown(
    val app: String, val key: String, val group: String?, val title: String, val text: String, val lines: List<String>, val at: Long,
    val summary: Boolean = false, val ongoing: Boolean = false, val progress: Boolean = false,
)

/** Decides what is worth a line, and builds it. Its memory is only of what is on screen now; the server drops an `id` it already has, so after a restart everything on screen may be told again. */
internal class NoticeBook(private val own: String) {
    private class Seen(val app: String, val group: String?, val id: String, val words: String, val at: Long, val summary: Boolean)
    private val shown = HashMap<String, Seen>()
    private val children = HashMap<String, Long>() // group -> when one of its notifications was last posted

    /** The line of [s] at [now], or null: nothing to read, the same words as before, a running thing that only moves on, or the summary of a group whose notifications are told one by one. */
    fun posted(s: Shown, now: Long): JSONObject? {
        if (s.app == own || s.app in NOISE || (s.title.isEmpty() && s.text.isEmpty() && s.lines.isEmpty())) return null
        if (s.group != null) {
            if (!s.summary) { children.values.removeIf { now - it > GROUP_MS }; children[s.group] = now }
            else if (now - (children[s.group] ?: Long.MIN_VALUE / 2) < GROUP_MS || shown.values.any { it.group == s.group && !it.summary }) return null
        }
        val m = Mask.item(s.app, s.title, s.text, s.lines)
        val words = listOf(m.title, m.text, m.lines).joinToString("\u001f")
        val last = shown[s.key]
        if (last != null && (last.words == words || s.progress || (s.ongoing && now - last.at < ONGOING_MS))) return null
        val id = sha(listOf(s.app, s.key, s.at, words).joinToString("\u001f")).take(16)
        shown[s.key] = Seen(s.app, s.group, id, words, now, s.summary)
        return JSONObject().put("type", "notification").put("app", s.app).put("title", m.title).put("text", m.text).put("when", WHEN.format(local(s.at))).apply {
            if (m.lines.isNotEmpty()) put("lines", JSONArray(m.lines))
            if (m.masked) put("redacted", true)
        }.put("seen", SEEN.format(local(now))).put("id", id)
    }

    /** The line that says the notification [key] is gone, null when it had none. */
    fun removed(key: String, reason: Int, now: Long): JSONObject? = shown.remove(key)?.let {
        JSONObject().put("type", "notification_removed").put("app", it.app).put("id", it.id).put("reason", why(reason)).put("removed", SEEN.format(local(now)))
    }

    /** Everything that left the screen while nobody listened. */
    fun gone(present: Set<String>) { shown.keys.retainAll(present); if (present.isEmpty()) children.clear() }

    private fun why(reason: Int) = when (reason) {
        NotificationListenerService.REASON_CLICK -> "opened"
        NotificationListenerService.REASON_CANCEL, NotificationListenerService.REASON_CANCEL_ALL -> "dismissed"
        NotificationListenerService.REASON_APP_CANCEL, NotificationListenerService.REASON_APP_CANCEL_ALL -> "app"
        else -> "other"
    }

    private fun local(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())

    companion object {
        val NOISE = setOf("android", "com.android.systemui")
        const val ONGOING_MS = 30_000L
        const val GROUP_MS = 10_000L
        /** A summary often comes just before the notification it sums up: it is judged this much later. */
        const val SUMMARY_MS = 2_000L
        private val WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        private val SEEN = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssZ")
    }
}

/**
 * Covers codes, links, passwords, cards and account numbers before a line is written anywhere. Amounts, times and dates stay. In a message that looks like a code or a password, and always in bank, wallet,
 * password and two-step apps, every word with a digit, every link and what follows «contraseña» are covered. Whether it looks like one is decided on all its texts together: the title may say it and the text hold the code.
 */
internal object Mask {
    class Item(val title: String, val text: String, val lines: List<String>, val masked: Boolean)

    private const val W = "[\\p{L}\\p{N}_]"
    /** `\b`, `\w`, `\s` and `\d` take other characters on a computer than on Android: spelled out, both agree on «código» and on a space that does not break. */
    private fun rx(p: String, any: Boolean = true) = Regex(
        p.replace("[\\w", "[\\p{L}\\p{N}_").replace("\\b", "(?:(?<=$W)(?!$W)|(?<!$W)(?=$W))").replace("\\S", "[^\\s\\p{Z}]").replace("\\d", "\\p{Nd}").replace(Regex("(?<!\\^)\\\\s"), "[\\\\s\\\\p{Z}]"),
        if (any) setOf(RegexOption.IGNORE_CASE) else emptySet(),
    )

    private val SENSITIVE = rx("bank|banc[oa]|\\bbanc|bbva|santander|caixa|unicaja|sabadell|abanca|kutxa|ibercaja|cajamar|ingdirect|\\bing\\b|revolut|transferwise|\\bwise\\b|paypal|traderepublic|\\bn26\\b|monzo|btrl|raiffeisen|" +
        "wallet|\\bpay\\b|bizum|authenticator|bitwarden|1password|lastpass|keepass|dashlane|protonpass|authy")
    private val BANK = rx("bbva|santander|bankinter|imagin|caixa|openbank|\\bing\\b|ingdirect|revolut|paypal|\\bwise\\b|trade ?rep|banca ?trans|\\bbt\\b|btpay|evo ?banco|unicaja|sabadell|abanca|kutxa|ibercaja|cajamar|bizum|n26|" +
        "raiffeisen|\\bbrd\\b|\\bbcr\\b|wizink|cetelem|monzo|barclays|hsbc|deutsche bank|commerzbank|unicredit|bnp")
    private const val SMS = "com.google.android.apps.messaging"
    private val CODE_TALK = rx("c[oó]digo|\\bcode\\b|\\bcod(?:ul|ice)?\\b|otp|\\bpin\\b|verifica|contrase|password|parol|clave|token|2fa|autentica|authentica|one.time|un solo uso|no lo compartas|don.t share|nu.l comunica|" +
        "sign.?in|log.?in|inicia(?:r)? sesi|iniciar? sesi|enlace|reset|restablec|magic link|acceso")
    private val LONE_CODE = rx("(?<![\\d.,:/€$-])\\b\\d{6,8}\\b(?![.,:/]\\d)", false) // six to eight digits alone: always a likely code
    private val CARD = rx("\\b(?:\\d[ -]?){12,18}\\d\\b", false)
    private val IBAN = rx("\\b[A-Z]{2}\\d{2}(?:[ -]?[A-Z0-9]{4}){3,7}(?:[ -]?[A-Z0-9]{1,4})?\\b")
    private val URL = rx("https?://\\S+|\\b\\S+\\.\\S+/\\S+")
    private val CODE_TOKEN = rx("\\b[\\w-]*\\d[\\w-]*\\b", false)
    private val KEEP = rx("(?:[€$]\\s?)\\d[\\d.,]*|\\d[\\d.,]*\\s?(?:€|eur\\b|euros?\\b|ron\\b|lei\\b|\\$|usd\\b)|\\b\\d{1,2}:\\d{2}\\b|\\b\\d{1,2}/\\d{1,2}(?:/\\d{2,4})?\\b")
    private const val SECRET = "password|contraseña|contrasena|parola|clave|pin|token"
    private val SECRET_AFTER = rx("((?:$SECRET)\\s*(?:[:=]|\\b(?:es|is|este|e)\\b)?\\s*)\\S+")
    private val SECRET_IS = rx("((?:$SECRET)\\b[^:=\\n]{1,30}\\b(?:es|is|este|e)\\b\\s*)\\S+") // «la contraseña temporal es X»
    private val SECRET_LINE = rx("((?:$SECRET)\\b[^:=\\n]{0,30}[:=]\\s*)[^\\n]+") // «contraseña temporal: X»
    private val KEPT = Regex("\u0000([a-j]+)\u0000")

    fun text(s: String, full: Boolean = false): String {
        val out = LONE_CODE.replace(CARD.replace(IBAN.replace(s.replace("\u0000", ""), // the mark of [KEPT]
            "[IBAN]"), "[tarjeta]"), "[código]")
        if (!full && !CODE_TALK.containsMatchIn(out)) return out
        val kept = mutableListOf<String>()
        val held = KEEP.replace(out) { kept += it.value; "\u0000${(kept.size - 1).toString().map { d -> 'a' + (d - '0') }.joinToString("")}\u0000" } // letters, so CODE_TOKEN leaves them
        val covered = CODE_TOKEN.replace(URL.replace(SECRET_AFTER.replace(SECRET_IS.replace(SECRET_LINE.replace(held, "$1[oculto]"), "$1[oculto]"), "$1[oculto]"), "[enlace]"), "[código]")
        return KEPT.replace(covered) { kept[it.groupValues[1].map { c -> '0' + (c - 'a') }.joinToString("").toInt()] }
    }

    /** An SMS: everything of a bank's is covered, and of the rest what looks like a code. */
    fun sms(from: String, body: String) = text(body, BANK.containsMatchIn(from))

    fun item(app: String, title: String, text: String, lines: List<String>): Item {
        val full = SENSITIVE.containsMatchIn(app) || (app == SMS && BANK.containsMatchIn(title)) || CODE_TALK.containsMatchIn((listOf(title, text) + lines).joinToString(" "))
        val t = text(title, full)
        val x = text(text, full)
        val l = lines.map { text(it, full) }
        return Item(t, x, l, t != title || x != text || l != lines)
    }
}

/** The lines that wait on the phone: [add] writes one to disk before it returns, [cut] closes the open file so that it can be sent, and a sent one is deleted. */
internal class NoticeQueue(private val dir: File) {
    private val open = File(dir, "open")

    fun add(row: JSONObject) = synchronized(LOCK) {
        dir.mkdirs()
        FileOutputStream(open, true).use { it.write("$row\n".toByteArray()); it.fd.sync() }
        if (open.length() > PART) close()
    }

    /** Every file ready to go, oldest first. One of over [KEEP_MS] is dropped: no server took it for a month. */
    fun cut(now: Long = System.currentTimeMillis()): List<File> = synchronized(LOCK) {
        if (open.length() > 0) close()
        dir.listFiles { f -> f.name.endsWith(".jsonl") }.orEmpty().sortedBy { it.name }.filterNot { f -> (now - f.lastModified() > KEEP_MS && f.delete()).also { if (it) diag("notices dropped: a file nobody took for a month") } }
    }

    private fun close() {
        var at = System.currentTimeMillis()
        while (File(dir, "$at.jsonl").exists()) at++
        if (!open.renameTo(File(dir, "$at.jsonl"))) throw IOException("the notices file could not be closed")
    }

    private companion object {
        val LOCK = Any() // the service, the passes and the beat each have their own instance
        const val PART = 256 * 1024L // the receiver takes 1 MiB
        const val KEEP_MS = 30 * 86_400_000L
    }
}

internal object Notices {
    private const val ALERT = 6
    fun component(c: Context) = ComponentName(c, NoticeService::class.java)
    fun queue(c: Context) = NoticeQueue(File(c.filesDir, "notices"))
    fun allowed(c: Context) = c.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component(c))
    /** Switched on, and with a server to copy to. */
    fun on(p: Prefs) = p.notices && p.backup != null

    /** Sends what waits; true when nothing is left. A file goes away only when the server answered with its own hash. */
    @Synchronized fun send(c: Context, stopped: () -> Boolean = { false }): Boolean {
        val prefs = Prefs(c)
        val target = prefs.backup ?: return false
        return send(queue(c).cut(), HttpWire(target.url, target.token), prefs.device) { stopped() || prefs.backup != target }
    }

    fun send(files: List<File>, wire: Wire, device: String?, stopped: () -> Boolean = { false }): Boolean {
        for ((i, f) in files.withIndex()) {
            if (stopped()) return false
            try {
                val d = digest(f::inputStream)
                val (code, body) = upload(wire, "avisos/${f.name}", device, d, f::inputStream)
                if (code == 409) { f.renameTo(File(f.parentFile, "${f.name.removeSuffix(".jsonl")}-${d.sha.take(8)}.jsonl")); diag("notices: that name was taken on the server, sent again under another"); return false } // a clock set back
                if (classify(code, body, d.sha) != Outcome.Ok) { diag("notices not taken HTTP $code waiting=${files.size - i}"); return false }
                f.delete()
            } catch (e: IOException) { diag("notices not sent ${AppLog.why(e)} waiting=${files.size - i}"); return false }
        }
        if (files.isNotEmpty()) diag("notices sent files=${files.size}")
        return true
    }

    /** Asks Android to connect the listener again when it is not, and tells the person once when that does not help. In the [Watch], every 15 to 30 minutes. */
    fun check(c: Context, waitMs: Long = 10_000) {
        val prefs = Prefs(c)
        if (!on(prefs)) return clear(c)
        val allowed = allowed(c)
        if (allowed && NoticeService.instance == null) {
            runCatching { NotificationListenerService.requestRebind(component(c)) }.onFailure { diag("the notification listener could not be asked back", it) }
            val end = SystemClock.elapsedRealtime() + waitMs
            while (NoticeService.instance == null && SystemClock.elapsedRealtime() < end) Thread.sleep(250)
        }
        if (allowed && NoticeService.instance != null) return clear(c)
        diag("notifications are not being copied: access=$allowed alerted=${prefs.noticesAlerted}")
        if (!prefs.noticesAlerted && Alert.post(c, ALERT, R.string.notices_alert_title, R.string.notices_alert_body, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) prefs.noticesAlerted = true
    }

    private fun clear(c: Context) {
        if (!Prefs(c).noticesAlerted) return
        c.getSystemService(NotificationManager::class.java).cancel(ALERT)
        Prefs(c).noticesAlerted = false
    }
}

/** Android tells it of every notification, also with the screen off; it runs only with the access the person gives in Android's settings. Its own thread writes and sends, so Android never waits. */
class NoticeService : NotificationListenerService() {
    private val thread = HandlerThread("grabador-notices").apply { start() }
    private val work = Handler(thread.looper)
    private val book by lazy { NoticeBook(packageName) }
    private val net = Executors.newSingleThreadExecutor()
    private val sending = Runnable {
        waiting = false
        busy.incrementAndGet()
        runCatching {
            net.execute { // not on [work]: a slow server must not keep the next notification from being written
                runCatching { if (!Notices.send(this)) Sync.kick(this) }.onFailure { diag("sending the notices failed", it) } // the backup pass waits for a network and takes them along
                if (busy.decrementAndGet() == 0 && !waiting && lock.isHeld) lock.release()
            }
        }.onFailure { diag("the notices wait for the next pass", it) } // the service is closing
    }
    private val busy = AtomicInteger()
    @Volatile private var waiting = false
    private val lock by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "grabador:notices").apply { setReferenceCounted(false) } }

    override fun onListenerConnected() {
        instance = this
        diag("notification listener connected")
        val present = runCatching { activeNotifications.orEmpty().toList() }.onFailure { diag("the notifications on screen could not be read", it) }.getOrNull() ?: return
        on { book.gone(present.mapTo(HashSet()) { it.key }) }
        present.sortedBy { (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0 }.forEach(::posted)
    }

    override fun onListenerDisconnected() { instance = null; diag("notification listener disconnected") }

    override fun onDestroy() { instance = null; thread.quitSafely(); net.shutdown(); super.onDestroy() }

    override fun onNotificationPosted(n: StatusBarNotification) = posted(n)

    override fun onNotificationRemoved(n: StatusBarNotification, ranking: RankingMap?, reason: Int) {
        val now = System.currentTimeMillis()
        on(if (n.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) NoticeBook.SUMMARY_MS else 0) { keep(book.removed(n.key, reason, now)) }
    }

    private fun posted(n: StatusBarNotification) {
        val s = runCatching { shown(n) }.onFailure { diag("a notification could not be read", it) }.getOrNull() ?: return
        val now = System.currentTimeMillis()
        on(if (s.summary) NoticeBook.SUMMARY_MS else 0) { keep(book.posted(s, now)) }
    }

    /** [f] on the service's thread, when the copy is on; a failure costs one line of the copy, never the service. */
    private fun on(delay: Long = 0, f: () -> Unit) {
        work.postDelayed({ runCatching { if (Notices.on(Prefs(this))) f() else book.gone(emptySet()) }.onFailure { diag("a notification could not be kept", it) } }, delay)
    }

    private fun keep(row: JSONObject?) {
        Notices.queue(this).add(row ?: return)
        lock.acquire(WAKE_MS)
        if (waiting) return
        waiting = true
        work.postDelayed(sending, SEND_MS)
    }

    private fun shown(n: StatusBarNotification): Shown {
        val x = n.notification.extras
        fun words(k: String) = x.getCharSequence(k)?.toString()?.take(MAX).orEmpty()
        val flags = n.notification.flags
        return Shown(
            n.packageName, n.key, n.groupKey.takeIf { n.isGroup }, words(Notification.EXTRA_TITLE), words(Notification.EXTRA_BIG_TEXT).ifEmpty { words(Notification.EXTRA_TEXT) },
            x.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty().filterNotNull().take(50).map { it.toString().take(MAX) }, n.notification.`when`.takeIf { it > 0 } ?: n.postTime,
            summary = flags and Notification.FLAG_GROUP_SUMMARY != 0, ongoing = n.isOngoing, progress = x.getInt(Notification.EXTRA_PROGRESS_MAX) > 0 || x.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE),
        )
    }

    companion object {
        @Volatile internal var instance: NoticeService? = null
        private const val MAX = 4_000 // characters of one text
        private const val SEND_MS = 3_000L // a burst goes in one file
        private const val WAKE_MS = 60_000L
    }
}
