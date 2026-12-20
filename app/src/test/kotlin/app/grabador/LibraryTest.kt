package app.grabador

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()

    /** A recording that never produced an AAC frame is deleted as nothing, but the person must see that an attempt happened. */
    @Test fun aRecordingWithoutFramesLeavesAVisibleFailedAttempt() {
        val id = "0a1b2c3d4e5f"
        val raw = File(Library.pendingDir(c), "$id.aac").apply { writeBytes(ByteArray(0)) }
        Recs(c)[id] = Meta(1_700_000_000_000, "saliente", "+34600")
        Library.recoverOrphans(c)
        assertFalse(raw.exists())
        assertEquals(setOf("1700000000000|saliente|empty"), Marks(c)[Marks.FAILED])
        Library.recoverOrphans(c)
        assertEquals(1, Marks(c)[Marks.FAILED].size) // nothing left to recover: no second row
    }
}
