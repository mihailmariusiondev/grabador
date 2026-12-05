package app.grabador

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the phone tells the server with an audio: the languages of its person, on the audio only. */
class ServerModeTest {
    private class Recorder(val sha: String) : Wire {
        val sent = mutableListOf<Req>()
        override fun send(r: Req): Reply { sent += r; return if (r.method == "HEAD") Reply(404, "") else Reply(200, sha) }
    }

    private val bytes = ByteArray(40) { it.toByte() }
    private fun d(partBytes: Long = PART_BYTES) = digest({ ByteArrayInputStream(bytes) }, partBytes)

    @Test fun anAudioCarriesTheLanguagesAndATextDoesNot() {
        val dig = d(); val w = Recorder(dig.sha)
        upload(w, "audio/a.m4a", "dev", dig, { ByteArrayInputStream(bytes) }, languages = "es,ro")
        assertEquals(listOf("es,ro", "es,ro"), w.sent.map { it.headers["X-Languages"] }) // HEAD and PUT: the receiver reads the PUT
        w.sent.clear()
        upload(w, "texto/a.txt", "dev", dig, { ByteArrayInputStream(bytes) }, languages = "es,ro")
        assertEquals(listOf(null, null), w.sent.map { it.headers["X-Languages"] })
        w.sent.clear()
        upload(w, "audio/a.m4a", "dev", dig, { ByteArrayInputStream(bytes) })
        assertNull(w.sent.last().headers["X-Languages"]) // none given: none sent
    }

    @Test fun everyPartOfALongAudioCarriesThemToo() {
        val dig = d(10); val w = Recorder(dig.sha)
        upload(w, "audio/long.m4a", "dev", dig, { ByteArrayInputStream(bytes) }, partBytes = 10, chunkFrom = 20, languages = "ca")
        assertEquals(true, w.sent.any { it.headers["X-Part"] != null } && w.sent.all { it.headers["X-Languages"] == "ca" })
    }

    @Test fun aPassSendsTheLanguagesWithItsAudiosOnly() {
        val dig = d(); val w = Recorder(dig.sha)
        val store = object : Store { val m = HashMap<String, String>(); override fun get(key: String) = m[key]; override fun set(key: String, v: String) { m[key] = v } }
        runPass(listOf(Job("k", "audio/k.m4a") { ByteArrayInputStream(bytes) }, Job("t:k", "texto/k.txt") { ByteArrayInputStream(bytes) }), store, "https://s.example", w, "dev", languages = "es,ro")
        assertEquals(setOf("audio/k.m4a" to "es,ro", "texto/k.txt" to null), w.sent.map { it.path to it.headers["X-Languages"] }.toSet())
    }
}
