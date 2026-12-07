package app.grabador.ui

import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.graphics.vector.ImageVector
import app.grabador.*
import app.grabador.R
import java.time.*
import java.util.Locale
import kotlin.math.roundToInt

/** Upload state of one recording, as Sync.kt stores it. */
sealed interface Up {
    data object Done : Up
    data object Pending : Up
    class Failed(val why: String) : Up
    /** The server holds other bytes under this name: the phone keeps its copy and stops trying. */
    data object Conflict : Up
}

/** Transcription of one recording. */
enum class TxState { Done, Running, Waiting, Offline, Quota, Key, Failed }

/** What the transcription state prefs say about a recording that has no text yet. */
fun txState(state: String?, running: Boolean): TxState = when {
    running -> TxState.Running
    state == "offline" -> TxState.Offline
    state == "quota" -> TxState.Quota
    state == "key" -> TxState.Key
    state == "error" -> TxState.Failed
    else -> TxState.Waiting
}

/** The phone transcribes, with the keys held per engine (the help texts name the engine that failed, the status line counts them). */
class Engines(val gemini: Int = 0, val cf: Int = 0)

/** The engine a text that is still pending is waiting on: Gemini goes first, Cloudflare answers when Gemini cannot; only Cloudflare errors reach [TxState.Failed]. */
fun engineName(tx: TxState, e: Engines) = when {
    tx == TxState.Failed -> if (e.cf > 0) "Cloudflare" else "Gemini"
    tx == TxState.Quota && e.gemini > 0 && e.cf > 0 -> "Gemini y Cloudflare"
    tx == TxState.Quota -> if (e.cf > 0) "Cloudflare" else "Gemini"
    else -> if (e.gemini > 0) "Gemini" else "Cloudflare"
}

/**
 * [kind] is the word used in the file name (entrante | saliente | llamada | manual), null for a name the app did not write.
 * [uri] null = an attempt that recorded nothing ("No se pudo grabar"). [silent]: SILENT_ALL / SILENT_PART / null.
 * [name] = file name without .m4a; [textUp] null while there is no text to copy; [snippet] = search fragment with marks.
 */
data class Item(
    val uri: Uri?,
    val at: LocalDateTime,
    val kind: String?,
    val number: String?,
    val durationMs: Long,
    val up: Up,
    val bluetooth: Boolean = false,
    val recovered: Boolean = false,
    val silent: String? = null,
    val interrupted: Boolean = false,
    val name: String = "",
    val tx: TxState = TxState.Done,
    val earpiece: Boolean = false,
    val textUp: Up? = null,
    val snippet: String? = null,
    /** First words of the transcript for the list row; null = no text yet. */
    val preview: String? = null,
    /** Epoch ms since the audio / the text exist, for "copy waiting over a day". */
    val since: Long = 0,
    val textSince: Long = 0,
    /** Detail screen: size in bytes, what the app noted while recording, who transcribed, when and with which hash the server confirmed the audio. */
    val sizeBytes: Long = 0,
    val fact: Fact? = null,
    val txInfo: TxInfo? = null,
    val upAt: Long? = null,
    val upSha: String? = null,
    /** Why an attempt recorded nothing (mic | rec | fgs), null for recordings and for attempts of 1.4 and before. */
    val failWhy: String? = null,
    /** The contact's name the call log knows for [number]; the row and the detail show it in place of the number. */
    val who: String? = null,
)

/** Label of a recording kind (also the description of its icon); a name the app did not write has kind null. */
fun kindRes(kind: String?) = when (kind) { "entrante" -> R.string.kind_in; "saliente" -> R.string.kind_out; "llamada" -> R.string.kind_call; "manual" -> R.string.kind_manual; else -> R.string.unknown_rec }

/** First words of a transcript for the list row: no stamps or non-speech tags, whitespace folded, at most 200 characters; null when there is nothing to show. */
fun previewOf(text: String) = spoken(text).replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() }?.take(200)

