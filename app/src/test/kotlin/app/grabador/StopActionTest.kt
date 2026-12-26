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

    /** Android refuses the foreground start and the service goes before the second try: that start is still closed. */
    @Test @Config(shadows = [RefusedForeground::class]) fun aServiceThatEndsBeforeTheSecondTryClosesTheStart() {
        shadowOf(c as android.app.Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        Library.busy.clear()
        val s = org.robolectric.Robolectric.buildService(GrabadorService::class.java).create().get()
        s.userStart()
        assertEquals(1, Library.busy.size) // waiting for the second try
        s.onDestroy()
        assertEquals(0, Library.busy.size)
    }

    @Test fun eachRecordingHasItsOwnStopIntentCarryingItsOwnId() {
        val a = stopAction(c, "0a1b2c3d4e5f")
        val b = stopAction(c, "1a1b2c3d4e5f")
        assertNotEquals(a, b) // different identity: the second does not update the first
        assertEquals("0a1b2c3d4e5f", shadowOf(a).savedIntent.getStringExtra(GrabadorService.EXTRA_ID))
        assertEquals("1a1b2c3d4e5f", shadowOf(b).savedIntent.getStringExtra(GrabadorService.EXTRA_ID))
    }
}

@org.robolectric.annotation.Implements(android.app.Service::class)
class RefusedForeground : org.robolectric.shadows.ShadowService() {
    @org.robolectric.annotation.Implementation
    override fun startForeground(id: Int, notification: android.app.Notification?, type: Int): Unit = throw SecurityException("refused")
}
