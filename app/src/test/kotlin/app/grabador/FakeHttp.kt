package app.grabador

import java.net.InetAddress
import java.net.ServerSocket

/** One request as the fake saw it: header names in lower case. */
internal class Seen(val line: String, val headers: Map<String, String>, val body: ByteArray, val at: Long)

/** A loopback HTTP server (the JVM's own HttpServer is not on the Android classpath), until it is closed: [answer] gets each request and returns (status, body); one request per connection. */
internal fun fakeHttp(answer: (Seen) -> Pair<Int, String>): ServerSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress()).also { s ->
    Thread {
        while (!s.isClosed) (runCatching { s.accept() }.getOrNull() ?: break).use {
            val inp = java.io.DataInputStream(it.getInputStream().buffered())
            fun line(): String { val sb = StringBuilder(); while (true) { val b = inp.read(); if (b < 0 || b == '\n'.code) return sb.toString().trimEnd('\r'); sb.append(b.toChar()) } }
            val head = generateSequence { line() }.takeWhile { l -> l.isNotEmpty() }.toList()
            if (head.isEmpty()) return@use // connected and said nothing
            val headers = head.drop(1).associate { h -> h.substringBefore(':').lowercase() to h.substringAfter(':').trim() }
            val body = ByteArray(headers["content-length"]?.toInt() ?: 0).also { b -> inp.readFully(b) }
            val (code, text) = answer(Seen(head[0], headers, body, System.nanoTime()))
            val bytes = text.toByteArray()
            it.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray() + bytes)
        }
    }.apply { isDaemon = true }.start()
}
