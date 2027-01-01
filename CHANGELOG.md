# Changelog

## Unreleased

- **A copy or a transcription that goes on failing says so**: one notice after many failed tries in a row that have lasted three hours, taken back when it works again; off unless switched on from the computer. It goes on retrying as before.
- **The log masks a phone number however it is written**: also with dots in groups, slashes, underscores, brackets or non-breaking spaces.

## 2.8.0

- **Settings that say how things are.** Each row tells what happens now, also when it cannot work: «Grabar las llamadas» and the floating button say so when a permission is missing. The permissions that are missing, the guide, the activity, the log, the version and **Texto mientras hablas** are on the first page; **Avanzado** keeps both sides, keys, server, copies and links.
- **Modo**: as the phone is, always light or always dark.
- **A copy switched on before its access was given no longer loses what came meanwhile**: what arrives from the moment it is switched on is copied once the access is there.
- **No «Las llamadas no se graban» for calls you switched off yourself**, so the other notices are seen; a missing permission is still told.

## 2.7.0

- **Text while you talk** (**Avanzado › Texto mientras hablas**, off by default): a phone call, an internet call or a recording by hand is written while it is being recorded, by a dictation app signed with the same key that offers this (Dicta 1.8.0 or later). The recording is at the top of the list from its start, marked «En curso», and opening it shows the text growing; on an internet call each line says «Yo» or «Otro». When the recording ends, the provisional text or Gemini's takes its place. With a server set up it also gets the text every few seconds, in `<device>/en-directo/<recording id>.txt` (update `receiver.py` first; an older one refuses it and nothing else changes). Without that app, or if it stops, the recording is exactly what it was.

## 2.6.1

- **The end of a call is no longer lost.** Gemini got the sound in a form that does not say how long it lasts, guessed short and stopped listening there: the last seconds of a call, or of each 30 minutes of a long one, could be missing from its text. It now gets the same sound, untouched, in a file that says its length. Texts already made stay as they are until you ask for them again («Volver a transcribir»).
- **Texts can be asked for again from the computer**: `adb shell am broadcast -n app.grabador/.RedoReceiver --es ids <id>,<id>`, with the ids at the end of the recordings' names. Only the computer with the cable or wireless debugging can send it.

## 2.6.0

- **A long call's text no longer starts over.** Each finished 30-minute piece is kept: when a model gives up, the next one goes on from there, also after a restart of the app or the phone. A long text may hold pieces of two models. The notification says «Trozo 3 de 6» and, on another try, «reintentando».
- **A provisional text as soon as you hang up.** If your server makes one as the audio arrives (`<device>/provisional/<name>.txt`; update `receiver.py` first), the app shows it in the recording, marked as provisional, until Gemini's text is whole, and the notification says «Texto provisional listo». Without it nothing changes.
- **Volver a transcribir** always asks Gemini again, also after the app died while saving; a power cut can no longer leave an empty text; a deleted recording keeps no provisional text.
- **Any language is written.** The languages chosen in the settings are told to Gemini as the usual ones; anything else said in a call is written as spoken, in its own script.
- **The internet call right after another one is recorded.** The normal end of a recording could be taken for a fault, and the next internet call, if it came before anything else, was not recorded.

- **The logs of your other apps reach your server too.** An app signed with the same key that keeps a log in the same way (and needs no network of its own) has its files copied to `<device>/log/`, with the half-hourly copy of the log.
- **Longer texts in the log.** One text of an object is now cut at 16,000 characters, not 2,000.
- **Less code.** Gone: the second try to start recording through the floating button, the 44.1 kHz microphone (every Android phone records at 16 kHz) and the clean-up of what versions before 1.14 had left behind.

## 2.5.3

- **Wireless debugging that stays on at home** (**Avanzado › Depuración inalámbrica siempre en casa**, off by default, with «Grabar los dos lados» set up): on a Wi-Fi where it was already allowed it is switched on again when the phone connects, at each start of the app and every 15 minutes, and the app no longer switches it off after its own start. No other Wi-Fi is touched. From a computer: `adb shell settings put global grabador_adb_home 1`.

## 2.5.2

- **Less battery and data.** The floating button redraws twice a second while recording, not up to every frame. A dictated text goes to your server alone, without going over every recording and file. The log is cut in files of 256 KB, so only the small current one is sent again, and each batch of notifications is one request. An hour of audio is no longer held twice in memory while Gemini answers. The app asks Android for notification events alone. No server update is needed.
- A text no longer begins with a sentence of the model about its own work («The following transcript has been compiled…»).

## 2.5.1

- **A call with words no longer ends with an empty text because one model heard none.** An empty answer for a recording that has sound goes to the next model; a second one that hears nothing, or no other model left that day, makes it the text. A day of busy models does too, but never a try without a connection. Recordings without sound are still not sent.
- **A text asked for again is not given up after one hurried try.** A model whose single try failed is asked again on the next pass, also when the last model failed or is out for the day; one that already heard nothing no longer hurries the model before it.

