package app.grabador

import android.annotation.SuppressLint
import android.app.Application
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Looper
import androidx.annotation.Keep
import java.io.*
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.system.exitProcess

/**
 * What the app and the call audio process say to each other over loopback. Every program on the phone can reach the port, so both sides prove they know the token first (the
 * scheme is JemRec's, Apache-2.0): the process before the app, because another app can take the port while the process is down, and the token itself is never sent.
 *
 *   app      -> 'G' + nonce                                     (16 bytes)
 *   process  -> version + nonce + HMAC(token, "process", version, nonces)
 *   app      -> command + HMAC(token, "app", command, nonces)
 *   process  -> one line of text, and for RECORD, when it says [OK] and the app answers [TAKE], the sound in blocks: length (2 bytes) + 16-bit mono PCM;
 *               length 0 + one line = why it ended, said once the phone has the capture back
 */
internal object CallWire {
    /** Raise it whenever the process's code changes: one that says another number is replaced at the next start. */
    const val VERSION = 1
    const val RECORD = 'R'.code
    const val PING = 'P'.code
    const val QUIT = 'Q'.code
    const val TAKE = 'T'.code
    const val STOP = 'S'.code
    const val OK = "ok"
    /** The rate the recordings are encoded at ([Recorder]). Mono on purpose: with the usual phone chips it carries both sides in one channel, where stereo lost one of them on some phones. */
    const val RATE = 16000
    /** 20 ms. */
    const val BLOCK = RATE / 50 * 2

    fun mac(token: String, who: String, what: Int, app: ByteArray, process: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(token.toByteArray(), "HmacSHA256"))
        update("grabador-$who".toByteArray()); update(what.toByte()); update(app); update(process)
        doFinal()
    }

    fun nonce() = ByteArray(16).also(SecureRandom()::nextBytes)

    /** The app's side: null when whoever answers does not know the token or is another version. Nothing but a random number is sent before that is known. */
    fun ask(input: DataInputStream, out: OutputStream, token: String, command: Int): String? {
        val mine = nonce()
        out.write(byteArrayOf('G'.code.toByte()) + mine); out.flush()
        val version = input.readUnsignedByte()
        val theirs = ByteArray(16).also(input::readFully)
        val proof = ByteArray(32).also(input::readFully)
        if (version != VERSION || !MessageDigest.isEqual(proof, mac(token, "process", version, mine, theirs))) return null
        out.write(byteArrayOf(command.toByte()) + mac(token, "app", command, mine, theirs)); out.flush()
        return input.readUTF()
    }

    /** The process's side: the command, null when the other end cannot prove itself. */
    fun answer(input: DataInputStream, out: OutputStream, token: String): Int? {
        if (token.length < 32 || input.readUnsignedByte() != 'G'.code) return null
        val theirs = ByteArray(16).also(input::readFully)
        val mine = nonce()
        out.write(byteArrayOf(VERSION.toByte()) + mine + mac(token, "process", VERSION, theirs, mine)); out.flush()
        val command = input.readUnsignedByte()
        val proof = ByteArray(32).also(input::readFully)
        return command.takeIf { MessageDigest.isEqual(proof, mac(token, "app", command, theirs, mine)) }
    }
}

/** The app's end of one recording. Nothing here is for the main thread. */
internal class CallLink private constructor(private val socket: Socket, private val input: DataInputStream, private val out: OutputStream) : Closeable {
    /** Why the sound ended. */
    var why = "open"
        private set

    /** Fills [pcm] (at least [CallWire.BLOCK] bytes) with the next block; 0 = no more. The process sends one every 20 ms, silence too, so a long pause means it is gone. */
    fun read(pcm: ByteArray): Int = try {
        val n = input.readUnsignedShort()
        if (n > pcm.size) throw IOException("block of $n")
        input.readFully(pcm, 0, n)
        if (n == 0) why = input.readUTF()
        n
    } catch (e: IOException) { why = AppLog.why(e); 0 }

    /** Asks for the end: what was captured until now still comes. */
    fun stop() { runCatching { out.write(CallWire.STOP); out.flush() } }
    override fun close() { runCatching { socket.close() } }

    /** Ends the capture and waits, at most [ms], for the process to say that the phone has it back: until then another source may be refused. */
    fun end(ms: Long) {
        val until = System.nanoTime() + ms * 1_000_000
        runCatching { socket.soTimeout = ms.toInt() }
        stop()
        val rest = ByteArray(4096)
        while (System.nanoTime() < until && read(rest) > 0) {}
        close()
    }

