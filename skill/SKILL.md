---
name: grabador-android
description: Build and verify Grabador, its offline tests and optional Python receiver.
---

From a checkout with the Android SDK and JDK configured, run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`. Run `python3 server/selftest.py` for the synthetic loopback receiver tests.

Transcription is Gemini only on the phone: one model at a time per recording (hydrogen, then 3.6, then 3.8), the whole recording in one request up to an hour, 30-minute pieces on the same model beyond that; Whisper never runs on its own; a finished piece is never asked again, so a long text may hold pieces of two models.

The phone does everything (call recording, languages, its own transcription keys, search, an app log it can share); an optional server receives copies of the audio, the texts and the log (and may hand back a provisional text of a recording while the phone's own is being made), and its owner decides the passwords. The guide **Puesta en marcha** (first launch, or **Ajustes → Abrir la guía**) takes a key typed or from a configuration link; a server is connected in **Ajustes → Sincronizar con un servidor** with a pasted link or a typed address and password. `python3 server/receiver.py add-phone <label> --url https://...` makes a phone's link. Keep recordings, transcripts, credentials and receiver settings outside Git.
