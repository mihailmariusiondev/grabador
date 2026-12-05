# Grabador

Grabador 1.11.0 is an Android app for recording calls and microphone audio, playing recordings and searching transcripts. The interface is in Spanish. Recordings stay on the device until you configure an optional receiver in the app.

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

The minimum Android version is 12. On first launch, and whenever a needed permission or the storage choice is missing, a three-step guide (**Puesta en marcha**) opens: permissions (one card per missing one, done ones collapse to a tick), where the recordings go (**Solo en este móvil** or **También en mi servidor**) and a final check. The guide can be closed and is reachable later from **Ajustes**. Phone state and call log permissions allow the app to label calls. The main screen also starts and stops manual recordings. Availability of the other side's audio depends on the device, Android version and audio routing.

## Server, transcription keys and configuration link

A fresh install has no server and no keys; recording, playback, local search and local deletion work without either. The main screen shows a card at the top while no server is connected (unless **Solo en este móvil** was chosen) or while the server refuses the password.

- **Servidor** (optional). The server is a status card: connected or the plain reason it is not, its address and the latest confirmed copy. **Cambiar** opens the only place with raw fields (address and password); a successful authenticated `GET /config` saves the server and the app then copies recordings and transcripts to it. **Desconectar** stops that and drops only the keys the server had handed out; it deletes no local file and no server copy, and remembers the choice "only on this phone". Only HTTPS addresses are accepted. **Pegar enlace de configuración** (in the guide and in Ajustes) reads the clipboard, accepts a message with the link inside it, shows the same confirmation as a tapped link, saves it and checks the connection.
- **Transcripción**. Audio is transcribed on the phone: Gemini first (any number of keys, rotated), Cloudflare Workers AI as reserve. Settings shows one line per engine ("4 claves del servidor") that opens to each key's masked form and status. Under **Avanzado** are the keys you typed, adding and removing them, and **Usar también las claves de mi servidor** (on by default). Server refreshes never overwrite or delete typed keys. Without any key, nothing is transcribed and the home screen says so.
- **Compartir configuración**. **Enviar enlace a otro móvil** builds a link `grabador://config#<data>` with the server address and password and hands it to the Android share sheet. When the phone holds typed keys a checkbox adds them; otherwise a note says the server supplies the keys. The data is base64url JSON with a version field, in the fragment. The link contains the password: send it only to yourself or someone you trust, and delete it from the chat afterwards. Opening or pasting the link shows what will be set (server host, number of keys, never the secrets) and merges it on **Guardar**: keys are added, a server of another address is refused while one is connected, nothing is wiped. Some chat apps do not make a custom-scheme link tappable: copy the message and use **Pegar enlace de configuración**.

You can play, share or delete individual recordings from their detail screen. When a server is configured, deletion waits for a verified copy of the audio and any current transcript. A recording being saved or transcribed cannot be deleted.

`server/receiver.py` is a standard library Python server that defaults to loopback. Configure it with [the environment example](server/config.example) and put it behind your own HTTPS reverse proxy. Use separate receiver storage and keep the bearer token and optional transcription credentials in the receiver's environment. The optional file `${XDG_CONFIG_HOME:-~/.config}/grabador/config` (one `KEY=VALUE` per line, `#` comments) may set `TRANSCRIBE_GEMINI_KEYS`: comma-separated names of environment variables that hold the keys. It never holds the keys themselves; the environment wins over the file. With provider credentials enabled, audio goes to the corresponding transcription provider. The receiver verifies uploads by SHA-256 and keeps prior versions of replacement transcripts.

Run the receiver contract tests with `python3 server/selftest.py`. They use synthetic inputs, a temporary directory and loopback. Android unit tests also cover the local receiver interface. The source and test history do not contain real recordings or transcripts.

## Development

Run `python3 scripts/command-inventory.py --check` to verify the generated Gradle task list. Run it without `--check` to regenerate the block. The [changelog](CHANGELOG.md) records the release configuration changes. See [SECURITY.md](SECURITY.md) for private vulnerability reporting.

App and receiver code are available under the [MIT license](LICENSE). The bundled [Newsreader](licenses/Newsreader-OFL.txt) and [Public Sans](licenses/PublicSans-OFL.txt) fonts use the SIL Open Font License.
