package app.grabador

import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import org.conscrypt.Conscrypt
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The phone's own adb, spoken to a fake adbd on loopback: the pairing, the TLS session, the shell and the port sweep. No device, no adb server. */
class AdbTest {
    private val tls = Conscrypt.newProvider() // the TLS library Android uses; the JDK's has no key exporter
    private val export = { s: SSLSocket -> Conscrypt.exportKeyingMaterial(s, "adb-label\u0000", null, 64) }
    private val phone = AdbKey.create()
    private val app = AdbKey.create()

    private fun listen() = ServerSocket(0, 8, InetAddress.getByName(LOOPBACK))

    private fun <T> serve(server: ServerSocket, body: (Socket) -> T): CompletableFuture<T> = CompletableFuture<T>().also { f ->
        Thread { runCatching { server.accept().use(body) }.onSuccess(f::complete).onFailure(f::completeExceptionally) }.apply { isDaemon = true; start() }
    }

    private fun accept(s: Socket): SSLSocket = (phone.tls(tls).socketFactory.createSocket(s, LOOPBACK, s.port, true) as SSLSocket).apply { useClientMode = false; needClientAuth = true; startHandshake() }

    /** adbd's side of the pairing: the public key the other side sent, null when its code is another one. */
    private fun pairingServer(code: String) = { s: Socket ->
        val t = accept(s)
        val p = Pairing(false, code.toByteArray() + export(t))
        val input = DataInputStream(t.inputStream)
        Adb.send(t.outputStream, 0, p.message)
        p.agree(Adb.receive(input, 0))
        Adb.send(t.outputStream, 1, p.seal(byteArrayOf(1) + "adb-guid".toByteArray().copyOf(8191)))
        runCatching { p.open(Adb.receive(input, 1)) }.getOrNull()?.let { info -> String(info, 1, info.drop(1).indexOf(0)) }
    }

    @Test fun pairsWithTheRightCodeOnly() {
        listen().use { server ->
            val seen = serve(server, pairingServer("123456"))
            assertEquals(Adb.Paired.Ok, Adb.pair(server.localPort, "123456", app, tls, export))
            assertEquals(String(app.publicKey()).trimEnd('\u0000'), seen.get(10, TimeUnit.SECONDS))
        }
        listen().use { server ->
            val seen = serve(server, pairingServer("123456"))
            assertEquals(Adb.Paired.WrongCode, Adb.pair(server.localPort, "654321", app, tls, export))
            assertNull(seen.get(10, TimeUnit.SECONDS))
        }
    }

    /** A transcript with Google's own adb (platform-tools 37.0.3, BoringSSL inside) as the other side: the key is the one its sealed packet opened with. Made by [realAdbPairs]. */
    @Test fun spake2MatchesGooglesAdb() {
        fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val lines = File("src/test/resources/spake2.txt").readLines().filter { !it.startsWith("#") }.associate { it.substringBefore('=') to hex(it.substringAfter('=')) }
        val bob = Spake2(false, "adb pair server\u0000".toByteArray(), "adb pair client\u0000".toByteArray(), lines.getValue("w"), lines.getValue("seed"))
        assertArrayEquals(lines.getValue("message"), bob.message)
        assertArrayEquals(lines.getValue("out"), bob.key(lines.getValue("theirs")))
        assertNull(bob.key(ByteArray(32).also { it[0] = 2 })) // y = 2 is not on the curve
        assertNull(bob.key(ByteArray(31)))
    }

    /** By hand: GRABADOR_ADB=<adb> pairs the real client with the fake phone, on a server and a home of its own, and prints the transcript of [spake2MatchesGooglesAdb]. */
    @Test fun realAdbPairs() {
        val adb = System.getenv("GRABADOR_ADB"); assumeTrue(adb != null)
        val home = Files.createTempDirectory("adbhome").toFile()
        fun run(vararg a: String) = ProcessBuilder(adb, "-P", "5999", *a).redirectErrorStream(true).apply { environment()["HOME"] = home.path; environment()["ANDROID_USER_HOME"] = home.path; environment()["ADB_MDNS_OPENSCREEN"] = "0" }.start()
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        try {
            listen().use { server ->
                val seed = ByteArray(64) { (it * 7 + 1).toByte() }
                val key = serve(server) { s ->
                    val t = accept(s)
                    val password = "123456".toByteArray() + export(t)
                    val input = DataInputStream(t.inputStream)
                    val names = "adb pair server\u0000".toByteArray() to "adb pair client\u0000".toByteArray()
                    val bob = Spake2(false, names.first, names.second, password, seed)
                    Adb.send(t.outputStream, 0, bob.message)
                    val theirs = Adb.receive(input, 0)
                    val sealed = Adb.receive(input, 1)
                    val p = Pairing(false, password, bob).apply { agree(theirs) }
                    val info = p.open(sealed) // throws unless the key is the same
                    Adb.send(t.outputStream, 1, p.seal(byteArrayOf(1) + "adb-guid".toByteArray().copyOf(8191)))
                    println("password=${hex(password)}\nseed=${hex(seed)}\nmessage=${hex(bob.message)}\ntheirs=${hex(theirs)}\nkey=${hex(bob.key(theirs)!!)}")
                    String(info, 1, 700).substringBefore(' ')
                }
                val out = run("pair", "$LOOPBACK:${server.localPort}", "123456").run { inputStream.bufferedReader().readText().also { waitFor() } }
                println(out)
                assertTrue(out, "Successfully paired" in out)
                val pem = home.walk().first { it.name == "adbkey" }.readLines().filter { !it.startsWith("-") }.joinToString("")
                assertEquals(String(AdbKey(Base64.getDecoder().decode(pem)).publicKey()).substringBefore(' '), key.get(5, TimeUnit.SECONDS)) // what it sent is its public key, encoded as we encode it
            }
        } finally { run("kill-server").waitFor(); home.deleteRecursively() }
    }

