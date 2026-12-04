# Grabador

This Kotlin Android app records and plays audio. The optional Python receiver stores copies for devices that explicitly opt in.

- App code and resources are under `app/src/main`, unit tests under `app/src/test`, and the receiver under `server/`.
- Run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` and `python3 server/selftest.py`.
- Never commit personal data, recordings, transcripts, device identifiers, tokens or local configuration. Use synthetic fixtures. Server settings come from environment variables or private files under `$XDG_CONFIG_HOME`. Devices are configured through the app.
