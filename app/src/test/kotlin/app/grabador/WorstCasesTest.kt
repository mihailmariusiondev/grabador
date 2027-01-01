package app.grabador

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.media.AudioDeviceInfo
import androidx.test.core.app.ApplicationProvider
import app.grabador.ui.ServerKind
import app.grabador.ui.Up
import app.grabador.ui.serverState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The brief's worst cases that are not covered in TranscribeTest (chunking, limits, key scope, faults) or server/selftest.py (duplicates, text before/after audio, legacy files). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorstCasesTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val day = 24 * 3600 * 1000L

    /** The copy and the transcription retry without end: a run of failures is said once, when it is long and many, on a phone where that is switched on. */
    @Test fun aWorkerThatGoesOnFailingSaysItOnce() {
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val manager = c.getSystemService(NotificationManager::class.java)
        val nm = shadowOf(manager)
        val hours = 3_600_000L
        val begun = 1_000_000_000L
        fun fail(s: Alert.Stuck, after: Long) = Alert.counted(c, s, failed = true, now = begun + after)
        // off until switched on: counted, never shown
        for (s in Alert.Stuck.entries) { repeat(s.at + 1) { fail(s, it * hours) }; Alert.counted(c, s, failed = false) }
        assertEquals(0, nm.allNotifications.size)
        RedoReceiver().onReceive(c, android.content.Intent().putExtra("stuck_notices", true))
        // a real fault of his phone: ten runs in thirteen minutes, each new recording starting the wait again, then it worked
        for (second in listOf(0, 60, 180, 523, 530, 543, 546, 548, 727, 787)) fail(Alert.Stuck.TEXT, second * 1000L)
        assertEquals(0, nm.allNotifications.size)
        Alert.counted(c, Alert.Stuck.TEXT, failed = false)
        for (s in Alert.Stuck.entries) {
            fail(s, 0); fail(s, 10 * hours)
            assertEquals("long but few", 0, nm.allNotifications.size)
            Alert.counted(c, s, failed = false)
            repeat(s.at) { fail(s, it * 1000L) }
            assertEquals("many but short", 0, nm.allNotifications.size)
            fail(s, 3 * hours)
            val shown = nm.allNotifications.single()
            assertEquals(c.getString(s.title), shown.extras.getString("android.title"))
            assertEquals("Van ${s.at + 1} intentos fallidos. Se sigue probando.", shown.extras.getString("android.text"))
            manager.cancelAll() // swiped away
            fail(s, 4 * hours)
            assertEquals("said once", 0, nm.allNotifications.size)
            Alert.counted(c, s, failed = false)
            repeat(s.at) { fail(s, it * hours) } // another long run is said again
            assertEquals(1, nm.allNotifications.size)
            Alert.counted(c, s, failed = false)
            assertEquals(0, nm.allNotifications.size)
        }
    }

    /** 1. Accessibility off: one notification when it breaks, none before it ever ran, one again only after it ran in between. */
    @Test fun accessibilityAlertOnlyWhenItBreaksAndOnce() {
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val nm = shadowOf(c.getSystemService(NotificationManager::class.java))
        assertFalse(accessibilityAlert(everConnected = false, enabled = false, running = false)) // fresh install: no alarm
        assertFalse(accessibilityAlert(true, true, true))
        assertTrue(accessibilityAlert(true, false, false)) // switched off
        assertTrue(accessibilityAlert(true, true, false)) // on in Settings but Android does not run it
        Alert.check(c, enabled = false, running = false)
        assertEquals(0, nm.allNotifications.size) // never ran yet
        Prefs(c).everConnected = true
        repeat(5) { Alert.check(c, enabled = false, running = false) } // the watch runs every 15 min
        assertEquals(1, nm.allNotifications.size)
        nm.allNotifications.single().let { assertEquals(c.getString(R.string.alert_title), it.extras.getString("android.title")) }
        Alert.clear(c) // onServiceConnected
        assertEquals(0, nm.allNotifications.size)
        Alert.check(c, enabled = true, running = true)
        assertEquals(0, nm.allNotifications.size)
        Alert.check(c, enabled = true, running = false) // breaks again
        assertEquals(1, nm.allNotifications.size)
    }

    /** 1b. Repair: off and on without touching other services, only with the permission, never a service the person switched off, and finished after a kill halfway. */
    @Test fun repairSwitchesOnlyAStuckServiceOffAndOn() {
        val list = android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        fun read() = android.provider.Settings.Secure.getString(c.contentResolver, list)
        fun write(v: String) = android.provider.Settings.Secure.putString(c.contentResolver, list, v)
        val own = "app.grabador/app.grabador.GrabadorService"
        write("other.app/.Reader:app.grabador/.GrabadorService")
        assertFalse(Repair.run(c, 0)) // no permission
        assertEquals("other.app/.Reader:app.grabador/.GrabadorService", read())
        shadowOf(c as Application).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        assertTrue(Repair.run(c, 0))
        assertEquals("other.app/.Reader:$own", read())
        assertFalse(Prefs(c).repairing)
        write("other.app/.Reader")
        assertFalse(Repair.run(c, 0)) // switched off by the person
        assertEquals("other.app/.Reader", read())
        Prefs(c).repairing = true // killed between off and on
        assertTrue(Repair.run(c, 0))
        assertEquals("other.app/.Reader:$own", read())
        write("other.app/.Reader")
        Prefs(c).repairing = true // killed halfway, then the person switched it on, it ran, and they switched it off
        org.robolectric.Robolectric.buildService(GrabadorService::class.java).create().get().let { s ->
            android.accessibilityservice.AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(s)
            assertFalse(Prefs(c).repairing)
            s.onDestroy()
        }
        assertFalse(Repair.run(c, 0))
        assertEquals("other.app/.Reader", read())
        write("other.app/.Reader:$own")
        Prefs(c).repairing = true // killed halfway, then switched on by the person: the app start leaves it alone
        Repair.resume(c)
        assertFalse(Prefs(c).repairing)
        assertEquals("other.app/.Reader:$own", read())
    }

    /** 2. Backup waiting over a day, or receiver unreachable with the network up (VPN down). */
    @Test fun backupRedStates() {
        val now = 100 * day
        val fresh = listOf(Up.Done to now - 5 * day, Up.Pending to now - 3600_000)
        assertEquals(ServerKind.Pending, serverState(true, true, "ok", fresh, now).kind)
        val stale = serverState(true, true, "ok", listOf(Up.Pending to now - day - 1), now)
        assertEquals(ServerKind.Stale, stale.kind); assertFalse(stale.silent)
        assertEquals(ServerKind.Offline, serverState(true, false, "offline", listOf(Up.Pending to now - 2 * day), now).kind) // no network: that, not the age of the copy
        val down = serverState(true, true, "offline", fresh, now)
        assertEquals(ServerKind.Unreachable, down.kind); assertTrue(down.silent)
        assertEquals(ServerKind.Offline, serverState(true, false, "offline", fresh, now).kind)
        assertTrue(serverState(true, true, "offline", listOf(Up.Pending to now - 2 * day), now).silent) // a day without an answer while online: what the main screen tells
        assertEquals(ServerKind.Ok, serverState(true, false, "offline", listOf(Up.Done to 0L), now).kind)
    }

    /** 6. Bluetooth or earpiece: only calls on the earpiece count, never a manual recording. */
    @Test fun earpieceMarksOnlyCalls() {
        assertTrue(earpieceSample("entrante", AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        assertFalse(earpieceSample("manual", AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        assertFalse(earpieceSample("saliente", AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertFalse(earpieceSample(null, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
    }
}