/** The string that says why an attempt recorded nothing (Item.failWhy). */
fun failText(why: String) = when (why) { "mic" -> R.string.need_mic; "fgs" -> R.string.fgs_refused; else -> R.string.rec_failed }

fun sizeText(bytes: Long) = if (bytes >= 1_000_000) "%.1f MB".format(Locale.US, bytes / 1e6) else "%d KB".format(maxOf(1, bytes / 1000))

/** Loudest sample as dBFS, e.g. "-23 dBFS"; null when unknown. */
fun peakText(peak: Int) = peak.takeIf { it >= 0 }?.let { if (it == 0) "silencio digital" else "%d dBFS".format((20 * kotlin.math.log10(it / 32768.0)).roundToInt()) }

fun providerName(p: String): String {
    val engine = p.substringBefore(':')
    return when (engine) {
        "restored" -> "texto recuperado de la copia del servidor (sin gastar cuota)"
        "server" -> "transcrito por tu servidor"
        "silence" -> "sin sonido: no se pidió texto"
        "gemini" -> (listOf("Gemini") + p.substringAfter(':', "").removePrefix("gemini-").split('-').filter(String::isNotEmpty).map { it.replaceFirstChar(Char::uppercase) }).joinToString(" ") // gemini-3.5-flash-lite = Gemini 3.5 Flash Lite
        else -> (if (engine == "cloudflare") "Cloudflare Workers AI" else if (engine == "groq") "Groq" else engine) + " (" + p.substringAfter(':') + ")"
    }
}

/** Deleting from the phone is allowed only when the server holds what would be lost (the audio, and the text if there is one) and no transcription is running. */
fun canDelete(up: Up, textUp: Up?, transcribing: Boolean, backup: Boolean = true) =
    !transcribing && (!backup || (up == Up.Done && (textUp == null || textUp == Up.Done)))

/** What stops the calls from being recorded, in the order the user has to fix it. [Service]: enabled in Settings but not running. */
enum class Fix { Accessibility, Service, Mic, Phone, Auto }

fun callsFix(accessibility: Boolean, connected: Boolean, mic: Boolean, phone: Boolean, auto: Boolean): Fix? = when {
    !accessibility -> Fix.Accessibility
    !connected -> Fix.Service
    !mic -> Fix.Mic
    !phone -> Fix.Phone
    !auto -> Fix.Auto
    else -> null
}

/** [Stale] and [Unreachable] are the red ones: a copy waiting over a day, or the receiver not answering while online (VPN down). */
enum class ServerKind { Unset, Ok, Pending, Offline, Failed, Token, Stale, Unreachable }

/** [n] = recordings the line talks about (pending, or failed for [ServerKind.Failed]). */
class Server(val kind: ServerKind, val n: Int = 0)

const val STALE_MS = 24L * 3600 * 1000

/**
 * [last] = result of the last backup pass against the saved receiver (ok | token | offline | error), null before the first.
 * [ups] = every audio and text copy with the time it has existed (epoch ms).
 */
fun serverState(hasToken: Boolean, online: Boolean, last: String?, ups: List<Pair<Up, Long>>, now: Long = System.currentTimeMillis()): Server {
    val failed = ups.count { it.first is Up.Failed || it.first is Up.Conflict }
    val waiting = ups.filter { it.first !is Up.Done }
    return when {
        !hasToken -> Server(ServerKind.Unset)
        last == "token" -> Server(ServerKind.Token, waiting.size)
        waiting.isEmpty() -> Server(ServerKind.Ok)
        waiting.any { now - it.second > STALE_MS } -> Server(ServerKind.Stale, waiting.size)
        online && last == "offline" -> Server(ServerKind.Unreachable, waiting.size)
        !online -> Server(ServerKind.Offline, waiting.size)
        failed > 0 -> Server(ServerKind.Failed, failed)
        else -> Server(ServerKind.Pending, waiting.size)
    }
}

