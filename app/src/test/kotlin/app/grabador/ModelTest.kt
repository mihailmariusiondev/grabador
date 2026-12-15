package app.grabador

import app.grabador.ui.Fix
import app.grabador.ui.ServerKind
import app.grabador.ui.Up
import app.grabador.ui.callsFix
import app.grabador.ui.formatNumber
import app.grabador.ui.kindRes
import app.grabador.ui.lasted
import app.grabador.ui.timeSpan
import app.grabador.ui.parseName
import app.grabador.ui.previewOf
import app.grabador.ui.serverState
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelTest {
    @Test fun startEndAndLengthInWords() {
        val at = java.time.LocalDateTime.of(2026, 12, 7, 12, 7, 50)
        assertEquals("12:07–12:40", timeSpan(at, 1_944_439)); assertEquals("12:07", timeSpan(at, 0)); assertEquals("23:59–00:01", timeSpan(at.withHour(23).withMinute(59), 120_000))
        assertEquals("45 s", lasted(45_900)); assertEquals("32 min", lasted(1_944_439)); assertEquals("1 h 5 min", lasted(3_900_000))
    }

    @Test fun previewFoldsWhitespaceAndCuts() {
        assertEquals("Hola, buenas tardes. Vale.", previewOf("  Hola, buenas\n tardes.\n\n\tVale.  "))
        assertNull(previewOf(" \n\t ")) // a transcript with no words has no preview
        assertEquals(200, previewOf("palabra ".repeat(100))!!.length)
        assertEquals("Aló? Aló? dumneavoastră", previewOf("[ 00:00 ] Aló? [ 00:02 ] Aló? [ 00:03 ] dumneavoastră")) // spaced stamps
        assertEquals("O persoană", previewOf("[00:00] [MUSIC] [00:08] O persoană")) // stamps and non-speech tags are not words
        assertNull(previewOf("[00:00] [MUSIC]"))
        assertEquals(R.string.unknown_rec, kindRes(null)) // a name the app did not write
        assertEquals(R.string.kind_in, kindRes("entrante"))
    }

    @Test fun namesFrom040And03x() {
        val a = parseName("2026-12-01_14-32-05_+34612345678_entrante", 0)
        assertEquals(LocalDateTime.of(2026, 12, 1, 14, 32, 5), a.at); assertEquals("entrante", a.kind); assertEquals("+34612345678", a.number)
        val m = parseName("2026-12-01_09-40-00_manual", 0)
        assertEquals("manual", m.kind); assertNull(m.number)
        assertNull(parseName("2026-12-01_09-40-00_desconocido_saliente", 0).number) // call log gave no number
        val old = parseName("2026-11-30_10-00-00_saliente_976123456", 0)
        assertEquals("saliente", old.kind); assertEquals("976123456", old.number)
        assertNull(parseName("something-else", 86_400).kind)
        val v6 = parseName("2026-12-01_14-32-05_+34612345678_entrante_0a1b2c3d4e5f", 0)
        assertEquals("entrante", v6.kind); assertEquals("+34612345678", v6.number)
        assertEquals("manual", parseName("2026-12-01_09-40-00_manual_0a1b2c3d4e5f", 0).kind)
        val voip = parseName("2026-12-01_09-40-00_WhatsApp_voip_0a1b2c3d4e5f", 0)
        assertEquals("voip", voip.kind); assertEquals("WhatsApp", voip.number)
        assertNull(parseName("2026-12-01_09-40-00_desconocido_voip_0a1b2c3d4e5f", 0).number) // an app this version does not know
        assertEquals(R.string.kind_voip, kindRes("voip"))
        val amb = parseName("2026-12-01_09-40-00_desconocido_llamada_0a1b2c3d4e5f", 0)
        assertEquals("llamada", amb.kind); assertNull(amb.number)
        assertEquals("346123456789", parseName("2026-11-30_10-00-00_saliente_346123456789", 0).number) // 0.3.x, 12 digits: not an id
        assertNull(parseName("2026-13-45_10-00-00_manual", 0).kind) // impossible date: fallback, no crash
    }

    @Test fun serverLine() {
        val ok = Up.Done to 0L; val wait = Up.Pending to 0L; val bad = Up.Failed("x") to 0L
        val now = 0L
        assertEquals(ServerKind.Unset, serverState(false, true, null, listOf(wait), now).kind)
        assertEquals(ServerKind.Ok, serverState(true, false, null, listOf(ok), now).kind)
        assertEquals(ServerKind.Offline, serverState(true, false, null, listOf(ok, wait, bad), now).kind)
        assertEquals(ServerKind.Token, serverState(true, true, "token", listOf(ok), now).kind)
        assertEquals(ServerKind.Failed, serverState(true, true, "error", listOf(ok, wait, bad), now).kind)
        assertEquals(1, serverState(true, true, "error", listOf(ok, wait, bad), now).n)
        assertEquals(ServerKind.Failed, serverState(true, true, "ok", listOf(Up.Conflict to 0L), now).kind)
        assertEquals(2, serverState(true, true, "ok", listOf(wait, wait), now).n)
    }

    @Test fun places() {
        assertEquals("Zaragoza · fijo", place("+34976123456"))
        assertEquals("Zaragoza · fijo", place("876123456"))
        assertEquals("Madrid · fijo", place("0034915555555"))
        assertEquals("Barcelona · fijo", place("932223344"))
        assertEquals("España · móvil", place("+34600001001"))
        assertEquals("España · móvil", place("712345678"))
        assertEquals("España · número especial", place("900123456"))
        assertEquals("Rumanía · móvil", place("+40700001001"))
        assertEquals("Rumanía · fijo", place("+40243123456"))
        assertEquals("Portugal", place("+351912345678"))
        assertEquals("Francia", place("0033612345678"))
        assertNull(place(null)); assertNull(place("123")); assertNull(place("+999123"))
    }

    @Test fun fixOrderAndNumber() {
        assertEquals(Fix.Accessibility, callsFix(false, false, false, false, false))
        assertEquals(Fix.Service, callsFix(true, false, true, true, true)) // enabled in Settings, not running
        assertEquals(Fix.Auto, callsFix(true, true, true, true, false))
        assertNull(callsFix(true, true, true, true, true))
        assertEquals("+34 612 345 678", formatNumber("+34612345678"))
        assertEquals("+40700001001", formatNumber("+40700001001"))
    }
}
