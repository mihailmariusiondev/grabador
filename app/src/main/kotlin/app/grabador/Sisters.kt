package app.grabador

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import java.io.IOException

/**
 * The logs of sister apps, signed with the same key as this one: each has a provider, under the signature permission `app.grabador.permission.LOGS`, that answers [ACTION], lists its log files and
 * opens them to read. They go to the server beside this app's own, as `log/<name>`; such an app needs no network of its own.
 */
internal object Sisters {
    private const val ACTION = "app.grabador.action.LOGS"
    /** `<app>.log` and `<app>-<day>[-n].log`; never one of this app's names, which a sister would overwrite. */
    private val NAME = Regex("(?!$LOG)[a-z0-9]+(-\\d{4}-\\d\\d-\\d\\d(-\\d+)?)?\\.log")

    /** Whoever answers and has the same key: any app can claim the action. */
    fun uris(c: Context): List<Uri> = c.packageManager.run {
        queryIntentContentProviders(Intent(ACTION), 0).mapNotNull { it.providerInfo }
            .filter { checkSignatures(it.packageName, c.packageName) == PackageManager.SIGNATURE_MATCH }.map { Uri.parse("content://${it.authority}") }
    }

    fun jobs(c: Context): List<Job> = uris(c).flatMap { sister ->
        val names = runCatching {
            c.contentResolver.query(sister, null, null, null, null)?.use { q -> generateSequence { if (q.moveToNext()) q.getString(0) else null }.toList() } ?: error("no answer")
        }.onFailure { diag("the logs of ${sister.authority} cannot be listed", it) }.getOrDefault(emptyList())
        names.filter(NAME::matches).map { name ->
            val open = { runCatching { c.contentResolver.openInputStream(Uri.withAppendedPath(sister, name))!! }.getOrElse { throw IOException(it) } }
            val now by lazy { open().use { it.readBytes() } } // the one that grows is hashed and sent from the same bytes
            Job(Uploads.LOG + name, "log/$name", replace = true) { if ('-' in name) open() else now.inputStream() }
        }
    }
}