/** Every audio and text copy the server has not confirmed, one line each (name, which file, why), for the Diagnóstico lines of Settings: what «Copia: N sin subir» counts. */
fun pendingLines(items: List<Item>): List<String> = items.filter { it.uri != null }.flatMap { r ->
    listOfNotNull("audio" to r.up, r.textUp?.let { "texto" to it }).filter { it.second !is Up.Done }.map { (what, u) ->
        "${r.name} · $what · " + when (u) { is Up.Conflict -> "conflicto"; is Up.Failed -> "error: ${u.why}"; else -> "pendiente" }
    }
}

val Server.red get() = kind == ServerKind.Stale || kind == ServerKind.Unreachable || kind == ServerKind.Token

private const val DATE = """(\d{4})-(\d\d)-(\d\d)_(\d\d)-(\d\d)-(\d\d)_"""
private val NEW = Regex(DATE + """(?:([^_]+)_)?(entrante|saliente|manual|llamada)(?:_((?=[0-9]*[a-f])[0-9a-f]{12}))?""") // date_time[_number]_kind[_id]
private val OLD = Regex(DATE + """(entrante|saliente|manual)(?:_([^_]+))?""") // 0.3.x: date_time_kind[_number]

class Parsed(val at: LocalDateTime, val kind: String?, val number: String?)

/** Date, kind and number of a recording name; a name the app did not write falls back to MediaStore's [addedSec]. */
fun parseName(n: String, addedSec: Long): Parsed {
    fun at(g: List<String>) = LocalDateTime.of(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].toInt())
    fun number(s: String) = s.ifEmpty { null }?.takeIf { it != "desconocido" }
    runCatching { // an impossible date (2026-13-45) falls through to the fallback instead of crashing the list
        NEW.matchEntire(n)?.groupValues?.let { return Parsed(at(it), it[8], number(it[7])) }
        OLD.matchEntire(n)?.groupValues?.let { return Parsed(at(it), it[7], number(it[8])) }
    }
    return Parsed(LocalDateTime.ofInstant(Instant.ofEpochSecond(addedSec), ZoneId.systemDefault()), null, null)
}

