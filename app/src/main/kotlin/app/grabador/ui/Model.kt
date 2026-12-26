package app.grabador.ui

import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.graphics.vector.ImageVector
import app.grabador.*
import app.grabador.R
import java.time.*
import java.util.Locale

/** Upload state of one recording, as Sync.kt stores it. */
sealed interface Up {
    data object Done : Up
    data object Pending : Up
    class Failed(val why: String) : Up
    /** The server holds other bytes under this name: the phone keeps its copy and stops trying. */
    data object Conflict : Up
}

/** The text of one recording: here, being made, waiting for its turn (whatever the reason, it comes by itself), or stopped until there is a key that works. */
enum class TxState { Done, Running, Waiting, Key }

/**
 * An upload error in plain words: the receipt keeps the exception's message (`err:<message>`), which says what broke but not to a person. null = no plain words known.
 * A certificate the phone does not trust is named as such and never blamed on one cause: it is a network that intercepts the connection, or a certificate that expired or is wrong.
 */
fun upWhy(raw: String): Int? = when {
    listOf("CertPath", "Trust anchor", "SSLHandshake", "SSLPeerUnverified", "certificate", "Certificate", "Hostname").any { it in raw } -> R.string.up_why_tls
    "timeout" in raw || "timed out" in raw -> R.string.up_why_timeout
    "resolve host" in raw || "UnknownHost" in raw -> R.string.up_why_dns
    "Failed to connect" in raw || "ECONNREFUSED" in raw || "Connection refused" in raw -> R.string.up_why_refused
    "reset" in raw || "broken pipe" in raw.lowercase() || "unexpected end of stream" in raw -> R.string.up_why_cut
    raw.startsWith("HTTP 401") || raw.startsWith("HTTP 403") -> R.string.up_why_denied
    raw.startsWith("HTTP 413") -> R.string.up_why_too_big
    raw.startsWith("HTTP 5") -> R.string.up_why_server
    else -> null
}

/**
 * [kind] is the word used in the file name (entrante | saliente | llamada | voip | manual), null for a name the app did not write.
 * [uri] null = there is nothing to open: an attempt that recorded nothing ([failWhy]: mic | rec | fgs | empty) or a recording that could not be saved yet (unsaved). [silent]: SILENT_ALL / SILENT_PART / null.
 * [name] = file name without .m4a; [textUp] null while there is no text to copy.
 */
data class Item(
    val uri: Uri?,
    val at: LocalDateTime,
    val kind: String?,
    val number: String?,
    val durationMs: Long,
    val up: Up,
    val name: String = "",
    val tx: TxState = TxState.Done,
    val textUp: Up? = null,
    /** First words of the text; null = none said, or no text yet. */
    val words: String? = null,
    /** What was agreed, the most urgent first. */
    val points: List<Point> = emptyList(),
    /** The contact's name the call log knows for [number]. */
    val who: String? = null,
    /** Without a contact: who the newest call with this number says it is ([named]). */
    val caller: String? = null,
    val silent: String? = null,
    val failWhy: String? = null,
    val bluetooth: Boolean = false,
    val earpiece: Boolean = false,
    val interrupted: Boolean = false,
    val recovered: Boolean = false,
    /** The text is an old one, of a method that could make words up. */
    val oldText: Boolean = false,
    /** «Volver a transcribir» was asked and is still to be done. */
    val redo: Boolean = false,
    /** It was done and its answer was no good: the text is still the one before. */
    val redoFailed: Boolean = false,
    /** Epoch ms since the audio / the text exist, for "copy waiting over a day". */
    val since: Long = 0,
    val textSince: Long = 0,
    val sizeBytes: Long = 0,
    val source: String? = null,
    /** When the server confirmed the audio. */
    val upAt: Long? = null,
)

/** The person at the other end, the same whatever the number's format; null for a note, a hidden number or an app's call (there the number is the app's name). */
val Item.person: String? get() = number?.takeIf { kind != "voip" && kind != "manual" }?.let(::numberKey)?.takeIf { it.length >= 5 }

/** The person at the other end is not in the contacts. */
val Item.unsaved: Boolean get() = who == null && person != null

