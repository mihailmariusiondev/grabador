# Grabador

Grabador 1.16.0 is an Android app for recording calls and microphone audio, playing recordings and searching transcripts. The interface is in Spanish and anyone can use it with their own settings. The phone always transcribes with its own keys; recordings and texts stay on the device unless you connect an optional server, which only receives copies.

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

The minimum Android version is 12. On first launch, and whenever a needed permission or every transcription key is missing, a guide (**Puesta en marcha**) opens: permissions (one card per missing one), the languages of your calls, a transcription key (typed, or from a configuration link) and a final check. The guide can be closed and is reachable later from **Ajustes**. Phone state and call log permissions allow the app to label calls, and the contact names the call log already holds replace the numbers in the list, the player and the detail (the number stays under the name). Calls over the internet (WhatsApp, Messenger, Telegram and the like) are recorded the same way: they never change the phone's call state, so the service watches the audio mode instead (`AudioManager.OnModeChangedListener`, Android 12+) and records from `MODE_IN_COMMUNICATION` until it ends. The file is named after the app (`..._WhatsApp_voip_<id>`) when the app's own call notification names it, read by the accessibility service (package and category only, never the text); an app the app does not know shows as "Llamada por internet". As with cellular calls, the other side is only captured through the speaker. The main screen starts and stops manual recordings, searches the transcripts, lists the recordings and has one status line: **Todo funciona**, or the one problem with the one button that fixes it.

## The phone transcribes, a server is optional

Everything happens on the phone: recording, transcription with its own keys, search. A server is only an optional place the phone copies the audio, the text and the log to; it never transcribes for the phone and the phone never waits for it, so a server that is down or blocked delays copies, never a text.

**Ajustes** (no hidden parts, no advanced section): **Grabar llamadas automáticamente**, **Burbuja**, **Idiomas de tus llamadas**, **Claves de transcripción**, **Sincronizar con un servidor** (optional), **Compartir configuración** and **Pegar configuración**, **Permisos** (one line, **Todo concedido**, or only the missing ones) and **Diagnóstico** with **Compartir registro**.