    companion object {
        /** One command to the process on [port]: its line, or null when nobody there knows the token. */
        fun <T> ask(port: Int, token: String, command: Int, timeoutMs: Int, use: (Socket, DataInputStream, OutputStream, String?) -> T): T? {
            val s = Socket()
            return runCatching {
                s.connect(InetSocketAddress(LOOPBACK, port), 400)
                s.soTimeout = timeoutMs
                s.tcpNoDelay = true
                val input = DataInputStream(BufferedInputStream(s.getInputStream()))
                use(s, input, s.getOutputStream(), CallWire.ask(input, s.getOutputStream(), token, command))
            }.onFailure { runCatching { s.close() } }.getOrNull() // closed, or the process would go on capturing for nobody
        }

        fun say(port: Int, token: String, command: Int): String? = ask(port, token, command, 2_000) { s, _, _, line -> s.close(); line }

        /** Opens the call's sound; the text is the process's answer when it refused, null when it is not there. */
        fun open(port: Int, token: String): Pair<CallLink?, String?> = ask(port, token, CallWire.RECORD, 1_500) { s, i, o, line -> // short: at the start of a call the microphone waits for this answer
            if (line == CallWire.OK) { o.write(CallWire.TAKE); o.flush(); s.soTimeout = 3_000; CallLink(s, i, o) to line } else { s.close(); null to line }
        } ?: (null to null)
    }
}

/** Where the process gets the sound from. [read] = bytes, or a code <= 0; [stop] makes it come back, [close] gives the capture back to the phone, once no read is inside. */
internal interface Capture { fun read(b: ByteArray): Int; fun stop(); fun close() }

/** The process's side of the port, without Android so the tests can run it. [open] starts a capture or throws. */
internal class CallServer(private val token: String, private val open: () -> Capture, private val quit: () -> Unit) {
    private val recording = AtomicBoolean()
    private val slots = Semaphore(8) // any app can connect: no more threads than this, and 3 s to prove itself

    fun serve(server: ServerSocket) { while (true) { val s = server.accept(); if (!slots.tryAcquire()) s.close() else Thread { try { s.use(::talk) } catch (_: IOException) {} finally { slots.release() } }.start() } }

    private fun talk(s: Socket) {
        s.soTimeout = 3_000
        s.tcpNoDelay = true
        val input = DataInputStream(s.getInputStream()); val out = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
        when (CallWire.answer(input, out, token)) {
            CallWire.PING -> out.writeUTF(if (recording.get()) "recording" else CallWire.OK)
            CallWire.QUIT -> { out.writeUTF(CallWire.OK); out.flush(); quit() }
            CallWire.RECORD -> if (!recording.compareAndSet(false, true)) out.writeUTF("busy") else record(s, input, out) // never two call captures: a second one can cost the first a side
            else -> {}
        }
        out.flush()
    }

    /**
     * One thread reads the capture into a queue, this one sends it: an app Android holds back for a while loses nothing. The capture is free for the next one ([recording]) when the
     * reading thread has given it back, whatever became of the app meanwhile.
     */
    private fun record(s: Socket, input: DataInputStream, out: DataOutputStream) {
        val c = try { open() } catch (t: Throwable) { recording.set(false); println("open failed: $t"); return out.writeUTF("open failed: ${t.javaClass.simpleName}: ${t.message}".take(300)) }
        val q = LinkedBlockingQueue<Any>(15_000) // 5 minutes, 9.6 MB
        val stopped = AtomicBoolean()
        Thread {
            val b = ByteArray(CallWire.BLOCK)
            var end: String? = null
            try {
                while (end == null) {
                    val n = c.read(b)
                    end = when { n > 0 && q.offer(b.copyOf(n)) -> null; stopped.get() -> "stopped"; n > 0 -> "overflow"; else -> "read $n" }
                }
            } finally { runCatching { c.close() }; recording.set(false) }
            q.put(end) // waits for room if it must
        }.apply { isDaemon = true; start() }
        fun stop() { if (stopped.compareAndSet(false, true)) c.stop() }
        try {
            out.writeUTF(CallWire.OK); out.flush()
            if (input.read() != CallWire.TAKE) return println("nobody took the sound") // the app gave up waiting; one that says nothing times out like any other
            s.soTimeout = 0
            Thread { runCatching { input.read() }; stop() }.apply { isDaemon = true; start() } // STOP, or the app is gone
            while (true) when (val x = q.take()) {
                is ByteArray -> { out.writeShort(x.size); out.write(x); out.flush() }
                else -> { println("capture ended: $x"); out.writeShort(0); out.writeUTF(x as String); break }
            }
        } finally { stop(); q.clear() }
    }
}

/**
 * The call audio process: started by the app through the phone's own adb as the shell user, which may read both sides of a call (AudioSource.VOICE_CALL asks for
 * CAPTURE_AUDIO_OUTPUT, a permission no installed app can hold: https://developer.android.com/reference/android/media/MediaRecorder.AudioSource#VOICE_CALL). It runs from the
 * app's own APK, `CLASSPATH=<apk> app_process / app.grabador.CallAudioProcess <port>`, outlives the adb session, and ends with a reboot, [CallWire.QUIT] or the app's removal.
 */
