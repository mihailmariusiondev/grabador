# Grabador

Grabador 1.10.0 is an Android app for recording calls and microphone audio, playing recordings and searching transcripts. The interface is in Spanish. Recordings stay on the device until you configure an optional receiver in the app.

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

## Server, transcription keys and configuration link

Open **Ajustes**. A fresh install has no server and no keys; recording, playback, local search and local deletion work without either.

- **Servidor** (optional). Enter your receiver's HTTPS address (**Dirección**) and its bearer token (**Contraseña**), then **Probar conexión**. The app does an authenticated `GET /config` and shows ✅ or ❌ with the reason (no connection, wrong password, not a receiver). Only a successful test saves the server, and the app then copies recordings and transcripts to it. **Quitar servidor** stops that and drops only the keys the server had handed out; it deletes no local file and no server copy. Only HTTPS addresses are accepted.
- **Transcripción**. Audio is transcribed on the phone with your own keys: Gemini first (any number of keys, rotated), Cloudflare Workers AI as plan B (account id and token, within its free daily share). Add or remove keys here; each shows its status from the app's own records (funciona, cupo agotado hasta HH:MM, rechazada y se reintenta mañana, sin probar) and only a masked form such as `AIza…x3Fq`. With a server configured, **Usar las claves del servidor** (on by default) adds the keys its `/config` serves to the ones you typed. Server refreshes never overwrite or delete typed keys. Without any key, nothing is transcribed and the home screen says so.
- **Configuración**. **Compartir configuración** builds a link `grabador://config#<data>` with the server address and password and, if you choose, your typed keys, and hands it to the Android share sheet. The data is base64url JSON with a version field, in the fragment. The link contains passwords: send it only to yourself or someone you trust, and delete it from the chat afterwards. Opening the link in Grabador on another phone, or after a reinstall, shows what will be set (server host, number of keys, never the secrets) and merges it on **Guardar**: keys are added, a server replaces the current one, nothing is wiped. Some chat apps do not make a custom-scheme link tappable.

You can play, share or delete individual recordings from their detail screen. When a server is configured, deletion waits for a verified copy of the audio and any current transcript. A recording being saved or transcribed cannot be deleted.

`server/receiver.py` is a standard library Python server that defaults to loopback. Configure it with [the environment example](server/config.example) and put it behind your own HTTPS reverse proxy. Use separate receiver storage and keep the bearer token and optional transcription credentials in the receiver's environment. The optional file `${XDG_CONFIG_HOME:-~/.config}/grabador/config` (one `KEY=VALUE` per line, `#` comments) may set `TRANSCRIBE_GEMINI_KEYS`: comma-separated names of environment variables that hold the keys. It never holds the keys themselves; the environment wins over the file. With provider credentials enabled, audio goes to the corresponding transcription provider. The receiver verifies uploads by SHA-256 and keeps prior versions of replacement transcripts.

Run the receiver contract tests with `python3 server/selftest.py`. They use synthetic inputs, a temporary directory and loopback. Android unit tests also cover the local receiver interface. The source and test history do not contain real recordings or transcripts.

## Development

Run `python3 scripts/command-inventory.py --check` to verify the generated Gradle task list. Run it without `--check` to regenerate the block. The [changelog](CHANGELOG.md) records the release configuration changes. See [SECURITY.md](SECURITY.md) for private vulnerability reporting.

App and receiver code are available under the [MIT license](LICENSE). The bundled [Newsreader](licenses/Newsreader-OFL.txt) and [Public Sans](licenses/PublicSans-OFL.txt) fonts use the SIL Open Font License.
