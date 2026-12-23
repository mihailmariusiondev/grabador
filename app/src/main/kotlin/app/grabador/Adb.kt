package app.grabador

import android.annotation.SuppressLint
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.*
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.*

// The phone's own adb, spoken over loopback only: pairing with a 6-digit code, one TLS session, one shell. No Android services here, so the tests run it against a fake adbd.
// The key encoding, the messages and the pairing follow Shizuku's Kotlin client (Copyright RikkaApps and thedjchi, Apache-2.0); the port sweep, the one-line shell and the
// proof of the shell follow JemRec (Apache-2.0). See THIRD_PARTY_NOTICES.md. Protocol: https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/protocol.txt

internal const val LOOPBACK = "127.0.0.1"

/** This app's adb identity: an RSA key made once and kept in the app's private storage, with the self-signed certificate TLS asks for. */
internal class AdbKey(private val key: RSAPrivateCrtKey) {
    constructor(pkcs8: ByteArray) : this(KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8)) as RSAPrivateCrtKey)

    val pkcs8: ByteArray get() = key.encoded

    /** The public key as adbd stores it (libcrypto_utils/android_pubkey.cpp): 2048-bit little-endian Montgomery form, base64, and the name «Dispositivos vinculados» shows. */
    fun publicKey(name: String = "Grabador"): ByteArray {
        val n = key.modulus
        val word = BigInteger.ONE.shiftLeft(32)
        val b = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
        fun number(v: BigInteger) = b.put(ByteArray(256) { v.shiftRight(8 * it).toByte() })
        b.putInt(64).putInt(n.mod(word).modInverse(word).negate().toInt())
        number(n); number(BigInteger.ONE.shiftLeft(4096).mod(n))
        b.putInt(key.publicExponent.toInt())
        return Base64.getEncoder().encode(b.array()) + " $name\u0000".toByteArray()
    }

    /** Self-signed, CN=00, 1970 to 2048, like adb's own: adbd only looks at the key inside. */
    val certificate: X509Certificate by lazy {
        fun der(tag: Int, vararg parts: ByteArray): ByteArray {
            val body = parts.fold(ByteArray(0), ByteArray::plus)
            val len = if (body.size < 128) byteArrayOf(body.size.toByte()) else body.size.toBigInteger().toByteArray().dropWhile { it == 0.toByte() }.toByteArray().let { byteArrayOf((0x80 or it.size).toByte()) + it }
            return byteArrayOf(tag.toByte()) + len + body
        }
        fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
        val sha256WithRsa = der(0x30, der(0x06, bytes(0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x01, 0x0b)), der(0x05))
        val name = der(0x30, der(0x31, der(0x30, der(0x06, bytes(0x55, 0x04, 0x03)), der(0x0c, "00".toByteArray()))))
        val dates = der(0x30, der(0x17, "700101000000Z".toByteArray()), der(0x17, "480101000000Z".toByteArray()))
        val public = KeyFactory.getInstance("RSA").generatePublic(java.security.spec.RSAPublicKeySpec(key.modulus, key.publicExponent)).encoded
        val body = der(0x30, der(0xa0, der(0x02, bytes(2))), der(0x02, bytes(1)), sha256WithRsa, name, dates, name, public)
        val signature = Signature.getInstance("SHA256withRSA").run { initSign(key); update(body); sign() }
        CertificateFactory.getInstance("X.509").generateCertificate(der(0x30, body, sha256WithRsa, der(0x03, bytes(0), signature)).inputStream()) as X509Certificate
    }

    /** TLS 1.3 with this key as the client's; [provider] is for the tests. adbd's certificate proves nothing (adb itself does not check it either): [AdbShell.proves] is what tells the phone's own shell from another app on loopback. */
    fun tls(provider: Provider? = null): SSLContext = (if (provider == null) SSLContext.getInstance("TLSv1.3") else SSLContext.getInstance("TLSv1.3", provider)).apply {
        init(arrayOf(object : X509ExtendedKeyManager() { // adbd names the keys it knows as issuers: the stock key manager would find none of them and send no certificate
            override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = "adb"
            override fun chooseEngineClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = "adb"
            override fun getCertificateChain(alias: String?) = arrayOf(certificate)
            override fun getPrivateKey(alias: String?): PrivateKey = key
            override fun getClientAliases(type: String?, issuers: Array<out Principal>?) = arrayOf("adb")
            override fun getServerAliases(type: String?, issuers: Array<out Principal>?) = arrayOf("adb") // the tests' fake adbd uses this class too
            override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) = "adb"
            override fun chooseEngineServerAlias(type: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = "adb"
        }), arrayOf(AnyPeer), SecureRandom())
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager") // loopback only, and adbd's certificate is made up at every start
    private object AnyPeer : X509ExtendedTrustManager() {
        override fun checkClientTrusted(c: Array<out X509Certificate>?, t: String?, s: Socket?) {}
        override fun checkClientTrusted(c: Array<out X509Certificate>?, t: String?, e: SSLEngine?) {}
        override fun checkClientTrusted(c: Array<out X509Certificate>?, t: String?) {}
        override fun checkServerTrusted(c: Array<out X509Certificate>?, t: String?, s: Socket?) {}
        override fun checkServerTrusted(c: Array<out X509Certificate>?, t: String?, e: SSLEngine?) {}
        override fun checkServerTrusted(c: Array<out X509Certificate>?, t: String?) {}
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }

    companion object {
        fun create() = AdbKey(KeyPairGenerator.getInstance("RSA").run { initialize(2048); generateKeyPair().private as RSAPrivateCrtKey })
    }
}

