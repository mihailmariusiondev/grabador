package app.grabador

import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.content.pm.Signature
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** A sister app offers its log files; they go to the server beside this app's own. Names and lines are made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SistersTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val uri = Uri.parse("content://com.example.sister.logs")
    private val url = "https://receiver.example.invalid"
    private val up = Uploads(c)
    private val dir = File(c.filesDir, "sister")
    private val server = HashMap<String, String>()
    private var listed: List<String>? = null
    private val wire = Wire { r ->
        val sha = r.headers.getValue("X-Sha256")
        val held = server[r.path]?.let { s -> digest(s.toByteArray()::inputStream).sha }
        when {
            r.method == "HEAD" -> Reply(if (held == null) 404 else if (held == sha) 200 else 409, held.orEmpty())
            else -> { server[r.path] = r.open!!().readBytes().decodeToString(); Reply(200, sha) }
        }
    }

    private inner class Logs : ContentProvider() {
        override fun onCreate() = true
        override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = MatrixCursor(arrayOf("_display_name")).apply { (listed ?: dir.list()!!.sorted()).forEach { addRow(arrayOf(it)) } }
        override fun openFile(u: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(File(dir, u.lastPathSegment!!), ParcelFileDescriptor.MODE_READ_ONLY)
        override fun getType(u: Uri) = null
        override fun insert(u: Uri, v: ContentValues?) = null
        override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
        override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    private fun install(key: String) {
        val pm = shadowOf(c.packageManager)
        pm.installPackage(PackageInfo().apply {
            packageName = "com.example.sister"; signatures = arrayOf(Signature(key))
            applicationInfo = ApplicationInfo().also { it.packageName = packageName }
        })
        val logs = ComponentName("com.example.sister", "com.example.sister.Logs")
        pm.addProviderIfNotPresent(logs).also { it.authority = uri.authority; it.exported = true }
        pm.addIntentFilterForProvider(logs, IntentFilter("app.grabador.action.LOGS"))
        ShadowContentResolver.registerProviderInternal(uri.authority, Logs().also { it.attachInfo(c, android.content.pm.ProviderInfo().apply { authority = uri.authority }) }) // without a context no file of it opens
    }

    @Before fun ready() {
        shadowOf(c.packageManager).getInternalMutablePackageInfo(c.packageName).signatures = arrayOf(Signature("aa"))
        AppLog.flush(60); File(c.filesDir, "logs").deleteRecursively(); AppLog.init(c)
        dir.mkdirs()
        File(dir, "sister-2026-03-09.log").writeText("2026-03-09 10:00:00.000 ayer\n")
        File(dir, "sister.log").writeText("2026-03-10 10:00:00.000 hoy\n")
    }

    @Test fun itsFilesGoBesideOursAndOnlyWhatChangedAgain() {
        assertEquals(emptyList<Job>(), Sisters.jobs(c)) // no such app
        install("aa")
        diag("de la app")
        sendLogs(c, up, url, wire, "phone-1", { false }, { 0L })
        assertEquals(setOf("log/grabador.log", "log/sister.log", "log/sister-2026-03-09.log"), server.keys)
        assertEquals("2026-03-10 10:00:00.000 hoy\n", server["log/sister.log"])
        File(dir, "sister.log").appendText("2026-03-10 10:00:05.000 más\n")
        server.remove("log/sister-2026-03-09.log") // unchanged: asked for by hash, and sent again only because the server lost it
        sendLogs(c, up, url, wire, "phone-1", { false }, { LOG_EVERY_MS })
        assertTrue(server["log/sister.log"]!!.endsWith("más\n"))
        assertTrue(up.sp.all.keys.containsAll(listOf("~log:sister.log", "~log:sister-2026-03-09.log", "~log:grabador.log")))
    }

    @Test fun onlyLogNamesAndNeverOurs() {
        install("aa")
        listed = listOf("grabador.log", "grabador-2026-03-10.log", "../x.log", "x/y.log", "notes.txt", ".log", "sister.log")
        assertEquals(listOf("log/sister.log"), Sisters.jobs(c).map { it.path })
    }

    @Test fun anAppWithAnotherKeyIsNotRead() {
        install("bb")
        Prefs(c).configureBackup(backupConfig(url, "ab12cd34".repeat(4)))
        assertEquals(emptyList<Uri>(), Sisters.uris(c))
        assertEquals(emptyList<Job>(), Sisters.jobs(c))
    }

    /** It says it has more: nothing is started for it, the copy every half hour takes its files. */
    @Test fun moreToReadStartsNoPassOfItsOwn() {
        install("aa")
        Prefs(c).configureBackup(backupConfig(url, "ab12cd34".repeat(4)))
        PhoneCopy.watch(c)
        assertEquals(0, shadowOf(c.contentResolver).getContentObservers(uri).size)
    }

    @Test fun thePermissionIsOnlyForTheSameKey() {
        val p = "app.grabador.permission.LOGS"
        assertEquals(PermissionInfo.PROTECTION_SIGNATURE, c.packageManager.getPermissionInfo(p, 0).protection)
        assertTrue(p in c.packageManager.getPackageInfo(c.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!)
    }
}
