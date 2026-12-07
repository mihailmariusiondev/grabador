#!/usr/bin/env python3
"""Grabador receiver, the phone's backup drawer: PUT /audio/<name>.m4a and PUT /texto/<name>.txt with `X-Sha256`, `X-Device: <name>`
(files them under <GRABADOR_DIR>/<name>/{audio,texto}; one shared token for every phone; no header = 400) and a bearer token.
The phone transcribes by itself and only copies here; the transcription command below is for phones of earlier versions.
PUT /log/<name>.log (the phone's own log files, at most LOG_MAX bytes, `X-Replace: 1` on a PUT over other bytes) is the one path that is a mirror, not an archive: the phone's current file takes the name
(<device>/log/<name>.log, replaced atomically, nothing kept). GET never serves a log.
HEAD on the same paths with the sha256 the caller holds in `X-Sha256`: 200 (that sha256 echoed) when the stored file has it, 409 when it has other bytes.
The stored hash is never revealed: it is the proof GET /texto accepts, so only a caller that already holds the bytes learns anything.
GET /config (same token) answers {"transcribes": true|false}: whether this server turns the audio it stores into texts (GRABADOR_TRANSCRIBE_CMD). It hands out no keys: the keys of the server's owner stay on the server.
Each audio PUT may carry `X-Languages: es,ro` (up to 5 codes): the languages the phone's person speaks; they are kept next to the audio (<device>/lang/<name>.txt) and given to the transcription command.
GET /texto/<name>.txt (same token, same `X-Device`) gives a phone back a transcript it lost in a reinstall, but only to a caller that proves it holds the audio:
`X-Audio-Sha256` must be the sha256 of the stored audio/<name>.m4a next to it, else 404 (so the shared token alone reads nothing). No listing, no audio download.
A text may be empty (a silent call) and at most TEXT_MAX; audio is 1 byte to MAX.
A re-transcribed text replaces the stored one only with `X-Replace: 1` on a plain PUT of a /texto path: the stored text first gets a second name, <device>/texto/old/<name>.<UTC time>.txt
(a hard link, then the new bytes take the name atomically), so no version is ever lost, GET /texto always gives the newest and `old/` is not reachable through any route.
Long recordings (Cloudflare's Free plan caps a request body at 100 MB) go in parts of at most PART_MAX: PUT with `X-Part: i`, `X-Parts: n`, `X-Part-Sha256` (this part) and
`X-Sha256` (the whole file). Parts wait in <GRABADOR_DIR>/parts/<key>/ (survives a restart, swept after 7 days, at most PARTS_BUDGET bytes in all); the request that completes the set
assembles them in incoming/, verifies the whole sha256 and publishes with link() like any other upload. `HEAD` with the whole `X-Sha256` answers 404 plus
`X-Have: 0,2,3` (parts already stored) so an interrupted upload resumes.

Binds to GRABADOR_BIND (loopback by default; put a private HTTPS reverse proxy in front). The body goes to incoming/ (same volume), is verified and fsynced, then
published with link(), which fails if the name exists: a stored file is never replaced and nothing is ever deleted.
The answer body is the sha256 of the file the caller sent (200), or "conflict" (409: other bytes are stored under that name).
Passwords: GRABADOR_TOKEN (one for everybody) and/or the file ${XDG_CONFIG_HOME:-~/.config}/grabador/tokens, one `<label> <token>` per line (the label is a person or phone name), read at every request so deleting a line revokes that phone.
`python3 receiver.py add-phone <label> --url https://...` adds a line with a new strong token and prints the grabador://config link that sets the phone up.
Transcription (optional): with GRABADOR_TRANSCRIBE_CMD (split like a shell would, but run without one) every stored audio that has no text is passed to `<cmd> <audio path>` with GRABADOR_LANGUAGES=es,ro in its environment;
its stdout (UTF-8) is the transcript and exit 0 means success; it becomes <device>/texto/<name>.txt like an uploaded text (never replacing one). One worker, a queue, GRABADOR_TRANSCRIBE_TIMEOUT seconds a run (3600),
retries with growing waits after a failure, a rescan at start so a restart loses nothing. Nothing is ever deleted. The phone then fetches the text with GET /texto;
a GET /texto that proves the audio (404: no text yet) queues it again for one run (no retry chain) when the worker gave up on it, at most once an hour per audio (TX_REQUEUE), so a transcription that failed for a day still arrives.
`X-Wait: <seconds>` (at most TX_WAIT_MAX) on that GET holds it while the audio is queued or being transcribed here, until its text appears, the run fails for good or the time ends; then 200 with the text or 404 as always. No header: the answer is immediate.
A failed run logs the reason from the command's stderr: each line up to its first colon, quoted spans, the audio's path and name and every run of 6+ digits (a phone number) removed, the last 300 characters.
Config: GRABADOR_TOKEN, GRABADOR_BIND, GRABADOR_DIR, GRABADOR_TRANSCRIBE_CMD, GRABADOR_TRANSCRIBE_TIMEOUT, all in the process environment.
"""
import argparse, base64, errno, hashlib, hmac, json, os, queue, re, secrets, shlex, shutil, signal, subprocess, sys, tempfile, threading, time
from urllib.parse import urlsplit
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HOME = Path.home()
BIND = os.environ.get("GRABADOR_BIND", "127.0.0.1:8080")
DATA = Path(os.environ.get("XDG_DATA_HOME") or HOME / ".local/share")
ROOT = Path(os.environ.get("GRABADOR_DIR") or DATA / "grabador")
INCOMING, PARTS = ROOT / "incoming", ROOT / "parts"
EXT = {"audio": "m4a", "texto": "txt", "log": "log"}
MAX, TEXT_MAX, LOG_MAX = 500 * 1024 * 1024, 1 << 20, 8 << 20
NAME = re.compile(r"^[0-9A-Za-z_+-][0-9A-Za-z_+.-]{0,119}$")  # no leading dot
DEVICE = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
RESERVED = {".", "..", "audio", "texto", "incoming", "state", "parts"}  # the root's own folders (the old legacy ones included) can never be a device
HEX = re.compile(r"^[0-9a-f]{64}$")
RID = re.compile(r"_([0-9a-f]{12})\.(m4a|txt)$")
SLOTS = threading.BoundedSemaphore(4)  # uploads at once; more get 503 and the phone retries
PART_MAX, PARTS_MAX, PART_TTL, PARTS_BUDGET = 8 << 20, 64, 7 * 86400, 4 << 30  # one part (what the phone sends), parts per file (64 x 8 MiB covers MAX), staging lifetime, staging bytes in all
ASSEMBLY = threading.Lock()  # one assembly at a time: two requests that both complete a set must not both write it
SUPERSEDE = threading.Lock()  # one text replacement at a time: two replacements of one name must each keep the version they find
swept = [0.0]
LANGS = re.compile(r"^[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8})*$")  # one language code, BCP 47 shaped; at most MAX_LANGS in a header
MAX_LANGS = 5
TOKEN_OK = re.compile(r"^[A-Za-z0-9._~+/=-]{8,512}$")  # what the app accepts as a password
TX_TIMEOUT = int(os.environ.get("GRABADOR_TRANSCRIBE_TIMEOUT") or 3600)  # seconds one run of the transcription command may take
TX_BACKOFF = (30, 120, 600, 3600)  # seconds waited after the 1st, 2nd... failure of one audio; then it waits for a restart, a new upload of that audio or a phone asking for its text
TX_WAIT_MAX = 240  # seconds a GET /texto with X-Wait may be held
TX_REQUEUE = 3600  # seconds between two queueings of one audio that a phone's GET /texto asked for
SHAS = {}  # (path, inode, size, mtime_ns) -> sha256 of a stored audio: it is never replaced, so the same stat is the same bytes; GET and HEAD stop re-reading hours of audio on every poll


