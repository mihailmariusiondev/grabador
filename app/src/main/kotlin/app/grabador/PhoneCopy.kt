package app.grabador

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.CallLog
import android.provider.MediaStore
import android.provider.Telephony
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

// The rest of what the phone can copy to the person's server besides its recordings: files, SMS and the call log. Each kind has its own switch, off by default. What was on the phone when a kind is switched
// on is its past and never goes; from then on every new thing goes once. A file goes to `/archivos/<id>.bin` and a line in the notices' queue ([NoticeQueue]) says its name and folder; SMS and calls are lines of that queue.

/** What can be copied. [folder] = the name the server files it under; null = it is told in lines. */
enum class Copy(val folder: String? = null) {
    Notices, Shots("capturas"), Photos("capturas"), Downloads("descargas"), Sms, Calls;

    /** Files, and not lines. */
    val files get() = folder != null
}

/** One file of the phone. [id] = name, size and date: a later file with the same name is another one. */
internal class PhoneFile(val file: File, val folder: String, val size: Long, val modified: Long) {
    val id get() = "${file.name}|$size|${modified / 1000}"
    val key get() = sha(id).take(32)
}

internal fun sha(s: String) = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

/** Where each kind of file lives under [root] and which of them go. */
internal class Folders(private val root: File) {
    private val shots = listOf("DCIM/Screenshots", "Pictures/Screenshots").map { File(root, it) } // where each maker puts them
    private val camera = File(root, "DCIM/Camera")

    fun list(k: Copy): List<PhoneFile> = when (k) {
        Copy.Shots -> shots.flatMap { files(it, "capturas") }
        Copy.Photos -> files(camera, "capturas") + listOf("DCIM", "Pictures", "Movies").flatMap { tree(it, "galeria") }
        Copy.Downloads -> listOf("Download", "Documents", "Music").flatMap { tree(it, "descargas") }
        else -> emptyList()
    }

    private fun tree(top: String, folder: String) = File(root, top).walkTopDown().onEnter { !it.name.startsWith(".") && it !in shots && it != camera }.filter { it.isDirectory }.flatMap { files(it, folder) }.toList()

    /** Unfinished and hidden ones stay out (`.pending-…`, `.trashed-…`, `….crdownload`). */
    private fun files(d: File, folder: String) = d.listFiles().orEmpty().filter { it.isFile && !it.name.startsWith(".") && PARTIAL.none { p -> it.name.endsWith(p, ignoreCase = true) } }.map { PhoneFile(it, folder, it.length(), it.lastModified()) }

    companion object {
        private val PARTIAL = listOf(".crdownload", ".part")
        private val VIDEO = listOf(".mp4", ".mov", ".mkv", ".3gp", ".webm")
        /** Videos of the camera and the screen, and anything over 10 MB, wait for the Wi-Fi. */
        fun needsWifi(f: PhoneFile) = if (f.folder == "capturas") VIDEO.any { f.file.name.endsWith(it, ignoreCase = true) } else f.size > 10_000_000
    }
}

/** What a kind has already sent, one id a line; no file = never switched on. */
internal class Sent(private val file: File) {
    private val ids: MutableSet<String> by lazy { if (file.isFile) file.readLines().toMutableSet() else mutableSetOf() }
    val started get() = file.isFile
    operator fun contains(id: String) = id in ids
    fun add(new: Collection<String>) {
        ids += new
        file.parentFile?.mkdirs()
        java.io.FileOutputStream(file, true).use { o -> o.write(new.joinToString("") { "${it.replace('\n', ' ')}\n" }.toByteArray()); o.fd.sync() }
    }
    fun forget() { file.delete() }
}