/** adbd does not know this key (any more): the phone has to be paired again. */
internal class KeyRefused(cause: Throwable) : IOException("adbd refused the key", cause)

internal object Adb {
    const val CNXN = 0x4e584e43
    const val OPEN = 0x4e45504f
    const val OKAY = 0x59414b4f
    const val CLSE = 0x45534c43
    const val WRTE = 0x45545257
    const val STLS = 0x534c5453
    const val VERSION = 0x01000000
    private const val MAX_DATA = 4096

    class Message(val command: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    fun message(command: Int, arg0: Int, arg1: Int, data: ByteArray = ByteArray(0)): ByteArray = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(command).putInt(arg0).putInt(arg1).putInt(data.size).putInt(data.sumOf { it.toInt() and 0xff }).putInt(command.inv()).put(data).array()

    fun read(input: DataInputStream): Message {
        val h = ByteArray(24).also(input::readFully).let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN) }
        val size = h.getInt(12)
        if (h.getInt(20) != h.getInt(0).inv() || size !in 0..(1 shl 20)) throw IOException("not an adb message")
        return Message(h.getInt(0), h.getInt(4), h.getInt(8), ByteArray(size).also(input::readFully))
    }

    /** Connects to [port] of this phone and says hello as adb does; the socket when adbd's TLS server answers (STLS: nothing else on a phone says it), null for anything else. */
    fun hello(port: Int, connectMs: Int = 200, answerMs: Int = 300): Socket? {
        val s = Socket()
        val ok = runCatching {
            s.connect(InetSocketAddress(LOOPBACK, port), connectMs)
            s.soTimeout = answerMs
            s.tcpNoDelay = true
            s.getOutputStream().write(message(CNXN, VERSION, MAX_DATA, "host::\u0000".toByteArray()))
            read(DataInputStream(s.getInputStream())).command == STLS
        }.getOrDefault(false)
        return if (ok) s else { runCatching { s.close() }; null }
    }

    /**
     * adbd's wireless port, asked for on the ports the kernel hands out (Linux's default ip_local_port_range, an app cannot read the phone's): it changes at every switch-on, and the
     * mDNS answer can be an old one for minutes (measured by JemRec, whose sweep this is: 1 to 4 s for the whole range on its phones).
     */
    fun find(ports: IntRange = 32768..60999, budgetMs: Long = 10_000): Socket? {
        val next = AtomicInteger(ports.first)
        val found = AtomicReference<Socket?>()
        val end = System.nanoTime() + budgetMs * 1_000_000
        List(32) {
            Thread {
                while (found.get() == null && System.nanoTime() < end) {
                    val p = next.getAndIncrement()
                    if (p > ports.last) break
                    hello(p)?.let { if (!found.compareAndSet(null, it)) it.close() }
                }
            }.apply { isDaemon = true; start() }
        }.forEach { it.join() }
        return found.get()
    }

    /** The TLS session over a socket [hello] gave, and its shell. */
    fun shell(socket: Socket, key: AdbKey, provider: Provider? = null): AdbShell {
        try {
            socket.soTimeout = 10_000
            socket.getOutputStream().write(message(STLS, VERSION, 0))
            val tls = key.tls(provider).socketFactory.createSocket(socket, LOOPBACK, socket.port, true) as SSLSocket
            tls.soTimeout = 10_000
            val input: DataInputStream
            try { // with TLS 1.3 a refused client key shows in the handshake or at the first read after it
                tls.startHandshake()
                input = DataInputStream(tls.inputStream)
                if (read(input).command != CNXN) throw IOException("no CNXN after TLS")
            } catch (e: SSLException) { throw KeyRefused(e) }
            return AdbShell(tls, input)
        } catch (t: Throwable) { runCatching { socket.close() }; throw t }
    }

    enum class Paired { Ok, WrongCode }

    /** Pairs with the code on the phone's screen (AOSP pairing_connection.cpp, pairing_auth.cpp, aes_128_gcm.cpp). [export] is TLS's exporter, public in Android since API 31. */
    fun pair(port: Int, code: String, key: AdbKey, provider: Provider? = null, export: (SSLSocket) -> ByteArray = { android.net.ssl.SSLSockets.exportKeyingMaterial(it, "adb-label\u0000", null, 64)!! }): Paired {
        Socket().use { s ->
            s.connect(InetSocketAddress(LOOPBACK, port), 3_000)
            s.soTimeout = 10_000
            val tls = key.tls(provider).socketFactory.createSocket(s, LOOPBACK, port, true) as SSLSocket
            tls.soTimeout = 10_000
            tls.startHandshake()
            val p = Pairing(true, code.toByteArray() + export(tls))
            val input = DataInputStream(tls.inputStream)
            send(tls.outputStream, 0, p.message)
            p.agree(receive(input, 0))
            send(tls.outputStream, 1, p.seal(byteArrayOf(0) + key.publicKey().copyOf(8191))) // type 0 = an RSA public key, in a fixed 8 KB
            return try { p.open(receive(input, 1)); Paired.Ok } // it opens only when adbd used the same code; with another one adbd hangs up instead
            catch (_: AEADBadTagException) { Paired.WrongCode } catch (_: java.io.EOFException) { Paired.WrongCode } catch (_: SSLException) { Paired.WrongCode } catch (_: java.net.SocketException) { Paired.WrongCode }
        }
    }

    fun send(out: java.io.OutputStream, type: Int, data: ByteArray) { out.write(ByteBuffer.allocate(6 + data.size).put(1).put(type.toByte()).putInt(data.size).put(data).array()); out.flush() }

    fun receive(input: DataInputStream, type: Int): ByteArray {
        val version = input.readByte(); val got = input.readByte(); val size = input.readInt()
        if (version != 1.toByte() || got != type.toByte() || size !in 1..16384) throw IOException("bad pairing packet version=$version type=$got size=$size")
        return ByteArray(size).also(input::readFully)
    }
}

