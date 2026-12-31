package app.grabador

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhoneCopyTest {
    private val root = Files.createTempDirectory("sd").toFile()
    private val home = Files.createTempDirectory("app").toFile()
    private val queue = NoticeQueue(File(home, "q"))
    private var net = true
    private var wifi = false
    private val got = mutableListOf<String>()
    private val wire = Wire { r ->
        if (!net) throw IOException("no network")
        if (r.method == "HEAD") Reply(404, "") else { got += r.path; Reply(200, r.headers["X-Part-Sha256"]?.takeIf { r.headers["X-Part"] != "${r.headers["X-Parts"]!!.toInt() - 1}" } ?: r.headers["X-Sha256"]!!) }
    }

    private fun put(path: String, text: String = "x", age: Long = 60_000) = File(root, path).apply { parentFile!!.mkdirs(); writeText(text); setLastModified(System.currentTimeMillis() - age) }
    private fun pass(k: Copy) = PhoneCopy.files(k, Folders(root), Sent(File(home, k.name)), queue, wire, "phone-1", { wifi })
    private fun rows() = queue.cut().flatMap { f -> f.readLines().also { f.delete() } }.map(::JSONObject)
    private fun told() = rows().map { "${it["type"]} ${it["dest"]}/${it["name"]}" }.sorted()

    @Test fun onlyWhatComesAfterTheSwitchGoesAndOnce() {
        put("DCIM/Screenshots/old.jpg"); put("Download/old.pdf")
        assertTrue(pass(Copy.Shots)); assertTrue(pass(Copy.Photos)); assertTrue(pass(Copy.Downloads))
        assertEquals(emptyList<String>(), told())
        put("DCIM/Screenshots/new shot.jpg"); put("DCIM/Camera/a.jpg"); put("Pictures/WhatsApp/b ñ.jpg"); put("Movies/c.mp4"); put("Download/x/d.pdf"); put("Documents/e.txt"); put("Music/f.mp3"); put("Download/unzipped.pdf", age = 90L * 86_400_000)
        for (n in listOf("Download/g.pdf.crdownload", "Download/.pending-1-h.pdf", "Pictures/.thumbnails/i.jpg")) put(n)
        put("Download/writing.pdf", age = 1_000)
        listOf(Copy.Shots, Copy.Photos, Copy.Downloads).forEach { assertTrue(pass(it)) }
        assertEquals(
            listOf("file_here capturas/a.jpg", "file_here capturas/new shot.jpg", "file_here descargas/d.pdf", "file_here descargas/e.txt", "file_here descargas/f.mp3", "file_here descargas/unzipped.pdf", "file_here galeria/b ñ.jpg", "file_here galeria/c.mp4"),
            told(),
        )
        listOf(Copy.Shots, Copy.Photos, Copy.Downloads).forEach { pass(it) }
        assertEquals(emptyList<String>(), told())
        put("DCIM/Screenshots/new shot.jpg", "another one with a used name"); pass(Copy.Shots)
        assertEquals(listOf("file_here capturas/new shot.jpg"), told())
    }

    @Test fun whatArrivedWhileTheAccessWasMissingIsNotPast() {
        put("Download/before.pdf", age = 7_200_000); put("Download/meanwhile.pdf", age = 600_000)
        assertTrue(PhoneCopy.files(Copy.Downloads, Folders(root), Sent(File(home, "d")), queue, wire, "phone-1", { wifi }, since = System.currentTimeMillis() - 3_600_000))
        assertEquals(listOf("file_here descargas/meanwhile.pdf"), told()) // switched on an hour ago, the access given now
    }

    @Test fun bigOnesAndVideosWaitForTheWifiAndNothingIsLostWithoutNetwork() {
        pass(Copy.Photos); pass(Copy.Shots)
        put("DCIM/Camera/v.mp4"); put("Pictures/big.jpg", "x".repeat(10_000_001)); put("DCIM/Screenshots/s.jpg")
        net = false; assertFalse(pass(Copy.Shots)); assertEquals(emptyList<String>(), told())
        net = true; assertTrue(pass(Copy.Shots)); pass(Copy.Photos); pass(Copy.Photos)
        assertEquals(listOf("file capturas/v.mp4", "file galeria/big.jpg", "file_here capturas/s.jpg"), told()) // said once that they wait
        wifi = true; pass(Copy.Photos)
        assertEquals(listOf("file_here capturas/v.mp4", "file_here galeria/big.jpg"), told())
    }

    @Test fun aLineOfAnSmsAndOfACall() {
        val s = PhoneCopy.sms("7", 1, "RENFE.", "482913 es el codigo", 1_800_000_000_000)!!
        assertEquals(listOf("type", "dir", "from", "number", "text", "when", "redacted", "seen", "id"), s.keys().asSequence().toList())
        assertEquals("[código] es el codigo", s["text"])
        assertEquals("ref [código]", PhoneCopy.sms("8", 1, "Revolut", "ref 77", 1)!!["text"])
        assertNull(PhoneCopy.sms("9", 6, "600", "hola", System.currentTimeMillis())) // on its way out
        assertNull(PhoneCopy.sms("9", 3, "600", "draft", 1))
        val c = PhoneCopy.call(2, "", "600", 1_800_000_000_000, 3_725)
        assertEquals("OUTGOING 01:02:05", "${c["kind"]} ${c["duration"]}"); assertEquals("00:07", PhoneCopy.call(1, "", "600", 1, 7)["duration"])
    }

    @Test fun smsAreToldOnceAndADraftHoldsNothingBack() {
        val c = ApplicationProvider.getApplicationContext<Context>()
        val rows = mutableListOf(arrayOf<Any>(5L, 1, "600", "antes", 1L))
        org.robolectric.Robolectric.setupContentProvider(Texts::class.java, "sms").rows = rows
        org.robolectric.Shadows.shadowOf(c as android.app.Application).grantPermissions(android.Manifest.permission.READ_SMS)
        Prefs(c).configureBackup(backupConfig("https://receiver.example.invalid", "ab12cd34".repeat(4))); Prefs(c).copy(Copy.Sms, true)
        fun told(): List<String> { PhoneCopy.pass(c); return Notices.queue(c).cut().flatMap { f -> f.readLines().also { f.delete() } }.map { JSONObject(it).getString("text") } }
        assertEquals(emptyList<String>(), told())
        rows += arrayOf(6L, 3, "600", "borrador", 2L); rows += arrayOf(7L, 1, "600", "hola", 3L)
        assertEquals(listOf("hola"), told()); assertEquals(emptyList<String>(), told())
        rows[1] = arrayOf(6L, 2, "600", "ya enviado", 4L); rows += arrayOf(8L, 1, "600", "otro", 5L)
        assertEquals(listOf("ya enviado", "otro"), told()); assertEquals(emptyList<String>(), told())
    }

    @Test fun anSmsThatArrivedWhileTheAccessWasMissingIsTold() {
        val c = ApplicationProvider.getApplicationContext<Context>()
        org.robolectric.Robolectric.setupContentProvider(Texts::class.java, "sms").rows = listOf(arrayOf<Any>(5L, 1, "600", "antes", 1L), arrayOf<Any>(6L, 1, "600", "mientras", 100L))
        org.robolectric.Shadows.shadowOf(c as android.app.Application).grantPermissions(android.Manifest.permission.READ_SMS)
        Prefs(c).configureBackup(backupConfig("https://receiver.example.invalid", "ab12cd34".repeat(4))); Prefs(c).copy(Copy.Sms, true)
        Prefs(c).copySince(Copy.Sms, 50) // switched on then, the access given after the second one
        PhoneCopy.pass(c)
        assertEquals(listOf("mientras"), Notices.queue(c).cut().flatMap { f -> f.readLines().also { f.delete() } }.map { JSONObject(it).getString("text") })
    }

    @Test fun aCallThatEndsLaterGetsAHigherNumberThanOneThatStartedAfterIt() {
        val c = ApplicationProvider.getApplicationContext<Context>() // `_id`, type, number, unused, date
        org.robolectric.Robolectric.setupContentProvider(Texts::class.java, "call_log").rows = listOf(arrayOf<Any>(50L, 3, "600", "", 150L), arrayOf<Any>(51L, 1, "600", "", 90L))
        org.robolectric.Shadows.shadowOf(c as android.app.Application).grantPermissions(android.Manifest.permission.READ_CALL_LOG)
        Prefs(c).configureBackup(backupConfig("https://receiver.example.invalid", "ab12cd34".repeat(4))); Prefs(c).copy(Copy.Calls, true)
        Prefs(c).copySince(Copy.Calls, 100)
        PhoneCopy.pass(c)
        assertEquals(listOf("MISSED"), Notices.queue(c).cut().flatMap { f -> f.readLines().also { f.delete() } }.map { JSONObject(it).getString("kind") })
    }

    @Test fun withoutNetworkAKindJustSwitchedOnOnlyNotesItsPast() {
        val c = ApplicationProvider.getApplicationContext<Context>()
        org.robolectric.shadows.ShadowEnvironment.addExternalDir("shared")
        val sd = android.os.Environment.getExternalStorageDirectory()
        fun there(path: String) = File(sd, path).apply { parentFile!!.mkdirs(); writeText("x"); setLastModified(System.currentTimeMillis() - 60_000) }
        Prefs(c).configureBackup(backupConfig("https://receiver.example.invalid", "ab12cd34".repeat(4)))
        Prefs(c).copy(Copy.Shots, true); Prefs(c).copy(Copy.Downloads, true); Prefs(c).copySince(Copy.Downloads, System.currentTimeMillis() - 3_600_000)
        File(c.filesDir, "copied/shots").apply { parentFile!!.mkdirs(); writeText("\n") } // screenshots are already going
        there("DCIM/Screenshots/s.jpg"); there("Download/meanwhile.pdf")
        org.robolectric.shadows.ShadowLog.clear()
        assertFalse(PhoneCopy.pass(c))
        assertEquals("one upload tried", 1, org.robolectric.shadows.ShadowLog.getLogs().count { it.msg.startsWith("file not sent") })
        assertTrue(File(c.filesDir, "copied/downloads").isFile)
    }

    class Texts : android.content.ContentProvider() {
        var rows: List<Array<Any>> = emptyList()
        override fun onCreate() = true
        override fun query(u: android.net.Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = android.database.MatrixCursor(arrayOf("_id", "type", "address", "body", "date")).apply {
            val told = if (s?.startsWith("date") == true) rows.filter { (it[4] as Long) <= a!![0].toLong() } else rows.filter { (it[0] as Long) > (a?.get(0)?.toLong() ?: 0) }
            told.let { if (o == "_id DESC") it.reversed() else it }.forEach(::addRow)
        }
        override fun getType(u: android.net.Uri) = null
        override fun insert(u: android.net.Uri, v: android.content.ContentValues?) = null
        override fun delete(u: android.net.Uri, s: String?, a: Array<String>?) = 0
        override fun update(u: android.net.Uri, v: android.content.ContentValues?, s: String?, a: Array<String>?) = 0
    }

    @Test fun nothingIsReadUntilItIsSwitchedOn() {
        val c = ApplicationProvider.getApplicationContext<Context>()
        Prefs(c).configureBackup(backupConfig("https://receiver.example.invalid", "ab12cd34".repeat(4)))
        assertEquals(emptyList<Copy>(), Copy.entries.filter { PhoneCopy.on(Prefs(c), it) })
        PhoneCopy.state(c); assertEquals(0, Notices.queue(c).cut().size)
        Prefs(c).copy(Copy.Sms, true)
        assertEquals(listOf(Copy.Sms), Copy.entries.filter { PhoneCopy.on(Prefs(c), it) })
        PhoneCopy.state(c)
        assertEquals("[\"falta el permiso: SMS\"]", JSONObject(Notices.queue(c).cut().single().readText())["errores"].toString())
    }
}
