package app.grabador

import android.content.*
import android.media.*
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.provider.MediaStore
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.Collections

/** The permission that lets a reinstalled app see its old recordings: READ_MEDIA_AUDIO from Android 13, READ_EXTERNAL_STORAGE on 12. */
val AUDIO_READ: String get() = if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_AUDIO else android.Manifest.permission.READ_EXTERNAL_STORAGE

/** Finished recordings live in MediaStore at Recordings/Grabador/; unfinished ADTS files in filesDir/pending/<id>.aac. */
object Library {
    private const val DIR = "Recordings/Grabador/"
    private val AUDIO = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    /** [added] = DATE_ADDED in seconds, [durationMs] = 0 when MediaStore has not read it. [key]: id, or the whole name before 0.6. */
    class Rec(val uri: Uri, val name: String, val added: Long, val durationMs: Long, val size: Long = 0) {
        val key get() = idOf(name) ?: name
    }

    /** Ids whose raw file a recorder or a save in this process still owns: recovery leaves them alone. */
    val busy: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    enum class Saved { Ok, Empty, Failed }

    fun pendingDir(c: Context) = File(c.filesDir, "pending").apply { mkdirs() }

    /**
     * Remux the ADTS [src] into a MediaStore .m4a called [name], publish it only once it reads back with audio in it, and only
     * then delete [src]. [id] (null for raw files older than 0.6) ties the attempt to its row, so a crash between publishing and
     * deleting never makes a second copy. Failures keep [src] for the next recovery.
     */
    fun save(c: Context, src: File, name: String, id: String?): Saved {
        val cr = c.contentResolver
        val recs = Recs(c)
        var uri: Uri? = null
        try {
            val end = adtsEnd(src)
            val meta = id?.let { recs[it] }
            val raw = src.length()
            diag("save ${id ?: "old"} raw=$raw bytes valid=$end") { mapOf("id" to id, "bytes" to raw, "valid" to end, "meta" to meta?.all()) }
            if (end == 0L) { // nothing was captured: the raw file is worth nothing, but the attempt must show in the list
                Marks(c).add(Marks.FAILED, "${meta?.start ?: src.lastModified()}|${meta?.kind ?: "manual"}|empty")
                src.delete(); id?.let { recs.remove(it); LiveText.forget(c, it) }; return Saved.Empty
            }
            if (end < src.length()) RandomAccessFile(src, "rw").use { it.setLength(end) } // a half-written last frame
            meta?.uri?.let(Uri::parse)?.let { old ->
                when (pending(cr, old)) {
                    false -> { diag("save ${id ?: "old"} was already published, only the raw file is removed"); if (src.delete()) recs.remove(id!!); return Saved.Ok } // published last time; only the delete was lost (the link stays until it works)
                    true -> cr.delete(old, null, null)
                    null -> {}
                }
            }
            uri = cr.insert(AUDIO, ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, "$name.m4a")
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
                put(MediaStore.Audio.Media.RELATIVE_PATH, DIR)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }) ?: error("insert refused")
            if (id != null && meta != null) recs[id] = meta.with(uri = uri.toString())
            check(remux(c, src, uri) > 0) { "no audio frames" }
            check(readable(c, uri)) { "result does not read back" }
            check(cr.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null) == 1) { "publish affected no row" }
            if (src.delete()) id?.let(recs::remove) // a raw file that would not go keeps its link: the next sweep finds the published row and only deletes
            val row = uri
            diag("save ${id ?: "old"} published") { mapOf("id" to id, "row" to ContentUris.parseId(row), "marks" to id?.let { Marks(c).all(it) }) }
            return Saved.Ok
        } catch (t: Throwable) {
            diag("save ${id ?: "old"} failed, keeping the raw file for retry", t)
            uri?.let { u -> runCatching { if (pending(cr, u) == true) cr.delete(u, null, null) } }
            return Saved.Failed
        }
    }

    /** Samples written. */
    private fun remux(c: Context, src: File, uri: Uri): Int {
        val ex = MediaExtractor()
        var mux: MediaMuxer? = null
        var n = 0
        try {
            ex.setDataSource(src.path)
            ex.selectTrack(0)
            c.contentResolver.openFileDescriptor(uri, "rw")!!.use { pfd ->
                val m = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                mux = m
                m.addTrack(ex.getTrackFormat(0))
                m.start()
                val buf = ByteBuffer.allocate(1 shl 16)
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val k = ex.readSampleData(buf, 0)
                    if (k < 0) break
                    val sampleFlags = ex.sampleFlags
                    check(sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0) { "Encrypted audio sample" }
                    var codecFlags = 0
                    if (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) codecFlags = MediaCodec.BUFFER_FLAG_KEY_FRAME
                    if (sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME != 0) codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
                    info.set(0, k, ex.sampleTime, codecFlags)
                    m.writeSampleData(0, buf, info)
                    ex.advance()
                    n++
                }
                if (n > 0) m.stop() // stop() throws on an empty track
            }
        } finally {
            runCatching { mux?.release() }
            ex.release()
        }
        return n
    }

    /** True when the .m4a opens with an audio track that has a duration. */
    private fun readable(c: Context, uri: Uri): Boolean {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(c, uri, null)
            ex.trackCount > 0 && ex.getTrackFormat(0).let { !it.containsKey(MediaFormat.KEY_DURATION) || it.getLong(MediaFormat.KEY_DURATION) > 0 }
        } catch (_: Exception) { false } finally { ex.release() }
    }

    /** IS_PENDING of a row of ours, null when it no longer exists. */
    private fun pending(cr: ContentResolver, uri: Uri): Boolean? {
        val q = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
        return cr.query(uri, arrayOf(MediaStore.Audio.Media.IS_PENDING), q, null)?.use { if (it.moveToFirst()) it.getInt(0) == 1 else null }
    }

    /**
     * Crash recovery, at service start and again a minute later: pending MediaStore rows nobody is writing are dropped (their raw
     * file still exists, a row is published only after it reads back), then every raw file nothing in this process owns is saved.
     */
    @Synchronized fun recoverOrphans(c: Context) { // the service and the 15-minute watch both call it: one sweep at a time
        val cr = c.contentResolver
        val q = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.Audio.Media.RELATIVE_PATH} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(DIR))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY)
        }
        runCatching {
            cr.query(AUDIO, arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME), q, null)?.use {
                while (it.moveToNext()) if (idOf(it.getString(1).removeSuffix(".m4a")) !in busy) cr.delete(ContentUris.withAppendedId(AUDIO, it.getLong(0)), null, null)
            }
        }.onFailure { diag("pending rows not reconciled", it) }
        val marks = Marks(c)
        for ((f, name) in unsaved(c)) {
            val id = idOf(name)
            diag("recovery of ${id ?: "old"}: raw file of ${f.length()} bytes")
            val saved = save(c, f, name, id)
            if (saved == Saved.Ok) marks.add(Marks.RECOVERED, id ?: name.take(19))
            if (saved != Saved.Failed) GrabadorService.bump() // its row in the list changes
        }
    }

    /** The raw files nothing in this process owns, each with the name its recording will have. */
    fun unsaved(c: Context): List<Pair<File, String>> {
        val recs = Recs(c)
        return pendingDir(c).listFiles { f -> f.extension == "aac" }.orEmpty().mapNotNull { f ->
            val id = idOf("_" + f.nameWithoutExtension)
            if (id != null && id in busy) return@mapNotNull null
            val meta = id?.let { recs[it] }
            // 0.6+: <id>.aac named from what was known when it stopped; before: the raw file carried the display name
            f to when {
                id == null -> f.nameWithoutExtension
                meta != null -> fileName(meta.start, meta.kind, meta.number, id)
                else -> fileName(f.lastModified(), "manual", null, id)
            }
        }
    }

    fun list(c: Context, limit: Int = 30): List<Rec> {
        val q = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.Audio.Media.RELATIVE_PATH} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(DIR))
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.Audio.Media.DISPLAY_NAME))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
        }
        val out = mutableListOf<Rec>()
        c.contentResolver.query(AUDIO, arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.SIZE), q, null)?.use {
            while (it.moveToNext()) {
                val name = it.getString(1)
                if (name.endsWith(".m4a")) out += Rec(ContentUris.withAppendedId(AUDIO, it.getLong(0)), name.removeSuffix(".m4a"), it.getLong(2), it.getLong(3), it.getLong(4))
            }
        }
        return out
    }

    /**
     * Deletes a finished recording from the phone: the MediaStore row first (the app inserted it; when Android refuses, nothing
     * else is touched), then everything kept about it. Never touches the server's copy. False = still there.
     */
    fun delete(c: Context, uri: Uri, name: String, noCopy: Boolean = false): Boolean {
        if (!deletable(c, name, noCopy)) return false
        val gone = runCatching { c.contentResolver.delete(uri, null, null) > 0 }.onFailure { diag("delete refused", it) }.getOrDefault(false)
        diag("delete ${tag(idOf(name) ?: name)} gone=$gone")
        if (gone) forget(c, name)
        return gone
    }

    /**
     * Deletable right now: nothing is writing, saving or transcribing it, and the receiver confirmed what the phone holds at this moment, the audio and the exact bytes of the text if
     * there is one. Asked again at the moment of deleting (and before the system consent), not trusted from the dialog that was opened earlier. [noCopy]: the person was told that the server
     * does not have it and deletes it all the same.
     */
    fun deletable(c: Context, name: String, noCopy: Boolean = false): Boolean {
        val key = idOf(name) ?: name
        if (key in busy || Tx.running == key) return false
        if (noCopy) return true
        val up = Uploads(c)
        val url = Prefs(c).backup?.url ?: return true
        val text = Tx.file(c, name)
        // the text receipt must be for the bytes on the phone now: a re-transcription replaced them and its upload may still be to come
        return confirmed(up[key], url) != null && (!text.isFile || confirmed(up[Uploads.TEXT + key], url) == digest({ text.inputStream() }).sha)
    }

    /**
     * Rows of an earlier install belong to another owner: deleting them takes the system's consent dialog. Launch the returned IntentSender;
     * when it answers OK the row is gone and the caller runs [forget].
     */
    fun deleteRequest(c: Context, uri: Uri) = MediaStore.createDeleteRequest(c.contentResolver, listOf(uri)).intentSender

    /** Text, search row, what was agreed, backup receipts, marks, transcription state and resume position of [name]; the audio is not touched. */
    fun forget(c: Context, name: String) {
        val key = idOf(name) ?: name
        Tx.file(c, name).delete() // before the search and the points: neither may be made from it again
        File(Tx.dir(c), "old").listFiles { f -> f.name.startsWith("$name.") }?.forEach { it.delete() } // earlier versions of the text
        Tx.pieces(c, key).deleteRecursively()
        Drafts.forget(c, key)
        LiveText.forget(c, key)
        Search.get(c).remove(name)
        Agreed.forget(c, name)
        Uploads(c).forget(key)
        Facts(c).forget(key)
        TxInfos(c).forget(key)
        Marks(c).forget(idOf(name) ?: name.take(19))
        TxStates(c)[key] = null
        c.getSharedPreferences(POSITIONS, 0).edit().remove(name).apply() // where the player left it
    }

    /**
     * Call-log rows that started in the 2 minutes around [start] (needs READ_CALL_LOG), without those written before it: they are of an earlier call, as when a number is dialled twice.
     * A time that says nothing (0, or before the call itself: the clock was set back meanwhile) leaves the row in.
     * LAST_MODIFIED: https://developer.android.com/reference/android/provider/CallLog.Calls#LAST_MODIFIED; a phone without that column gives them all.
     */
    fun callRows(c: Context, start: Long): List<CallRow> {
        val out = mutableListOf<CallRow>()
        c.contentResolver.query(
            CallLog.Calls.CONTENT_URI, null,
            "${CallLog.Calls.DATE} BETWEEN ? AND ?", arrayOf((start - 120_000).toString(), (start + 10_000).toString()), null,
        )?.use {
            val (date, type, number) = listOf(CallLog.Calls.DATE, CallLog.Calls.TYPE, CallLog.Calls.NUMBER).map(it::getColumnIndexOrThrow)
            val written = it.getColumnIndex(CallLog.Calls.LAST_MODIFIED); val seconds = it.getColumnIndex(CallLog.Calls.DURATION)
            while (it.moveToNext()) {
                val at = it.getLong(date)
                if (written < 0 || it.getLong(written) !in at until start) out += CallRow(at, it.getInt(type), it.getString(number), at + if (seconds < 0) 0 else it.getLong(seconds) * 1000)
            }
        }
        return out
    }

    /** Names the call log cached for the numbers it holds, by [numberKey] (READ_CALL_LOG, the permission recording already asks for); empty without it. */
    fun contactNames(c: Context): Map<String, String> = runCatching {
        val rows = mutableListOf<Pair<String?, String?>>()
        c.contentResolver.query(
            CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME),
            "${CallLog.Calls.CACHED_NAME} IS NOT NULL AND ${CallLog.Calls.CACHED_NAME} != ''", null, "${CallLog.Calls.DATE} DESC",
        )?.use { while (it.moveToNext()) rows += it.getString(0) to it.getString(1) }
        namesByNumber(rows)
    }.getOrDefault(emptyMap())
}

/** The same phone in any format (+34 915…, 915…, 0034915…) has the same key: its last 9 digits. */
fun numberKey(n: String) = n.filter { it in '0'..'9' }.takeLast(9)

/** (number, name) rows, newest first, as number key -> name: a number keeps the name of its newest call. */
fun namesByNumber(rows: List<Pair<String?, String?>>): Map<String, String> = buildMap {
    for ((n, name) in rows) { val k = n?.let(::numberKey).orEmpty(); if (k.length >= 5 && !name.isNullOrBlank()) putIfAbsent(k, name.trim()) }
}
