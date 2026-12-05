# Changelog

## 1.11.0

- A guided setup (**Puesta en marcha**) opens on first launch and while permissions or the storage choice are missing: one card per missing permission, then "Solo en este móvil" or "También en mi servidor", with **Pegar enlace de configuración** first and typed address and password second, then an automatic connection check with a plain ✅ or ❌. The choice "only on this phone" is remembered. It is also reachable from Ajustes.
- The main screen shows a card at the top when no server is connected or the server refuses the password, with one action; a phone reinstalled without its server no longer stays silent. The status card and its texts use plain words.
- Ajustes is reorganised: a summary (calls, server, transcription), Permisos collapsed to one line when complete, Servidor as a status card with Cambiar and Desconectar (the address and password fields only appear in a dialog), Transcripción as one line per engine that opens to the keys, typed keys and the server-keys switch under Avanzado, Compartir configuración, Grabación, Diagnóstico.
- Sharing the configuration no longer shows a switch that cannot be turned on: the link always carries the server and password, a working checkbox adds the typed keys when there are any, and otherwise a note says the server supplies them. **Pegar enlace de configuración** reads a link from the clipboard (also inside a chat message) with the same confirmation and security as a tapped link.
- Texts: no "receptor", "token", "plan B" or "cupo"; Cloudflare is the reserve engine.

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
