#!/usr/bin/env python3
"""Grabador receiver, the phone's backup drawer: PUT /audio/<name>.m4a and PUT /texto/<name>.txt with `X-Sha256`, `X-Device: <name>`
(files them under <GRABADOR_DIR>/<name>/{audio,texto}; one shared token for every phone; no header = 400) and a bearer token.
HEAD on the same paths with the sha256 the caller holds in `X-Sha256`: 200 (that sha256 echoed) when the stored file has it, 409 when it has other bytes.
The stored hash is never revealed: it is the proof GET /texto accepts, so only a caller that already holds the bytes learns anything.
GET /config (same token) hands a phone its transcription keys (Workers AI when both Cloudflare variables are set; Gemini when set, a 503 only with neither; Gemini fields: `gemini` = the first key as a string for 1.8.0 phones, `gemini_keys` = the list, and `retx_daily` = this phone's share of the day's re-transcription requests; Groq only for phones before 1.9.2, when set), read from the environment at request time.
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
Config: GRABADOR_TOKEN, GRABADOR_BIND, GRABADOR_DIR, all in the process environment; /config reads CLOUDFLARE_ACCOUNT_ID, CLOUDFLARE_WORKERS_AI_TOKEN (Workers AI only; never the broad CLOUDFLARE_API_TOKEN) and the
variables named by TRANSCRIBE_GEMINI_KEYS (environment first, else the KEY=VALUE file ${XDG_CONFIG_HOME:-~/.config}/grabador/config; else just GEMINI_API_KEY; optional: left out of the answer when none) and, the same way, TRANSCRIBE_GROQ_KEYS (optional, old phones only), the keys themselves belong in the environment (for example a systemd EnvironmentFile), never in the config file.
"""
import errno, hashlib, hmac, json, os, re, shutil, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HOME = Path.home()
BIND = os.environ.get("GRABADOR_BIND", "127.0.0.1:8080")
CONFIG = Path(os.environ.get("XDG_CONFIG_HOME") or HOME / ".config") / "grabador" / "config"
DATA = Path(os.environ.get("XDG_DATA_HOME") or HOME / ".local/share")
ROOT = Path(os.environ.get("GRABADOR_DIR") or DATA / "grabador")
INCOMING, PARTS = ROOT / "incoming", ROOT / "parts"
EXT = {"audio": "m4a", "texto": "txt"}
MAX, TEXT_MAX = 500 * 1024 * 1024, 1 << 20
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
RETX_BASE, RETX_MIN, RETX_MAX = 300, 10, 1000  # requests a day per Gemini key for re-transcription; the least and the most one phone is told


def token():
    value = os.environ.get("GRABADOR_TOKEN")
    if not value:
        sys.exit("Set GRABADOR_TOKEN in the receiver environment")
    return value


def env_list(var):
    """Values of the env vars that [var] names, comma separated (environment first, else the CONFIG file; unset names are skipped)."""
    names = os.environ.get(var)
    if names is None:
        try:
            for line in CONFIG.read_text().splitlines():
                if line.startswith(var + "="):
                    names = line.split("=", 1)[1].strip()
        except OSError:
            pass
    return [v for n in (names or "").split(",") if (v := os.environ.get(n.strip()))]


def gemini_keys():
    """TRANSCRIBE_GEMINI_KEYS' values; when it names none, just GEMINI_API_KEY."""
    return env_list("TRANSCRIBE_GEMINI_KEYS") or ([os.environ["GEMINI_API_KEY"]] if os.environ.get("GEMINI_API_KEY") else [])


def phones_this_week():
    """Device folders that received an upload in the last 7 days (their audio or texto folder changed)."""
    since = time.time() - 7 * 86400
    return sum(1 for d in ROOT.iterdir() if d.is_dir() and DEVICE.fullmatch(d.name) and d.name.lower() not in RESERVED
               and any((d / k).is_dir() and (d / k).stat().st_mtime >= since for k in EXT))


