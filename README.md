# Grabador

Grabador 1.9.2 is an Android app for recording calls and microphone audio, playing recordings and searching transcripts. The interface is in Spanish. Recordings stay on the device until you configure an optional receiver in the app.

## Build

Use JDK 17 or newer, the Android SDK with platform 36, and Python 3 for the local receiver tests. Set `ANDROID_HOME` to the SDK directory.

```sh
./gradlew :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. On a fresh machine, Gradle downloads the wrapper and dependencies. Use `--offline` once they are cached.

<!-- gradle-tasks:start -->
- `./gradlew :app:assembleDebug` — Assembles main output for variant debug
- `./gradlew :app:testDebugUnitTest` — Run unit tests for the debug build.
- `./gradlew :app:lintDebug` — Print text output from the corresponding lint report task
<!-- gradle-tasks:end -->

## Recording on Android

The minimum Android version is 12. In **Ajustes**, grant microphone access and enable the accessibility service for automatic recording when Android allows it. Phone state and call log permissions allow the app to label calls. The main screen also starts and stops manual recordings. Availability of the other side's audio depends on the device, Android version and audio routing.

Recording, playback, search of existing text and local deletion work with backup disabled. You can play, share or delete individual recordings from their detail screen. When backup is configured, deletion waits for a verified copy of the audio and any current transcript. A recording being saved or transcribed cannot be deleted.

## Optional backup

In **Ajustes → Copia de seguridad (servidor) → Configurar copia**, enter your receiver's HTTPS origin and its bearer token. A fresh install has no server or token. The app copies recordings and transcripts after saving the configuration. Select **Desactivar copia** to stop backup. This clears the connection and provider credentials from the app. It does not delete local files or server copies. Existing HTTPS settings remain valid. Legacy HTTP settings require a new HTTPS address.

`server/receiver.py` is a standard library Python server that defaults to loopback. Configure it with [the environment example](server/config.example) and put it behind your own HTTPS reverse proxy. Use separate receiver storage and keep the bearer token and optional transcription credentials in the receiver's environment. The optional file `${XDG_CONFIG_HOME:-~/.config}/grabador/config` (one `KEY=VALUE` per line, `#` comments) may set `TRANSCRIBE_GEMINI_KEYS` and `TRANSCRIBE_GROQ_KEYS`: comma-separated names of environment variables that hold the keys. It never holds the keys themselves; the environment wins over the file. With provider credentials enabled, audio goes to the corresponding transcription provider. The receiver verifies uploads by SHA-256 and keeps prior versions of replacement transcripts.

Run the receiver contract tests with `python3 server/selftest.py`. They use synthetic inputs, a temporary directory and loopback. Android unit tests also cover the local receiver interface. The source and test history do not contain real recordings or transcripts.

## Development

Run `python3 scripts/command-inventory.py --check` to verify the generated Gradle task list. Run it without `--check` to regenerate the block. The [changelog](CHANGELOG.md) records the release configuration changes. See [SECURITY.md](SECURITY.md) for private vulnerability reporting.

App and receiver code are available under the [MIT license](LICENSE). The bundled [Newsreader](licenses/Newsreader-OFL.txt) and [Public Sans](licenses/PublicSans-OFL.txt) fonts use the SIL Open Font License.