def tokens_file():
    return Path(os.environ.get("XDG_CONFIG_HOME") or HOME / ".config") / "grabador" / "tokens"


def tokens():
    """Every password that opens the receiver right now: GRABADOR_TOKEN and the last word of each `<label> <token>` line of the tokens file (read each time: a deleted line is a revoked phone)."""
    out = [os.environ["GRABADOR_TOKEN"]] if os.environ.get("GRABADOR_TOKEN") else []
    try:
        for line in tokens_file().read_text().splitlines():
            label, _, tok = line.strip().rpartition(" ")
            if label.strip() and not label.startswith("#") and TOKEN_OK.match(tok):
                out.append(tok)
    except OSError:
        pass
    return out


def languages(value):
    """The `X-Languages` header as "es,ro": None when absent, False when it is not up to MAX_LANGS language codes."""
    if value is None:
        return None
    codes = [c.strip() for c in value.split(",")]
    return ",".join(c.lower() for c in codes) if 1 <= len(codes) <= MAX_LANGS and all(LANGS.match(c) for c in codes) else False


def lang_file(audio):
    return audio.parent.parent / "lang" / f"{audio.stem}.txt"


def note_languages(audio, langs):
    """Keep what the phone said its person speaks next to the audio, for the transcriber (temp file + rename)."""
    if not langs:
        return
    lang_file(audio).parent.mkdir(mode=0o700, exist_ok=True)
    tmp = INCOMING / f"{audio.name}.{threading.get_ident()}.lang"
    tmp.write_text(langs)
    os.replace(tmp, lang_file(audio))


