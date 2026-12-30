#!/usr/bin/env python3
"""Grabador receiver, the phone's backup drawer: PUT /audio/<name>.m4a and PUT /texto/<name>.txt with `X-Sha256`, `X-Device: <name>`
(files them under <GRABADOR_DIR>/<name>/{audio,texto}; one shared token for every phone; no header = 400) and a bearer token.
The phone transcribes by itself and only copies here: this receiver never transcribes, and the one thing it serves back is a provisional text (below).
PUT /log/<name>.log (the phone's own log files, at most LOG_MAX bytes, `X-Replace: 1` on a PUT over other bytes) is the one path that is a mirror, not an archive: the phone's current file takes the name
(<device>/log/<name>.log, replaced atomically, nothing kept). GET never serves a log. The phone keeps 30 days of files of up to 256 KB, several a day (grabador.log is the one being written, grabador-<day>[-n].log the closed ones) and so does its copy:
each log that arrives deletes that phone's *.log files over LOG_DAYS days old, by the day in the name or by when they were written, never grabador.log and nothing outside its log folder.
HEAD on the same paths with the sha256 the caller holds in `X-Sha256`: 200 (that sha256 echoed) when the stored file has it, 409 when it has other bytes.
GET /config (same token) answers {"transcribes": false} (what a phone checks to know this is a receiver; it hands out no keys). GET /provisional/<recording id> (same token, `X-Device`) answers the provisional text of that phone's own recording: the file <device>/provisional/<name>.txt that the owner's GRABADOR_ON_AUDIO command
may leave, only while <device>/audio/<name>.m4a is here. The id is the 12 hex digits that end the name; nothing else is found by it, and another phone's folder is never looked into.
No other GET is served: no listing, no audio, no other text.
PUT /en-directo/<recording id>.txt is the text of a recording while it is being made (the phone sends it whole every few seconds): <device>/en-directo/<id>.txt, at most TEXT_MAX, replaced atomically, nothing kept,
for whatever on this machine reads it as it grows; GET never serves it. It goes when that recording's text arrives in /texto, or when the phone fetches its provisional one; one that arrives after that text is answered 200 and dropped,
and each one that arrives deletes that phone's live texts over LIVE_DAYS old (a recording with no text ever).
A text may be empty (a silent call) and at most TEXT_MAX; audio is 1 byte to MAX.
A re-transcribed text replaces the stored one only with `X-Replace: 1` on a plain PUT of a /texto path: the stored text first gets a second name, <device>/texto/old/<name>.<UTC time>.txt
(a hard link, then the new bytes take the name atomically), so no version is ever lost and `old/` is not reachable through any route.
PUT /archivos/<id>.bin is a file of a phone whose owner switched that copy on (a photo, a download), whole or in parts like audio; a line in /avisos says its name and folder.
PUT /avisos/<time>.jsonl holds notifications, SMS and calls of such a phone: JSON lines, 1 byte to TEXT_MAX, never replaced; what reads them may take the file away (the phone sends each one once).
Long recordings (Cloudflare's Free plan caps a request body at 100 MB) go in parts of at most PART_MAX: PUT with `X-Part: i`, `X-Parts: n`, `X-Part-Sha256` (this part) and
`X-Sha256` (the whole file). Parts wait in <GRABADOR_DIR>/parts/<key>/ (survives a restart, swept after 7 days, at most PARTS_BUDGET bytes in all); the request that completes the set
assembles them in incoming/, verifies the whole sha256 and publishes with link() like any other upload. `HEAD` with the whole `X-Sha256` answers 404 plus
`X-Have: 0,2,3` (parts already stored) so an interrupted upload resumes.

Binds to GRABADOR_BIND (loopback by default; put a private HTTPS reverse proxy in front). The body goes to incoming/ (same volume), is verified and fsynced, then
published with link(), which fails if the name exists: a stored recording is never replaced, and no recording or text is ever deleted (the live one above is not a stored text).
The answer body is the sha256 of the file the caller sent (200), or "conflict" (409: other bytes are stored under that name).
Passwords: GRABADOR_TOKEN (one for everybody) and/or the file ${XDG_CONFIG_HOME:-~/.config}/grabador/tokens, one `<label> <token>` per line (the label is a person or phone name), read at every request so deleting a line revokes that phone.
`python3 receiver.py add-phone <label> --url https://...` adds a line with a new strong token and prints the grabador://config link that sets the phone up.
GRABADOR_ON_AUDIO: a command of the owner's that is started with the path of each new audio at its end, once it is stored and never for one that was there. It must come back at once (`systemd-run` for a long job); how it ends changes no answer.
Config: GRABADOR_TOKEN, GRABADOR_BIND, GRABADOR_DIR, GRABADOR_ON_AUDIO, all in the process environment.
"""
import argparse, base64, errno, hashlib, hmac, json, os, re, secrets, shlex, shutil, subprocess, sys, threading, time
from urllib.parse import urlsplit
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HOME = Path.home()
BIND = os.environ.get("GRABADOR_BIND", "127.0.0.1:8080")
DATA = Path(os.environ.get("XDG_DATA_HOME") or HOME / ".local/share")
ROOT = Path(os.environ.get("GRABADOR_DIR") or DATA / "grabador")
INCOMING, PARTS = ROOT / "incoming", ROOT / "parts"
ON_AUDIO = shlex.split(os.environ.get("GRABADOR_ON_AUDIO", ""))
EXT = {"audio": "m4a", "texto": "txt", "log": "log", "avisos": "jsonl", "archivos": "bin", "en-directo": "txt"}
MAX, TEXT_MAX, LOG_MAX = 500 * 1024 * 1024, 1 << 20, 8 << 20
LIVE_DAYS = 1
LOG_DAYS, LOG_DAY = 30, re.compile(r"grabador-(\d{4}-\d\d-\d\d)(-\d+)?\.log")
NAME = re.compile(r"^[0-9A-Za-z_+-][0-9A-Za-z_+.-]{0,119}$")  # no leading dot
DEVICE = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
RESERVED = {".", "..", "audio", "texto", "incoming", "state", "parts"}  # the root's own folders (the old legacy ones included) can never be a device
PARTED = ("audio", "archivos")  # what may come in parts
HEX = re.compile(r"^[0-9a-f]{64}$")
PROVISIONAL = re.compile(r"/provisional/([0-9a-f]{12})")
LIVE_ID = re.compile(r"[0-9a-f]{12}")
DIGITS = re.compile(r"[0-9]{1,18}")  # not isdigit(): it takes "²", which int() refuses
RID = re.compile(r"_([0-9a-f]{12})\.(m4a|txt)$")
SLOTS = threading.BoundedSemaphore(4)  # uploads at once; more get 503 and the phone retries
PART_MAX, PARTS_MAX, PART_TTL, PARTS_BUDGET = 8 << 20, 64, 7 * 86400, 4 << 30  # one part (what the phone sends), parts per file (64 x 8 MiB covers MAX), staging lifetime, staging bytes in all
ASSEMBLY = threading.Lock()  # one assembly at a time: two requests that both complete a set must not both write it
SUPERSEDE = threading.Lock()  # one text replacement at a time: two replacements of one name must each keep the version they find
swept = [0.0]
TOKEN_OK = re.compile(r"^[A-Za-z0-9._~+/=-]{8,512}$")  # what the app accepts as a password
SHAS = {}  # (path, inode, size, mtime_ns) -> sha256 of a stored audio: it is never replaced, so the same stat is the same bytes; HEAD stops re-reading hours of audio on every poll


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
    total = 0
    for p in PARTS.rglob("*"):
        try:
            if p.is_file():
                total += p.stat().st_size
        except FileNotFoundError:  # another upload finished or replaced it meanwhile
            pass
    return total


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