/** [items] with a name for every number that has no contact: the one its newest call that says it gives ([said], by recording name), the same in all its rows. */
fun named(items: List<Item>, said: (String) -> String?): List<Item> {
    val names = mutableMapOf<String, String>()
    for (r in items.sortedByDescending { it.at }) if (r.unsaved) said(r.name)?.let { names.putIfAbsent(r.person!!, it) }
    return if (names.isEmpty()) items else items.map { if (it.unsaved) it.copy(caller = names[it.person]) else it }
}

/** Label of a recording kind (also the description of its icon); a name the app did not write has kind null. */
fun kindRes(kind: String?) = when (kind) { "entrante" -> R.string.kind_in; "saliente" -> R.string.kind_out; "llamada" -> R.string.kind_call; "voip" -> R.string.kind_voip; "manual" -> R.string.kind_manual; else -> R.string.unknown_rec }

/** First words of a transcript for the list row: what was said, without stamps, speakers or non-speech tags, at most 200 characters; null when there is nothing to show. */
fun previewOf(text: String) = spoken(turns(tidy(text)).joinToString(" ") { it.text }).replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() }?.take(200)

fun sizeText(bytes: Long) = if (bytes >= 1_000_000) "%.1f MB".format(Locale.US, bytes / 1e6) else "%d KB".format(maxOf(1, bytes / 1000))

/** What was agreed, as it is sent to somebody: who and when, then one line for each point. */
fun agreedText(name: String, day: LocalDate, points: List<Point>) = (listOf("$name, ${day.dayOfMonth}/${day.monthValue}/${day.year}") + points.map { p ->
    "- " + listOf(p.whenText, p.what).filter { it.isNotEmpty() }.joinToString(": ") + if (p.more.isEmpty()) "" else " (${p.more})"
}).joinToString("\n")

/** What deleting a recording from the phone means, as the dialog says it before anything is deleted. */
enum class Goodbye {
    /** It is being saved or turned into text right now: not yet. */
    Busy,
    /** The server holds all of it. */
    Copied,
    /** There should be a copy on the server and there is not one (of the audio or of the text). */
    NoCopy,
    /** No server: this phone has the only one. */
    Only,
}

fun goodbye(up: Up, textUp: Up?, busy: Boolean, backup: Boolean) = when {
    busy -> Goodbye.Busy
    !backup -> Goodbye.Only
    up == Up.Done && (textUp == null || textUp == Up.Done) -> Goodbye.Copied
    else -> Goodbye.NoCopy
}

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

/** [Stale]: a copy waiting over a day; [Unreachable]: the receiver not answering while online. */
enum class ServerKind { Unset, Ok, Pending, Offline, Failed, Token, Stale, Unreachable }

/** [n] = the copies it talks about (pending, or failed for [ServerKind.Failed]); [silent]: it did not answer the last time, with the phone online. */
class Server(val kind: ServerKind, val n: Int = 0, val silent: Boolean = false)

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
        !online -> Server(ServerKind.Offline, waiting.size) // before Stale: with no network the receiver is not what is missing
        waiting.any { now - it.second > STALE_MS } -> Server(ServerKind.Stale, waiting.size, last == "offline")
        last == "offline" -> Server(ServerKind.Unreachable, waiting.size, true)
        failed > 0 -> Server(ServerKind.Failed, failed)
        else -> Server(ServerKind.Pending, waiting.size)
    }
}

/** The recordings the server has not confirmed whole, each with what its audio, or else its text, waits for. */
fun uncopied(items: List<Item>): List<Pair<Item, Up>> = items.filter { it.uri != null }.mapNotNull { r -> (r.up.takeIf { it !is Up.Done } ?: r.textUp?.takeIf { it !is Up.Done })?.let { r to it } }

private const val DATE = """(\d{4})-(\d\d)-(\d\d)_(\d\d)-(\d\d)-(\d\d)_"""
private val NEW = Regex(DATE + """(?:([^_]+)_)?(entrante|saliente|manual|llamada|voip)(?:_((?=[0-9]*[a-f])[0-9a-f]{12}))?""") // date_time[_number]_kind[_id]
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