def sha_file(p):
    fd = os.open(p, os.O_RDONLY | os.O_NOFOLLOW)  # a planted symlink is not a recording
    with open(fd, "rb") as f:
        st = os.fstat(f.fileno())
        key = (str(p), st.st_ino, st.st_size, st.st_mtime_ns) if p.parent.name == "audio" else None  # only stored audio: texts are replaced and temp names are reused
        if key in SHAS:
            return SHAS[key]
        h = hashlib.sha256()
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    if key:
        if len(SHAS) >= 4096:  # shortcut: forgets everything when full, one more read per file; use an LRU if it ever matters
            SHAS.clear()
        SHAS[key] = h.hexdigest()
    return h.hexdigest()


def stage(final, want):
    """Staging folder of one file's parts: the same phone, name and whole hash always find the same one."""
    return PARTS / hashlib.sha256(f"{final}\0{want}".encode()).hexdigest()


def have(d):
    return sorted(int(p.name) for p in d.iterdir() if p.name.isdigit()) if d.is_dir() else []


def staged():
    return sum(p.stat().st_size for p in PARTS.rglob("*") if p.is_file())


def archive_name(final):
    """texto/old/<name>.<UTC time>.txt, a free one."""
    old, stamp = final.parent / "old", time.strftime("%Y%m%dT%H%M%SZ", time.gmtime())
    return next(p for n in range(1000) if not (p := old / f"{final.stem}.{stamp}{f'-{n}' if n else ''}.txt").exists())


def sync_dirs(*dirs):
    for d in dirs:
        fd = os.open(d, os.O_RDONLY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)


def sweep_parts():
    """Staging folders untouched for PART_TTL: a phone that never came back. Recordings are never touched."""
    swept[0] = time.time()
    for d in PARTS.iterdir():
        if d.is_dir() and d.stat().st_mtime < time.time() - PART_TTL:
            shutil.rmtree(d, ignore_errors=True)


def wait_seconds(header):
    """The seconds an `X-Wait` header asks for: 0 when absent or not a plain number, never more than TX_WAIT_MAX."""
    return min(int(header), TX_WAIT_MAX) if header and len(header) <= 4 and header.isascii() and header.isdigit() else 0


