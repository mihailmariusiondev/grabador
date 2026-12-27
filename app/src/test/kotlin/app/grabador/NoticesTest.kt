package app.grabador

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) // org.json is only real under Robolectric
@Config(sdk = [35])
class NoticesTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val book = NoticeBook("app.grabador")
    private fun shown(text: String, key: String = "k", group: String? = null, summary: Boolean = false, ongoing: Boolean = false, progress: Boolean = false, app: String = "com.example.chat") =
        Shown(app, key, group, "Ana", text, emptyList(), 1_800_000_000_000, summary, ongoing, progress)

    @Test fun codesPasswordsCardsAndBanksAreCovered() {
        for ((app, title, text, wantTitle, wantText) in listOf(
        listOf("com.example.chat", "Ana", "Quedamos a las 20:30, son 12,50 €", "Ana", "Quedamos a las 20:30, son 12,50 €"),
        listOf("com.example.chat", "Ana", "el piso cuesta 95000 euros, llama al 2026", "Ana", "el piso cuesta 95000 euros, llama al 2026"),
        listOf("com.example.mail", "Tu código de verificación", "Escribe 48213 antes de las 10:15", "Tu código de verificación", "Escribe [código] antes de las 10:15"),
        listOf("com.example.mail", "Example", "Tu código es G-482913. Entra en https://example.com/a/b", "Example", "Tu código es [código]. Entra en [enlace]"),
        listOf("com.example.mail", "Example", "contraseña temporal: Az9!kk p", "Example", "contraseña [oculto] [oculto]"),
        listOf("com.example.mail", "Hola", "La clave es melon77 y nada más", "Hola", "La clave es [oculto] y nada más"),
        listOf("com.example.shop", "Pedido 123456", "Llega el 12/03/2026 entre 9:00 y 14:00", "Pedido [código]", "Llega el 12/03/2026 entre 9:00 y 14:00"),
        listOf("com.example.mail", "Factura", "Tarjeta 4111 1111 1111 1111, cuenta ES91 2100 0418 4502 0005 1332", "Factura", "Tarjeta [tarjeta], cuenta [IBAN]"),
        listOf("com.example.bank", "Compra", "Has pagado 23,40 € en Tienda 24, ref AB12", "Compra", "Has pagado 23,40 € en Tienda [código], ref [código]"),
        listOf("com.google.android.apps.messaging", "Example Bank", "hola 77", "Example Bank", "hola 77"),
        listOf("com.google.android.apps.messaging", "Revolut", "ref 77 y 10 €", "Revolut", "ref [código] y 10 €"),
        listOf("com.example.mail", "Sign in", "Open www.example.com/x1/y to continue", "Sign in", "Open [enlace] to continue"),
        listOf("com.example.chat", "Bea", "codificar no es un codigo, nos vemos 3/4", "Bea", "codificar no es un codigo, nos vemos 3/4"),
        listOf("com.example.chat", "Bea", "mañana a las 7:05 te doy 100 € o 20 lei", "Bea", "mañana a las 7:05 te doy 100 € o 20 lei"),
        listOf("com.example.authenticator", "Aprobar", "¿Eres tú? 57", "Aprobar", "¿Eres tú? [código]"),
        listOf("com.example.chat", "Leo", "línea 1\ncontraseña: a b c\nlínea 3", "Leo", "línea [código]\ncontraseña: [oculto]\nlínea [código]"),
        )) {
            val m = Mask.item(app, title, text, emptyList())
            assertEquals(wantTitle, m.title)
            assertEquals(wantText, m.text)
            assertEquals(title != wantTitle || text != wantText, m.masked)
        }
        val lines = Mask.item("com.example.mail", "2 mensajes", "", listOf("Ana: hola 12", "Tu código: 9911"))
        assertEquals(listOf("Ana: hola [código]", "Tu código: [código]"), lines.lines) // one of them talks of a code: all are covered
    }

    @Test fun oneLineWhenItAppearsAndOneWhenItGoes() {
        val row = book.posted(shown("hola"), 1_800_000_001_000)!!
        assertEquals(listOf("type", "app", "title", "text", "when", "seen", "id"), row.keys().asSequence().toList())
        assertNull(book.posted(shown("hola"), 1_800_000_002_000)) // the app posted the same again
        val more = book.posted(shown("hola\nadiós"), 1_800_000_003_000)!!
        assertTrue(row.getString("id") != more.getString("id"))
        val gone = book.removed("k", NotificationListenerService.REASON_CANCEL, 1_800_000_004_000)!!
        assertEquals("notification_removed dismissed " + more.getString("id"), "${gone["type"]} ${gone["reason"]} ${gone["id"]}")
        assertNull(book.removed("k", NotificationListenerService.REASON_CANCEL, 1_800_000_005_000))
        assertEquals(row.getString("id"), NoticeBook("app.grabador").posted(shown("hola"), 1_800_000_009_000)!!.getString("id")) // after a restart it is told again under the same id
    }

    @Test fun summariesProgressAndNoiseAreLeftOut() {
        assertNotNull(book.posted(shown("uno", "a", "g"), 1_000))
        assertNull(book.posted(shown("2 mensajes", "s", "g", summary = true), 3_000))
        assertNotNull(book.posted(shown("3 mensajes", "s2", "alone", summary = true), 3_000)) // nothing else of its group was told
        assertNotNull(book.posted(shown("Descargando 1 %", "d", ongoing = true, progress = true), 3_000))
        assertNull(book.posted(shown("Descargando 80 %", "d", ongoing = true, progress = true), 90_000))
        assertNotNull(book.posted(shown("Canción 1", "m", ongoing = true), 3_000))
        assertNull(book.posted(shown("Canción 2", "m", ongoing = true), 4_000))
        assertNotNull(book.posted(shown("Canción 3", "m", ongoing = true), 40_000))
        assertNull(book.posted(shown("x", "own", app = "app.grabador"), 1_000))
        assertNull(book.posted(shown("x", "sys", app = "com.android.systemui"), 1_000))
    }

    @Test fun aFileWaitsUntilTheServerHasIt() {
        val dir = Files.createTempDirectory("notices").toFile()
        val q = NoticeQueue(dir)
        q.add(JSONObject().put("n", 1)); q.add(JSONObject().put("n", 2))
        assertFalse(Notices.send(q.cut(), { throw IOException("no network") }, "phone-1"))
        q.add(JSONObject().put("n", 3)) // written while the first file waits
        assertFalse(Notices.send(q.cut(), { if (it.method == "HEAD") Reply(404, "") else Reply(200, "0".repeat(64)) }, "phone-1")) // not our hash: it may not have it
        val got = mutableListOf<String>()
        assertTrue(Notices.send(q.cut(), { r -> if (r.method == "HEAD") Reply(404, "") else { got += r.open!!().bufferedReader().readText(); Reply(200, r.headers["X-Sha256"]!!) } }, "phone-1"))
        assertEquals(listOf("{\"n\":1}\n{\"n\":2}\n", "{\"n\":3}\n"), got)
        assertEquals(emptyList<File>(), q.cut())
        q.add(JSONObject().put("n", 4))
        assertEquals(emptyList<File>(), q.cut(System.currentTimeMillis() + 31 * 86_400_000L)) // no server took it for a month
    }

    @Test fun theServiceKeepsNothingUntilItIsSwitchedOn() {
        val s = Robolectric.buildService(NoticeService::class.java).create().get()
        val nm = c.getSystemService(NotificationManager::class.java).apply { createNotificationChannel(NotificationChannel("x", "x", NotificationManager.IMPORTANCE_LOW)) }
        fun post(text: String) {
            nm.notify(1, Notification.Builder(c, "x").setSmallIcon(R.drawable.ic_rec).setContentTitle("Ana").setContentText(text).build())
            @Suppress("DEPRECATION") val n = StatusBarNotification("com.example.chat", "com.example.chat", 1, null, 0, 0, 0, nm.activeNotifications.single().notification, android.os.Process.myUserHandle(), 1_800_000_000_000)
            s.onNotificationPosted(n); s.onNotificationRemoved(n, null, NotificationListenerService.REASON_CANCEL)
            org.robolectric.Shadows.shadowOf(HandlerLooper.of(s)).idle()
        }
        fun rows() = Notices.queue(c).cut().flatMap { it.readLines() }.map(::JSONObject)
        post("hola")
        assertEquals(0, rows().size)
        Prefs(c).notices = true
        post("hola")
        assertEquals("on, but there is no server to copy to", 0, rows().size)
        Prefs(c).configureBackup(backupConfig("https://receiver.example.invalid", "ab12cd34".repeat(4)))
        post("tu código es 1234")
        assertEquals(listOf("notification tu código es [código]", "notification_removed null"), rows().map { "${it["type"]} ${it.opt("text")}" })
        assertEquals(1, c.packageManager.getPackageInfo(c.packageName, android.content.pm.PackageManager.GET_SERVICES).services!!.count { it.permission == "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE" && !it.exported })
    }

    @Test fun whatTheOldRulesLeftReadable() {
        fun m(s: String) = Mask.item("com.example.chat", "", s, emptyList()).text
        assertEquals("cuenta [IBAN]", m("cuenta es91 2100 0418 4502 0005 1332"))
        assertTrue("melon" !in m("Tu contraseña temporal es melon"))
        assertTrue("abcdef" !in m("Enlace: HTTPS://example.com?t=abcdef"))
        assertEquals("código a las 10:15", m("código\u0000b\u0000 a las 10:15").replace("b ", " "))
    }

    @Test fun aNameTakenOnTheServerDoesNotHoldTheRest() {
        val q = NoticeQueue(Files.createTempDirectory("notices").toFile())
        q.add(JSONObject().put("n", 1))
        val name = q.cut().single().name
        val wire = Wire { r -> if (r.path == "avisos/$name") Reply(409, "conflict") else if (r.method == "HEAD") Reply(404, "") else Reply(200, r.headers["X-Sha256"]!!) }
        assertFalse(Notices.send(q.cut(), wire, "phone-1"))
        assertTrue(Notices.send(q.cut(), wire, "phone-1"))
        assertEquals(0, q.cut().size)
    }

    @Test fun oneAlertWhenAndroidStopsTelling() {
        val nm = c.getSystemService(NotificationManager::class.java)
        org.robolectric.Shadows.shadowOf(c as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        fun alerts() = nm.activeNotifications.size
        Notices.check(c, 0); assertEquals("off", 0, alerts())
        Prefs(c).notices = true; Prefs(c).configureBackup(backupConfig("https://receiver.example.invalid", "ab12cd34".repeat(4)))
        Notices.check(c, 0); assertEquals(1, alerts()); assertTrue(Prefs(c).noticesAlerted)
        nm.cancelAll(); Notices.check(c, 0); assertEquals("told once", 0, alerts())
        org.robolectric.Shadows.shadowOf(nm).setNotificationListenerAccessGranted(Notices.component(c), true)
        val s = Robolectric.buildService(NoticeService::class.java).create().get()
        s.onListenerConnected(); Notices.check(c, 0); assertFalse(Prefs(c).noticesAlerted)
        s.onListenerDisconnected(); Notices.check(c, 0); assertEquals(1, alerts())
    }

    private object HandlerLooper {
        fun of(s: NoticeService): Looper = (NoticeService::class.java.getDeclaredField("work").apply { isAccessible = true }.get(s) as android.os.Handler).looper
    }
}