def published(final):
    """[final] is new on the disk: durable, and the owner's command is told of an audio. Its failure is logged without the name, and costs nothing."""
    sync_dirs(final.parent, final.parent.parent, ROOT)  # the file, its device folder and the folder that holds that one
    if ON_AUDIO and final.parent.name == "audio":
        try:
            subprocess.run([*ON_AUDIO, str(final)], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=10, check=True, env={k: v for k, v in os.environ.items() if k != "GRABADOR_TOKEN"})
        except (OSError, subprocess.SubprocessError) as e:
            sys.stderr.write(f"GRABADOR_ON_AUDIO failed: {type(e).__name__} {getattr(e, 'returncode', '')}\n")


def drop_live(device, rid):
    """A better text of recording [rid] is here: the one written while it was made goes."""
    (device / "en-directo" / f"{rid}.txt").unlink(missing_ok=True)


def sweep_live(d):
    """The live texts of one phone's folder [d] that are over LIVE_DAYS old."""
    for p in d.glob("*.txt"):
        try:
            if p.lstat().st_mtime < time.time() - LIVE_DAYS * 86400:
                p.unlink()
        except OSError:  # another request got there first
            pass


def sweep_parts():
    """Staging folders untouched for PART_TTL: a phone that never came back. Recordings are never touched."""
    swept[0] = time.time()
    for d in PARTS.iterdir():
        if d.is_dir() and d.stat().st_mtime < time.time() - PART_TTL:
            shutil.rmtree(d, ignore_errors=True)