class H(BaseHTTPRequestHandler):
    timeout = 60  # a stalled client must not hold a thread forever (per read; the total deadline is in store)
    server_version, sys_version = "grabador", ""  # no Python version in the Server header


    def reply(self, code, body="", sha=None, ctype=None):
        data = (body + "\n").encode()
        self.send_response(code)
        if sha:
            self.send_header("X-Sha256", sha)
        if ctype:
            self.send_header("Content-Type", ctype)
            self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)

    def authorized(self):
        got = self.headers.get("Authorization", "").encode()
        return any([hmac.compare_digest(got, ("Bearer " + t).encode()) for t in tokens()])  # a list, not a generator: every password is compared

    def target(self, texto=False):
        m = re.fullmatch(r"/(audio|texto|log)/([^/]+)\.(m4a|txt|log)", self.path)
        if not m or EXT[m[1]] != m[3] or not NAME.match(m[2]) or (texto and m[1] != "texto"):
            return None
        dev = self.headers.get("X-Device", "")
        if not DEVICE.fullmatch(dev) or dev.lower() in RESERVED:
            return None
        return ROOT / dev / m[1] / f"{m[2]}.{m[3]}"

    def do_GET(self):
        if not self.authorized():
            return self.reply(401, "unauthorized")
        if self.path != "/config":  # no listing, no audio: the config, and a transcript to whoever proves it holds the audio
            return self.get_text()
        self.reply(200, json.dumps({"transcribes": self.server.transcriber is not None}), ctype="application/json")  # no keys, ever

    def get_text(self):
        final = self.target(texto=True)
        proof = self.headers.get("X-Audio-Sha256", "").lower()
        audio = final and final.parent.parent / "audio" / (final.stem + ".m4a")
        try:
            proven = bool(final and HEX.match(proof) and audio.is_file() and hmac.compare_digest(sha_file(audio), proof))
            if proven and not final.is_file() and self.server.transcriber:
                self.server.transcriber.again(audio)  # the phone holds the audio and has no text: a worker that gave up gets another go
                self.server.transcriber.wait(audio, final, wait_seconds(self.headers.get("X-Wait")))
            if not (proven and final.is_file()):
                return self.reply(404, "not found")  # one answer for every reason: no oracle for names
            fd = os.open(final, os.O_RDONLY | os.O_NOFOLLOW)
            with open(fd, "rb") as f:
                data = f.read(TEXT_MAX + 1)
            if len(data) > TEXT_MAX:  # an old file over the cap is never served cut short with a hash that would vouch for the prefix
                return self.reply(404, "not found")
        except OSError:
            return self.reply(404, "not found")
        self.send_response(200)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Sha256", hashlib.sha256(data).hexdigest())
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_HEAD(self):
        if not self.authorized():
            return self.reply(401, "unauthorized")
        final = self.target()
        if not final:
            return self.reply(400, "bad request")
        if not final.is_file():
            want = self.headers.get("X-Sha256", "").lower()
            if HEX.match(want):  # a chunked upload asks which parts are already here
                self.send_response(404)
                self.send_header("X-Have", ",".join(map(str, have(stage(final, want)))))
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            return self.reply(404, "missing")
        want = self.headers.get("X-Sha256", "").lower()
        if HEX.match(want) and hmac.compare_digest(sha_file(final).encode(), want.encode()):
            return self.reply(200, want, sha=want)
        self.reply(409, "conflict")  # other bytes, or a caller that did not say which it holds: no hash either way

    def do_PUT(self):
        if not self.authorized():
            self.close_connection = True  # the body was not read: do not parse it as the next request
            return self.reply(401, "unauthorized")
        final, want, length = self.target(), self.headers.get("X-Sha256", "").lower(), self.headers.get("Content-Length", "")
        lo, hi = {"texto": (0, TEXT_MAX), "log": (0, LOG_MAX)}.get(final.parent.name, (1, MAX)) if final else (1, MAX)  # a silent call's transcript is empty; audio never is
        if not final or not HEX.match(want) or not length.isdigit() or self.headers.get("Transfer-Encoding") \
                or len(self.headers.get_all("Content-Length")) != 1 or not lo <= int(length) <= hi:
            self.close_connection = True  # the body was not read: do not parse it as the next request
            return self.reply(400 if not length.isdigit() or int(length) <= hi else 413, "bad request")
        self.langs = languages(self.headers.get("X-Languages")) if final.parent.name == "audio" else None  # per request: a connection serves many
        if self.langs is False:
            self.close_connection = True
            return self.reply(400, "bad request")
        part = self.part_header()
        replace = self.headers.get("X-Replace")
        if replace is not None and (replace != "1" or part or final.parent.name == "audio"):  # only a whole text or log can replace one
            self.close_connection = True
            return self.reply(400, "bad request")
        if part is False or (part and (final.parent.name != "audio" or not 0 < int(length) <= PART_MAX)):  # a text or a log is one request: parts could add up past what GET serves
            self.close_connection = True
            return self.reply(400 if part is False or final.parent.name != "audio" or not int(length) else 413, "bad request")
        if not SLOTS.acquire(blocking=False):
            self.close_connection = True
            return self.reply(503, "busy")
        try:
            self.part(final, want, int(length), *part) if part else self.store(final, want, int(length), replace == "1")
        finally:
            SLOTS.release()

    def part_header(self):
        """(index, count, sha of this part), None when this is a plain upload, False when the part headers are bad."""
        i, n, ps = (self.headers.get(k) for k in ("X-Part", "X-Parts", "X-Part-Sha256"))
        if i is None and n is None and ps is None:
            return None
        if not (i and n and i.isdigit() and n.isdigit() and ps and HEX.match(ps.lower())) or not 2 <= int(n) <= PARTS_MAX or int(i) >= int(n):
            return False
        return int(i), int(n), ps.lower()

    def read_body(self, tmp, size):
        """The next [size] body bytes into [tmp], fsynced; their sha256, or None when the client cut the body short or took too long."""
        deadline = time.monotonic() + 300 + size / 65536  # whole body at >= 64 KiB/s, plus slack
        h, left = hashlib.sha256(), size
        with open(tmp, "wb") as f:
            while left and time.monotonic() < deadline:
                b = self.rfile.read1(min(left, 1 << 20))  # one socket read at a time: the deadline is checked between reads, a trickle cannot hold the slot
                if not b:
                    break
                f.write(b); h.update(b); left -= len(b)
            f.flush(); os.fsync(f.fileno())
        return h.hexdigest() if not left else None

    def storage_error(self, e):
        """Disk full, client gone, read timeout: logged without the name."""
        self.close_connection = True
        sys.stderr.write(f"PUT failed errno={e.errno} {self.rid()}\n")
        try:
            self.reply(507 if e.errno == errno.ENOSPC else 500, "storage error")
        except OSError:
            pass

    def supersede(self, tmp, final):
        """Other text under this name and a caller that asked to replace it: the old bytes get their own name first (link, never a delete), then the new ones take the name. A log is the phone's current file: it just takes the name."""
        if final.parent.name == "log":
            os.replace(tmp, final)
            sync_dirs(final.parent, final.parent.parent, ROOT)
            return
        with SUPERSEDE:
            if sha_file(final) == sha_file(tmp):  # an identical replacement got here first: nothing more to keep
                return
            (final.parent / "old").mkdir(mode=0o700, exist_ok=True)
            os.link(final, archive_name(final))
            sync_dirs(final.parent / "old")  # the old version is durable before it loses its name
            os.replace(tmp, final)  # atomic: a reader sees the old text or the new one
            sync_dirs(final.parent / "old", final.parent, final.parent.parent, ROOT)

    def store(self, final, want, size, replace=False):
        tmp = INCOMING / f"{final.name}.{threading.get_ident()}.part"
        try:
            for d in (final.parent.parent, final.parent):  # a new device folder, owner-only
                d.mkdir(mode=0o700, exist_ok=True)
            got = self.read_body(tmp, size)
            if got is None:
                self.close_connection = True
                return self.reply(422, "short body")
            if got != want:
                return self.reply(422, "sha256 mismatch")
            if final.parent.name == "audio" and not final.exists():
                note_languages(final, self.langs)
            try:
                os.link(tmp, final)  # atomic, and never replaces: two racing uploads of one name cannot both win
            except FileExistsError:
                if sha_file(final) == want:
                    self.transcribe(final)  # a text that never came (a crash, a failed run) gets another go
                    return self.reply(200, want)
                if not replace:
                    return self.reply(409, "conflict")
                self.supersede(tmp, final)
                return self.reply(200, want)
            sync_dirs(final.parent, final.parent.parent, ROOT)  # the file, its device folder and the folder that holds that one
            self.transcribe(final)
            self.reply(200, want)
        except OSError as e:
            self.storage_error(e)
        finally:
            tmp.unlink(missing_ok=True)

    def part(self, final, want, size, i, n, part_sha):
        """Store part i of n; the request that completes the set assembles and publishes the file."""
        d = stage(final, want)
        tmp = d / f".{i}.{threading.get_ident()}.tmp"
        try:
            if PARTS.is_dir() and staged() + size > PARTS_BUDGET:  # staging cannot fill the disk, whoever asks (after dropping what expired: a phone that never came back must not block the rest)
                sweep_parts()
            if PARTS.is_dir() and staged() + size > PARTS_BUDGET:
                self.close_connection = True
                return self.reply(507, "staging full")
            for x in (final.parent.parent, final.parent, PARTS, d):
                x.mkdir(mode=0o700, exist_ok=True)
            got = self.read_body(tmp, size)
            if got is None:
                self.close_connection = True
                return self.reply(422, "short body")
            if got != part_sha:
                return self.reply(422, "sha256 mismatch")
            if final.exists():  # a late or repeated part of a file that is already published: only the answer is left to give
                shutil.rmtree(d, ignore_errors=True)
                return self.reply(200, want) if sha_file(final) == want else self.reply(409, "conflict")
            os.replace(tmp, d / str(i))  # the same part again replaces itself; whole-file verification guards the result
            os.utime(d)
            if time.time() - swept[0] > 3600:
                sweep_parts()
            if have(d) != list(range(n)):
                return self.reply(200, part_sha)
            self.assemble(final, want, d, n)
        except OSError as e:
            self.storage_error(e)
        finally:
            tmp.unlink(missing_ok=True)

    def assemble(self, final, want, d, n):
        with ASSEMBLY:
            if not final.exists():
                if have(d) != list(range(n)):  # parts vanished (a sweep): the phone asks HEAD again and resends
                    return self.reply(500, "parts missing")
                out = INCOMING / f"{final.name}.{threading.get_ident()}.part"
                try:
                    h, total = hashlib.sha256(), 0
                    with open(out, "wb") as o:
                        for k in range(n):
                            with open(d / str(k), "rb") as f:
                                for b in iter(lambda: f.read(1 << 20), b""):
                                    o.write(b); h.update(b); total += len(b)
                        o.flush(); os.fsync(o.fileno())
                    if total > MAX or h.hexdigest() != want:  # these parts can never be right: start over
                        shutil.rmtree(d, ignore_errors=True)
                        return self.reply(413 if total > MAX else 422, "too big" if total > MAX else "sha256 mismatch")
                    try:
                        note_languages(final, self.langs)
                        os.link(out, final)  # never replaces; a file that appeared meanwhile is compared below
                        sync_dirs(final.parent, final.parent.parent, ROOT)
                    except FileExistsError:
                        pass
                finally:
                    out.unlink(missing_ok=True)
            shutil.rmtree(d, ignore_errors=True)
            if sha_file(final) == want:
                self.transcribe(final)
                return self.reply(200, want)
            self.reply(409, "conflict")

    def transcribe(self, audio):
        """Queue a stored audio for the server's transcription command, when it has one and the audio is an audio."""
        if self.server.transcriber and audio.parent.name == "audio":
            self.server.transcriber.add(audio)

    def rid(self):
        m = RID.search(getattr(self, "path", "") or "")
        return m[1] if m else "-"

    # Logs never carry the path or the request line: the name holds the phone number.
    def log_request(self, code="-", size="-"):
        sys.stderr.write(f"{self.command} {code} {self.rid()}\n")

    def log_message(self, fmt, *a):
        sys.stderr.write(f"{self.command} error: {fmt}\n")


