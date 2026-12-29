package app.grabador

import android.annotation.SuppressLint
import android.app.Application
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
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
 *   process  -> one line of text, and for RECORD and FAR, when it says [OK] and the app answers [TAKE], the sound in blocks: length (2 bytes) + 16-bit mono PCM;
 *               length 0 + one line = why it ended, said once the phone has the capture back
 */
internal object CallWire {
    /**
     * Raise it whenever the process's code changes. An app that was updated goes on using a process of an older version for what that one can do, until it can start a new one (that
     * takes a Wi-Fi): so a command keeps its meaning for ever, and a new one gets a new letter. 1: phone calls. 2: internet calls ([FAR]). 3: the Wi-Fi ([WIFI]).
     */
    const val VERSION = 3
    /** The sound of a phone call, both sides. */
    const val RECORD = 'R'.code
    /** The other side of an internet call: a copy of what the calling app plays. */
    const val FAR = 'F'.code
    const val PING = 'P'.code
    /** The access point the phone is on ([bssid]): the app may not read it without the location permission, the shell may. */
    const val WIFI = 'W'.code
    const val QUIT = 'Q'.code
    const val TAKE = 'T'.code
    const val STOP = 'S'.code
    const val OK = "ok"
    /** After [PING]'s answer: this phone lets the process copy internet calls. */
    const val NET = " net"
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

    /** What a process said: its [version] and one [line]. */
    class Said(val version: Int, val line: String)

    /** The app's side: null when whoever answers does not know the token. Nothing but a random number is sent before that is known. */
    fun ask(input: DataInputStream, out: OutputStream, token: String, command: Int): Said? {
        val mine = nonce()
        out.write(byteArrayOf('G'.code.toByte()) + mine); out.flush()
        val version = input.readUnsignedByte()
        val theirs = ByteArray(16).also(input::readFully)
        val proof = ByteArray(32).also(input::readFully)
        if (version !in 1..VERSION || !MessageDigest.isEqual(proof, mac(token, "process", version, mine, theirs))) return null
        out.write(byteArrayOf(command.toByte()) + mac(token, "app", command, mine, theirs)); out.flush()
        return Said(version, input.readUTF())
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

/** The access point in what `cmd wifi status` prints, "" = none (also the made-up address Android gives whoever may not know it). */
internal fun bssid(status: String) = Regex("\\bBSSID: ((?:[0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2})").find(status)?.groupValues?.get(1)?.takeUnless { it == "02:00:00:00:00:00" || it == "00:00:00:00:00:00" }.orEmpty()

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
        fun <T> ask(port: Int, token: String, command: Int, timeoutMs: Int, use: (Socket, DataInputStream, OutputStream, CallWire.Said?) -> T): T? {
            val s = Socket()
            return runCatching {
                s.connect(InetSocketAddress(LOOPBACK, port), minOf(400, timeoutMs))
                s.soTimeout = timeoutMs
                s.tcpNoDelay = true
                val input = DataInputStream(BufferedInputStream(s.getInputStream()))
                use(s, input, s.getOutputStream(), CallWire.ask(input, s.getOutputStream(), token, command))
            }.onFailure { runCatching { s.close() } }.getOrNull() // closed, or the process would go on capturing for nobody
        }

        fun say(port: Int, token: String, command: Int, timeoutMs: Int = 2_000): CallWire.Said? = ask(port, token, command, timeoutMs) { s, _, _, said -> s.close(); said }

        /** Whether anything is on [port], answering or not. */
        fun listens(port: Int) = Socket().use { s -> runCatching { s.connect(InetSocketAddress(LOOPBACK, port), 400) }.isSuccess }

        /** Opens a sound ([CallWire.RECORD] or [CallWire.FAR]); the text is the process's answer when it refused, null when it is not there. */
        fun open(port: Int, token: String, what: Int = CallWire.RECORD): Pair<CallLink?, String?> = ask(port, token, what, 1_500) { s, i, o, said -> // short: at the start of a call the microphone waits for this answer
            val line = said?.line
            if (line == CallWire.OK) { o.write(CallWire.TAKE); o.flush(); s.soTimeout = 3_000; CallLink(s, i, o) to line } else { s.close(); null to line }
        } ?: (null to null)
    }
}

/** Where the process gets the sound from. [read] = bytes, or a code <= 0; [stop] makes it come back, [close] gives the capture back to the phone, once no read is inside. */
internal interface Capture { fun read(b: ByteArray): Int; fun stop(); fun close() }

/** The process's side of the port, without Android so the tests can run it. [open] starts the capture of [CallWire.RECORD] or [CallWire.FAR], or throws; [net] says whether the second is possible. */
internal class CallServer(private val token: String, private val open: (Int) -> Capture, private val net: () -> Boolean, private val quit: () -> Unit, private val wifi: () -> String = { "" }) {
    private val taken = mapOf(CallWire.RECORD to AtomicBoolean(), CallWire.FAR to AtomicBoolean()) // each capture for one at a time
    private val slots = Semaphore(8) // any app can connect: no more threads than this, and 3 s to prove itself

    fun serve(server: ServerSocket) { while (true) { val s = server.accept(); if (!slots.tryAcquire()) s.close() else Thread { try { s.use(::talk) } catch (_: IOException) {} finally { slots.release() } }.start() } }