def sweep_logs(d):
    """The *.log files of one phone's log folder [d] that are over LOG_DAYS days old."""
    old = time.time() - LOG_DAYS * 86400
    day = time.strftime("%Y-%m-%d", time.localtime(old))
    for p in d.glob("*.log"):
        m = LOG_DAY.fullmatch(p.name)
        try:
            if p.name != "grabador.log" and p.is_file() and (p.lstat().st_mtime < old or (m and m[1] < day)):
                p.unlink()
        except OSError:  # another request got there first: the answer of this one is already out
            pass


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

    def target(self):
        m = re.fullmatch(r"/(audio|texto|log|avisos|archivos|en-directo)/([^/]+)\.(m4a|txt|log|jsonl|bin)", self.path)
        if not m or EXT[m[1]] != m[3] or not NAME.match(m[2]) or (m[1] == "en-directo" and not LIVE_ID.fullmatch(m[2])):
            return None
        dev = self.headers.get("X-Device", "")
        if not DEVICE.fullmatch(dev) or dev.lower() in RESERVED:
            return None
        return ROOT / dev / m[1] / f"{m[2]}.{m[3]}"

    def do_GET(self):
        if not self.authorized():
            return self.reply(401, "unauthorized")
        if m := PROVISIONAL.fullmatch(self.path):
            return self.provisional(m[1])
        if self.path != "/config":  # no listing, no audio, no other text
            return self.reply(404, "not found")
        self.reply(200, json.dumps({"transcribes": False}), ctype="application/json")  # no keys, ever; the field is what phones read to tell a receiver from any other server

    def provisional(self, rid):
        dev = self.headers.get("X-Device", "")
        if not DEVICE.fullmatch(dev) or dev.lower() in RESERVED:
            return self.reply(400, "bad request")
        for f in (ROOT / dev / "provisional").glob(f"*_{rid}.txt"):
            if NAME.match(f.stem) and (ROOT / dev / "audio" / f"{f.stem}.m4a").is_file():
                drop_live(ROOT / dev, rid)
                return self.reply(200, f.read_text(errors="replace").strip(), ctype="text/plain; charset=utf-8")
        self.reply(404, "missing")

    def do_HEAD(self):
        if not self.authorized():
            return self.reply(401, "unauthorized")
        final = self.target()
        if not final:
            return self.reply(400, "bad request")
        want = self.headers.get("X-Sha256", "").lower()
        if not final.is_file():
            if HEX.match(want):  # a chunked upload asks which parts are already here
                self.send_response(404)
                self.send_header("X-Have", ",".join(map(str, have(stage(final, want)))))
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            return self.reply(404, "missing")
        if HEX.match(want) and hmac.compare_digest(sha_file(final).encode(), want.encode()):
            return self.reply(200, want, sha=want)
        self.reply(409, "conflict")  # other bytes, or a caller that did not say which it holds: no hash either way

    def do_PUT(self):
        if not self.authorized():
            self.close_connection = True  # the body was not read: do not parse it as the next request
            return self.reply(401, "unauthorized")
        final, want, length = self.target(), self.headers.get("X-Sha256", "").lower(), self.headers.get("Content-Length", "")
        lo, hi = {"texto": (0, TEXT_MAX), "en-directo": (0, TEXT_MAX), "log": (0, LOG_MAX), "avisos": (1, TEXT_MAX)}.get(final.parent.name, (1, MAX)) if final else (1, MAX)  # a silent call's transcript is empty; audio never is
        if not final or not HEX.match(want) or not DIGITS.fullmatch(length) or self.headers.get("Transfer-Encoding") \
                or len(self.headers.get_all("Content-Length")) != 1 or not lo <= int(length) <= hi:
            self.close_connection = True  # the body was not read: do not parse it as the next request
            return self.reply(400 if not DIGITS.fullmatch(length) or int(length) <= hi else 413, "bad request")
        part = self.part_header()
        replace = self.headers.get("X-Replace")
        if replace is not None and (replace != "1" or part or final.parent.name not in ("texto", "log")):  # only a whole text or log can replace one
            self.close_connection = True
            return self.reply(400, "bad request")
        if part is False or (part and (final.parent.name not in PARTED or not 0 < int(length) <= PART_MAX)):  # a text or a log is one request: parts could add up past TEXT_MAX / LOG_MAX
            self.close_connection = True
            return self.reply(400 if part is False or final.parent.name not in PARTED or not int(length) else 413, "bad request")
        if not SLOTS.acquire(blocking=False):
            self.close_connection = True
            return self.reply(503, "busy")
        try:
            self.part(final, want, int(length), *part) if part else self.store(final, want, int(length), replace == "1")
            if final.parent.name == "log":
                sweep_logs(final.parent)
            if final.parent.name == "en-directo":
                sweep_live(final.parent)
        finally:
            SLOTS.release()

    def part_header(self):
        """(index, count, sha of this part), None when this is a plain upload, False when the part headers are bad."""
        i, n, ps = (self.headers.get(k) for k in ("X-Part", "X-Parts", "X-Part-Sha256"))
        if i is None and n is None and ps is None:
            return None
        if not (i and n and DIGITS.fullmatch(i) and DIGITS.fullmatch(n) and ps and HEX.match(ps.lower())) or not 2 <= int(n) <= PARTS_MAX or int(i) >= int(n):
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
            if final.parent.name == "en-directo":  # only as it is now: it takes the name, nothing kept
                if not any((final.parent.parent / "texto").glob(f"*_{final.stem}.txt")):  # a late one, after the recording's text: dropped
                    os.replace(tmp, final)
                return self.reply(200, want)
            if final.parent.name == "texto" and (m := RID.search(final.name)):
                drop_live(final.parent.parent, m[1])  # before the answer: whoever has it finds the live one gone
            try:
                os.link(tmp, final)  # atomic, and never replaces: two racing uploads of one name cannot both win
            except FileExistsError:
                if sha_file(final) == want:
                    return self.reply(200, want)
                if not replace:
                    return self.reply(409, "conflict")
                self.supersede(tmp, final)
                return self.reply(200, want)
            published(final)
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
                        published(final)
                    except FileExistsError:
                        pass
                finally:
                    out.unlink(missing_ok=True)
            shutil.rmtree(d, ignore_errors=True)
            if sha_file(final) == want:
                return self.reply(200, want)
            self.reply(409, "conflict")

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
    if not tokens():
        sys.exit("Set GRABADOR_TOKEN in the receiver environment, or add a phone: python3 receiver.py add-phone <label> --url https://...")
    for d in (INCOMING, PARTS):
        d.mkdir(parents=True, exist_ok=True, mode=0o700)
    for p in INCOMING.iterdir():  # leftovers of a crash mid-upload (parts/ is kept: that is what resuming needs)
        p.unlink(missing_ok=True)
    sweep_parts()
    host, port = bind.rsplit(":", 1)
    return Server((host, int(port)), H)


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
