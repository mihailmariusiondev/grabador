package app.grabador

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource

/** The one player: it opens the file off the main thread, applies what was asked while it opened, survives an error, resumes and changes speed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val made = mutableListOf<Playback>()
    private fun playback() = Playback(app).also { made += it }
    private val uri = Uri.parse("content://media/external/audio/media/7")
    private val other = Uri.parse("content://media/external/audio/media/8")

    @After fun release() { made.forEach { it.release() } } // a started shadow player must not leave work on the looper for the next test

    @Before fun media() {
        for (u in listOf(uri, other)) ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(app, u), ShadowMediaPlayer.MediaInfo(120_000, 20))
        app.getSharedPreferences("positions", 0).edit().clear().commit()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1)) // the shadow player takes its 20 ms to open
    private fun player(p: Playback) = Playback::class.java.getDeclaredField("mp").apply { isAccessible = true }.get(p) as android.media.MediaPlayer?

    /** A play pressed before the file is ready is not lost: the bar already says "playing" and the sound starts when Android has opened it. */
    @Test fun aPlayAskedWhileTheFileOpensStartsWhenItIsReady() {
        val p = playback()
        p.toggle("a", uri)
        assertEquals("a", p.current); assertTrue(p.ui().playing)
        idle()
        assertTrue(player(p)!!.isPlaying); assertEquals(120_000, p.ui().durationMs)
    }

    /** The bar of a recording not loaded yet seeks and skips: it loads the recording and plays from where it was pointed. */
    @Test fun aStampOrTheBarOfARecordingNotLoadedPlaysFromThere() {
        val p = playback()
        p.jump("a", uri, 30_000)
        idle()
        assertTrue(player(p)!!.isPlaying); assertTrue(p.ui().positionMs in 30_000..32_000) // it plays on while the shadow clock runs
        p.skip(10_000); idle()
        assertTrue(p.ui().positionMs in 40_000..43_000)
    }

    /** A player that fails (Error state) is released at once: the screen's poll never throws and the bar goes away. */
    @Test fun anErrorReleasesThePlayerAndThePollNeverThrows() {
        val p = playback()
        p.toggle("a", uri); idle()
        shadowOf(player(p)!!).invokeErrorListener(1, -1004)
        assertNull(p.current); assertNull(player(p)); assertFalse(p.ui().playing)
    }

    @Test fun aRecordingLeftHalfHeardResumesThereAndOneLeftNearTheEndStartsOver() {
        assertEquals(0L, resumeAt(3_000, 120_000)); assertEquals(0L, resumeAt(118_000, 120_000)); assertEquals(50_000L, resumeAt(50_000, 120_000))
        val p = playback()
        p.jump("a", uri, 50_000); idle()
        p.pause()
        val at = p.ui().positionMs
        val again = playback()
        again.toggle("a", uri); idle()
        assertTrue(at in 50_000..52_000 && again.ui().positionMs in at..at + 2_000) // resumed where it was left, then played on
        again.toggle("b", other) // another recording replaces it and a recording never heard starts at 0
        idle()
        assertTrue(again.ui().positionMs < 2_000)
    }

    /** 1x, 1.5x, 2x and back; the change never starts a paused player. */
    @Test fun theSpeedCyclesAndNeverStartsAPausedPlayer() {
        val p = playback()
        p.toggle("a", uri); idle(); p.pause()
        assertEquals(listOf(1.5f, 2f, 1f), List(3) { p.cycleSpeed(); p.speed })
        assertFalse(player(p)!!.isPlaying)
        p.cycleSpeed(); assertEquals(1.5f, p.ui().speed)
    }
}
