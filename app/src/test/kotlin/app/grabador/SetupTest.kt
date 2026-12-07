package app.grabador

import android.content.Context
import android.media.AudioDeviceInfo
import androidx.test.core.app.ApplicationProvider
import app.grabador.ui.Issue
import app.grabador.ui.Perms
import app.grabador.ui.Server
import app.grabador.ui.ServerKind
import app.grabador.ui.issue
import app.grabador.ui.needsSetup
import app.grabador.ui.peakText
import app.grabador.ui.providerName
import app.grabador.ui.sizeText
import app.grabador.ui.Engines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SetupTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val token = "ab12cd34".repeat(4)

    @Test fun onlyAnHttpsOriginAndPlainTokenEnableBackup() {
        val ok = backupConfig("  HTTPS://receiver.example.invalid:8443/  ", "  $token  ")!!
        assertEquals("https://receiver.example.invalid:8443", ok.url)
        assertEquals(token, ok.token)
        assertEquals("ab+cd/ef=gh~12ab", backupConfig(ok.url, "ab+cd/ef=gh~12ab")!!.token)
        for (address in listOf(
            null, "", "http://receiver.example.invalid", "https://receiver.example.invalid/backup",
            "https://receiver.example.invalid?q=1", "https://receiver.example.invalid/#fragment",
            "https://user@receiver.example.invalid", "https://receiver.example.invalid:65536",
        )) assertNull(address, backupConfig(address, token))
        assertNull(backupConfig(ok.url, ""))
        assertNull(backupConfig(ok.url, "token with spaces"))
    }

    @Test fun aReceiverIsRecognisedFromItsConfigAnswerAndChangingTheServerForgetsTheOldOne() {
        assertTrue(Setup.isReceiver("""{"transcribes":true}""")); assertTrue(Setup.isReceiver("""{"transcribes":false,"x":1}""")) // whether it transcribes is its owner's business, not the phone's
        assertTrue(!Setup.isReceiver("not json")); assertTrue(!Setup.isReceiver("[1]")); assertTrue(!Setup.isReceiver("{}")); assertTrue(!Setup.isReceiver("""{"gemini_keys":["k"]}"""))
        val p = Prefs(c)
        val a = backupConfig("https://first.example.invalid", token)!!
        val b = backupConfig("https://second.example.invalid", token)!!
        assertNull(p.backup)
        p.configureBackup(a); assertEquals(a, Prefs(c).backup)
        p.configureBackup(b); assertEquals(b, Prefs(c).backup)
        p.configureBackup(null); assertNull(Prefs(c).backup)
    }

    private fun old() = c.getSharedPreferences("grabador", Context.MODE_PRIVATE)

    @Test fun aPhoneFrom1110WithAServerKeepsItAsTheSyncTargetAndDropsWhatTheServerGave() {
        old().edit().remove("v").putString("url", "https://first.example.invalid").putString("token", token) // the Application has already started the preferences: an old phone has no version marker
            .putString("gemini", "server-gemini-key").putString("cf", "srvacc srvtok").putInt("retx_daily", 150).putBoolean("server_keys", false)
            .putString("mgemini", "AIza" + "a".repeat(35)).putString("mcf", "0123456789abcdef0123456789abcdef " + "t".repeat(40)).putString("bubble", "calls").apply()
        val p = Prefs(c)
        assertEquals(backupConfig("https://first.example.invalid", token), p.backup) // the server stays
        for (gone in listOf("gemini", "cf", "retx_daily", "server_keys", "storage", "server_tx")) assertTrue(gone, !old().contains(gone)) // what it handed out and the old choice are dropped
        assertEquals(listOf("AIza" + "a".repeat(35)), p.geminiKeys); assertEquals(1, p.cfKeys.size) // the typed ones are what the phone transcribes with
        assertEquals("calls", p.bubble); assertEquals(3, old().getInt("v", 0))
    }

    @Test fun aPhoneFrom1130InServerModeStaysConnectedAndTranscribesLocally() {
        old().edit().putInt("v", 2).putString("url", "https://first.example.invalid").putString("token", token).putString("storage", "server").putBoolean("server_tx", true).apply()
        val p = Prefs(c)
        assertEquals(backupConfig("https://first.example.invalid", token), p.backup) // still where copies go
        assertTrue(!old().contains("storage") && !old().contains("server_tx"))
        assertEquals(3, old().getInt("v", 0))
        // no keys yet: the guide asks for them (typed or from a link), and the status line says so; nothing waits for the server
        assertTrue(needsSetup(Perms(true, true, true, true, true, true, true), p.geminiKeys.size + p.cfKeys.size))
        assertEquals(Issue.NoKeys, issue(null, Engines(0, 0), Server(ServerKind.Ok), false))
        addKey(p, "AIza" + "c".repeat(35))
        assertEquals(listOf("AIza" + "c".repeat(35)), Prefs(c).geminiKeys)
        assertNull(issue(null, Engines(1, 0), Server(ServerKind.Ok), false))
    }

    @Test fun aPhoneFrom1110WithoutAServerKeepsItsKeys() {
        old().edit().remove("v").putString("storage", "local").putString("mgemini", "AIza" + "b".repeat(35)).putString("gemini", "stale").apply()
        val p = Prefs(c)
        assertNull(p.backup); assertEquals(listOf("AIza" + "b".repeat(35)), p.geminiKeys); assertTrue(!old().contains("gemini")); assertTrue(!old().contains("storage"))
    }

    @Test fun theLanguagesDefaultToThePhoneAndAreKeptValid() {
        val p = Prefs(c)
        assertEquals(listOf("en"), p.languages) // Robolectric's locale is en-US: the language of the phone
        p.languages = listOf("es", "ro")
        assertEquals(listOf("es", "ro"), Prefs(c).languages)
        p.languages = listOf("ES", "es", " ro ", "xx-yy", "", "1x", "ca", "en", "fr", "de") // case, repeats, junk, and at most five
        assertEquals(listOf("es", "ro", "ca", "en", "fr"), p.languages)
        p.languages = emptyList(); assertEquals(listOf("en"), p.languages) // never none
        assertEquals("es", phoneLanguage(java.util.Locale("es", "ES"))); assertEquals("ro", phoneLanguage(java.util.Locale("ro"))); assertEquals("es", phoneLanguage(java.util.Locale.ROOT))
    }

    @Test fun languagesAreNamedInSpanishByThePhoneAndSentAsACodeList() {
        assertEquals("Español", languageName("es")); assertEquals("Rumano", languageName("ro")); assertEquals("Catalán", languageName("ca")); assertEquals("xx", languageName("xx"))
        assertEquals("Español, Rumano", languagesText(listOf("es", "ro")))
        assertEquals("es,ro", languagesHeader(listOf("es", "ro")))
        assertTrue(LANGUAGE_CHOICES.size >= 30 && LANGUAGE_CHOICES.all { Regex("[a-z]{2,3}").matches(it) } && LANGUAGE_CHOICES.toSet().size == LANGUAGE_CHOICES.size)
        assertEquals("Spanish", languageName("es", java.util.Locale.ENGLISH))
        assertTrue(geminiPrompt(listOf("es", "ro")).endsWith("The speakers use Spanish and Romanian, possibly mixed in the same sentence."))
    }

    @Test fun deviceNamesAreSafeReadableAndUnique() {
        assertEquals("Redmi-Note-13-Pro-a1b2c3", deviceName("Redmi Note 13 Pro+", "a1b2c3"))
        assertEquals("phone-a1b2c3", deviceName("", "a1b2c3")); assertEquals("phone-a1b2c3", deviceName(null, "a1b2c3")); assertEquals("phone-a1b2c3", deviceName("../../", "a1b2c3"))
        assertEquals("phone-a1b2c3", deviceName("日本語", "a1b2c3"))
        assertTrue(deviceName("x".repeat(500), "a1b2c3").length <= 64)
        val re = Regex("^[A-Za-z0-9._-]{1,64}$")
        for (m in listOf("Pixel 9", "SM-S918B", "a/b\\c", "..", ".", "audio", "a\u0000b", "Ünïcödé", "  ", "a--b")) {
            val n = deviceName(m, "a1b2c3")
            assertTrue(n, re.matches(n) && n !in setOf(".", "..", "audio", "texto", "incoming", "state", "parts"))
        }
        assertTrue(deviceName("Pixel 9", "a1b2c3") != deviceName("Pixel 9", "d4e5f6")) // two phones of one model
    }

    @Test fun installIdIsStableAndBackupStartsDisabled() {
        val p = Prefs(c)
        assertEquals(p.device, Prefs(c).device)
        assertTrue(p.device, Regex("robolectric-[0-9a-f]{6}").matches(p.device))
        assertNull(p.backup)
    }

    @Test fun theServerFolderSurvivesAReinstall() {
        val cr = c.contentResolver
        android.provider.Settings.Secure.putString(cr, android.provider.Settings.Secure.ANDROID_ID, "fictional-device-1")
        val before = Prefs(c).device
        c.getSharedPreferences("grabador", Context.MODE_PRIVATE).edit().clear().apply() // an uninstall wipes the preferences, not ANDROID_ID
        assertEquals(before, Prefs(c).device)
        android.provider.Settings.Secure.putString(cr, android.provider.Settings.Secure.ANDROID_ID, "fictional-device-2") // another phone of the same model
        assertTrue(before != Prefs(c).device)
    }

    @Test fun theMicrophoneFollowsTheHeadsetTheCallIsOn() {
        val mic = AudioDeviceInfo.TYPE_BUILTIN_MIC to ""
        val bt1 = AudioDeviceInfo.TYPE_BLUETOOTH_SCO to "AA:01"; val bt2 = AudioDeviceInfo.TYPE_BLUETOOTH_SCO to "BB:02"
        val wired = AudioDeviceInfo.TYPE_WIRED_HEADSET to ""; val usb = AudioDeviceInfo.TYPE_USB_HEADSET to "card=1"
        val all = listOf(mic, bt1, bt2, wired, usb)
        assertEquals(2, pickInput(bt2, all)) // two headsets connected: the one the call uses
        assertEquals(1, pickInput(AudioDeviceInfo.TYPE_BLUETOOTH_SCO to "CC:03", all)) // address unknown: any of that type
        assertEquals(3, pickInput(wired, all)); assertEquals(4, pickInput(usb, all))
        assertNull(pickInput(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE to "", all)) // earpiece and speaker: the phone's microphone
        assertNull(pickInput(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER to "", all))
        assertNull(pickInput(AudioDeviceInfo.TYPE_HEARING_AID to "x", all)) // no such input exists
        assertNull(pickInput(AudioDeviceInfo.TYPE_BLE_HEADSET to "x", listOf(mic, bt1))) // the headset has no input of its own type
        assertNull(pickInput(null, all)); assertNull(pickInput(bt1, emptyList()))
        assertEquals("mic", routeLabel(AudioDeviceInfo.TYPE_BUILTIN_MIC))
    }

    @Test fun anOldTokenAloneCannotSelectAReceiver() {
        val settings = c.getSharedPreferences("grabador", Context.MODE_PRIVATE)
        settings.edit().putString("token", token).apply()
        assertNull(Prefs(c).backup)
        settings.edit().putString("url", "http://receiver.example.invalid").apply()
        assertNull(Prefs(c).backup)
        settings.edit().putString("url", "https://receiver.example.invalid").apply()
        assertEquals(backupConfig("https://receiver.example.invalid", token), Prefs(c).backup)
    }

    @Test fun receiptsCarryTheirTimeAndOldOnesStillCount() {
        val sha = "b".repeat(64); val url = "https://s.example"
        val r = receipt(sha, url, 1_700_000_000_000)
        assertEquals(sha, confirmed(r, url)); assertEquals(1_700_000_000_000, confirmedAt(r, url))
        assertEquals(sha, confirmed(receipt(sha, url), url)); assertNull(confirmedAt(receipt(sha, url), url))
        assertNull(confirmed(r, "https://other.example")); assertNull(confirmedAt(r, "https://other.example"))
        assertNull(confirmed("ok:$sha $url 1 2", url))
    }

    @Test fun factsAndTranscriptionInfoRoundTrip() {
        val f = Facts(c)
        f.put("0a1b2c3d4e5f", Fact(SOURCE_NAME, "direct"))
        f.update("0a1b2c3d4e5f") { it.copy(route = "earpiece,speaker", peak = 1234, input = "bt,mic") }
        f.update("nope") { it.copy(route = "x") } // nothing to update: no entry appears
        assertEquals(Fact("VOICE_RECOGNITION", "direct", "earpiece,speaker", 1234, "bt,mic"), f["0a1b2c3d4e5f"]); assertNull(f["nope"])
        f.forget("0a1b2c3d4e5f"); assertNull(f["0a1b2c3d4e5f"])
        val t = TxInfos(c)
        t["k"] = TxInfo(listOf("cloudflare:@cf/openai/whisper-large-v3-turbo", "groq:whisper-large-v3-turbo"), "es", 5L)
        assertEquals(listOf("cloudflare:@cf/openai/whisper-large-v3-turbo", "groq:whisper-large-v3-turbo"), t["k"]!!.used); assertEquals("es", t["k"]!!.lang)
        t["n"] = TxInfo(listOf("groq:m"), null, 6L); assertNull(t["n"]!!.lang)
        assertEquals("Cloudflare Workers AI (@cf/openai/whisper-large-v3-turbo)", providerName("cloudflare:@cf/openai/whisper-large-v3-turbo"))
        assertEquals("Groq (whisper-large-v3-turbo)", providerName("groq:whisper-large-v3-turbo"))
        assertEquals("Gemini 3.5 Flash Lite", providerName("gemini:gemini-3.5-flash-lite")); assertEquals("Gemini 3.8 Flash", providerName("gemini:gemini-3.8-flash")); assertEquals("Gemini", providerName("gemini:")); assertEquals("transcrito por tu servidor", providerName("server:"))
        assertTrue(providerName("restored:server").startsWith("texto recuperado"))
    }

    @Test fun routesAndTexts() {
        assertEquals("speaker", routeLabel(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)); assertEquals("earpiece", routeLabel(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        assertEquals("bt", routeLabel(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)); assertEquals("bt", routeLabel(AudioDeviceInfo.TYPE_BLE_HEADSET))
        assertEquals("wired", routeLabel(AudioDeviceInfo.TYPE_WIRED_HEADSET)); assertEquals("other", routeLabel(AudioDeviceInfo.TYPE_TELEPHONY)); assertNull(routeLabel(null))
        assertEquals("1.5 MB", sizeText(1_500_000)); assertEquals("12 KB", sizeText(12_345)); assertEquals("1 KB", sizeText(10))
        assertEquals("0 dBFS", peakText(32768)); assertEquals("-6 dBFS", peakText(16384)); assertEquals("silencio digital", peakText(0)); assertNull(peakText(-1))
    }
}