class Transcriber:
    """The server's own transcription: one thread runs [argv] + [audio path] for every stored audio without a text. See the module docstring for the contract."""

    def __init__(self, argv):
        self.argv, self.q, self.queued, self.lock, self.stopped = argv, queue.Queue(), set(), threading.Lock(), threading.Event()
        self.asked = {}  # audio -> monotonic time of its last queueing by a phone's GET
        threading.Thread(target=self.run, daemon=True).start()
        for a in sorted(ROOT.glob("*/audio/*.m4a")):  # a restart loses no work: whatever has no text is queued again
            if DEVICE.fullmatch(a.parent.parent.name) and a.parent.parent.name.lower() not in RESERVED and NAME.match(a.stem) and a.is_file() and not a.is_symlink():
                self.add(a)

    def add(self, audio, attempt=0):
        with self.lock:
            if attempt == 0 and audio in self.queued:
                return
            self.queued.add(audio)
        self.q.put((audio, attempt))

    def again(self, audio):
        """A phone proved it holds [audio] and has no text: queue it unless it is queued already or was queued this way in the last TX_REQUEUE seconds."""
        with self.lock:
            now = time.monotonic()
            if audio in self.queued or now - self.asked.get(audio, -TX_REQUEUE) < TX_REQUEUE:
                return
            self.asked[audio] = now
        self.add(audio, len(TX_BACKOFF))  # a single run: no retry chain, so an audio that always fails costs one run an hour at most, and only while a phone keeps asking

    def wait(self, audio, final, seconds):
        """Holds the caller's thread (the server is threaded) until [final] exists, [audio] is neither queued nor running any more, or [seconds] pass. Polled: a stat every 0.2 s per held phone."""
        end = time.monotonic() + seconds
        while not final.is_file() and not self.stopped.is_set() and time.monotonic() < end:
            with self.lock:
                if audio not in self.queued:
                    return
            self.stopped.wait(0.2)

    def stop(self):
        self.stopped.set()

    def run(self):
        while not self.stopped.is_set():
            try:
                audio, attempt = self.q.get(timeout=0.5)
            except queue.Empty:
                continue
            try:
                ok = self.once(audio)
            except Exception as e:  # nothing here may kill the worker; the name stays out of the log
                sys.stderr.write(f"transcribe error {type(e).__name__} {rid(audio.name)}\n")
                ok = False
            if not ok and attempt < len(TX_BACKOFF):
                t = threading.Timer(TX_BACKOFF[attempt], self.add, (audio, attempt + 1))
                t.daemon = True
                t.start()
            else:
                with self.lock:
                    self.queued.discard(audio)

    def once(self, audio):
        """True when the audio now has a text (or already had one), False when this run failed."""
        final = audio.parent.parent / "texto" / f"{audio.stem}.txt"
        if final.exists():
            return True
        try:
            langs = lang_file(audio).read_text().strip()
        except OSError:
            langs = ""
        # Own session: on a timeout the whole group dies, not only the command's first process (a shell wrapper would leave the real work running and holding its locks).
        # Own TMPDIR, removed after the run: a killed command cannot clean up its copies of the call.
        tmp = tempfile.mkdtemp(prefix="grabador-tx.")
        try:
            with subprocess.Popen([*self.argv, str(audio)], env={**{k: v for k, v in os.environ.items() if k != "GRABADOR_TOKEN"}, "GRABADOR_LANGUAGES": langs if languages(langs) else "", "TMPDIR": tmp},  # the passwords are the receiver's, not the command's
                                  stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE, start_new_session=True) as p:  # leaving the block waits for the killed child
                try:
                    out, err = p.communicate(timeout=TX_TIMEOUT)
                except subprocess.TimeoutExpired:
                    os.killpg(p.pid, signal.SIGKILL)
                    raise
        finally:
            shutil.rmtree(tmp, ignore_errors=True)
        if p.returncode != 0 or len(out) > TEXT_MAX:
            sys.stderr.write(f"transcribe failed rc={p.returncode} {rid(audio.name)} stderr: {stderr_tail(err, audio)}\n")
            return False
        try:
            out.decode("utf-8")
        except UnicodeDecodeError:
            sys.stderr.write(f"transcribe failed not-utf8 {rid(audio.name)}\n")
            return False
        tmp = INCOMING / f"{final.name}.{threading.get_ident()}.tx"
        try:
            final.parent.mkdir(mode=0o700, exist_ok=True)
            with open(tmp, "wb") as f:
                f.write(out); f.flush(); os.fsync(f.fileno())
            try:
                os.link(tmp, final)  # never replaces: the phone's own text, if it got here first, stays
                sync_dirs(final.parent, final.parent.parent, ROOT)
            except FileExistsError:
                pass
        finally:
            tmp.unlink(missing_ok=True)
        return True


