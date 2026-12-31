package app.grabador

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One session of the live service: the sound of one side goes into [sound], its words come back on [words]. [room] waits until [sound] takes a block of at most 4096 bytes without blocking;
 * false = it did not in time: a frozen app, whose pipe is full. After [release], [words] ends.
 */
internal class Ear(val sound: OutputStream, val words: InputStream, val release: () -> Unit = {}, val room: () -> Boolean = { true })

/**
 * «Texto mientras hablas»: what is recorded also goes to a dictation app signed with the same key, which writes it as it is said (its live service: the sound through a pipe, the words back
 * through another). The text grows in a file of its own, on the screen and on the person's server, until a provisional text or Gemini's takes its place. The recording never waits for any of
 * this: [hear] drops what does not fit in its queue, and all else is on threads of its own. No app, an old one, one that dies: the recording is what it would be without it.
 * [keep] gets the whole text each time it changes, [send] the same every [sendEveryMs] while it does.
 */
internal class LiveText(
    private val connect: (fromMs: Long) -> Ear?,
    private val keep: (String) -> Unit,
    private val send: (String) -> Unit,
    private val sendEveryMs: Long = 3_000,
    private val done: () -> Unit = {},
) {
    private class Block(val at: Long, val mine: ByteArray, val other: ByteArray?)
    private class Said(val ms: Long, val side: Int, val words: String)

    private inner class Side(i: Int, val ear: Ear, var next: Long) {
        @Volatile var lost = false
        val reader = Thread({
            runCatching { ear.words.bufferedReader().useLines { all -> all.forEach { take(i, it) } } }.onFailure { complain("its words stopped coming: ${AppLog.why(it)}") }
            settle(i)
            lost = true
        }, "grabador-words").apply { isDaemon = true; start() }

        fun release() { runCatching { ear.sound.close() }; runCatching { ear.release() } }
    }

    private val queue = ArrayBlockingQueue<Block>(QUEUE)
    @Volatile private var over = false
    private val lines = ArrayList<Said>() // final, by the moment they begin at
    private val open = arrayOfNulls<Said>(2)
    private var text: String? = null // of [lines] and [open], until they change
    private var two = false // the other side of an internet call came apart: both get a name
    private val sides = arrayOfNulls<Side>(2)
    private val opens = IntArray(2)
    private val retryAt = LongArray(2)
    private val complained = ConcurrentHashMap.newKeySet<String>()
    private val net = Executors.newSingleThreadExecutor()
    private var sending: Future<*>? = null
    private var shown: String? = null
    @Volatile private var sent: String? = null // what the server has
    private var shownAt = 0L
    private var sentAt = 0L
    private val thread = Thread(::run, "grabador-live").apply { isDaemon = true; start() }

    /** From the audio loop: [n] bytes that begin at sample [at] of the recording; [other] is the far side of an internet call, and [mine] then goes without it. Copies, never waits. */
    fun hear(mine: ByteArray, other: ByteArray?, n: Int, at: Long) {
        if (!over) queue.offer(Block(at, mine.copyOf(n), other?.copyOf(n)))
    }

    /** No more sound: what waits still goes, and the last words are taken. Never waits. */
    fun close() { over = true }

    /** False = still at work after [ms]. */
    fun join(ms: Long = 0): Boolean { thread.join(ms); return !thread.isAlive }

    private fun run() {
        try {
            while (true) {
                publish() // the first time at once: the file is there from the first moment
                val b = queue.poll(250, TimeUnit.MILLISECONDS)
                if (b == null) { if (over) break else continue }
                write(0, b.at, b.mine)
                if (b.other != null) { named(); write(1, b.at, b.other) }
            }
            sides.forEach { s -> runCatching { s?.ear?.sound?.close() } } // the end of the sound: the last words come back
            val until = System.currentTimeMillis() + LAST_WORDS_MS
            sides.forEach { if (it?.lost == false) it.reader.join(maxOf(1, until - System.currentTimeMillis())) }
            for (i in sides.indices) settle(i) // one that stopped listening never ends its words
            publish(last = true)
        } catch (t: Throwable) {
            diag("live text stopped, the recording goes on", t)
        } finally {
            over = true
            queue.clear()
            sides.forEach { it?.release() }
            net.shutdown()
            done()
        }
    }

    private fun write(i: Int, at: Long, pcm: ByteArray) {
        var side = sides[i]
        if (side == null || side.lost) {
            if (opens[i] >= OPENS || at < retryAt[i] || over && side != null) return // no second try once it is over: that would only make the end longer
            opens[i]++
            retryAt[i] = at + AGAIN
            side?.release()
            side = runCatching { connect(at * 1000 / CallWire.RATE) }.onFailure { complain("the app did not open: ${AppLog.why(it)}") }.getOrNull()?.let { Side(i, it, at) }
            sides[i] = side
            if (side == null) return complain("no app to write it")
        }
        fun give(b: ByteArray, n: Int) {
            if (!side.ear.room()) throw java.io.IOException("it takes no more sound")
            side.ear.sound.write(b, 0, n)
        }
        try {
            while (side.next < at) { // what the queue dropped, or a time without the other side: silence, so that the minutes stay true
                val n = minOf((at - side.next) * 2, SILENCE.size.toLong()).toInt()
                give(SILENCE, n)
                side.next += n / 2
            }
            give(pcm, pcm.size)
            side.next = at + pcm.size / 2
        } catch (e: java.io.IOException) {
            side.lost = true
            complain("the app stopped listening: ${AppLog.why(e)}")
        }
    }

    /** One line in the log for each kind of fault, however often it happens. */
    private fun complain(what: String) { if (complained.add(what.substringBefore(':'))) diag("live text: $what") }

    @Synchronized private fun named() { if (!two) { two = true; text = null } }

    /** A line of the service: `L` final, `O` not final yet, `A` what was said from there on comes again; then the milliseconds and the words, tabs between. */
    @Synchronized private fun take(i: Int, line: String) {
        val f = line.split('\t', limit = 3)
        val ms = f.getOrNull(1)?.toLongOrNull() ?: return
        val words = f.getOrNull(2)?.trim().orEmpty()
        val said = Said(ms, i, words).takeIf { words.isNotEmpty() }
        when (f[0]) {
            "L" -> { open[i] = null; said?.let(::add) }
            "O" -> open[i] = said
            "A" -> { lines.removeAll { it.side == i && it.ms >= ms }; open[i] = null }
            else -> return
        }
        text = null
    }

    private fun add(s: Said) = lines.add(lines.indexOfLast { it.ms <= s.ms } + 1, s)

    /** A side ended: what was open was heard, and stays. */
    @Synchronized private fun settle(i: Int) { open[i]?.let(::add); open[i] = null; text = null }

    /** As the other texts are written, `[mm:ss] words`; the words not final yet come last, after a `~`. */
    @Synchronized private fun text(): String = text ?: (lines.map { it to "" } + open.filterNotNull().sortedBy { it.ms }.map { it to "~ " }).joinToString("\n") { (s, mark) ->
        "[%02d:%02d] %s%s%s".format(Locale.US, s.ms / 60_000, s.ms / 1000 % 60, if (!two) "" else if (s.side == 0) "Yo: " else "Otro: ", mark, s.words)
    }.also { text = it }

    private fun publish(last: Boolean = false) {
        val now = System.nanoTime() / 1_000_000
        if (!last && shown != null && now - shownAt < SHOW_MS) return
        val all = text()
        if (all != shown) {
            shown = all
            shownAt = now
            runCatching { keep(all) }.onFailure { complain("its file was not written: ${AppLog.why(it)}") }
        }
        // one send at a time; each carries the whole text, so one that failed goes again with the next round
        if (last) net.execute { // nothing comes after this one: a few tries
            for (i in 1..LAST_TRIES) { if (all == sent || deliver(all)) break; if (i < LAST_TRIES) Thread.sleep(sendEveryMs) }
        } else if (all != sent && sending?.isDone != false && (sending == null || now - sentAt >= sendEveryMs)) {
            sentAt = now
            sending = net.submit { deliver(all) }
        }
    }

    private fun deliver(all: String) = runCatching { send(all) }.onSuccess { sent = all }.onFailure { complain("the server did not take it: ${AppLog.why(it)}") }.isSuccess

    companion object {
        private const val ACTION = "app.grabador.action.LIVE"
        private const val QUEUE = 256 // blocks of at most 4096 bytes: half a minute
        private const val SHOW_MS = 500L
        private const val OPENS = 4 // the first, and three more after the app died or did not answer
        private const val AGAIN = 5L * CallWire.RATE // samples of the recording before it is tried again
        private const val LAST_WORDS_MS = 30_000L
        private const val LAST_TRIES = 3
        private const val BIND_MS = 5_000L
        private const val ROOM_MS = 5_000 // a pipe that takes nothing for this long belongs to a frozen app
        private val SILENCE = ByteArray(4096)

        /** Recordings whose live text is gone: a writer still at work must not bring it back. */
        private val gone = ConcurrentHashMap.newKeySet<String>()

        fun file(c: Context, key: String) = File(c.filesDir, "en-directo/$key.txt")
        fun text(c: Context, key: String): String? = file(c, key).takeIf { it.isFile }?.readText()?.ifBlank { null }

        /** A better text of recording [key] is here, or the recording is gone. */
        fun forget(c: Context, key: String) { synchronized(gone) { gone += key; file(c, key).delete() } }

        private fun put(c: Context, key: String, text: String) = synchronized(gone) {
            if (key in gone) return@synchronized false
            val f = file(c, key).apply { parentFile!!.mkdirs() }
            val part = File(f.path + ".part")
            part.writeText(text) // no sync to disk, many times a minute: a better text replaces it anyway
            part.renameTo(f)
        }

        /** The live text of the recording that begins as [id]. */
        fun start(c: Context, id: String): LiveText {
            val app = c.applicationContext
            return LiveText(
                { connect(app, it) },
                { if (put(app, id, it)) GrabadorService.said(id, it) },
                { if (id !in gone) upload(app, id, it) },
                done = { GrabadorService.bump() },
            )
        }

        /** The dictation app's live service. Any app can claim the action, so only one signed with this key counts. */
        private fun service(c: Context) = c.packageManager.queryIntentServices(Intent(ACTION), 0).mapNotNull { it.serviceInfo }
            .firstOrNull { c.packageManager.checkSignatures(it.packageName, c.packageName) == PackageManager.SIGNATURE_MATCH }

        /** There is a dictation app that can write it. */
        fun there(c: Context) = service(c) != null

        /**
         * One session of the dictation app's live service, for a side that begins at [fromMs]; null = there is none that can (not installed, an older one, it does not answer).
         * The sound of a call goes only to [service]. Not for the main thread.
         */
        fun connect(c: Context, fromMs: Long): Ear? {
            val s = service(c) ?: return null
            val got = ArrayBlockingQueue<IBinder>(1)
            val bound = object : ServiceConnection {
                override fun onServiceConnected(n: ComponentName, b: IBinder) { got.offer(b) }
                override fun onServiceDisconnected(n: ComponentName) {}
            }
            val release = { runCatching { c.unbindService(bound) }; Unit }
            val asked = c.bindService(Intent(ACTION).setClassName(s.packageName, s.name), Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT, Executor { it.run() }, bound)
            val binder = (if (asked) got.poll(BIND_MS, TimeUnit.MILLISECONDS) else null) ?: return null.also { release() }
            val (soundOut, soundIn) = ParcelFileDescriptor.createPipe() // each pipe: the end that is read, the end that is written
            val (wordsOut, wordsIn) = ParcelFileDescriptor.createPipe()
            try {
                Messenger(binder).send(Message.obtain().apply {
                    data = Bundle().apply { putParcelable("sound", soundOut); putParcelable("words", wordsIn); putLong("from", fromMs) }
                })
            } catch (e: Exception) {
                soundIn.close(); wordsOut.close(); release()
                throw e
            } finally { soundOut.close(); wordsIn.close() } // theirs now; held here too, their death would not be seen
            val released = AtomicBoolean()
            fun ready(f: ParcelFileDescriptor, events: Int, ms: Int) = Os.poll(arrayOf(StructPollfd().also { it.fd = f.fileDescriptor; it.events = events.toShort() }), ms) > 0
            // a read of a frozen app's words would never return: it looks between waits whether it was let go
            val words = object : FilterInputStream(ParcelFileDescriptor.AutoCloseInputStream(wordsOut)) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    while (!released.get()) if (ready(wordsOut, OsConstants.POLLIN, 500)) return super.read(b, off, len)
                    return -1
                }
            }
            return Ear(ParcelFileDescriptor.AutoCloseOutputStream(soundIn), words, { released.set(true); release() }) { runCatching { ready(soundIn, OsConstants.POLLOUT, ROOM_MS) }.getOrDefault(false) }
        }

        /** `PUT <url>/en-directo/<id>.txt`: the whole text, which the server keeps only as it is now. Without a server nothing. */
        fun upload(c: Context, id: String, text: String, to: BackupConfig? = Prefs(c).backup) {
            if (to == null) return
            val body = text.toByteArray()
            val k = request("${to.url}/en-directo/$id.txt", to.token, 10_000)
            try {
                k.requestMethod = "PUT"
                k.setRequestProperty("X-Device", Prefs(c).device)
                k.setRequestProperty("X-Sha256", digest({ body.inputStream() }).sha)
                k.doOutput = true
                k.setFixedLengthStreamingMode(body.size)
                k.outputStream.use { it.write(body) }
                check(k.responseCode == 200) { "HTTP ${k.responseCode}" }
            } finally { k.disconnect() }
        }
    }
}
