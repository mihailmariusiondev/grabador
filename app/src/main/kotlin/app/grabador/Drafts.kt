package app.grabador

import android.content.Context
import androidx.work.*
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The provisional text of a recording: the server makes it with its own engine as the audio arrives, long before Gemini has a long call whole. The app asks for it
 * (`GET <url>/provisional/<recording id>`, the same password and `X-Device` as the uploads) with a growing pause, shows it until Gemini's text is saved and drops it then.
 * It is never the recording's text: it is not searched, shared, copied to the server or counted. No server, no network, or a server that does not serve it (404): as before.
 */
object Drafts {
    /** Recordings older than this are not asked about: the server made it on arrival or never will. */
    private const val FRESH_MS = 4 * 3_600_000L
    /** Asks of one round: with a pause that grows by 30 s each time, about 4 hours. */
    internal const val TRIES = 30

    fun file(c: Context, key: String) = File(c.filesDir, "provisional/$key.txt")
    fun text(c: Context, key: String): String? = file(c, key).takeIf { it.isFile }?.readText()

    /** The recordings of [recs] worth asking for: their audio is on the server at [url] and neither text is here yet. */
    internal fun wanted(c: Context, recs: List<Library.Rec>, ups: Store, url: String, now: Long = System.currentTimeMillis()) =
        recs.filter { now - it.added * 1000 < FRESH_MS && !Tx.file(c, it.name).isFile && !file(c, it.key).isFile && confirmed(ups[it.key], url) != null }

    fun kick(c: Context, recs: List<Library.Rec>, ups: Store, url: String) {
        for (r in wanted(c, recs, ups, url)) WorkManager.getInstance(c).enqueueUniqueWork(work(r.key), ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<DraftWorker>().setInputData(workDataOf("key" to r.key, "name" to r.name)).setConstraints(Sync.net)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS).build())
    }

    /** The recording is deleted: its provisional text goes, and nobody asks for it again. */
    fun forget(c: Context, key: String) {
        runCatching { WorkManager.getInstance(c).cancelUniqueWork(work(key)) }.onFailure { diag("draft ${tag(key)} not cancelled", it) }
        file(c, key).delete()
    }

    private fun work(key: String) = "draft-$key"

    /** The text the server holds for [key], or null: not there yet, not this phone's, a server without it. Throws without a network or server. */
    internal fun ask(url: String, token: String, device: String, key: String): String? {
        val c = request("$url/provisional/$key", token, 30_000).apply { setRequestProperty("X-Device", device) }
        return try {
            val code = c.responseCode
            if (code != 200) null else c.inputStream.use { it.readBytes() }.decodeToString().trim().ifEmpty { null }
        } finally { c.disconnect() }
    }

    /** One ask. True = nothing left to do: the text is here (this one or Gemini's), there is no server, or [stopped] (the recording was deleted). */
    internal fun fetch(c: Context, key: String, name: String, stopped: () -> Boolean = { false }, ask: (String, String, String, String) -> String? = ::ask): Boolean {
        val prefs = Prefs(c)
        val target = prefs.backup ?: return true
        if (Tx.file(c, name).isFile || file(c, key).isFile) return true
        val text = runCatching { ask(target.url, target.token, prefs.device, key) }.onFailure { diag("draft ${tag(key)} not asked", it) }.getOrNull() ?: return false
        if (stopped() || Tx.file(c, name).isFile) return true // deleted, or Gemini's came, while this one was asked
        val f = file(c, key).apply { parentFile!!.mkdirs() }
        f.writeSafely(text, File(f.path + ".part"))
        if (stopped() || Tx.file(c, name).isFile) { f.delete(); return true }
        LiveText.forget(c, key)
        diag("draft ${tag(key)} saved chars=${text.length}")
        Tx.progress?.takeIf { it.key == key }?.let { Tx.listener?.invoke(it) } // the ongoing notice says so
        GrabadorService.bump()
        return true
    }
}

class DraftWorker(private val c: Context, p: WorkerParameters) : Worker(c, p) {
    override fun doWork(): Result = traced("draft") {
        val key = inputData.getString("key")
        val name = inputData.getString("name")
        if (key == null || name == null || Drafts.fetch(c, key, name, stopped = { isStopped }) || runAttemptCount >= Drafts.TRIES) Result.success() else Result.retry()
    }
}