def stderr_tail(raw, audio):
    """The reason a command failed, safe to log: each stderr line cut at its first colon (what follows may be words of the call: "...: line repeated: <text>"), quoted spans and the audio's path or name removed,
    runs of 6+ digits (phone numbers) hidden, the last 300 characters. Cleaned first, then cut, so a cut never leaves half a name.
    shortcut: a line with no colon and no quotes is kept as it is (80 characters at most); a command must not print the call to stderr."""
    text = raw[-4096:].decode("utf-8", "replace").replace(str(audio), "<audio>").replace(audio.name, "<audio>")
    text = re.sub(r"\"[^\"]*\"|'[^']*'|«[^»]*»", "", text)
    reasons = (" ".join(line.split(":", 1)[0].split())[:80] for line in text.splitlines())
    return re.sub(r"\d{6,}", "#", " | ".join(r for r in reasons if r))[-300:]


def rid(name):
    m = RID.search(name)
    return m[1] if m else "-"


class Server(ThreadingHTTPServer):
    daemon_threads = True
    transcriber = None

    def handle_error(self, request, client_address):  # the default traceback can hold the file name
        sys.stderr.write(f"handler error: {sys.exc_info()[0].__name__}\n")

    def server_close(self):
        if self.transcriber:
            self.transcriber.stop()
        super().server_close()


