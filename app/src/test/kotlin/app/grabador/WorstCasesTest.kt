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
        assertEquals(ServerKind.Stale, serverState(true, false, "offline", listOf(Up.Pending to now - 2 * day), now).kind) // even with no network
        val down = serverState(true, true, "offline", fresh, now)
        assertEquals(ServerKind.Unreachable, down.kind); assertTrue(down.silent)
        assertEquals(ServerKind.Offline, serverState(true, false, "offline", fresh, now).kind)
        assertTrue(serverState(true, true, "offline", listOf(Up.Pending to now - 2 * day), now).silent) // a day without an answer while online: what the main screen tells
        assertEquals(ServerKind.Ok, serverState(true, false, "offline", listOf(Up.Done to 0L), now).kind)
    }

    /** 3. The day's limit: the next try is just after it renews. */
    @Test fun theNextTryAfterTheDaysLimit() {
        assertTrue(untilNextUtcDay(java.time.Instant.parse("2026-12-01T23:00:00Z").toEpochMilli()) in 60 * 60_000L..66 * 60_000L)
    }

    /** 6. Bluetooth or earpiece: only calls on the earpiece count, never a manual recording. */
    @Test fun earpieceMarksOnlyCalls() {
        assertTrue(earpieceSample("entrante", AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        assertFalse(earpieceSample("manual", AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        assertFalse(earpieceSample("saliente", AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertFalse(earpieceSample(null, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        assertEquals(8, (EARPIECE_MARK_MS / 2000 + 1).toInt()) // 8 samples of 2 s = a quick switch to speaker is not marked
    }

    /** 12. Update over 0.6.0: same receipts, keys survive, and the key list parses as it was written. */
    @Test fun updateKeepsStateAndKeys() {
        val p = Prefs(c)
        p.geminiKeys = listOf("AIza" + "a".repeat(35), "AIza" + "b".repeat(35))
        assertEquals(listOf("AIza" + "a".repeat(35), "AIza" + "b".repeat(35)), Prefs(c).geminiKeys)
        val up = Uploads(c)
        up["0a1b2c3d4e5f"] = receipt("a".repeat(64), "https://receiver.example.invalid") // what 0.6.0 stored for an uploaded audio
        assertEquals("a".repeat(64), confirmed(up["0a1b2c3d4e5f"], "https://receiver.example.invalid"))
        assertEquals(null, up[Uploads.TEXT + "0a1b2c3d4e5f"]) // its text is a separate copy, still to do
    }
}
