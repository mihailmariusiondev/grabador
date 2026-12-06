# Grabador

Grabador 1.13.0 is an Android app for recording calls and microphone audio, playing recordings and searching transcripts. The interface is in Spanish and anyone can use it with their own settings. Recordings stay on the device until you connect an optional server in the app.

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

The minimum Android version is 12. On first launch, and whenever a needed permission or the storage choice is missing, a guide (**Puesta en marcha**) opens: permissions (one card per missing one), the languages of your calls, where the recordings go (**Solo en este móvil** or **En un servidor**) and a final check. The guide can be closed and is reachable later from **Ajustes**. Phone state and call log permissions allow the app to label calls. The main screen starts and stops manual recordings, searches the transcripts, lists the recordings and has one status line: **Todo funciona**, or the one problem with the one button that fixes it.

## Each person's settings, the server owner's settings

What belongs to the person lives on the phone; what belongs to whoever runs the server lives on the server.

**Ajustes** (no hidden parts, no advanced section): **Grabar llamadas automáticamente**, **Burbuja**, **Idiomas de tus llamadas**, **Dónde se guardan**, **Claves de transcripción**, **Compartir configuración** and **Pegar configuración**, and **Permisos** (one line, **Todo concedido**, or only the missing ones).

- **Idiomas de tus llamadas**: one to five languages, by default the phone's own, shown by name ("Español, Rumano"). They are told to Gemini ("The speakers use Spanish and Romanian, possibly mixed in the same sentence.", which stops invented text and garbled mixed phrases) and sent with each audio to the server (`X-Languages: es,ro`). No language is built into the app.
- **Solo en este móvil**: the phone transcribes with keys the person pastes in the app. **Añadir clave** accepts a Gemini key (`AIza…`, free at aistudio.google.com/apikey) or a Cloudflare Workers AI account as `<account id>:<access key>`; the provider is recognised from the format, and each key shows *funciona*, *vuelve a las 09:00* (limit reached) or *rechazada*. The models are tried in this order: `gemini-3.8-flash`, `gemini-3.6-flash`, `gemini-3-flash`, `gemini-4-hydrogen`, `gemini-3.5-flash-lite`, `gemini-3.1-flash-lite`, then Cloudflare Whisper when configured. Gemini's free tier counts per project and per model (20 requests a day for the first four, 500 for the two lite ones, reset at midnight Pacific), so the phone remembers a cooldown per key and model, kept across restarts; a daily limit on one model never cools the key for the others. Requests to one key and model start 12 s apart on the four 5-a-minute models and 4 s apart on the two lite ones (15 a minute). Re-transcribing old texts uses only the two lite models.
- **En un servidor**: address and password only. The phone uploads each audio (and its languages), then fetches the text the server made with `GET /texto/<name>.txt`, proving it holds the audio; right after an upload it asks with `X-Wait: 55` (under the minute Android guarantees an expedited job and the 100 s a Cloudflare proxy allows before a response starts) and the server holds the request until the text exists (a text shows up seconds after the server finishes), asks again at once while the upload is less than 20 minutes old (a minute later when the server answered 404 at once), and after that on its next passes (the 15-minute watch and the backup pass after an upload) until it has the text, and indexes it for search. The phone never receives keys and does not transcribe itself. **Conectado a <host>** with **Cambiar** shows the connection; choosing **Solo en este móvil** again disconnects after a confirmation (nothing is deleted on the phone or the server).
- **Compartir configuración** sends a link `grabador://config#<data>` through Android's share sheet: with a server it carries the server address and password, on the phone alone the pasted keys. **Pegar configuración** reads the clipboard (also a chat message with the link inside), shows what it will set (server host, key masks, never the secrets) and saves on **Guardar**. A link with a server of another address is refused while a server is connected, and the password never goes to another host. Some chat apps do not make a custom-scheme link tappable: copy the message and paste it.