def serve(bind):
    if not tokens():
        sys.exit("Set GRABADOR_TOKEN in the receiver environment, or add a phone: python3 receiver.py add-phone <label> --url https://...")
    for d in (INCOMING, PARTS):
        d.mkdir(parents=True, exist_ok=True, mode=0o700)
    for p in INCOMING.iterdir():  # leftovers of a crash mid-upload (parts/ is kept: that is what resuming needs)
        p.unlink(missing_ok=True)
    sweep_parts()
    host, port = bind.rsplit(":", 1)
    srv = Server((host, int(port)), H)
    if argv := shlex.split(os.environ.get("GRABADOR_TRANSCRIBE_CMD", "")):
        srv.transcriber = Transcriber(argv)
    return srv


def https_origin(url):
    """https://host[:port] of [url], or None when it is anything but a plain HTTPS address (what the app accepts)."""
    u = urlsplit(url.strip())
    try:
        port = u.port
    except ValueError:
        return None
    if u.scheme.lower() != "https" or not u.hostname or "@" in u.netloc or u.query or u.fragment or u.path not in ("", "/") or port == 0:
        return None
    return "https://" + u.netloc


def add_phone(label, url):
    """Append `<label> <new token>` to the tokens file (0600) and return the configuration link of that phone: server and password, no keys."""
    origin, label = https_origin(url), label.strip()
    if not origin:
        sys.exit("--url must be a plain https address, like https://grabador.example.com")
    if not label or label.startswith("#") or any(c in label for c in "\r\n\0"):
        sys.exit("The label is the phone or person's name: one line, not starting with #")
    path = tokens_file()
    path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    try:
        text = path.read_text()
    except FileNotFoundError:
        text = ""
    if any(l.strip().rpartition(" ")[0].strip().lower() == label.lower() for l in text.splitlines()):
        sys.exit(f"{label!r} already has a password: delete its line from {path} first")
    token = secrets.token_urlsafe(32)
    fd = os.open(path, os.O_WRONLY | os.O_APPEND | os.O_CREAT, 0o600)
    with os.fdopen(fd, "a") as f:
        os.fchmod(f.fileno(), 0o600)
        f.write(("\n" if text and not text.endswith("\n") else "") + f"{label} {token}\n")
        f.flush(); os.fsync(f.fileno())
    body = json.dumps({"v": 1, "server": {"url": origin, "token": token}, "gemini": [], "cf": []}, separators=(",", ":"))
    return "grabador://config#" + base64.urlsafe_b64encode(body.encode()).rstrip(b"=").decode()


if __name__ == "__main__":
    if sys.argv[1:2] == ["add-phone"]:
        a = argparse.ArgumentParser(prog="receiver.py add-phone", description="New password for one phone; prints the link that configures it.")
        a.add_argument("label")
        a.add_argument("--url", required=True, help="the https address the phone will use")
        args = a.parse_args(sys.argv[2:])
        print(add_phone(args.label, args.url))
    else:
        serve(BIND).serve_forever()