## 2.5.0

- **The text of a call comes sooner.** A model that fails, or gives no answer in three minutes, hands the recording over at once while another model is free. The last one free, and recordings over 20 minutes, keep three tries and five minutes, so no text is lost to the hurry; one bad answer in a hurry does not rule a model out for the day, three do. A busy model rests five minutes, not ten.
- **Two calls to the same place within two minutes keep their number.** The row of the first one in the call log was taken for a second candidate, and the recording was named without a number. The number is also there about half a second sooner after a call.
- Copies to your server: after a fault of hours (a certificate, a server that is down) they go on within minutes of its end; before, the wait doubled each time, up to hours.

## 2.4.0

- **The text of a call comes sooner.** A model that is busy hands the whole recording to the next one in the same pass; before, it was asked in six passes, about an hour, first. When all are busy, the next pass asks all of them again. The fast model goes second: `gemini-4-hydrogen`, `gemini-3.6-flash`, `gemini-3.8-flash`. A model whose keys all rest is not waited for.
- What was agreed: still asked of `gemini-3.6-flash`, now with a second try at once.
- Server: `GRABADOR_ON_AUDIO`, empty by default, is a command of yours that is started with the path of each new audio, for whatever you want to do with it there.

## 2.3.0

- **Dictated texts go to your server too**, when a dictation app signed with the same key is on the phone (`content://app.grabador.dictations`, see the README). Text only, within seconds; without network, or with either app stopped, they wait, as long as the dictation app keeps them. Texts dated before Grabador was installed, reinstalled or updated to this version are never sent. The texts that connect a server say that what you dictate goes too. The server needs no update.

## 2.2.0

- **Copy more than recordings to your server** (**Avanzado › Copiar también**): notifications, screenshots, photos and videos, downloads, SMS and the call log, each with its own switch, off until you turn it on, when Android asks for the access. What is on the phone at that moment is never sent; each new thing goes once, within seconds. Videos of the camera, and files over 10 MB of the other folders, wait for the Wi-Fi. Without network everything waits on the phone.
- A notification is written the moment it appears, and again when it goes away, also with the screen off. Codes, passwords, cards and account numbers of notifications and SMS are covered before anything is written. If Android stops telling the app, one notification says so.
- Server: `receiver.py` takes lines at `PUT /avisos/<time>.jsonl` and files at `PUT /archivos/<id>.bin`. Update it before you turn a switch on.

## 2.0.3

- **Xiaomi phones**: opening the camera with little memory free ended the app, sometimes for minutes. It now declares what those phones ask of an accessibility app to leave it alone. Nothing vibrates.

## 2.0.2

- **A sign of life every 30 minutes, also with the phone asleep.** The check that calls are being recorded, and the copy of the log to your server, now also run from an alarm Android lets through while it sleeps, with the app out of battery saving; before, some phones put them off for hours.
- **The log keeps thirty days and tells everything.** Each line now ends with the whole object behind the event as JSON: the settings, the permissions and the state of the phone, what every call and recording was decided from, each worker, upload and transcription request, each press with its screen. A file a day, `grabador.log` for today and `grabador-<day>.log` for the days before, 60 MB at most; before, three files of 1 MB, which a phone in heavy use filled in about two weeks. What was said, keys, passwords, names and phone numbers stay out, and the `txrun` line no longer has the number in the name of the recording.
- Server: `receiver.py` deletes the log files of a phone that are over thirty days old when one of its logs arrives. Recordings and texts are never deleted, as before.

## 2.0.1

- **A warning when calls are being recorded with your voice only.** With **Grabar los dos lados** on, a restart of the phone away from a Wi-Fi where wireless debugging is allowed leaves calls with the microphone alone, and nothing said so. Now the title of the main screen does, with the button that helps: the Wi-Fi settings, starting it now, or the step that is missing. One notification says it too, after at least two minutes without it, never during a call, and it goes away by itself.
- **Android 17**: wireless debugging may stay switched on where the Wi-Fi is not allowed, with nothing behind the switch. The app now believes only a server that answers, so it no longer takes such a Wi-Fi for one that is always allowed.

## 2.0.0

- **New screens.** A list where every row is the same, one bar at the bottom for recording and playing, and settings on one screen with the technical part under **Avanzado**. Nothing on the screen moves, opens or closes by itself; Back always does one visible step; every list keeps its place.
- What needs you takes the place of the title, with one button that fixes exactly that.
- **All the calls with one person**, from the menu of a recording. Search shows each hit inside its sentence and plays it.
- A recording that never reached the server can be deleted, after a warning.
- A recording that could not be saved yet has its own row in the list until it is; a text made again that did not come out well is told in the recording.
- Gone: the state of each Gemini model, the playback speed and the forward button.
- **What was agreed** in each recording (appointments, amounts, who does what), taken from its text by Gemini with your own keys, each point tied to the moment it is said. Older recordings get theirs little by little.
- **Who called**: a number that is not in your contacts shows the name said in the call, when it is said. A saved contact always goes first.
- Old texts are no longer transcribed again by themselves; **Volver a transcribir** does it when you ask.
- Search no longer needs its own copy of SQLite: the app is about a third smaller, and the old search file is deleted on the first start.