Updating from 1.11.0: a phone with a configured server becomes **En un servidor**; the keys that server had handed out are dropped (the keys you typed are kept for **Solo en este móvil**); recordings, texts and backup receipts are untouched.

You can play, share or delete individual recordings from their detail screen. When a server is configured, deletion waits for a verified copy of the audio and any current transcript. A recording being saved or transcribed cannot be deleted.

## Server

`server/receiver.py` is a standard library Python server that defaults to loopback. Configure it with [the environment example](server/config.example) and put it behind your own HTTPS reverse proxy. Use separate receiver storage. It stores a copy of every recording and text per phone folder (verified by SHA-256, never replaced, never deleted; replaced texts keep their earlier versions), and it never hands out keys: `GET /config` answers only `{"transcribes": true|false}`.

- **Passwords.** `GRABADOR_TOKEN` is one password for everybody. Per-person passwords go in `${XDG_CONFIG_HOME:-~/.config}/grabador/tokens`, one `<label> <token>` per line (the label is a person or phone name). The file is read at every request, so deleting a line revokes that phone at once. `python3 server/receiver.py add-phone "<label>" --url https://grabador.example.com` appends a line with a new strong token (file mode 0600) and prints the configuration link of that phone, with the server address and password and no keys. Send it only to that person and delete it from the chat afterwards.
- **Transcription (optional).** Set `GRABADOR_TRANSCRIBE_CMD` to a command (split into arguments the way a shell would, but run without a shell). For every stored audio without a text the receiver runs `<command> <audio path>` with `GRABADOR_LANGUAGES=es,ro` in its environment (the languages the phone sent, empty when it sent none). Its standard output, UTF-8, is the transcript, and exit code 0 means success; the receiver writes it atomically as `<device>/texto/<name>.txt` unless a text already exists. A silent call that prints nothing becomes an empty text. One worker thread runs them one at a time, with a timeout of `GRABADOR_TRANSCRIBE_TIMEOUT` seconds each (default 3600; the run and every process in its group are killed), and retries after 30 s, 2 min, 10 min and 1 h when a run fails (non-zero exit, timeout, output that is not UTF-8 or over 1 MiB); after that the audio waits for a restart, a new upload of it, or a phone that asks for its text with `GET /texto` (it proves it holds the audio; the audio is queued again at most once an hour). With `X-Wait: <seconds>` (at most 240) that request is held while the audio is queued or being transcribed, until the text appears, the run fails for good or the time ends, then answers 200 with the text or 404 as usual; without the header it answers at once. A reverse proxy in front of the receiver must allow a response that takes up to 240 s to start. A failed run logs a reason from the command's standard error only: each line up to its first colon, quoted spans, the audio's path and name and any run of six or more digits removed, 300 characters at most (a command should not print the call to stderr). The re-queue by a phone's `GET /texto` is one run, without the retry chain. At start the receiver queues again every audio that has no text, so a restart loses nothing. Without the variable the server does not transcribe and `/config` says so. The command and the credentials it needs belong to the server's owner; with provider credentials, audio goes to that provider.

Run the receiver contract tests with `python3 server/selftest.py`. They use synthetic inputs, a temporary directory and loopback. Android unit tests also cover the local receiver interface. The source and test history do not contain real recordings or transcripts.

## Development

Run `python3 scripts/command-inventory.py --check` to verify the generated Gradle task list. Run it without `--check` to regenerate the block. Before publishing, `python3 server/e2e.py` makes one unique Spanish speech clip, uploads it to a real receiver as a test device and checks that the transcript comes back with the spoken words (settings in `~/.config/grabador/e2e`, see the script's header). It spends one real transcription, so run it on publication, never on a timer. The [changelog](CHANGELOG.md) records the release configuration changes. See [SECURITY.md](SECURITY.md) for private vulnerability reporting.

App and receiver code are available under the [MIT license](LICENSE). The bundled [Newsreader](licenses/Newsreader-OFL.txt) and [Public Sans](licenses/PublicSans-OFL.txt) fonts use the SIL Open Font License.