fun mmss(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

/** When a recording started and ended, `12:07–12:40` (only the start when its length is unknown). */
fun timeSpan(at: LocalDateTime, ms: Long) = "%02d:%02d".format(at.hour, at.minute) + if (ms > 0) at.plusNanos(ms * 1_000_000).let { "–%02d:%02d".format(it.hour, it.minute) } else ""

/** How long it lasted in words, `45 s`, `32 min`, `1 h 5 min`: `32:24` beside a clock time reads as another clock time. */
fun lasted(ms: Long) = (ms / 1000).let { s -> when { s < 60 -> "$s s"; s < 3600 -> "${s / 60} min"; else -> "${s / 3600} h ${s / 60 % 60} min" } }

/** Spanish mobiles read as +34 612 345 678; any other number is shown as stored. */
fun formatNumber(n: String) =
    if (n.length == 12 && n.startsWith("+34")) "${n.take(3)} ${n.substring(3, 6)} ${n.substring(6, 9)} ${n.substring(9)}" else n

/** Which permissions Grabador has: the first three are what recording needs, the rest make it nicer ([Perm] lists them in that order). */
class Perms(
    val accessibility: Boolean, val mic: Boolean, val phone: Boolean,
    val callLog: Boolean, val storage: Boolean, val notifications: Boolean, val battery: Boolean,
)

/** What the person is asked for, in plain words: the icon, the name and one sentence of why. The first three are what recording needs ([required]), the rest make it nicer. */
enum class Perm(val icon: ImageVector, val title: Int, val why: Int) {
    Accessibility(Icons.Rounded.Accessibility, R.string.p_accessibility, R.string.p_accessibility_why),
    Mic(Icons.Rounded.Mic, R.string.p_mic, R.string.p_mic_why),
    Phone(Icons.Rounded.PhoneAndroid, R.string.p_phone, R.string.p_phone_why),
    CallLog(Icons.Rounded.History, R.string.p_calllog, R.string.p_calllog_why),
    Storage(Icons.Rounded.FolderOpen, R.string.p_storage, R.string.p_storage_why),
    Notifications(Icons.Rounded.Notifications, R.string.p_notif, R.string.p_notif_why),
    Battery(Icons.Rounded.BatteryChargingFull, R.string.p_battery, R.string.p_battery_why);

    val required get() = ordinal < 3
    val button get() = if (this == Accessibility) R.string.fix_accessibility_btn else R.string.allow
}

fun Perms.has(p: Perm) = when (p) {
    Perm.Accessibility -> accessibility; Perm.Mic -> mic; Perm.Phone -> phone; Perm.CallLog -> callLog
    Perm.Storage -> storage; Perm.Notifications -> notifications; Perm.Battery -> battery
}

/** What is still missing, the required ones first. */
fun Perms.missing() = Perm.entries.filter { !has(it) }

val Perms.required get() = accessibility && mic && phone

/** The guided setup opens by itself while recording cannot work or there is no key to transcribe with ([keys] counts both providers). */
fun needsSetup(p: Perms, keys: Int) = !p.required || keys == 0

/** The one thing the main screen says besides "Todo funciona": what needs the person, most urgent first. [Calls] carries its own [Fix]. */
enum class Issue { Calls, LowSpace, NoKeys, Rejected, ServerDown, UploadFailed, TxFailed, Languages }

/**
 * null = everything works. The phone must record and transcribe (keys); a server, when there is one, must accept the password, answer and take the copies: a failed upload or a transcription
 * that failed ([txFailed]) is a problem, a text only waiting for the network or the day's limit is not.
 */
fun issue(fix: Fix?, e: Engines, s: Server, lowSpace: Boolean, languagesChosen: Boolean = true, txFailed: Boolean = false): Issue? = when {
    fix != null -> Issue.Calls
    lowSpace -> Issue.LowSpace
    e.gemini + e.cf == 0 -> Issue.NoKeys
    s.kind == ServerKind.Token -> Issue.Rejected
    s.red -> Issue.ServerDown
    s.kind == ServerKind.Failed -> Issue.UploadFailed
    txFailed -> Issue.TxFailed
    !languagesChosen -> Issue.Languages // last: it only improves the text, and it goes away for good once answered
    else -> null
}

/** What a server check found. */
enum class ServerResult { Ok, Offline, Unreachable, Denied, NotReceiver, Invalid }

/** One verdict for the server card: the last check when there is one, otherwise what the backup passes found. */
fun verdict(check: ServerResult?, s: Server): ServerResult = check ?: when (s.kind) {
    ServerKind.Token -> ServerResult.Denied
    ServerKind.Offline -> ServerResult.Offline
    ServerKind.Unreachable -> ServerResult.Unreachable
    else -> ServerResult.Ok
}

/** The server as the person sees it: [origin] is its HTTPS address, [lastCopy] the epoch ms of the latest confirmed copy (null = none yet). */
class ServerView(val origin: String, val verdict: ServerResult, val checking: Boolean = false, val lastCopy: Long? = null)

enum class Ago { Now, Min, Hour, Day }

/** "just now", minutes, hours or days for a time that has passed; the unit is the largest one that fits. */
fun ago(diffMs: Long): Pair<Ago, Int> = when {
    diffMs < 60_000 -> Ago.Now to 0
    diffMs < 3_600_000 -> Ago.Min to (diffMs / 60_000).toInt()
    diffMs < 86_400_000 -> Ago.Hour to (diffMs / 3_600_000).toInt()
    else -> Ago.Day to (diffMs / 86_400_000).toInt()
}