## 1.24.0

- **Both sides of internet calls too** (WhatsApp, Messenger, Telegram, Meet and the others the app already noticed), under the same switch «Grabar los dos lados», with nothing to choose. From Android 14. The microphone records as before, and what the calling app plays is copied and mixed in, once also on the loudspeaker. The call itself is not touched. When there is no copy (Android 12 and 13, an app that keeps its sound from being captured, the process missing), the recording is the microphone's, without losing any of it.
- The main screen says which kinds of call have both sides, and only after a phone call has really had them; the live bar and the detail say what a recording really has. A phone that refuses the call's audio three times is treated like one that gives silence.
- A phone call answered over an internet call is recorded, and so is the internet call when it comes back, or one that begins right after a phone call. Before, those calls were left out. A call stopped by hand is not recorded again.
- After an update of the app, phone calls keep both sides with the process that was running, and the new one is started by itself on the next known Wi-Fi, without pairing again. The status line says so meanwhile.
- A microphone the phone keeps refusing shows as **Interrumpida**, on the screen, the bubble, the notification and the recording, instead of as recording.
- A process that hangs holds the microphone up for half a second at most, not two.
- The guide says to restart the phone when Xiaomi's «Depuración USB (ajustes de seguridad)» is on and the permission is still refused.

## 1.23.1

- Grabador no longer appears among the recent apps: some phones end the whole app, call service included, when its card is swiped away.

## 1.23.0

- **Grabar los dos lados de la llamada**: phone calls with both people in them, with headphones, on the earpiece or on speaker, without root, a computer or a second app. Optional and off by default: without it nothing changes. It is set up once in the guide or in Ajustes, one step at a time, and from then on there is nothing to touch: every phone call uses it, and after a reboot it comes back by itself on a Wi-Fi where wireless debugging is always allowed. How it works and what it switches on: README, «Both sides of a call».
- When the call's audio is missing, refused, cut or only digital silence, the microphone goes on in the same recording, and the call's audio is tried again. That has a cost only on a phone that offers the call's audio and gives silence: each try takes the microphone away for about a second. In a call that came in, 2 s at the start and about 4 s of tries in the first half minute; in one going out, 8 s at the start and up to 16 tries in the first minute and a half. After three such calls the app stops trying. With no process, nothing is lost.
- The main screen says in one quiet line whether both sides or only the microphone are recorded, and what fixes it; the live bar says it during a call and the detail of a recording says what it was made from. «Solo se oye tu voz» no longer marks a call that had both sides.
- Diagnóstico › Comprobar opens the call's audio for a moment and says whether the phone allows it. New log lines: `both: …` and, on every saved recording, `source= call_s= mic_s=`.
- The permission that lets the app restart its own stuck accessibility service (1.22.0) now comes with this setup, no computer needed.
- No new libraries: the pairing uses Android's own TLS and a Kotlin version of BoringSSL's SPAKE2. Third-party notices added.

## 1.22.0

- Some phones kill the app in the background and never start its accessibility service again, although Settings shows it switched on. With one permission granted by hand over adb (README, «Phones that stop the service»), the 15-minute check now switches the service off and on by itself. Without the permission nothing changes: the notification asks to do it by hand.
- The log says why Android ended the app, as far back as Android remembers it (`process ended … reason=`): low memory, a system cleaner, a crash.

## 1.21.0

- New look, built on Material 3. The main screen is the list: a top app bar, one status line («Todo funciona», a calm card while Gemini transcribes or waits, or the one problem with its button), the search field and the recordings by day. **Grabar** is the screen's floating button instead of a 96 dp disc and its labels taking the top third, so about twice as many recordings fit on the first screen.
- While recording, a red bar pinned at the bottom holds what is being recorded, the timer, the mic level, the live warnings and **Parar**; the list stays visible above it. After Parar the bar turns into **Guardando la grabación…** until the recording is in the list. The recording red is used for this and nothing else; the accent for everything the person does (play, search, links) is now ink blue, and errors keep Material's error colours.
- Rows: who, then when and how long in one line (no clock and stopwatch icons), the first words of the text, and what its transcription is doing; play/pause at the end. Sharing the audio moved to a long press on the row (and stays in the detail). Day headers read «Hoy», «Ayer», «Martes 1 dic» instead of tracked capitals.
- The detail: a Material top app bar with **Volver a transcribir** and **Borrar grabación** in its menu; Copiar texto, Compartir texto and Compartir audio as chips under the header; the transcript set like a script, each speaker's name in its own colour with the time beside it, and a tap on a line plays from there (TalkBack: «Reproducir desde 0:09»); long press still selects text across lines. The player is docked at the bottom. «Información» lists only what the app knows instead of a column of dashes.
- System font (Roboto) with Material's type scale, tabular figures for times; the two bundled fonts and their licences are gone. Dark theme redone with the same roles. Lines stay at most 640 dp wide on a tablet or a wide window. At 200 % font size the rows wrap instead of cutting the time and the player keeps its buttons on their own line.
- Behaviour, texts, the live progress and the speaker labels are unchanged; Gemini stays the only engine.

