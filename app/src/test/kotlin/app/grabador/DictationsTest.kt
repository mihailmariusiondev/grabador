package app.grabador

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.content.pm.ProviderInfo
import android.content.pm.Signature
import android.database.MatrixCursor
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper

/** Another app keeps the texts; every pass asks for them. The names, words and times are made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DictationsTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val uri = Uri.parse("content://app.grabador.dictations")
    private val url = "https://receiver.example.invalid"
    private val up = Uploads(c)
    private val rows = mutableListOf<Pair<Long, String?>>()
    private var answers = true
    private var columns = arrayOf("_id", "text")
    private val server = HashMap<String, String>()
    private var net = true
    private val wire = Wire { r ->
        if (!net) throw IOException("no network")
        val sha = r.headers.getValue("X-Sha256")
        val held = server[r.path]?.let { s -> digest(s.toByteArray()::inputStream).sha }
        when {
            r.method == "HEAD" -> Reply(if (held == null) 404 else if (held == sha) 200 else 409, held.orEmpty())
            else -> { server[r.path] = r.open!!().readBytes().decodeToString(); Reply(200, sha) }
        }
    }

    private inner class Texts : ContentProvider() {
        override fun onCreate() = true
        override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = if (answers) MatrixCursor(columns).apply { rows.forEach { r -> newRow().add("_id", r.first).add("text", r.second).also { if ("lang" in columns) it.add("lang", "es") } } } else null
        override fun getType(u: Uri) = null
        override fun insert(u: Uri, v: ContentValues?) = null
        override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
        override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    /** Puts an app with that address on the phone, signed with [key]. */
    private fun install(key: String) {
        shadowOf(c.packageManager).installPackage(PackageInfo().apply {
            packageName = "com.example.dictation"; signatures = arrayOf(Signature(key))
            applicationInfo = ApplicationInfo().also { it.packageName = packageName }
            providers = arrayOf(ProviderInfo().also { it.packageName = packageName; it.name = "Texts"; it.authority = uri.authority; it.applicationInfo = applicationInfo; it.exported = true })
        })
        ShadowContentResolver.registerProviderInternal(uri.authority, Texts())
    }
    private fun pass() = runPass(Dictations.jobs(c, up), up, url, wire, "phone-1")!!

    @Before fun updated() { shadowOf(c.packageManager).getInternalMutablePackageInfo(c.packageName).apply { lastUpdateTime = 1_000; signatures = arrayOf(Signature("aa")) } }

    @Test fun eachTextGoesOnceAndWaitsWithoutNetwork() {
        assertEquals(emptyList<Job>(), Dictations.jobs(c, up)) // no such app
        install("aa")
        val at = 1_760_000_000_000
        rows += listOf(at + 5 to "segundo", at to "hola, qué tal", 900L to "de antes de poder copiarlo")
        net = false
        assertTrue(pass().retry); assertEquals(0, server.size)
        net = true
        assertFalse(pass().retry)
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date(at))
        assertEquals(mapOf("texto/${stamp}_dictado_saliente_0199c82cc000.txt" to "hola, qué tal", "texto/${stamp}_dictado_saliente_0199c82cc005.txt" to "segundo"), server.toMap())
        server.clear(); pass(); assertEquals(0, server.size) // the receipts say it is there
        rows[1] = at to "hola, ¿qué tal?"; pass(); assertEquals(listOf("hola, ¿qué tal?"), server.values.toList()) // written again by the person
        rows.removeAt(0); pass(); assertEquals(setOf("d:0199c82cc000"), up.sp.all.keys.filter { it.startsWith("d:") }.toSet()) // the other app forgot it
    }

    @Test fun aRowWithoutTextAndAnAppThatDoesNotAnswerStopNothing() {
        install("aa")
        rows += listOf(2_000L to null, 3_000L to "", 4_000L to "sí")
        assertFalse(pass().retry); assertEquals(listOf("sí"), server.values.toList())
        answers = false; ShadowLog.clear()
        assertEquals(emptyList<Job>(), Dictations.jobs(c, up))
        assertTrue(ShadowLog.getLogsForTag("Grabador").any { "the dictations cannot be read" in it.msg })
        assertTrue("d:000000000fa0" in up.sp.all) // no answer is not «they are gone»
    }

    /** The README names the columns and gives them no order. */
    @Test fun theColumnsAreReadByTheirNames() {
        install("aa"); columns = arrayOf("lang", "text", "_id")
        rows += 2_000L to "hola"
        pass(); assertEquals(listOf("hola"), server.values.toList())
    }

    @Test fun aStartWrittenWhileTheClockRanAheadBecomesNow() {
        install("aa")
        val before = System.currentTimeMillis()
        up["~dictations"] = (before + 86_400_000).toString()
        Dictations.jobs(c, up)
        assertTrue(up["~dictations"]!!.toLong() in before..System.currentTimeMillis())
        rows += System.currentTimeMillis() + 1_000 to "ahora"
        assertEquals(1, Dictations.jobs(c, up).size)
    }

    @Test fun anAppWithAnotherKeyIsNeitherReadNorListenedTo() {
        install("bb"); rows += 2_000L to "falso"
        Prefs(c).configureBackup(backupConfig(url, "ab12cd34".repeat(4)))
        assertEquals(emptyList<Job>(), Dictations.jobs(c, up))
        PhoneCopy.watch(c); assertEquals(0, shadowOf(c.contentResolver).getContentObservers(uri).size)
    }

    /** Told by the address of all the texts, or by the one of its own; the pass is of dictations alone. */
    @Test fun aNewTextStartsAPass() {
        WorkManager.initialize(c, Configuration.Builder().setExecutor(Executors.newFixedThreadPool(2)).build())
        install("aa")
        PhoneCopy.watch(c); assertEquals("without a server", 0, shadowOf(c.contentResolver).getContentObservers(uri).size)
        Prefs(c).configureBackup(backupConfig(url, "ab12cd34".repeat(4)))
        PhoneCopy.watch(c); PhoneCopy.watch(c); assertEquals(1, shadowOf(c.contentResolver).getContentObservers(uri).size)
        val work = WorkManager.getInstance(c)
        work.enqueueUniquePeriodicWork("watch", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<WatchWorker>(15, TimeUnit.MINUTES).setInitialDelay(1, TimeUnit.DAYS).build()).result.get() // it starts passes too: here only the new text may
        for (told in listOf(uri, Uri.withAppendedPath(uri, "1760000000000"))) {
            c.contentResolver.notifyChange(told, null)
            val end = System.nanoTime() + 10_000_000_000
            fun passes() = work.getWorkInfosForUniqueWork("dictations").get().count { !it.state.isFinished }
            while (passes() == 0 && System.nanoTime() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(10) }
            assertEquals("$told", 1, passes())
            work.cancelUniqueWork("dictations").result.get()
        }
    }

    @Test fun thePermissionIsOnlyForTheSameKey() {
        val p = "app.grabador.permission.DICTATIONS"
        assertEquals(PermissionInfo.PROTECTION_SIGNATURE, c.packageManager.getPermissionInfo(p, 0).protection)
        assertTrue(p in c.packageManager.getPackageInfo(c.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!)
    }
}
