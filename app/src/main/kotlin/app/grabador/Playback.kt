package app.grabador

import android.app.Application
import android.media.MediaPlayer
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import app.grabador.ui.PlayerUi
import app.grabador.ui.skipTo

/** A recording stopped this close to its start or end is played from the start next time; in between, play resumes where it was left. */
/** The prefs file holding where each recording was left, by recording name; [Library.forget] clears an entry when its recording goes. */
internal const val POSITIONS = "positions"

internal const val RESUME_MARGIN_MS = 5_000L

/** Where to start [name] again: the position it was left at, unless that was within [RESUME_MARGIN_MS] of either end. */
internal fun resumeAt(savedMs: Long, totalMs: Long) = if (savedMs > RESUME_MARGIN_MS && savedMs < totalMs - RESUME_MARGIN_MS) savedMs else 0L

/**
 * The app's one player: a platform MediaPlayer for the recording [current] (by name), opened on first Play, released when another recording is played, the bar is closed or the app goes away
 * (https://developer.android.com/reference/android/media/MediaPlayer: "You must call release() once you have finished"). It is a ViewModel so a rotation keeps the sound going; [version] changes
 * on every action so the screen re-reads [ui]. The file is opened with prepareAsync, never on the main thread: what is asked before it is ready (play, a position) is applied when it is.
 * shortcut: the position is saved on pause, close and switch, not while playing; a killed process loses at most the last stretch.
 */
class Playback(app: Application) : AndroidViewModel(app) {
    private var mp: MediaPlayer? = null
    private var ready = false
    private var wantPlay = false
    private var wantAt = 0L
    private val positions = app.getSharedPreferences(POSITIONS, 0)

    var current by mutableStateOf<String?>(null)
        private set
    var version by mutableIntStateOf(0)
        private set
    /** 1x, 1.5x or 2x, kept for every recording. */
    var speed by mutableFloatStateOf(1f)
        private set

    /** Where the player is; a player in the Error state throws, and the screen polls this on the main thread. */
    fun ui(): PlayerUi {
        val p = mp ?: return PlayerUi(speed = speed)
        if (!ready) return PlayerUi(wantPlay, wantAt, speed = speed)
        return runCatching { PlayerUi(p.isPlaying, p.currentPosition.toLong(), p.duration.toLong(), speed) }.getOrDefault(PlayerUi(speed = speed))
    }

    /** Play or pause the loaded recording. */
    fun toggle() {
        val p = mp ?: return
        if (!ready) wantPlay = !wantPlay
        else if (p.isPlaying) { p.pause(); remember() } else play(p)
        version++
    }

    /** Play or pause [name]; another recording replaces the one loaded, and a recording left half-heard resumes there. */
    fun toggle(name: String, uri: Uri) { if (load(name, uri)) toggle() }

    /** Play [name] from [ms] (a tap on a stamp of its text, or the bar's seek on a recording not loaded yet). */
    fun jump(name: String, uri: Uri, ms: Long) {
        if (!load(name, uri, ms)) return
        seek(ms)
        if (!ready) wantPlay = true else mp?.let { if (!it.isPlaying) play(it) }
        version++
    }

    fun seek(ms: Long) { if (ready) mp?.seekTo(ms.toInt()) else wantAt = ms; version++ }

    fun skip(deltaMs: Long) {
        val p = mp ?: return
        if (ready) p.seekTo(skipTo(p.currentPosition.toLong(), deltaMs, p.duration.toLong()).toInt()) else wantAt = maxOf(0, wantAt + deltaMs)
        version++
    }

    fun pause() { mp?.takeIf { ready && it.isPlaying }?.let { it.pause(); remember() }; wantPlay = false; version++ }

    fun cycleSpeed() {
        speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; else -> 1f }
        mp?.takeIf { ready && it.isPlaying }?.let(::setSpeed) // never on a paused player: setting the rate may start it
        version++
    }

    /** Closes the player; [save] = keep where it was for next time (not when the recording is about to be deleted). */
    fun release(save: Boolean = true) { if (save) remember(); mp?.release(); mp = null; ready = false; wantPlay = false; current = null; version++ }

    override fun onCleared() = release()

    private fun play(p: MediaPlayer) { setSpeed(p); p.start() }

    private fun setSpeed(p: MediaPlayer) { runCatching { p.playbackParams = p.playbackParams.setSpeed(speed) } }

    /** Saves where the loaded recording is, or forgets it near either end. */
    private fun remember() {
        val name = current ?: return
        val p = mp?.takeIf { ready } ?: return
        val at = runCatching { resumeAt(p.currentPosition.toLong(), p.duration.toLong()) }.getOrDefault(0L)
        positions.edit().apply { if (at > 0) putLong(name, at) else remove(name) }.apply()
    }

    /** [name] is the loaded recording (loading it when it is not); false when Android could not open it. [startMs] null = resume where it was left. */
    private fun load(name: String, uri: Uri, startMs: Long? = null): Boolean {
        if (current == name && mp != null) return true
        release()
        val app = getApplication<Application>()
        val p = MediaPlayer()
        try {
            p.setDataSource(app, uri)
            p.setOnPreparedListener {
                ready = true
                if (wantAt > 0) it.seekTo(wantAt.toInt())
                if (wantPlay) play(it)
                version++
            }
            p.setOnCompletionListener { positions.edit().remove(name).apply(); version++ }
            p.setOnErrorListener { _, what, extra -> diag("player error $what/$extra ${tag(name)}"); release(); true }
            wantAt = startMs ?: positions.getLong(name, 0)
            p.prepareAsync()
        } catch (e: Exception) {
            p.release(); diag("player cannot open ${tag(name)}", e); return false
        }
        mp = p; current = name
        return true
    }
}
