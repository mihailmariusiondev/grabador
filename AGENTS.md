# Grabador

This Kotlin Android app records and plays audio. The phone records and transcribes by itself; the optional Python receiver stores copies (audio, text, log) for devices that explicitly opt in.

- App code and resources are under `app/src/main`, unit tests under `app/src/test`, and the receiver under `server/`.
- Run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` and `python3 server/selftest.py`.
- Never commit personal data, recordings, transcripts, device identifiers, tokens or local configuration. Use synthetic fixtures. Server settings come from environment variables or private files under `$XDG_CONFIG_HOME`. Devices are configured through the app.
- To run the real pre-publish check, wire `server/e2e.py` into a pre-push hook: one real upload (audio and text, HEAD confirms the stored sha) against a running receiver. `GRABADOR_E2E=0` is the skip convention for such a hook. Never run it on a schedule.