internal object PhoneCopy {
    private const val TRIES = 8
    private const val MAX = 500L * 1024 * 1024 // what the receiver takes
    private val WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val SEEN = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssZ")
    private val io = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "grabador-copy").apply { isDaemon = true } }
    private val fails = HashMap<String, Int>()
    private val told = HashSet<String>()
    private var watching: ContentObserver? = null
    private val queued = AtomicBoolean()
    private val passing = Any() // not [watch]'s own lock: the screen calls that one, and a pass may upload for minutes

    private fun stamp(f: DateTimeFormatter, ms: Long) = f.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
    private fun sent(c: Context, k: Copy) = Sent(File(c.filesDir, "copied/${k.name.lowercase()}"))
    private fun granted(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    fun on(p: Prefs, k: Copy) = p.copies(k) && p.backup != null

    /** Android lets the app read [k]. */
    fun allowed(c: Context, k: Copy) = when {
        k == Copy.Notices -> Notices.allowed(c)
        k == Copy.Sms -> granted(c, Manifest.permission.READ_SMS)
        k == Copy.Calls -> granted(c, Manifest.permission.READ_CALL_LOG)
        else -> Environment.isExternalStorageManager()
    }

    /** Switches [k] on or off; switched on again, what came meanwhile is past too. */
    fun set(c: Context, k: Copy, on: Boolean) {
        Prefs(c).copy(k, on)
        if (on) Prefs(c).copySince(k, System.currentTimeMillis()) // the access may come much later: what arrives until then is not past
        watch(c)
        io.execute { runCatching { if (k != Copy.Notices) synchronized(passing) { sent(c, k).forget() } }.onFailure { diag("the past of a copy could not be forgotten", it) } } // a pass that runs now ends first
        soon(c)
    }

    /** Listens for new files, SMS and calls while anything is on, and for new dictations: Android tells the process, which the call service keeps alive. The [Watch] looks too, for what was missed. */
    @Synchronized fun watch(c: Context) {
        val app = c.applicationContext
        watching?.let(app.contentResolver::unregisterContentObserver)
        watching = null
        val p = Prefs(app)
        val uris = listOfNotNull(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL).takeIf { Copy.entries.any { it.files && on(p, it) && allowed(app, it) } },
            Telephony.Sms.CONTENT_URI.takeIf { on(p, Copy.Sms) && allowed(app, Copy.Sms) }, CallLog.Calls.CONTENT_URI.takeIf { on(p, Copy.Calls) && allowed(app, Copy.Calls) },
            Dictations.URI.takeIf { p.backup != null && Dictations.there(app) },
        )
        if (uris.isEmpty()) return
        val o = object : ContentObserver(Handler(Looper.getMainLooper())) { override fun onChange(self: Boolean, uri: Uri?) = if (uri?.authority == Dictations.URI.authority) Sync.kick(app, Sync.DICTATIONS) else soon(app) }
        watching = o
        runCatching { uris.forEach { app.contentResolver.registerContentObserver(it, true, o) } }.onFailure { diag("the phone's changes cannot be listened to", it) }
    }

    /** A pass in [ms]; a burst of changes makes one. */
    fun soon(c: Context, ms: Long = 1_500) {
        if (!queued.compareAndSet(false, true)) return
        val app = c.applicationContext
        val lock = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "grabador:copy").apply { acquire(10 * 60_000L) }
        io.schedule({
            queued.set(false)
            try { runCatching { if (!pass(app)) Sync.kick(app) }.onFailure { diag("copying the phone failed", it) } } finally { if (lock.isHeld) lock.release() }
        }, ms, TimeUnit.MILLISECONDS)
    }

    /** Everything new, of every kind that is on, and the lines that wait; false when the server did not answer. */
    fun pass(c: Context, stopped: () -> Boolean = { false }): Boolean = synchronized(passing) {
        val p = Prefs(c)
        val target = p.backup ?: return true
        val wire = HttpWire(target.url, target.token)
        val gone = { stopped() || p.backup != target }
        var ok = true
        for (k in Copy.entries) if (k != Copy.Notices && on(p, k) && allowed(c, k) && !gone()) runCatching {
            val s = sent(c, k)
            if (!k.files) lines(c, k)
            else if (ok || !s.started) ok = files(k, Folders(Environment.getExternalStorageDirectory()), s, Notices.queue(c), wire, p.device, { wifi(c) }, { !ok || gone() || !p.copies(k) }, since = p.copySince(k)) { soon(c, 5_000) } && ok // without network the past of a kind just switched on is noted all the same
        }.onFailure { diag("copying ${k.name} failed", it) }
        return@synchronized Notices.send(c, gone) && ok
    }

    /** The new files of [k]: one line each once the server has it. False when the server did not answer: the rest waits for the next pass. */
    internal fun files(k: Copy, all: Folders, sent: Sent, queue: NoticeQueue, wire: Wire, device: String?, wifi: () -> Boolean, stopped: () -> Boolean = { false }, now: Long = System.currentTimeMillis(), since: Long = Long.MAX_VALUE, again: () -> Unit = {}): Boolean {
        val found = all.list(k)
        if (!sent.started) sent.add(found.filter { it.modified <= since }.map { it.id } + "") // what was there when it was switched on is its past
        val new = found.filter { it.id !in sent }.sortedBy { it.modified }
        if (new.any { now - it.modified in 0 until SETTLE_MS }) again()
        for (f in new) {
            if (stopped()) return false
            if (now - f.modified in 0 until SETTLE_MS || fails.getOrDefault(f.key, 0) >= TRIES) continue // still being written; given up
            fun missing(why: String) { if (told.add("${f.key}|$why")) queue.add(row("file", f).put("why", why).put("at", now / 1000).put("id", sha("${f.key}|$why").take(16))) }
            if (Folders.needsWifi(f) && !wifi()) { missing("espera al Wi-Fi"); continue }
            if (f.size > MAX) { missing("demasiado grande"); fails[f.key] = TRIES; continue }
            if (f.size == 0L) { sent.add(listOf(f.id)); continue } // the receiver takes no empty file, and there is nothing in it
            try {
                val d = digest(f.file::inputStream)
                val (code, body) = upload(wire, "archivos/${f.key}.bin", device, d, f.file::inputStream)
                if (classify(code, body, d.sha) == Outcome.Ok) {
                    queue.add(row("file_here", f).put("modified", f.modified / 1000).put("id", f.key)) // first the line, then the mark: cut in between, it is told twice and the server's side sees it is the same
                    sent.add(listOf(f.id)); fails.remove(f.key)
                    continue
                }
                diag("file not taken HTTP $code bytes=${f.size}")
                if (code == 401 || code >= 500) return false
            } catch (e: java.io.FileNotFoundException) { continue // deleted meanwhile
            } catch (e: IOException) { diag("file not sent ${AppLog.why(e)} bytes=${f.size}"); return false }
            if (fails.merge(f.key, 1, Int::plus) == TRIES) missing("no se pudo subir tras $TRIES intentos")
        }
        return true
    }

    private fun row(type: String, f: PhoneFile) = JSONObject().put("type", type).put("dest", f.folder).put("name", f.file.name).put("size", f.size)

    /** New SMS or calls, by the number Android gives each. The first pass marks as told what is dated before the switch: by date, as the numbers do not follow it (a call gets its own when it ends). */
    private fun lines(c: Context, k: Copy) {
        val sent = sent(c, k)
        val uri = if (k == Copy.Sms) Telephony.Sms.CONTENT_URI else CallLog.Calls.CONTENT_URI
        val p = Prefs(c)
        if (!sent.started) {
            val past = c.contentResolver.query(uri, arrayOf("_id"), "date <= ?", arrayOf(p.copySince(k).toString()), null)?.use { q -> List(q.count) { q.moveToPosition(it); q.getString(0) } } ?: return
            p.lastRow(k, 0)
            sent.add(past + "")
        }
        c.contentResolver.query(uri, null, "_id > ?", arrayOf(p.lastRow(k).toString()), "_id ASC")?.use { q ->
            var whole = true // everything up to here is told: the next look starts after it
            fun text(n: String) = q.getColumnIndex(n).takeIf { it >= 0 }?.let(q::getString).orEmpty()
            while (q.moveToNext()) {
                val id = text("_id")
                val row = if (id in sent) null else if (k == Copy.Sms) sms(id, text("type").toIntOrNull() ?: 0, text("address"), text("body"), text("date").toLongOrNull() ?: 0).also { if (it == null) whole = false }
                else call(text("type").toIntOrNull() ?: 0, text("name"), text("number"), text("date").toLongOrNull() ?: 0, text("duration").toLongOrNull() ?: 0)
                if (row != null) { Notices.queue(c).add(row); sent.add(listOf(id)) }
                if (whole) p.lastRow(k, id.toLong())
            }
        }
    }

    /** The line of an SMS, null for a draft or one on its way out now: a later look tells it when it is sent, and what came after does not wait for it. */
    internal fun sms(id: String, type: Int, from: String, body: String, at: Long, now: Long = System.currentTimeMillis()): JSONObject? {
        val dir = when (type) { 1 -> "inbox"; 2 -> "sent"; 5 -> "failed"; 4, 6 -> if (now - at < 600_000) return null else "outbox"; else -> return null }
        val text = Mask.sms(from, body)
        return JSONObject().put("type", "sms").put("dir", dir).put("from", from).put("number", from).put("text", text).put("when", stamp(WHEN, at)).apply { if (text != body) put("redacted", true) }
            .put("seen", stamp(SEEN, now)).put("id", sha(listOf("s", id, from, at, text).joinToString("\u001f")).take(16))
    }

    internal fun call(type: Int, name: String, number: String, at: Long, seconds: Long, now: Long = System.currentTimeMillis()): JSONObject {
        val kind = when (type) { 1 -> "INCOMING"; 2 -> "OUTGOING"; 3 -> "MISSED"; 4 -> "VOICEMAIL"; 5 -> "REJECTED"; 6 -> "BLOCKED"; else -> "OTHER" }
        val long = if (seconds >= 3600) "%02d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else "%02d:%02d".format(seconds / 60, seconds % 60)
        return JSONObject().put("type", "call").put("kind", kind).put("name", name).put("number", number).put("when", stamp(WHEN, at)).put("duration", long)
            .put("seen", stamp(SEEN, now)).put("id", sha(listOf("c", number, at, kind).joinToString("\u001f")).take(16))
    }

    private fun wifi(c: Context) = c.getSystemService(ConnectivityManager::class.java).run { getNetworkCapabilities(activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }

    /** Every half hour: how the copy is, for whoever looks from the server: the time, what is on and lacks its permission, the battery and the network. */
    fun state(c: Context) {
        val p = Prefs(c)
        val on = Copy.entries.filter { on(p, it) }
        if (on.isEmpty()) return
        val b = c.getSystemService(BatteryManager::class.java)
        val now = System.currentTimeMillis()
        Notices.queue(c).add(JSONObject().put("type", "state").put("ultima_pasada", stamp(SEEN, now)).put("errores", JSONArray(on.filter { !allowed(c, it) }.map { "falta el permiso: ${c.getString(it.title)}" }))
            .put("bateria", b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).put("cargando", b.isCharging).put("red", if (wifi(c)) "wifi" else "datos o sin red")
            .put("version", c.packageManager.getPackageInfo(c.packageName, 0).versionName).put("copia", JSONArray(on.map { it.name })).put("id", sha("state$now").take(16)))
    }

    private const val SETTLE_MS = 5_000L
}

/** The name of [this] in the settings. */
val Copy.title: Int get() = when (this) {
    Copy.Notices -> R.string.notices; Copy.Shots -> R.string.copy_shots; Copy.Photos -> R.string.copy_photos
    Copy.Downloads -> R.string.copy_downloads; Copy.Sms -> R.string.copy_sms; Copy.Calls -> R.string.copy_calls
}
