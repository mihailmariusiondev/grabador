package app.grabador

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The rule that keeps the long-poll worker going or stops it: which uploads still count, and when it queues itself again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SrvTextTest {
    private val url = "https://receiver.example.invalid"
    private val now = 10_000_000L
    private fun rec(id: String) = Library.Rec(Uri.parse("content://media/external/audio/media/1"), "2026-12-02_10-00-00_manual_$id", 0, 0)

    @Test fun onlyRecentUploadsWithoutTextCountOldestFirst() {
        val a = rec("aaaaaaaaaaaa"); val b = rec("bbbbbbbbbbbb"); val old = rec("cccccccccccc"); val done = rec("dddddddddddd"); val other = rec("eeeeeeeeeeee"); val none = rec("ffffffffffff")
        val ups = MapStore().apply {
            this[a.key] = receipt("1".repeat(64), url, now - 60_000)
            this[b.key] = receipt("2".repeat(64), url, now - 120_000)
            this[old.key] = receipt("3".repeat(64), url, now - SrvText.WINDOW_MS) // exactly the window: over
            this[done.key] = receipt("4".repeat(64), url, now - 1_000)
            this[other.key] = receipt("5".repeat(64), "https://other.example.invalid", now - 1_000)
            this[none.key] = receipt("6".repeat(64), url) // a receipt of 1.4 or before has no time
        }
        val left = SrvText.pending(listOf(a, b, old, done, other, none), ups, url, now) { it === done }
        assertEquals(listOf(b, a), left.map { it.first })
    }

    @Test fun itStopsWhenNothingIsLeftAndRestsAfterAQuick404() {
        assertNull(SrvText.next(anyPending = false, stuck = false, waitedMs = 240_000)) // all have their text: stop
        assertEquals(0L, SrvText.next(anyPending = true, stuck = true, waitedMs = 240_000)) // a held wait that ended without text: ask again at once
        assertEquals(0L, SrvText.next(anyPending = true, stuck = false, waitedMs = 3_000)) // the first got its text quickly, another is waiting: at once
        assertEquals(60_000L, SrvText.next(anyPending = true, stuck = true, waitedMs = 2_000)) // answered 404 at once: not being worked on, no hot loop
    }
}