def retx_daily(keys):
    """Gemini requests a day one phone may spend re-transcribing old texts: RETX_BASE per key (the free tier's share, the rest is for new calls), divided among the phones in use."""
    return max(RETX_MIN, min(RETX_MAX, RETX_BASE * keys // max(1, phones_this_week())))


def sha_file(p):
    h = hashlib.sha256()
    fd = os.open(p, os.O_RDONLY | os.O_NOFOLLOW)  # a planted symlink is not a recording
    with open(fd, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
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
        return hmac.compare_digest(self.headers.get("Authorization", "").encode(), ("Bearer " + self.server.token).encode())

    def target(self, texto=False):
        m = re.fullmatch(r"/(audio|texto)/([^/]+)\.(m4a|txt)", self.path)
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
        acct, tok = os.environ.get("CLOUDFLARE_ACCOUNT_ID"), os.environ.get("CLOUDFLARE_WORKERS_AI_TOKEN")  # the phones get the narrow token only
        out = {"cf": f"{acct}:{tok}"} if acct and tok else {}  # never half of the Cloudflare pair
        if groq := env_list("TRANSCRIBE_GROQ_KEYS"):  # only phones before 1.9.2 use these; later ones ignore the field
            out["groq"] = groq
        if gem := gemini_keys():  # first engine of the phones; without it they go straight to Workers AI
            out["gemini"] = gem[0]  # a string, what 1.8.0 phones read: a list there would be stored as one key
            out["gemini_keys"] = gem  # 1.9.0 and later rotate over these
            out["retx_daily"] = retx_daily(len(gem))  # 1.9.2 and later: this phone's share of the day's re-transcription requests
        if not ("cf" in out or gem):  # no engine at all
            return self.reply(503, "config unavailable")
        self.reply(200, json.dumps(out), ctype="application/json")

    def get_text(self):
        final = self.target(texto=True)
        proof = self.headers.get("X-Audio-Sha256", "").lower()
        audio = final and final.parent.parent / "audio" / (final.stem + ".m4a")
        try:
            if not (final and HEX.match(proof) and audio.is_file() and hmac.compare_digest(sha_file(audio), proof) and final.is_file()):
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
        lo, hi = (0, TEXT_MAX) if final and final.parent.name == "texto" else (1, MAX)  # a silent call's transcript is empty; audio never is
        if not final or not HEX.match(want) or not length.isdigit() or self.headers.get("Transfer-Encoding") \
                or len(self.headers.get_all("Content-Length")) != 1 or not lo <= int(length) <= hi:
            self.close_connection = True  # the body was not read: do not parse it as the next request
            return self.reply(400 if not length.isdigit() or int(length) <= hi else 413, "bad request")
        part = self.part_header()
        replace = self.headers.get("X-Replace")
        if replace is not None and (replace != "1" or part or final.parent.name != "texto"):  # only a whole text can replace one
            self.close_connection = True
            return self.reply(400, "bad request")
        if part is False or (part and (final.parent.name == "texto" or not 0 < int(length) <= PART_MAX)):  # a text is one request: parts could add up past what GET serves
            self.close_connection = True
            return self.reply(400 if part is False or final.parent.name == "texto" or not int(length) else 413, "bad request")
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
        """Other text under this name and a caller that asked to replace it: the old bytes get their own name first (link, never a delete), then the new ones take the name."""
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
            try:
                os.link(tmp, final)  # atomic, and never replaces: two racing uploads of one name cannot both win
            except FileExistsError:
                if sha_file(final) == want:
                    return self.reply(200, want)
                if not replace:
                    return self.reply(409, "conflict")
                self.supersede(tmp, final)
                return self.reply(200, want)
            sync_dirs(final.parent, final.parent.parent, ROOT)  # the file, its device folder and the folder that holds that one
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
                        os.link(out, final)  # never replaces; a file that appeared meanwhile is compared below
                        sync_dirs(final.parent, final.parent.parent, ROOT)
                    except FileExistsError:
                        pass
                finally:
                    out.unlink(missing_ok=True)
            shutil.rmtree(d, ignore_errors=True)
            self.reply(200, want) if sha_file(final) == want else self.reply(409, "conflict")

    def rid(self):
        m = RID.search(getattr(self, "path", "") or "")
        return m[1] if m else "-"

    # Logs never carry the path or the request line: the name holds the phone number.
    def log_request(self, code="-", size="-"):
        sys.stderr.write(f"{self.command} {code} {self.rid()}\n")

    def log_message(self, fmt, *a):
        sys.stderr.write(f"{self.command} error: {fmt}\n")


class Server(ThreadingHTTPServer):
    daemon_threads = True

    def handle_error(self, request, client_address):  # the default traceback can hold the file name
        sys.stderr.write(f"handler error: {sys.exc_info()[0].__name__}\n")


def serve(bind):
    receiver_token = token()
    for d in (INCOMING, PARTS):
        d.mkdir(parents=True, exist_ok=True, mode=0o700)
    for p in INCOMING.iterdir():  # leftovers of a crash mid-upload (parts/ is kept: that is what resuming needs)
        p.unlink(missing_ok=True)
    sweep_parts()
    host, port = bind.rsplit(":", 1)
    srv = Server((host, int(port)), H)
    srv.token = receiver_token
    return srv


if __name__ == "__main__":
    serve(BIND).serve_forever()
