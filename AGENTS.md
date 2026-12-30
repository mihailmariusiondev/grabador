# grabador
Android app (Kotlin) that records audio and transcribes on the phone; an optional Python receiver (`server/`) stores audio, text and log copies for devices that opt in, and hands back only a phone's own provisional text (`Drafts.kt`).
Skill: `skill/SKILL.md`

## Commands
| Task | Command |
|------|---------|
| Build, test, lint | `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` |
| Test one | `./gradlew :app:testDebugUnitTest --tests 'app.grabador.GeminiTest'` |
| Receiver self-test | `python3 server/selftest.py` |

## Runtime
- JDK 21 and the Android SDK (platform 36, build-tools 36.0.0; `sdk.dir` in `local.properties`), Python 3 for `server/`.
- Release signing reads `~/.config/grabador/signing.properties`; without it a release build gets the debug key.

## Gotchas
- Engine rule: Gemini only, one model at a time per recording (order `gemini-4-hydrogen`, `gemini-3.6-flash`, `gemini-3.8-flash`); whole recording in one request up to 1 h, else 30-min pieces on the same model; a model that does not finish in the pass (busy, out for the day, bad answers) hands the recording to the next, which goes on from the pieces already written, never asked again (a long text may hold two models' pieces; «nothing said» in a piece is that model's alone) (at once and after 3 minutes without an answer while another is free and the recording is under 20 min; else three tries and 5 minutes), and only three bad answers in one pass (or a refusal of the recording itself) rule it out for later passes. A text without words goes to the next model too, rules one out only when a text with words is made again (over 90 s), and is final when a second model agrees, no other can answer that day, or a day has passed (never on a pass that only lost the connection). Whisper never runs: no Cloudflare engine, no fallback. Keep README and the changelog in line.
- What was agreed (`Agreed.kt`): asked of the text only, on `gemini-3.6-flash` alone (the prompt was proven on it), after every transcription of the pass; its failures never reach a transcription or the screen. Points are tied to the text by its SHA-256. Do not reword the prompt without new proof.
- Search (`Search.kt`) keeps the folded texts in memory, one character per character of the shown text; there is no index file.
- Receiver settings are environment variables only: `GRABADOR_TOKEN`, `GRABADOR_BIND`, `GRABADOR_DIR`, `GRABADOR_ON_AUDIO` (template: `server/config.example`). Per-phone passwords live in `$XDG_CONFIG_HOME/grabador/tokens` (`<label> <token>` lines, read on every request); data defaults to `$XDG_DATA_HOME/grabador`.
- `server/e2e.py` uploads a synthetic audio and text to a running receiver: run it by hand only, before publishing; `GRABADOR_E2E=0` skips it. Settings: environment or `$XDG_CONFIG_HOME/grabador/e2e`.
- Both sides of a call: `CallAudioProcess` runs in another process (`app_process`, shell user) from the same APK: no app classes that need a `Context`, output only with `println`, and raise `CallWire.VERSION` when its code changes; an updated app goes on using an older process, so a command never changes its meaning. Internet calls: the microphone stays the app's own and `FarSide` only adds to it. Never open the microphone and the call source at once.
- «Texto mientras hablas» (`LiveText.kt`): the recording never waits for it (bounded queue that drops, its own threads); its file `en-directo/` is never the provisional's, and whatever brings a better text calls `LiveText.forget`.
- Devices are configured in the app, not in files. Test fixtures are synthetic.