@Keep // R8 cannot see the command line that names it
object CallAudioProcess {
    const val TOKEN = "GRABADOR_TOKEN"

    @JvmStatic fun main(args: Array<String>) {
        try {
            prepareLooper()
            val shell = ShellContext(runCatching { systemContext() }.onFailure { println("no system context: $it") }.getOrNull())
            val server = ServerSocket(args[0].toInt(), 16, InetAddress.getByName(LOOPBACK))
            val call = CallServer(System.getenv(TOKEN).orEmpty(), { VoiceCall(shell) }) { exitProcess(0) }
            Thread.setDefaultUncaughtExceptionHandler { t, e -> println("uncaught in ${t.name}: $e") } // one call's failure must not cost the next ones
            Thread({ call.serve(server) }, "accept").start()
            Thread(::watchRemoval, "removal").start()
            println("listening version=${CallWire.VERSION} uid=${android.os.Process.myUid()}")
            Looper.loop()
        } catch (t: Throwable) { t.printStackTrace(); exitProcess(1) }
    }

    /** An update moves the APK, a removal leaves none: only then ask Android, twice, whether the app still exists. */
    private fun watchRemoval() {
        val apk = File(System.getenv("CLASSPATH").orEmpty())
        var gone = 0
        while (gone < 2) {
            Thread.sleep(60_000)
            gone = if (!apk.exists() && runCatching { ProcessBuilder("pm", "path", "app.grabador").start().run { inputStream.readBytes().isEmpty() && waitFor() == 1 } }.getOrDefault(false)) gone + 1 else 0
        }
        exitProcess(0)
    }

    @SuppressLint("MissingPermission") // the shell holds it, not this app
    private class VoiceCall(shell: Context) : Capture {
        private val rec = AudioRecord.Builder().setContext(shell).setAudioSource(MediaRecorder.AudioSource.VOICE_CALL)
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(CallWire.RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
            .setBufferSizeInBytes(8 * maxOf(AudioRecord.getMinBufferSize(CallWire.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), CallWire.BLOCK))
            .build()

        init {
            try {
                rec.startRecording()
                check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "not recording" }
            } catch (t: Throwable) { rec.release(); throw t }
        }

        override fun read(b: ByteArray) = rec.read(b, 0, b.size)
        override fun stop() { runCatching { rec.stop() } }
        override fun close() = rec.release()
    }

    // What follows lets a program that is not an app use AudioRecord. From scrcpy (Copyright Genymobile and Romain Vimont, Apache-2.0: Workarounds.java, FakeContext.java, Server.java), cut to this one use.

    private class ShellContext(base: Context?) : ContextWrapper(base) {
        override fun getPackageName() = SHELL
        override fun getOpPackageName() = SHELL
        override fun getAttributionSource() = AttributionSource.Builder(android.os.Process.SHELL_UID).setPackageName(SHELL).build()
        override fun getDeviceId() = 0
        override fun getApplicationContext() = this
        override fun createPackageContext(name: String?, flags: Int) = this
    }

    private const val SHELL = "com.android.shell"

    @SuppressLint("DiscouragedPrivateApi") // Looper.prepareMainLooper, but one that may quit
    private fun prepareLooper() {
        Looper.prepare()
        Looper::class.java.getDeclaredField("sMainLooper").apply { isAccessible = true }.set(null, Looper.myLooper())
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi") // hidden-API limits are for apps: this process is started by the shell
    private fun systemContext(): Context {
        val at = Class.forName("android.app.ActivityThread")
        fun set(name: String, on: Any?, v: Any?) = at.getDeclaredField(name).apply { isAccessible = true }.set(on, v)
        val thread = at.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        set("sCurrentActivityThread", null, thread)
        set("mSystemThread", thread, true)
        runCatching { // some phones ask it for its configuration
            val c = Class.forName("android.app.ConfigurationController").getDeclaredConstructor(Class.forName("android.app.ActivityThreadInternal")).apply { isAccessible = true }
            set("mConfigurationController", thread, c.newInstance(thread))
        }.onFailure { println("no configuration controller: $it") }
        runCatching { // others ask which package this is
            val data = Class.forName("android.app.ActivityThread\$AppBindData")
            val d = data.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            data.getDeclaredField("appInfo").apply { isAccessible = true }.set(d, ApplicationInfo().apply { packageName = SHELL })
            set("mBoundApplication", thread, d)
        }.onFailure { println("no application info: $it") }
        val context = at.getDeclaredMethod("getSystemContext").invoke(thread) as Context
        runCatching { set("mInitialApplication", thread, android.app.Instrumentation.newApplication(Application::class.java, ShellContext(context))) }.onFailure { println("no application: $it") }
        return context
    }
}
