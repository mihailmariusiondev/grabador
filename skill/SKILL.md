---
name: grabador-android
description: Build and verify Grabador, its offline tests and optional Python receiver.
---

From a checkout with the Android SDK and JDK configured, run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`. Run `python3 server/selftest.py` for the synthetic loopback receiver tests. Use `python3 scripts/command-inventory.py --check` to validate the README task list.

The server starts unconfigured. The guide **Puesta en marcha** (first launch, or **Ajustes → Abrir la guía**) connects your own HTTPS server with a pasted configuration link or a typed address and password; transcription keys of your own go under **Ajustes → Transcripción → Avanzado**, and **Compartir configuración** moves the setup to another phone. Keep recordings, transcripts, credentials and receiver settings outside Git.
