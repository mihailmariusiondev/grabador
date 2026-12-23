# grabador
Android app (Kotlin) that records audio and transcribes on the phone; an optional Python receiver (`server/`) stores audio, text and log copies for devices that opt in.
Skill: `skill/SKILL.md`

## Commands
| Task | Command |
|------|---------|
| Build, test, lint | `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` |
| Test one | `./gradlew :app:testDebugUnitTest --tests 'app.grabador.GeminiTest'` |
| Receiver self-test | `python3 server/selftest.py` |
| Command inventory | `python3 scripts/command-inventory.py` (refreshes the README Gradle task list; CI runs it with `--check`) |

## Runtime
- JDK 21 and the Android SDK (platform 36, build-tools 36.0.0; `sdk.dir` in `local.properties`), Python 3 for `server/`.

## Gotchas
- Engine rule: Gemini only, one model per recording (order `gemini-4-hydrogen`, `gemini-3.8-flash`, `gemini-3.6-flash`); whole recording in one request up to 1 h, else 30-min pieces on the same model; a busy model is retried on later passes, and only a model that cannot finish restarts the WHOLE recording on the next. Whisper never runs: there is no Cloudflare engine or key any more, and `Transcriber.transcribeRecording` has no fallback. Keep README and the changelog in line.
- What was agreed (`Agreed.kt`): asked of the text only, on the last model alone (the others are for transcription), after every transcription of the pass; its failures never reach a transcription or the screen. Points are tied to the text by its SHA-256. The prompt was proven on real calls: do not reword it without new proof.
- Search (`Search.kt`) keeps the folded texts in memory, one character per character of the shown text; there is no index file.
- Receiver settings are environment variables only: `GRABADOR_TOKEN`, `GRABADOR_BIND`, `GRABADOR_DIR` (template: `server/config.example`). Per-phone passwords live in `$XDG_CONFIG_HOME/grabador/tokens` (`<label> <token>` lines, read on every request); data defaults to `$XDG_DATA_HOME/grabador`.
- `server/e2e.py` does one real upload and transcription against a running receiver: run it by hand only, before publishing; `GRABADOR_E2E=0` skips it. Its settings come from the environment or `$XDG_CONFIG_HOME/grabador/e2e`.
- Both sides of a call: `CallAudioProcess` runs in another process (`app_process`, shell user) from the same APK: no app classes that need a `Context`, output only with `println`, and raise `CallWire.VERSION` when its code changes; an updated app goes on using an older process, so a command never changes its meaning. Internet calls: the microphone stays the app's own and `FarSide` only adds to it. Never open the microphone and the call source at once.
- Devices are configured in the app, not in files. Test fixtures are synthetic.
