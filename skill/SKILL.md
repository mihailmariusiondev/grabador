---
name: grabador-android
description: Build and verify Grabador, its offline tests and optional Python receiver.
---

From a checkout with the Android SDK and JDK configured, run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`. Run `python3 server/selftest.py` for the synthetic loopback receiver tests. Use `python3 scripts/command-inventory.py --check` to validate the README task list.

The server starts unconfigured. Set your own HTTPS receiver and password in **Ajustes → Servidor**, your transcription keys in **Ajustes → Transcripción**, and move both to another phone with **Compartir configuración**. Keep recordings, transcripts, credentials and receiver settings outside Git.
