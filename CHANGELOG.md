# Changelog

## Unreleased

- A refused Gemini key (401/403) now waits until midnight Pacific and a refused Workers AI token until 00:00 UTC, instead of being retired for good. Old permanent flags are ignored.
- The receiver's `/config` serves whichever engines are configured: Workers AI only with both Cloudflare variables, Gemini with its keys, a 503 only with neither.
- Backup starts disabled. Configure an HTTPS receiver and token from Settings.
- Recordings remain usable without a server. Cancelling backup clears the receiver's credentials from the app.
- The receiver reads its optional key-name file from `${XDG_CONFIG_HOME:-~/.config}/grabador/config`.
- The sample receiver binds to 127.0.0.1:8080 by default. Choose a different bind address with `GRABADOR_BIND`.

## 1.9.2

- Text backup receipts are tied to the exact uploaded bytes.
- Gemini retry and re-transcription checks retain the current transcript when validation fails.