    @Test fun keySurvivesStorageAndIsEncodedLikeAdbs() {
        val again = AdbKey(app.pkcs8)
        assertArrayEquals(app.publicKey(), again.publicKey())
        app.certificate.verify(app.certificate.publicKey)
        val n = (app.certificate.publicKey as RSAPublicKey).modulus
        val b = Base64.getDecoder().decode(String(app.publicKey()).substringBefore(' '))
        assertEquals(524, b.size)
        assertEquals(n, java.math.BigInteger(1, b.copyOfRange(8, 264).reversedArray()))
        val r = java.math.BigInteger.ONE.shiftLeft(2048)
        assertEquals((r * r).mod(n), java.math.BigInteger(1, b.copyOfRange(264, 520).reversedArray()))
        assertEquals("65537 little-endian", listOf<Byte>(1, 0, 1, 0), b.takeLast(4))
    }

    /** adbd as far as the app uses it: STLS, TLS, CNXN, one exec:sh. The commands really run, in this machine's sh; [echo] puts the terminal's echo before the output. */
    private fun adbd(known: AdbKey?, echo: Boolean = false, answer: ((String) -> String)? = null) = { s: Socket ->
        val plain = DataInputStream(s.getInputStream())
        assertEquals(Adb.CNXN, Adb.read(plain).command)
        s.getOutputStream().write(Adb.message(Adb.STLS, Adb.VERSION, 0))
        assertEquals(Adb.STLS, Adb.read(plain).command)
        val t = accept(s)
        val out = t.outputStream
        if (known == null || !(t.session.peerCertificates[0].publicKey.encoded.contentEquals(known.certificate.publicKey.encoded))) { t.close(); throw SecurityException("unknown key") }
        out.write(Adb.message(Adb.CNXN, Adb.VERSION, 4096, "device::\u0000".toByteArray()))
        val input = DataInputStream(t.inputStream)
        assertEquals("exec:sh\u0000", String(Adb.read(input).data))
        out.write(Adb.message(Adb.OKAY, 77, 1))
        while (true) {
            val m = runCatching { Adb.read(input) }.getOrNull() ?: break
            if (m.command != Adb.WRTE) continue
            assertEquals(77, m.arg1)
            out.write(Adb.message(Adb.OKAY, 77, 1))
            val line = String(m.data)
            val said = (if (echo) "phone:/ $ ${line.replace("\n", "\r\n")}" else "") + (answer?.invoke(line) ?: ProcessBuilder("sh", "-c", line).redirectErrorStream(true).start().run { inputStream.bufferedReader().readText() }).replace("\n", if (echo) "\r\n" else "\n")
            said.toByteArray().toList().chunked(7).forEach { out.write(Adb.message(Adb.WRTE, 77, 1, it.toByteArray())) } // cut anywhere, also inside a character
        }
    }

    @Test fun runsCommandsAndKnowsTheRealShell() {
        for (echo in listOf(false, true)) listen().use { server ->
            serve(server, adbd(app, echo))
            Adb.shell(Adb.hello(server.localPort, 1000, 2000)!!, app, tls).use { sh ->
                assertEquals("uno\ndos á", sh.run("echo uno; echo 'dos á'"))
                assertEquals("", sh.run("sleep 0 &"))
                assertTrue(sh.proves(Files.createTempDirectory("proof").toFile()))
                assertFalse(sh.proves(null))
            }
        }
        listen().use { server -> // another app that answers like adbd but cannot read the app's folder
            serve(server, adbd(app) { line -> val mark = line.substringAfter("echo ").substringBefore("a;"); "${mark}a\nNo such file\n${mark}z\n" })
            val dir = Files.createTempDirectory("proof").toFile()
            Adb.shell(Adb.hello(server.localPort, 1000, 2000)!!, app, tls).use { assertFalse(it.proves(dir)) }
            assertEquals(0, dir.list()!!.size)
        }
    }

    @Test fun findsAdbdAmongOtherPorts() {
        // three ports in a row, so that the sweep touches nothing else of this machine
        val (silent, other, real) = generateSequence { runCatching { val a = listen(); listOf(a, ServerSocket(a.localPort + 1, 8, a.inetAddress), ServerSocket(a.localPort + 2, 8, a.inetAddress)) }.getOrNull() ?: emptyList() }.first { it.isNotEmpty() }
        Thread { runCatching { while (true) other.accept().use { it.getOutputStream().write("HTTP/1.1 400\r\n\r\n".toByteArray() + ByteArray(64)) } } }.apply { isDaemon = true; start() }
        Thread { runCatching { while (true) { val s = real.accept(); Adb.read(DataInputStream(s.getInputStream())); s.getOutputStream().write(Adb.message(Adb.STLS, Adb.VERSION, 0)) } } }.apply { isDaemon = true; start() }
        assertNull(Adb.hello(other.localPort)); assertNull(Adb.hello(silent.localPort))
        assertEquals(real.localPort, Adb.find(silent.localPort..real.localPort)?.port)
        assertNull(Adb.find(other.localPort..other.localPort))
        listOf(silent, other, real).forEach { it.close() }
        assertNull(Adb.find(1..40, 2_000))
    }
}