- **Idiomas de tus llamadas**: one to five languages, by default the phone's own, shown by name ("Español, Rumano"). They are told to Gemini ("The speakers use Spanish and Romanian, possibly mixed in the same sentence.", which stops invented text and garbled mixed phrases). No language is built into the app.
- **Claves de transcripción**: the phone transcribes with keys the person pastes in the app or takes from a configuration link. **Añadir clave** accepts a Gemini key (`AIza…`, free at aistudio.google.com/apikey) (Cloudflare accounts, accepted by older versions, are gone: a configuration link made by one still imports its Gemini keys and ignores the rest); each key shows *funciona*, *vuelve a las 09:00* (limit reached) or *rechazada*. A phone without keys says so on the main screen and in the guide. Transcription is Gemini only and Whisper never runs. The models are used in this order: `gemini-4-hydrogen`, `gemini-3.8-flash`, `gemini-3.6-flash`. One model writes a whole recording from start to end: up to an hour the audio is one request, longer recordings go in consecutive 30-minute pieces on the same model, each told the last lines and speaker names of the piece before. A busy model (503, network) is asked again on later passes; only a model that cannot finish (its daily limit is used, its answers fail the checks or stop more than 2 minutes before the end of audio that still has sound, or it stayed busy for six passes in a row) hands the WHOLE recording to the next model, and a model ruled out that way is not asked again for that recording, so a text never mixes models. Gemini's free tier counts per project and per model (20 requests a day, reset at midnight Pacific), so the phone remembers a cooldown per key and model, kept across restarts; a daily limit on one model never cools the key for the others. Requests to one key and model start 12 s apart (5 a minute). Re-transcribing old texts uses only the two lite models.
- **Sincronizar con un servidor**: address and password only (typed, or from a configuration link). The phone copies each audio (with its languages), each text and its log files to it, one backup pass after another, and retries later when the server cannot be reached; nothing is ever held back by it. **Conectado a <host>** with **Cambiar** shows the connection and **Desconectar** stops copying after a confirmation (nothing is deleted on the phone or the server). The main screen says so when the server refuses the password or does not answer, and when an upload failed.
- **Compartir configuración** sends a link `grabador://config#<data>` through Android's share sheet: the pasted keys and, when a server is connected, its address and password. **Pegar configuración** reads the clipboard (also a chat message with the link inside), shows what it will set (server host, key masks, never the secrets) and saves on **Guardar**. A link with a server of another address is refused while a server is connected, and the password never goes to another host. Some chat apps do not make a custom-scheme link tappable: copy the message and paste it.
- **Registro**: the app writes everything it does to `logs/grabador.log` in its own storage (a line per event with the time: starts, recordings, call detection, accessibility and permission state, every worker run, every transcription request with model, masked key, HTTP code and time, every upload request with the server's host and the HTTP code or the exception, every caught exception with its stack, and what the person pressed), rotated at 1 MB into three older files. Keys, tokens, configuration links and call texts never go in; numbers in exception messages are removed. **Compartir registro** in **Ajustes** sends it through the share sheet, and with a server connected the backup pass also copies the files to `<device>/log/` there, at most every 30 minutes.

Updating from 1.13.0 or earlier: a phone that was set to use a server keeps it as the place copies go, and from then on transcribes on the phone with the keys it has (the guide asks for them, or paste a configuration link); the keys that server had handed out before 1.12.0 are dropped, recordings, texts and backup receipts are untouched.

You can play a recording from the list or its detail screen with one player (a bar to drag, time, back and forward 10 s, pause, a speed button 1×, 1,5×, 2×; a tap on a `[mm:ss]` stamp of the text plays from there; a recording left half heard resumes where it was left, and a rotation does not stop the sound), and share or delete it from the detail screen. When a server is configured, deletion waits for a verified copy of the audio and any current transcript. A recording being saved or transcribed cannot be deleted.

## Server

`server/receiver.py` is a standard library Python server that defaults to loopback. Configure it with [the environment example](server/config.example) and put it behind your own HTTPS reverse proxy. Use separate receiver storage. It stores a copy of every recording and text per phone folder (verified by SHA-256, never replaced, never deleted; replaced texts keep their earlier versions), and it never hands out keys or serves a text or an audio back: `GET /config` answers only `{"transcribes": false}` (the field phones read to tell a receiver from any other server) and every other GET is a 404. The phone log files go in `<device>/log/` (`PUT /log/<name>.log`, at most 8 MiB, `X-Replace: 1` over other bytes): the one place that mirrors the phone's file instead of archiving it, and no route reads it back.

- **Passwords.** `GRABADOR_TOKEN` is one password for everybody. Per-person passwords go in `${XDG_CONFIG_HOME:-~/.config}/grabador/tokens`, one `<label> <token>` per line (the label is a person or phone name). The file is read at every request, so deleting a line revokes that phone at once. `python3 server/receiver.py add-phone "<label>" --url https://grabador.example.com` appends a line with a new strong token (file mode 0600) and prints the configuration link of that phone, with the server address and password and no keys. Send it only to that person and delete it from the chat afterwards.

Run the receiver contract tests with `python3 server/selftest.py`. They use synthetic inputs, a temporary directory and loopback. Android unit tests also cover the local receiver interface. The source and test history do not contain real recordings or transcripts.

## Development

Run `python3 scripts/command-inventory.py --check` to verify the generated Gradle task list. Run it without `--check` to regenerate the block. Before publishing, `python3 server/e2e.py` uploads a small synthetic audio and a text to a real receiver as a test device and checks that HEAD confirms the stored SHA-256 (settings in `~/.config/grabador/e2e`, see the script's header; `GRABADOR_E2E=0` skips it). Run it on publication, never on a timer. The [changelog](CHANGELOG.md) records the release configuration changes. See [SECURITY.md](SECURITY.md) for private vulnerability reporting.

App and receiver code are available under the [MIT license](LICENSE). The bundled [Newsreader](licenses/Newsreader-OFL.txt) and [Public Sans](licenses/PublicSans-OFL.txt) fonts use the SIL Open Font License.
