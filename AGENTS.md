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
- Receiver settings are environment variables only: `GRABADOR_TOKEN`, `GRABADOR_BIND`, `GRABADOR_DIR` (template: `server/config.example`). Per-phone passwords live in `$XDG_CONFIG_HOME/grabador/tokens` (`<label> <token>` lines, read on every request); data defaults to `$XDG_DATA_HOME/grabador`.
- `server/e2e.py` does one real upload and transcription against a running receiver: run it by hand only, before publishing; `GRABADOR_E2E=0` skips it. Its settings come from the environment or `$XDG_CONFIG_HOME/grabador/e2e`.
- Devices are configured in the app, not in files. Test fixtures are synthetic.
