package app.grabador

import android.Manifest
import android.content.Context
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** Parar of an old notification must not stop a newer recording: with one shared PendingIntent, Android rewrote the old action's id to the newest one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StopActionTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()

    @Test fun missingMicrophonePermissionLeavesNoRecordingFile() {
        shadowOf(c as android.app.Application).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val file = File(c.cacheDir, "permission-test.aac")
        assertThrows(SecurityException::class.java) {
            Recorder(c, file, c.getSystemService(AudioManager::class.java))
        }
        assertFalse(file.exists())
    }

    @Test fun eachRecordingHasItsOwnStopIntentCarryingItsOwnId() {
        val a = stopAction(c, "0a1b2c3d4e5f")
        val b = stopAction(c, "1a1b2c3d4e5f")
        assertNotEquals(a, b) // different identity: the second does not update the first
        assertEquals("0a1b2c3d4e5f", shadowOf(a).savedIntent.getStringExtra(GrabadorService.EXTRA_ID))
        assertEquals("1a1b2c3d4e5f", shadowOf(b).savedIntent.getStringExtra(GrabadorService.EXTRA_ID))
        assertEquals("0a1b2c3d4e5f", shadowOf(stopAction(c, "0a1b2c3d4e5f").also { stopAction(c, "1a1b2c3d4e5f") }).savedIntent.getStringExtra(GrabadorService.EXTRA_ID)) // still its own after another was made
    }
}
