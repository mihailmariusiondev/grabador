---
name: grabador-android
description: Build and verify Grabador, its offline tests and optional Python receiver.
---

From a checkout with the Android SDK and JDK configured, run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`. Run `python3 server/selftest.py` for the synthetic loopback receiver tests. Use `python3 scripts/command-inventory.py --check` to validate the README task list.

The phone has the person's settings (call recording, languages, where the recordings go, own transcription keys); the server has its owner's (passwords, an optional transcription command). The guide **Puesta en marcha** (first launch, or **Ajustes → Abrir la guía**) connects your own HTTPS server with a pasted configuration link or a typed address and password, or keeps everything on the phone with a key of your own; `python3 server/receiver.py add-phone <label> --url https://...` makes a phone's link. Keep recordings, transcripts, credentials and receiver settings outside Git.
