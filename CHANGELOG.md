# Changelog

## 1.10.0

- Settings has three new parts. **Servidor**: address and password fields, **Probar conexión** (an authenticated `GET /config`, ✅ or ❌ with the reason; a good test saves the server) and **Quitar servidor**. **Transcripción**: Gemini keys and Cloudflare accounts typed in the app, shown masked with their live status, plus **Usar las claves del servidor**. **Configuración**: **Compartir configuración** builds a `grabador://config#...` link that sets up another phone or restores a reinstall; opening it asks for confirmation and merges, never wipes.
- Typed keys are kept apart from the ones a server hands out: a server refresh never touches them, and removing the server drops only its keys. Without a server, transcription works with typed keys alone.
- A Gemini key refused by Google shows as rejected, not as out of quota. When every Gemini key is out and there is no Cloudflare account, the recording waits for Gemini's next day instead of showing "no keys".
- The home status card has a third line with the transcription engines; "Copia" became "Servidor" in the server line. Help texts name the engine (Gemini or Cloudflare) and no longer mention a specific phone brand or the computer.
- Removed the audio-source test (**Probar fuentes de audio**) with its share provider, and the receiver's `gemini` string and `groq` fields, which only phones before 1.9.2 read. Existing recordings, receipts and names are read as before.
- A refused Gemini key (401/403) now waits until midnight Pacific and a refused Workers AI token until 00:00 UTC, instead of being retired for good. Old permanent flags are ignored.
- The receiver's `/config` serves whichever engines are configured: Workers AI only with both Cloudflare variables, Gemini with its keys, a 503 only with neither.
- The server starts unconfigured; set an HTTPS receiver and password from Settings.
- Recordings remain usable without a server. Removing the server drops the keys it handed out.
- The receiver reads its optional key-name file from `${XDG_CONFIG_HOME:-~/.config}/grabador/config`.
- The sample receiver binds to 127.0.0.1:8080 by default. Choose a different bind address with `GRABADOR_BIND`.

## 1.9.2

- Text backup receipts are tied to the exact uploaded bytes.
- Gemini retry and re-transcription checks retain the current transcript when validation fails.