/** One side of the pairing: SPAKE2 with the code, then AES-128-GCM with a key derived from it, a counter as the nonce for each direction. */
internal class Pairing(client: Boolean, password: ByteArray, private val spake: Spake2 = NAMES.let { Spake2(client, it[if (client) 0 else 1], it[if (client) 1 else 0], password) }) {
    private companion object { val NAMES = listOf("adb pair client\u0000".toByteArray(), "adb pair server\u0000".toByteArray()) }

    private lateinit var key: SecretKeySpec
    val message get() = spake.message

    /** HKDF-SHA256 (RFC 5869) with no salt, one block. */
    fun agree(theirs: ByteArray) {
        fun mac(k: ByteArray, m: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(k, "HmacSHA256")); doFinal(m) }
        val shared = spake.key(theirs) ?: throw IOException("bad pairing point")
        key = SecretKeySpec(mac(mac(ByteArray(32), shared), "adb pairing_auth aes-128-gcm key".toByteArray() + 1).copyOf(16), "AES")
    }

    // each side sends one message, so the counter that is the nonce never leaves 0
    fun seal(data: ByteArray): ByteArray = cipher(Cipher.ENCRYPT_MODE, data)
    fun open(data: ByteArray): ByteArray = cipher(Cipher.DECRYPT_MODE, data)
    private fun cipher(mode: Int, data: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").run { init(mode, key, GCMParameterSpec(128, ByteArray(12))); doFinal(data) }
}

/** One shell of the phone over an adb session. [run] is for one thread. */
internal class AdbShell(private val socket: Socket, private val input: DataInputStream) : Closeable {
    private val out = socket.getOutputStream()
    private val remote: Int
    private val pending = StringBuilder()

    init {
        out.write(Adb.message(Adb.OPEN, 1, 0, "exec:sh\u0000".toByteArray()))
        val m = Adb.read(input)
        if (m.command != Adb.OKAY) throw IOException("adbd gave no shell")
        remote = m.arg0
    }

    /**
     * What [command] prints. It goes as one line between two marks: adbd may give a terminal, which echoes the line back before the shell runs it, and an echo is never
     * a mark alone on its line. In a subshell, so a command may end in `&`.
     */
    fun run(command: String): String {
        require('\n' !in command)
        val mark = "__" + java.util.UUID.randomUUID().toString().take(12)
        val line = "echo ${mark}a; ( $command ) ; echo ${mark}z\n".toByteArray()
        require(line.size <= 4096)
        pending.clear()
        out.write(Adb.message(Adb.WRTE, 1, remote, line))
        while (true) {
            val m = Adb.read(input)
            if (m.command == Adb.CLSE) throw IOException("the shell closed")
            if (m.command != Adb.WRTE) continue
            out.write(Adb.message(Adb.OKAY, 1, remote))
            pending.append(String(m.data, Charsets.ISO_8859_1)) // byte by byte: a message can end inside a character
            val lines = pending.toString().split('\n').map { it.trim('\r', ' ') }
            val from = lines.indexOf(mark + "a"); val to = lines.indexOf(mark + "z")
            if (from in 0 until to) return String(lines.subList(from + 1, to).joinToString("\n").toByteArray(Charsets.ISO_8859_1))
        }
    }

    /**
     * Whether this really is the phone's own shell, asked before any secret goes over it: only the shell (and this app) can read a file in [dir], the app's own folder on shared
     * storage. Another app on loopback that answers like adbd cannot.
     */
    fun proves(dir: java.io.File?): Boolean {
        val value = java.util.UUID.randomUUID().toString()
        val f = java.io.File(dir ?: return false, "prueba.txt")
        return try { f.writeText(value + "\n"); run("cat '${f.path}'") == value } finally { f.delete() }
    }

    override fun close() { runCatching { socket.close() } }
}
