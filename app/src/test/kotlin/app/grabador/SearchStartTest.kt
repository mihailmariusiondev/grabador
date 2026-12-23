package app.grabador

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The first start after 1.x, in a class of its own: [Search] is made once per process. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SearchStartTest {
    @Test fun theOldIndexFilesAreDroppedAndTheTextsStillFound() {
        val c = ApplicationProvider.getApplicationContext<Context>()
        val old = listOf("search.db", "search.db-wal", "search.db-shm").map { File(c.filesDir, it).apply { writeText("x") } }
        val name = "2026-12-01_11-00-00_manual_1a1b2c3d4e5f"
        Tx.file(c, name).writeText("hola")
        assertEquals(listOf(name), Search.get(c).search("hola").map { it.name })
        assertTrue(old.none { it.exists() })
    }
}
