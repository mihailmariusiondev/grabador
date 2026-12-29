package app.grabador

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri

/**
 * The texts of a dictation app signed with the same key as this one, copied to the person's server with the recordings' texts: `texto/<date>_<time>_dictado_saliente_<id>.txt`.
 * That app keeps them and is asked in every backup pass: a broadcast would be lost while this app is force-stopped (Android adds FLAG_EXCLUDE_STOPPED_PACKAGES to every one) or not allowed to start by itself.
 */
internal object Dictations {
    val URI: Uri = Uri.parse("content://app.grabador.dictations")
    const val RECEIPT = "d:"
    private const val SINCE = "~dictations"

    /** Whoever has the same key: another app could take the same address. */
    fun there(c: Context) = c.packageManager.run { resolveContentProvider(URI.authority!!, 0)?.let { checkSignatures(it.packageName, c.packageName) == PackageManager.SIGNATURE_MATCH } == true }

    /** One job per text; [Uploads] knows which ones the server has. What was dictated before this app could copy it is never sent. */
    fun jobs(c: Context, up: Uploads): List<Job> {
        if (!there(c)) return emptyList()
        val kept = up[SINCE]?.toLong()
        val since = minOf(kept ?: c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime, System.currentTimeMillis()) // written while the clock ran ahead, it would leave out all that comes
        if (since != kept) up[SINCE] = since.toString()
        val texts = runCatching {
            c.contentResolver.query(URI, null, null, null, null)?.use { q ->
                val (id, text) = listOf("_id", "text").map(q::getColumnIndexOrThrow)
                generateSequence { if (q.moveToNext()) q.getLong(id) to q.getString(text).orEmpty() else null }.filter { it.first > since && it.second.isNotEmpty() }.toList()
            } ?: error("no answer")
        }.onFailure { diag("the dictations cannot be read", it) }.getOrNull() ?: return emptyList()
        return texts.map { (at, text) ->
            val id = "%012x".format(at)
            Job(RECEIPT + id, "texto/${fileName(at, "saliente", "dictado", id)}.txt", replace = true, open = text.toByteArray()::inputStream)
        }.also { up.keepOnly(RECEIPT, it.map(Job::receipt).toSet()) }
    }
}