/** `1:23`, `1:02:05`: a moment or a length. */
fun mmss(ms: Long) = (ms / 1000).let { s -> if (s < 3600) "%d:%02d".format(s / 60, s % 60) else "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) }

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

/** What the person is asked for, in plain words: the icon, the name and why. The first three are what recording needs ([required]), the rest make it nicer. */
enum class Perm(val icon: ImageVector, val title: Int, val why: Int) {
    Accessibility(Icons.Rounded.Accessibility, R.string.p_accessibility, R.string.p_accessibility_why),
    Mic(Icons.Rounded.Mic, R.string.p_mic, R.string.p_mic_why),
    Phone(Icons.Rounded.PhoneAndroid, R.string.p_phone, R.string.p_phone_why),
    CallLog(Icons.Rounded.History, R.string.p_calllog, R.string.p_calllog_why),
    Storage(Icons.Rounded.FolderOpen, R.string.p_storage, R.string.p_storage_why),
    Notifications(Icons.Rounded.Notifications, R.string.p_notif, R.string.p_notif_why),
    Battery(Icons.Rounded.BatteryChargingFull, R.string.p_battery, R.string.p_battery_why);

    val required get() = ordinal < 3
}

fun Perms.has(p: Perm) = when (p) {
    Perm.Accessibility -> accessibility; Perm.Mic -> mic; Perm.Phone -> phone; Perm.CallLog -> callLog
    Perm.Storage -> storage; Perm.Notifications -> notifications; Perm.Battery -> battery
}

/** What is still missing, the required ones first. */
fun Perms.missing() = Perm.entries.filter { !has(it) }

/**
 * A phone where Grabador has never been set up: no permission given now or before ([known]: the app has seen one, or has shown the guide), no recordings. Only then does the guide open by itself;
 * a permission lost later is a [Issue], and so is a missing key.
 */
fun firstRun(p: Perms, known: Boolean, recordings: () -> Boolean) = !known && !p.accessibility && !p.mic && !p.phone && !p.callLog && !p.storage && !recordings()

/** The one thing that needs the person, most urgent first; each one has a button that opens exactly what fixes it. What only takes time (no network, a busy service, an upload that failed) is none. */
enum class Issue { Calls, LowSpace, SideWifi, SideStart, SideStep, NoKeys, KeyRefused, Password, ServerSilent, Languages }

/** null = the app says nothing. [keys] the phone holds; [refused]: a text stopped because none of them works; [side]: [oneSide]. */
fun issue(fix: Fix?, keys: Int, s: Server, lowSpace: Boolean, languagesChosen: Boolean = true, refused: Boolean = false, side: Issue? = null): Issue? = when {
    fix != null -> Issue.Calls
    lowSpace -> Issue.LowSpace
    side != null -> side // before the texts and the copies: those can still be made later, the other voice cannot
    keys == 0 -> Issue.NoKeys
    refused -> Issue.KeyRefused
    s.kind == ServerKind.Token -> Issue.Password
    s.kind == ServerKind.Stale && s.silent -> Issue.ServerSilent // a day without an answer: it is off, or its address changed
    !languagesChosen -> Issue.Languages // last: it only improves the text, and it goes away for good once answered
    else -> null
}

/**
 * «Grabar los dos lados» worked on this phone and its process is gone (a restart ends it), by what brings it back: a Wi-Fi where wireless debugging is allowed, starting it now, or a step of its setup.
 * null = nothing to say: it runs, is about to, was never set up, or this phone does not give the sound of its calls.
 */
fun oneSide(f: BothFacts): Issue? = when {
    !f.on || !f.lost || f.alive || f.starting || f.resting || f.deaf -> null
    !f.wifi -> Issue.SideWifi
    f.askedHere -> Issue.SideStep // on a Wi-Fi, but not allowed there: at home the step is «permitir siempre»
    f.paired && (f.granted || f.wireless) -> Issue.SideStart
    else -> Issue.SideStep
}

/** What a server check found. */
enum class ServerResult { Ok, Offline, Unreachable, Denied, NotReceiver, Invalid }

/** One verdict for the server card: the last check when there is one, otherwise what the backup passes found. */
fun verdict(check: ServerResult?, s: Server): ServerResult = check ?: when (s.kind) {
    ServerKind.Token -> ServerResult.Denied
    ServerKind.Offline -> ServerResult.Offline
    ServerKind.Unreachable -> ServerResult.Unreachable
    ServerKind.Stale -> if (s.silent) ServerResult.Unreachable else ServerResult.Ok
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