## 1.20.0

- The screen says what is happening. A recording Gemini left busy shows **Gemini saturado: se reintenta solo** instead of the generic «Transcripción pendiente» (the pass stored `busy` and the screen only knew offline, quota, key and error). The recording being transcribed shows, on its row, in its detail and on the status line, the model, the piece of a long recording («parte 2 de 4», with a bar over the pieces), and how long Gemini has had the request («esperando respuesta 1:32»), live: the pass publishes it as it goes (`Tx.progress`, a StateFlow), so a pass of ten minutes no longer looks like «pendiente».
- The detail card of a recording without a text: what it is doing in two lines (why in plain words: Gemini saturado (503), no contestó en 5 minutos, se cortó la conexión, respuesta repetitiva descartada; and when it is tried again: the queued pass's time from WorkManager, «Gemini en pausa hasta las 11:48» when every model rests, or «en cuanto haya conexión»), its place in the queue when more than one waits, and **Ver detalles** for the passes each model ended busy («intento 3 de 6»), the models ruled out for it and until when, each model's pause, the key in use and the last failure. Only a reason code and its time are stored per recording (`why:<key>` in the `tx` prefs), never the failure's message, which can hold words of the call. A by-hand **Volver a transcribir** that meets a busy Gemini keeps its mark (it is what asks again) and the detail says it is pending and why.
- **Reintentar** says what it did: «Reintentando ahora», «Ya se está transcribiendo», «Sin conexión: se intenta al volver» or «Gemini está en pausa hasta las HH:MM: lo intenta solo entonces».
- The status line has a calm info state (not red) while recordings are being transcribed or wait for Gemini, with the next try or the pause; when all is well and a server is set it also says when the last copy reached it. The help text of a waiting recording no longer blames the connection while the phone is online.
- After **Parar**, a **Guardando la grabación…** card (with «Buscando el número en el registro de llamadas» for a call) stays until the recording is in the list; before, a call vanished for up to 22 s. While recording, the live panel warns «El micrófono recibe silencio» when Android silences the capture and «En el auricular: el otro lado puede no oírse» when the call is on the earpiece.
- Upload errors in plain words: a certificate the phone does not trust reads «Certificado del servidor no reconocido (la red bloquea la conexión o el certificado ha caducado)», never one cause; also no answer in time, server not found, connection refused or cut, password refused, file too large, server error. Anything else keeps the raw text.
- **Ajustes**: **Modelos de Gemini** (each model free, «en pausa hasta las 11:48» or «sin cuota hasta las 09:05», from the per-key cooldowns the phone keeps); the server card says when the backup worker is copying, or its try number and next time after a failure; **Actividad reciente** under Diagnóstico lists the last 20 events (recording saved, text ready with a model, a failure's reason, a model that could not finish, a sync result), held in memory only, codes and model names, never a text or a number.
- One transcription worker: «Reintentar» and a saved recording no longer start a thread each (they piled up waiting on one another and WorkManager did not know about them); they replace the queued pass with one that runs now (expedited), or, while a pass runs, that pass queues the next one when it ends. The pass checks WorkManager's stop between recordings. While it works on a recording it is a foreground worker (`dataSync`, new permission `FOREGROUND_SERVICE_DATA_SYNC`) with a quiet notification (model, piece, «esperando respuesta» with a timer, a bar over the pieces), so a pass of many minutes is not stopped at 10; a pass with nothing to do shows nothing, and when Android refuses the foreground start the pass goes on as before. When recordings wait for the day's limit or for a key, one quiet notice says so (once per cause, removed when a pass ends without it).
- Speaker labels: Gemini is asked to write every line as `[mm:ss] Speaker: text`, a new line at every change of speaker and at least every 30 s, naming a speaker only when the audio makes it clear, else by their role in the call («Operadora», «Asesor»), else by the voice as «Hombre 1», «Mujer 1», never guessing a name and keeping one label per voice. Gemini's audio documentation lists speaker diarization (https://ai.google.dev/gemini-api/docs/audio); telling a voice's sex is not documented, so «Hombre» / «Mujer» are best effort. New setting **Tu nombre** (empty by default): when set, Gemini is told who made the recording. When the call log's own contact-name cache knows the number (the permission recording already asks for, not the contacts one), Gemini is told the other party's contact name. Names are cut to one line of 40 characters without quotes or brackets. The context a long recording's next piece gets still lists the speaker labels.
- Faster call start: the microphone, the encoder and the raw file are opened on their own thread (measured 565 ms on the main thread at the start of a call on 21/12/2026), and the recording's metadata is written with `apply()` instead of `commit()`; a stop that arrives while the microphone opens still discards it, as before. Removing a deleted recording's text and search row runs off the main thread.
- Less redrawing: the player position is read only by the player bars (the detail and the list redrew 5 times a second while playing); the live panel's level and halo are read where they are drawn and its timer once a second (it redrew 10 times a second); date formatters are built once instead of per row and redraw; a burst of receipts during a sync pass reloads the list once (300 ms), and the first words of a text are read again only when its file changed. The 100 ms live loop, the 200 ms player poll and the new clock (1 s while a request is out, else 10 s, only while something waits) run only while the app is on screen. Ajustes is a plain scrolling column (a short, bounded page).
- Insets: the main screen no longer counts the navigation bar twice under the search keyboard (the list's end and the player card take the navigation bar or the keyboard, whichever is taller); the detail's top bar keeps clear of the status bar and its actions of the navigation bar, with the background under both. Dialog flags in Ajustes and the main screen and the server address being typed survive a rotation (the password and key fields stay unsaved on purpose).

## 1.19.2

- Debug record: every stop now says who caused it. The `act Stop id=<id> by=<cause>` line and the `recording stop` line carry `by`, the `recording <id> saved=…` line ends with `stop_by=<cause>`, and the `txrun` record has a `stop_by` field (null for a recording made before 1.19.2). Causes: `button` (main screen), `bubble`, `notification`, `call_end` (cellular call ended), `voip_end` (the audio mode ended and the 4 s grace ran out), `died` (the capture stopped by itself), `service_end` (the accessibility service was shut down).
- Hang-up on a call over the internet: while the 4 s grace runs, the bubble shows «Se para en 3…» and the recording notification shows «Se para en» with a countdown. If the call audio comes back, both return to normal and the recording goes on; pressing stop during the grace stops at once. The grace length and the detection are unchanged.

## 1.19.1

- Debug record: when a transcription of a recording ends (ok, empty, silent or failed) the app log gets one line `txrun {json}` with the recording name, its sha256, length and size, the language hint, the model that wrote the text, the models tried, the outcome and error, the total time (waits included), the number of pieces and, for every request, its model, masked key, piece, time, result (`ok`, `http_429`, `http_503`, `http_5xx`, `timeout`, `lost`, `rejected`, `empty`, `cooling`), HTTP code and tokens (in, out, thinking). It also says whether the run was a new text or a re-transcription (`kind`) and whether it started by itself or by hand (`trigger`). Never the text. The server's log copy carries it. 
- Re-transcription (automatic, or by hand with **Volver a transcribir**) uses the same models as new calls, `gemini-4-hydrogen`, `gemini-3.8-flash`, `gemini-3.6-flash` in that order, one model per recording from start to end; the two lite models and their 15-a-minute pacing are gone (every model is paced 12 s apart per key). Automatic re-transcription of old texts may use at most 10 requests a day (it was 300, sized for the lite models), so it never takes the capacity new calls need; the by-hand one is not limited. Same fallback as before: only a model that cannot finish hands the whole recording to the next.

## 1.19.0

- Calls over the internet (WhatsApp, Messenger, Telegram, Signal and the like) are recorded automatically, like cellular calls. They never change the phone's call state, which is all the app used before; now the service also listens to the audio mode (`AudioManager.OnModeChangedListener`, Android 12+, no new permission) and records from `MODE_IN_COMMUNICATION` until it ends (a drop of under 4 s inside one call is ignored). Same source (`VOICE_RECOGNITION`) and same limit as cellular calls: the other side is captured through the speaker only.
- The recording is kind `voip` ("Llamada por internet") and its file name carries the app (`<date>_WhatsApp_voip_<id>`) when the app posted a call notification just before or during the call; the accessibility service now receives notification events and reads only the package and the notification category, never the text. An app the list does not know is recorded without a name.
- Cellular calls are unchanged: a telephony state never ends a VoIP recording, a VoIP recording never blocks a manual one, and a cellular call that arrives during a VoIP call takes over once the first file is closed.

## 1.18.0

- Transcription is Gemini only: the automatic fallback to Cloudflare Whisper (after a day of failures, or when Gemini is out for the day) is gone, so a text never holds Whisper's invented phrases. The Cloudflare Workers AI engine, its key entry in Settings and the key dialog, and its daily-budget ledger are deleted; a configuration link from an older version still imports its Gemini keys and ignores its `cf` entries.
- One model per recording, in the order `gemini-4-hydrogen`, `gemini-3.8-flash`, `gemini-3.6-flash` (the two lite models no longer take new recordings; they still serve re-transcription). Up to an hour the whole recording is one request; longer ones go in 30-minute pieces, one after the other, each told the last lines and speaker names of the piece before. A model that is busy is asked again on later passes; only a model that cannot finish (out for the day, answers failing the checks, six busy passes in a row) hands the whole recording to the next model.
- An answer that stops more than 2 minutes before the end of a piece while the audio after its last stamp is not quiet (AAC frame sizes stand in for loudness) fails that model, and a model ruled out is remembered per recording (`gone_<model>`, for 24 h) so later passes skip it; a recording with every model ruled out waits for a later pass while the others in the pass go on. Pieces already done are kept per model (`<model>_<start>_<seconds>`), so a later pass resumes on the same model.

## 1.16.0

- Contact names: a call from a number the phone has a name for shows the name (from the call log's own cache, the permission recording already asks for; no new permission) in the list, the player card and the detail, with the number under it. A number without a name looks as before.
- The player: a speed button (1×, 1,5×, 2×, kept for every recording), a recording left half heard resumes where it was left (not within 5 s of either end), the sound keeps going through a rotation (the player outlives the screen), and the file is opened with `prepareAsync`, never on the main thread; a play, a position or a tap on a stamp asked while it opens is applied when it is ready.
- The main screen: the search field sits under the record panel, next to the list it searches, instead of between the status line and the button; the idle `00:00` is gone, so the first recording starts about a third of a screen higher; Grabar and Parar give a haptic tick.
- Android audit fixes: the app log is appended by one background thread (a tap on the screen no longer waits for the disk; the log is flushed before it is shared, mirrored or when the process dies); the text of a recording and the delete checks are read off the main thread; lists scroll behind the system bars (`contentPadding`, keyed items with content types), the window resizes for the keyboard (`adjustResize`, `imePadding`); a permission that Android will not ask about again (also notifications on Android 12) opens the app's settings instead of a button that does nothing.
- The server no longer transcribes: removed the transcription command (`GRABADOR_TRANSCRIBE_CMD`, its queue, retries and process-group kill), `GET /texto` with `X-Audio-Sha256` and `X-Wait`, and the `lang/` files. `GET /config` stays and answers `{"transcribes": false}` (phones read the field to tell a receiver from any other server); every other GET is a 404. The phone no longer sends `X-Languages` (an older phone's header is ignored). `server/e2e.py` is an upload-only check (synthetic audio and text, HEAD confirms the stored sha256; `GRABADOR_E2E=0` skips it). `server/` goes from 1407 to 931 lines.
- Smaller code: one `Theme.kt`, `Perm` as one enum with its icon and texts, one `ConfirmDialog`, one `TopBar`, thin files merged, wildcard imports. Behaviour is unchanged.
- Tests: the player with a shadow `MediaPlayer` (error state, a bar on a recording not loaded, resume, speed), the contact names (pure and through a fake call-log provider), the permission rule, the search field's focus (1.15.1).

## 1.15.1

- Fixed: typing in the search field of the main screen closed the keyboard on the first key. The list items above the field (the status line, which hides while searching) changed its position and rebuilt it; the items now have stable keys, so the field keeps its focus while the list switches to results.

## 1.15.0

- A real player. Pressing play on a recording, in the list or in its detail, plays it in the app (the list no longer hands it to another app) with one player: a bar to drag (the sound jumps when the finger lifts), the time as "now / total", back 10 s, pause/resume and forward 10 s. In the list the player is pinned under the recordings while one is loaded, with its name and a close button, and the playing row shows pause. Playing another recording replaces the first; leaving the app pauses it. In a detail, tapping a `[mm:ss]` stamp of the text plays from there.
- Gemini: a 5xx answer (503 "high demand") no longer costs the 30 s wait before the next try. The next key is asked at once, model order unchanged; after two keys the model counts as busy for all of them (each try uploads the audio again) and the next model is asked; only when nothing usable is left in a turn does the existing wait start.

## 1.14.1

- Gemini keys of the newer `AQ.` kind are accepted (typed, pasted or in a configuration link) and masked in the log; before, only `AIza…` keys were.

## 1.14.0

- The phone always transcribes, with its own keys (Gemini first, Cloudflare Whisper behind), and never waits for a server. A server is only an optional place the phone copies the audio, the text and the log to; it no longer transcribes for the phone, so a server that is down or blocked (a failed connection, a blocked address) can no longer leave recordings on "Transcripción pendiente". Removed: **Solo en este móvil** / **En un servidor** in the guide and in Ajustes, the phone's fetching of texts from the server (`GET /texto`, `X-Wait`) with its worker, and the server's `transcribes` answer on the phone side.
- **Ajustes** reads: **Claves de transcripción** (typed, or from a configuration link) and an optional **Sincronizar con un servidor** (**Conectado a <host>**, **Cambiar**, **Desconectar**). The guide asks for a key instead of where the recordings go, and opens again while there is no key. **Compartir configuración** carries the keys and, when there is one, the server. A phone that was in server mode keeps its server as the sync target and needs keys (the guide asks; a configuration link brings them).
- Model order: `gemini-4-hydrogen`, `gemini-3.8-flash`, `gemini-3.6-flash`, `gemini-3.5-flash-lite`, `gemini-3.1-flash-lite`; `gemini-3-flash` is gone (it answers 404). Re-transcribing old texts still uses the last two. The three first models are paced 12 s apart per key.
- Every text the phone sends is a replacement (`X-Replace: 1`): the phone's text becomes the current one and any other text the server holds under that name goes to its `texto/old/`; this also clears `conflict:` receipts of texts that an earlier version or a server that transcribed first left behind.
- A phone without a server shows no upload state: no pending/done icon on the rows, no "Copia en el servidor" in the detail, and failures or conflicts of a server that was removed or changed are forgotten.
- A persistent log, readable without a cable: everything the app does goes to `logs/grabador.log` in its storage with a time per line (app start, recordings, call detection, accessibility and permission state, every worker run, every transcription request with model, masked key, HTTP code, time and size, every upload request with the server's host and the HTTP code or the exception with its causes, every caught exception with its stack, what was pressed in the app), rotated at 1 MB with three older files kept. Keys, tokens, configuration links and call texts never go in, and numbers inside exception messages are removed. **Ajustes → Compartir registro** sends it through the share sheet.
- With a server connected, the backup pass also copies the log files (`PUT /log/<name>.log`); the server's copy is replaced by the phone's file, never archived and never readable through any route. A failing log upload does not change how the backup pass ends, and the files are offered at most every 30 minutes whatever the answer, so a receiver without `/log` is not asked on every pass.
- Fixed: the main screen said **Todo funciona** under a recording that said **No se pudo subir**. The status line now says when an upload failed (**No se pudo subir alguna grabación**) and when a transcription failed (**No se pudo pasar a texto alguna grabación**), each with **Reintentar**; a text only waiting for the network or the day's limit is still not a problem.
- Server: a transcription run that times out is killed as a whole process group (the command is started in its own session and gets SIGKILL), so a wrapper script no longer leaves the real transcriber running and holding its lock; before, only the first process died and the retries then found the file locked. `PUT /log/<name>.log` is new (see above). The transcription command stays optional and is only for phones of 1.13.0 or earlier.

## 1.13.0

- Server mode: the text of a call shows up on the phone seconds after the server finishes it, not at the next 15-minute pass. After a backup pass confirms an upload to a server that transcribes, the phone asks `GET /texto` with `X-Wait: 55` (one worker, `srvtext`, expedited when Android allows) and the receiver holds that request while the audio is queued or being transcribed, until its text appears, the run fails for good or 55 s pass. The worker queues itself again while a recording uploaded less than 20 minutes ago still has no text (a minute later when the server answered 404 at once); after that the 15-minute watch is the fallback.
- Server: `GET /texto` accepts `X-Wait: <seconds>` (at most 240); without it the answer is immediate as before. The held request uses its own thread, so other requests are not blocked.

## 1.12.2

- Transcription on the phone: a recording with no sound at all (its loudest sample at the microphone's noise floor, 3 s or more) is saved with an empty text and no request is sent; before, Gemini wrote an invented sentence for 5 s of digital silence. The Gemini prompt also says to output nothing when there is no intelligible speech and never to invent text for silence, music or noise. A silent stretch inside a long call is still sent and only the prompt guards it.

## 1.12.1

- Server: a phone that asks for a text it does not have (`GET /texto/<name>.txt` with the proof of the audio) queues that audio again when the transcription command had given up on it, as a single run (no new retry chain) at most once an hour per audio; before, a failure that outlasted the retries left the audio without text until a restart. A silent call (empty output, exit 0) is stored as an empty text, now tested.
- Server: a failed transcription run logs a reason from the command's standard error only (each line up to its first colon, quoted spans, the audio's path and name and any run of six or more digits removed, 300 characters at most), so words of a call never reach the log. `GET /texto` and `HEAD` keep the sha256 of a stored audio by (path, inode, size, modification time) instead of reading it again on every poll.
- A phone updated from 1.11.0 (or a fresh one) has not chosen its languages: the main screen asks once, **¿En qué idiomas son tus llamadas?**, and the guide waits for the answer; until then the phone's language is sent.
- Gemini pacing is per key and model: 12 s between requests on the four 5-a-minute models, 4 s on the two lite ones (15 a minute); before, 4 s on all of them.
- `[beep]`, `[Beep]`, `<BEEP>` and `(pitido)` are removed from texts like the other non-speech tags; bracketed words that are not on the list stay.
- Backup passes: at most one running and one waiting, so retries during a long outage no longer grow WorkManager's queue.
- **Compartir configuración** with a server explains that each phone should get its own link from the server's owner (`receiver.py add-phone`) and asks for a tick before sharing the person's own password. On the phone alone it is unchanged.
- Whisper's single-chunk `transcribe` is internal (used by tests only).

## 1.12.0

- What the person decides lives on the phone, what the server's owner decides lives on the server. **Ajustes** now has no hidden parts: **Grabar llamadas automáticamente**, **Burbuja**, **Idiomas de tus llamadas**, **Dónde se guardan** (**Solo en este móvil** or **En un servidor**, with **Conectado a <host>** and **Cambiar**), **Claves de transcripción**, **Compartir configuración**, **Pegar configuración** and **Permisos** (one line, **Todo concedido**, or only the missing ones). The main screen has one status line, **Todo funciona** or the one problem with its one button. The guide gains a languages step and, on the phone alone, a key step with where to get one.
- New setting **Idiomas de tus llamadas** (default: the phone's language, one to five, shown by name). The Gemini prompt no longer names any language: it says "The speakers use Spanish and Romanian, possibly mixed in the same sentence." from the setting, and the audio upload carries `X-Languages: es,ro`.
- **Solo en este móvil**: the phone transcribes with the person's own keys (Gemini, optionally Cloudflare), pasted in one list where the provider is recognised from the format, each key with its status. Model chain `gemini-3.8-flash`, `gemini-3.6-flash`, `gemini-3-flash`, `gemini-4-hydrogen`, `gemini-3.5-flash-lite`, `gemini-3.1-flash-lite`, then Cloudflare Whisper. Cooldowns are kept per key and model (limits count per key and per model), so a daily limit on one model leaves the key free for the others; a model that does not exist is skipped for the day. Re-transcribing old texts uses only the two lite models.
- **En un servidor**: address and password only. The phone uploads the audio and its languages and fetches the text from the server (`GET /texto/<name>.txt` with the proof of the audio) on its next passes until it has it; it never receives keys and does not transcribe.
- Server: `GET /config` no longer hands out keys, it answers `{"transcribes": true|false}` (always 200 to an authenticated caller; the phone treats any other answer, including the old 503, as "not a Grabador server"). Removed: `GEMINI_API_KEY`, `CLOUDFLARE_*`, `TRANSCRIBE_GEMINI_KEYS` and the `grabador/config` file. New: `GRABADOR_TRANSCRIBE_CMD` (hook contract in the README), `X-Languages` (up to five codes, validated, kept in `<device>/lang/<name>.txt`), a per-phone tokens file read at every request, and `receiver.py add-phone <label> --url https://...`.
- Updating from 1.11.0: a phone with a server becomes **En un servidor**; the keys the server had handed out are dropped, typed keys are kept for **Solo en este móvil**, recordings, texts and receipts are untouched. A 1.12 server and a 1.11 phone do not fit: update both.
- Removed: the **Avanzado** section, **Usar también las claves de mi servidor**, the share checkbox for typed keys and the server card's **Desconectar** button (choose **Solo en este móvil**).

## 1.11.0

- A guided setup (**Puesta en marcha**) opens on first launch and while permissions or the storage choice are missing: one card per missing permission, then "Solo en este móvil" or "También en mi servidor", with **Pegar enlace de configuración** first and typed address and password second, then an automatic connection check with a plain ✅ or ❌. The choice "only on this phone" is remembered. It is also reachable from Ajustes.
- The main screen shows a card at the top when no server is connected or the server refuses the password, with one action; a phone reinstalled without its server no longer stays silent. The status card and its texts use plain words.
- Ajustes is reorganised: a summary (calls, server, transcription), Permisos collapsed to one line when complete, Servidor as a status card with Cambiar and Desconectar (the address and password fields only appear in a dialog), Transcripción as one line per engine that opens to the keys, typed keys and the server-keys switch under Avanzado, Compartir configuración, Grabación, Diagnóstico.
- Sharing the configuration no longer shows a switch that cannot be turned on: the link always carries the server and password, a working checkbox adds the typed keys when there are any, and otherwise a note says the server supplies them. **Pegar enlace de configuración** reads a link from the clipboard (also inside a chat message) with the same confirmation and security as a tapped link.
- Texts: no "receptor", "token", "plan B" or "cupo"; Cloudflare is the reserve engine.

## 1.10.0

- Settings has three new parts. **Servidor**: address and password fields, **Probar conexión** (an authenticated `GET /config`, ✅ or ❌ with the reason; a good test saves the server) and **Quitar servidor**. **Transcripción**: Gemini keys and Cloudflare accounts typed in the app, shown masked with their live status, plus **Usar las claves del servidor**. **Configuración**: **Compartir configuración** builds a `grabador://config#...` link that sets up another phone or restores a reinstall; opening it asks for confirmation and merges, never wipes.
- Typed keys are kept apart from the ones a server hands out: a server refresh never touches them, and removing the server drops only its keys. Without a server, transcription works with typed keys alone.
- A Gemini key refused by Google shows as rejected, not as rate-limited. When every Gemini key is out and there is no Cloudflare account, the recording waits for Gemini's next day instead of showing "no keys".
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
