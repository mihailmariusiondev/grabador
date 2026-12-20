package app.grabador

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The server only receives: nothing the phone sends asks it to transcribe (no `X-Languages`, which only a transcribing server used). */
class ServerModeTest {
    @Test fun noRequestOfAPassCarriesTheLanguages() {
        val bytes = ByteArray(40) { it.toByte() }
        val sent = mutableListOf<Req>()
        val wire = Wire { r -> sent += r; if (r.method == "HEAD") Reply(404, "") else Reply(200, digest({ ByteArrayInputStream(bytes) }).sha) }
        runPass(listOf(Job("k", "audio/k.m4a") { ByteArrayInputStream(bytes) }, Job("t:k", "texto/k.txt") { ByteArrayInputStream(bytes) }), MapStore(), "https://x.example.invalid", wire, "dev")
        assertTrue(sent.size >= 4)
        assertEquals(emptyList<String?>(), sent.mapNotNull { it.headers["X-Languages"] })
    }
}