    private fun talk(s: Socket) {
        s.soTimeout = 3_000
        s.tcpNoDelay = true
        val input = DataInputStream(s.getInputStream()); val out = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
        when (val command = CallWire.answer(input, out, token)) {
            CallWire.PING -> out.writeUTF((if (taken.values.any { it.get() }) "recording" else CallWire.OK) + if (net()) CallWire.NET else "")
            CallWire.WIFI -> out.writeUTF(wifi())
            CallWire.QUIT -> { out.writeUTF(CallWire.OK); out.flush(); quit() }
            CallWire.RECORD, CallWire.FAR -> taken.getValue(command).let { t -> if (!t.compareAndSet(false, true)) out.writeUTF("busy") else record(s, input, out, t) { open(command) } } // never two call captures: a second one can cost the first a side
            else -> {}
        }
        out.flush()
    }

    /**
     * One thread reads the capture into a queue, this one sends it: an app Android holds back for a while loses nothing. The capture is free for the next one ([taken]) when the
     * reading thread has given it back, whatever became of the app meanwhile.
     */
    private fun record(s: Socket, input: DataInputStream, out: DataOutputStream, taken: AtomicBoolean, open: () -> Capture) {
        val c = try { open() } catch (t: Throwable) { taken.set(false); println("open failed: $t"); return out.writeUTF("open failed: ${t.javaClass.simpleName}: ${t.message}".take(300)) }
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
            } finally { runCatching { c.close() }; taken.set(false) }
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
            runCatching { copy(shell) }.onFailure { println("internet calls: ${it.cause ?: it}") } // before any call: one that plays through a fast path of the phone opened earlier could not be copied
            val call = CallServer(System.getenv(TOKEN).orEmpty(), { if (it == CallWire.FAR) CallCopy(copy(shell)) else VoiceCall(shell) }, { copy != null }, { exitProcess(0) }) { runCatching { bssid(ProcessBuilder("cmd", "wifi", "status").start().inputStream.bufferedReader().readText()) }.getOrDefault("") }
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

    private var copy: AudioRecordSource? = null

    /** What makes a reader of the copied calls. */
    private fun interface AudioRecordSource { fun open(): AudioRecord }

    /**
     * Asks Android for a copy of what apps play as a call (USAGE_VOICE_COMMUNICATION: no music, videos nor notifications) that leaves it playing where it was (ROUTE_FLAG_LOOP_BACK_RENDER).
     * It takes CAPTURE_VOICE_COMMUNICATION_OUTPUT, which the shell has from Android 14. An app that does not allow its sound to be captured is left out by Android, and nothing here gets
     * round that. From JemRec (Apache-2.0, Voip.java), which measured it with WhatsApp, Viber, Telegram and Meet: both people heard each other throughout.
     */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi")
    @Synchronized private fun copy(shell: Context): AudioRecordSource {
        copy?.let { return it }
        check(android.os.Build.VERSION.SDK_INT >= 34) { "Android ${android.os.Build.VERSION.RELEASE} does not let the shell copy calls" }
        val rules = Class.forName("android.media.audiopolicy.AudioMixingRule"); val mixes = Class.forName("android.media.audiopolicy.AudioMix"); val policies = Class.forName("android.media.audiopolicy.AudioPolicy")
        fun builder(of: Class<*>, type: Class<*>? = null, arg: Any? = null): Any = Class.forName(of.name + "\$Builder").let { if (type == null) it.getConstructor().newInstance() else it.getConstructor(type).newInstance(arg) }
        fun Any.set(name: String, vararg args: Pair<Class<*>, Any>) = apply { javaClass.getMethod(name, *args.map { it.first }.toTypedArray()).invoke(this, *args.map { it.second }.toTypedArray()) }
        fun Any.build(): Any = javaClass.getMethod("build").invoke(this)!!
        fun constant(of: Class<*>, name: String) = Int::class.java to of.getField(name).getInt(null)
        val rule = builder(rules).set("setTargetMixRole", constant(rules, "MIX_ROLE_PLAYERS"))
            .set("addMixRule", constant(rules, "RULE_MATCH_ATTRIBUTE_USAGE"), Any::class.java to AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build())
            .set("voiceCommunicationCaptureAllowed", Boolean::class.java to true).build()
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val mix = builder(mixes, rules, rule).set("setFormat", AudioFormat::class.java to format).set("setRouteFlags", constant(mixes, "ROUTE_FLAG_LOOP_BACK_RENDER")).build()
        val policy = builder(policies, Context::class.java, shell).set("addMix", mixes to mix).build()
        val answer = AudioManager::class.java.getDeclaredMethod("registerAudioPolicyStatic", policies).apply { isAccessible = true }.invoke(null, policy)
        check(answer == 0) { "Android refused the copy: $answer" }
        println("internet calls: ready")
        return AudioRecordSource { policies.getMethod("createAudioRecordSink", mixes).invoke(policy, mix) as AudioRecord }.also { copy = it }
    }

    /** One reading of that copy, for one recording. Between recordings nobody reads it. */
    private class CallCopy(source: AudioRecordSource) : Capture {
        private val rec = source.open()
        private val down = To16k()
        private val stereo = ShortArray(CallWire.BLOCK / 2 * 3 * 2) // 20 ms at 48 kHz

        init {
            try {
                rec.startRecording()
                check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "not recording" }
            } catch (t: Throwable) { rec.release(); throw t }
        }

        override fun read(b: ByteArray): Int { while (true) { val n = rec.read(stereo, 0, stereo.size); if (n <= 0) return n; down.put(stereo, n, b).let { if (it > 0) return it } } }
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
