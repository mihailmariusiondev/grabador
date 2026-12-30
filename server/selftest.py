#!/usr/bin/env python3
"""Offline check of the receiver, no network beyond 127.0.0.1: python3 server/selftest.py
Ephemeral port, temp dir; audio and text uploads, races, cut bodies, headers, 401, HEAD, X-Device folders, /config, chunked uploads,
the tokens file, add-phone and the phone's log files (replaced in place, never archived or read back, kept 30 days). The receiver never transcribes and serves back no audio and no text but a phone's own provisional one. The text of a recording being made is replaced in place and goes when a better one is here.
Every request carries X-Device (the phone always sends it) unless a test passes {"X-Device": None}."""
import base64, hashlib, http.client, json, os, re, socket, subprocess, sys, tempfile, threading, time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

tmp = tempfile.TemporaryDirectory()
os.umask(0o077)  # what the unit sets
KEYS = dict(CLOUDFLARE_ACCOUNT_ID="acct1", CLOUDFLARE_WORKERS_AI_TOKEN="cftok", CLOUDFLARE_API_TOKEN="BROAD-NEVER-SERVED", GEMINI_API_KEY="gk1")  # the receiver must never serve these
os.environ.clear()
os.environ.update(GRABADOR_DIR=tmp.name, XDG_CONFIG_HOME=tmp.name, GRABADOR_TOKEN="t0k", **KEYS)
sys.path.insert(0, str(Path(__file__).parent))
import receiver  # noqa: E402  (reads GRABADOR_DIR at import)

# --- receiver ---
srv = receiver.serve("127.0.0.1:0")
port = srv.server_address[1]
threading.Thread(target=srv.serve_forever, daemon=True).start()
DEV = "dev0"
AUDIO, TEXTO, INCOMING = Path(tmp.name, DEV, "audio"), Path(tmp.name, DEV, "texto"), Path(tmp.name, "incoming")


def finish():
    """Waits for the requests already answered: the receiver tidies up after its answer."""
    for t in threading.enumerate():
        if "process_request" in t.name:
            t.join(5)


def req(method, name, data=b"", sha=None, auth="Bearer t0k", headers=None, path=None):
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    h = {"X-Sha256": sha or hashlib.sha256(data).hexdigest(), "X-Device": DEV, **({"Authorization": auth} if auth else {}), **(headers or {})}
    h = {k: v for k, v in h.items() if v is not None}
    folder = "texto" if name.endswith((".txt", ".md")) else "log" if name.endswith(".log") else "audio"
    try:
        c.request(method, path or f"/{folder}/{name}", body=data if method == "PUT" else None, headers=h)
    except (BrokenPipeError, ConnectionResetError):  # an early refusal (413) may close before the whole body is sent; the answer is still readable
        pass
    r = c.getresponse()
    out = r.status, r.read().decode().strip(), r.getheader("X-Sha256")
    c.close()
    return out


def raw(head_lines, body=b""):
    s = socket.create_connection(("127.0.0.1", port), timeout=10)
    head_lines = [head_lines[0], f"X-Device: {DEV}", *head_lines[1:]]
    s.sendall(("\r\n".join(head_lines) + "\r\n\r\n").encode("latin-1") + body)
    return s


def status(s):
    data = s.recv(200)
    s.close()
    return int(data.split()[1])


def settle(cond, n=50):
    for _ in range(n):
        if cond():
            return True
        time.sleep(0.05)
    return False


def get(path, auth="Bearer t0k"):
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    c.request("GET", path, headers={"Authorization": auth} if auth else {})
    r = c.getresponse()
    out = r.status, r.getheader("Content-Type"), r.read().decode()
    c.close()
    return out


n, data = "2026-01-01_10-00-00_+34600_entrante_0123456789ab.m4a", b"x" * 100_000
sha = hashlib.sha256(data).hexdigest()
assert req("PUT", n, data, auth=None)[0] == 401
assert req("PUT", n, data, auth="Bearer no")[0] == 401
assert req("PUT", n, data, auth="Bearer ñ")[0] == 401  # non-ASCII bearer: 401, not a crash
assert req("HEAD", n, auth=None)[0] == 401
assert req("PUT", n, data, sha="0" * 64)[0] == 422 and not list(AUDIO.iterdir())
assert req("PUT", "../x.m4a", data)[0] in (400, 404)
assert req("PUT", "a%20b.m4a", data)[0] == 400
assert req("HEAD", n)[0] == 404
assert req("PUT", n, data)[:2] == (200, sha)
assert req("PUT", n, data)[:2] == (200, sha)  # re-upload: no-op
r = req("PUT", n, b"other")
assert r[0] == 409 and sha not in r[1] and r[2] is None and (AUDIO / n).read_bytes() == data  # the stored hash is never in a 409
assert req("HEAD", n, sha=sha) == (200, "", sha)  # re-confirm: the caller's own hash comes back
for wrong in ("0" * 64, "zz", "A" * 64):  # a caller that does not hold the bytes learns nothing: 409, no hash in headers or body
    r = req("HEAD", n, sha=wrong)
    assert r == (409, "", None), (wrong, r)
c = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
c.request("HEAD", f"/audio/{n}", headers={"Authorization": "Bearer t0k", "X-Device": DEV})  # no X-Sha256 at all
r = c.getresponse(); assert r.status == 409 and r.getheader("X-Sha256") is None; c.close()

for cl in ("abc", "-5", "0", "1e3", "\xb2", "9" * 5000):  # bad Content-Length
    s = raw([f"PUT /audio/{n} HTTP/1.1", "Host: x", "Authorization: Bearer t0k", f"X-Sha256: {sha}", f"Content-Length: {cl}"])
    assert status(s) == 400, cl
s = raw([f"PUT /audio/b{n} HTTP/1.1", "Host: x", "Authorization: Bearer t0k", f"X-Sha256: {sha}"])  # missing
assert status(s) == 400
s = raw([f"PUT /audio/b{n} HTTP/1.1", "Host: x", "Authorization: Bearer t0k", f"X-Sha256: {sha}", "Content-Length: 9", "Content-Length: 9"])
assert status(s) == 400
s = raw([f"PUT /audio/b{n} HTTP/1.1", "Host: x", "Authorization: Bearer t0k", f"X-Sha256: {sha}", f"Content-Length: {receiver.MAX + 1}"])
assert status(s) == 413

# a part removed by another upload between the listing and the look at it: not counted, no error
class Gone:
    def is_file(self):
        return True

    def stat(self):
        raise FileNotFoundError


real_parts, receiver.PARTS = receiver.PARTS, type("Tree", (), {"rglob": lambda self, pattern: [Gone()]})()
try:
    assert receiver.staged() == 0
finally:
    receiver.PARTS = real_parts

# interrupted body: the client sends a tenth and disappears; nothing is published, the temp file is gone
s = raw([f"PUT /audio/cut{n} HTTP/1.1", "Host: x", "Authorization: Bearer t0k", f"X-Sha256: {sha}", f"Content-Length: {len(data)}"], data[:10_000])
time.sleep(0.2)
s.close()
assert settle(lambda: not (AUDIO / f"cut{n}").exists() and not list(INCOMING.iterdir())), list(INCOMING.iterdir())

# concurrent PUTs of one name: same bytes all get 200; different bytes: exactly one wins, the others get 409 (no hash)
for i in range(5):
    name = f"2026-01-02_10-00-0{i}_manual_0123456789a{i}.m4a"
    bodies = [data] * 3 if i % 2 else [data, b"y" * 100_000, b"z" * 100_000]
    with ThreadPoolExecutor(3) as ex:
        res = list(ex.map(lambda b: (b, req("PUT", name, b)), bodies))
    stored = (AUDIO / name).read_bytes()
    winners = [b for b, r in res if r[0] == 200]
    assert all((r[0] == 200 and r[1] == hashlib.sha256(stored).hexdigest()) or (r[0] == 409 and hashlib.sha256(stored).hexdigest() not in r[1]) for _, r in res), res
    assert winners and all(b == stored for b in winners) and (len(winners) == 3 if i % 2 else len(winners) == 1), res
assert settle(lambda: not list(INCOMING.iterdir()))

# leftovers of a crash are removed at start
(INCOMING / "x.part").write_bytes(b"1")
srv2 = receiver.serve("127.0.0.1:0")
assert settle(lambda: not list(INCOMING.iterdir()))
srv2.server_close()

# --- texts: own folder, same rules; may arrive before or after their audio ---
txt, body = "2026-01-01_10-00-00_+34600_entrante_0123456789ab.txt", "Hola, ¿qué tal?".encode()
assert req("PUT", n.replace(".m4a", ".txt"), body)[:2] == (200, hashlib.sha256(body).hexdigest())  # text after its audio
assert req("PUT", txt, body)[0] == 200 and (TEXTO / txt).read_bytes() == body  # repeat: no-op, one file
assert req("PUT", txt, b"other")[0] == 409 and (TEXTO / txt).read_bytes() == body  # never replaced
assert req("HEAD", txt, sha=hashlib.sha256(body).hexdigest())[2] == hashlib.sha256(body).hexdigest()
early = "2026-01-03_10-00-00_manual_0123456789ff.txt"
assert req("PUT", early, b"texto primero")[0] == 200 and not (AUDIO / early.replace(".txt", ".m4a")).exists()  # text before audio
assert req("PUT", early.replace(".txt", ".m4a"), data)[0] == 200  # its audio later
assert req("PUT", "x.md", body)[0] == 400 and req("PUT", "../texto/x.txt", body)[0] in (400, 404)
for wrong in (f"/audio/{txt}", f"/texto/{n}", "/texto/.hidden.txt", "/state/a.txt"):  # extension must match its folder
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    c.request("PUT", wrong, body=body, headers={"X-Sha256": hashlib.sha256(body).hexdigest(), "Authorization": "Bearer t0k"})
    assert c.getresponse().status == 400, wrong
    c.close()
assert sorted(p.name for p in TEXTO.iterdir()) == sorted([txt, early]), list(TEXTO.iterdir())
# an empty transcript (a silent call) is a valid text with its own sha256; an empty audio never is; a text over TEXT_MAX is refused up front
empty = "2026-01-04_10-00-00_manual_0123456789aa.txt"
esha = hashlib.sha256(b"").hexdigest()
assert req("PUT", empty, b"")[:2] == (200, esha) and (TEXTO / empty).read_bytes() == b"" and req("HEAD", empty)[2] == esha
assert req("PUT", empty, b"")[:2] == (200, esha)  # repeat: no-op
assert req("PUT", "2026-01-04_10-00-00_manual_0123456789bb.m4a", b"")[0] == 400  # empty audio: still no
assert req("PUT", "2026-01-04_10-00-00_manual_0123456789cc.txt", b"t" * (receiver.TEXT_MAX + 1))[0] == 413
assert req("PUT", "2026-01-04_10-00-00_manual_0123456789dd.txt", b"t" * receiver.TEXT_MAX)[0] == 200  # the cap itself fits
for k in ("cc", "dd"):
    (TEXTO / f"2026-01-04_10-00-00_manual_0123456789{k}.txt").unlink(missing_ok=True)
(TEXTO / empty).unlink()
# --- X-Device: one shared token, one folder pair per phone; no header at all is refused (every phone since 1.4 sends it) ---
dn, dev = "2026-02-01_10-00-00_manual_0123456789aa.m4a", {"X-Device": "phone-1.a_B"}
assert req("HEAD", dn, headers=dev)[0] == 404 and not Path(tmp.name, "phone-1.a_B").exists()  # HEAD creates nothing
assert req("PUT", dn, data, headers={"X-Device": None})[0] == 400 and req("HEAD", dn, headers={"X-Device": None})[0] == 400  # no header: no legacy root any more
assert not (Path(tmp.name, "audio")).exists() and not (Path(tmp.name, "texto")).exists()
assert req("PUT", dn, data, headers=dev)[:2] == (200, sha)
stored = Path(tmp.name, "phone-1.a_B", "audio", dn)
assert stored.read_bytes() == data and not (AUDIO / dn).exists()
assert oct(stored.stat().st_mode & 0o777) == "0o600" and oct(stored.parent.stat().st_mode & 0o777) == "0o700" and oct(stored.parent.parent.stat().st_mode & 0o777) == "0o700"
assert req("HEAD", dn, sha=sha, headers=dev) == (200, "", sha) and req("HEAD", dn)[0] == 404  # not visible from another device
assert req("PUT", dn, b"other", headers=dev)[0] == 409  # never replaced inside a device either
assert req("PUT", dn, b"other", headers={"X-Device": "phone-2"})[0] == 200 and (Path(tmp.name, "phone-2", "audio", dn)).read_bytes() == b"other"  # same name, other phone
dt = dn.replace(".m4a", ".txt")
assert req("PUT", dt, body, headers=dev)[0] == 200 and (Path(tmp.name, "phone-1.a_B", "texto", dt)).read_bytes() == body and not (TEXTO / dt).exists()
assert req("PUT", dn, data)[:2] == (200, sha) and (AUDIO / dn).exists()  # the default test device shares no state with the other one
before = sorted(p.name for p in Path(tmp.name).iterdir())
for bad in ("", ".", "..", "audio", "texto", "incoming", "state", "AUDIO", "a/b", "a b", "x" * 65, "ñ", "..%2f", "a;b"):
    assert req("PUT", dn.replace("0123456789aa", "0123456789bb"), data, headers={"X-Device": bad})[0] == 400, repr(bad)
    assert req("HEAD", dn, headers={"X-Device": bad})[0] == 400, repr(bad)
assert req("PUT", dn.replace("0123456789aa", "0123456789bb"), data, headers={"X-Device": "x" * 64})[0] == 200  # 64 is the limit
assert sorted(p.name for p in Path(tmp.name).iterdir()) == sorted(before + ["x" * 64]), "a bad device name created something"
assert req("PUT", dn, data, headers=dev, auth=None)[0] == 401 and req("PUT", dn, data, headers={"X-Device": ".."}, auth=None)[0] == 401  # auth first

# --- chunked upload: parts in any order, resume through HEAD X-Have, one atomic publish, whole sha256 checked, never overwritten ---
PARTS = Path(tmp.name, "parts")


def put_part(name, whole, i, n, body, dev=None, psha=None, extra=None):
    h = {"X-Part": str(i), "X-Parts": str(n), "X-Part-Sha256": psha or hashlib.sha256(body).hexdigest(), **({"X-Device": dev} if dev else {}), **(extra or {})}
    return req("PUT", name, body, sha=hashlib.sha256(whole).hexdigest(), headers=h)


def have_of(name, whole, dev=None):
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    c.request("HEAD", f"/audio/{name}", headers={"Authorization": "Bearer t0k", "X-Sha256": hashlib.sha256(whole).hexdigest(), "X-Device": dev or DEV})
    r = c.getresponse(); r.read(); out = r.status, r.getheader("X-Have"), r.getheader("X-Sha256")
    c.close()
    return out


# the owner's command: once for each new audio, whole or in parts, never for a text or one that was there; it never sees the password, and how it ends changes no answer
with tempfile.TemporaryDirectory() as told:
    receiver.ON_AUDIO = [sys.executable, "-c", "import os, sys; open(sys.argv[1], 'a').write(sys.argv[2] + os.environ.get('GRABADOR_TOKEN', '') + '\\n')", f"{told}/x"]
    a, b = "2026-02-01_10-00-00_manual_0123456789d1.m4a", "2026-02-01_10-00-01_manual_0123456789d2.m4a"
    for _ in range(2):
        assert req("PUT", a, data)[0] == 200 and req("PUT", a.replace("m4a", "txt"), b"hola")[0] == 200
        assert put_part(b, data, 0, 2, data[:50_000])[0] == 200 and put_part(b, data, 1, 2, data[50_000:])[0] == 200
    assert Path(told, "x").read_text().splitlines() == [str(AUDIO / a), str(AUDIO / b)]
    for i, receiver.ON_AUDIO in enumerate((["false"], ["no-such-command"], [])):
        assert req("PUT", f"2026-02-01_10-00-02_manual_0123456789f{i}.m4a", data)[0] == 200

big = os.urandom(300_000)
cut = [big[i:i + 100_000] for i in range(0, len(big), 100_000)]  # 3 parts
bsha = hashlib.sha256(big).hexdigest()
cn, cdev = "2026-03-01_10-00-00_manual_0123456789c1.m4a", "chunky"
assert have_of(cn, big, cdev) == (404, "", None)
assert put_part(cn, big, 2, 3, cut[2], cdev)[:2] == (200, hashlib.sha256(cut[2]).hexdigest())  # out of order is fine
assert not Path(tmp.name, cdev, "audio", cn).exists() and have_of(cn, big, cdev)[:2] == (404, "2")  # nothing published yet, HEAD says what to resume with
assert put_part(cn, big, 2, 3, cut[2], cdev)[0] == 200  # a repeat of a part is harmless
assert put_part(cn, big, 0, 3, cut[0], cdev, psha="0" * 64)[0] == 422 and have_of(cn, big, cdev)[1] == "2"  # damaged part: not stored
assert put_part(cn, big, 0, 3, cut[0], cdev)[0] == 200 and have_of(cn, big, cdev)[1] == "0,2"
assert put_part(cn, big, 1, 3, cut[1], cdev)[:2] == (200, bsha)  # the last one assembles: answer = whole sha256
stored = Path(tmp.name, cdev, "audio", cn)
assert stored.read_bytes() == big and oct(stored.stat().st_mode & 0o777) == "0o600"
assert have_of(cn, big, cdev) == (200, None, bsha) and not list(PARTS.iterdir()) and settle(lambda: not list(INCOMING.iterdir()))  # staging cleaned
assert put_part(cn, big, 2, 3, cut[2], cdev)[:2] == (200, bsha) and not list(PARTS.iterdir())  # a late repeat of a published file's part: its answer, no staging
# the file exists with other bytes: 409 at once and no hash, the stored file stays, nothing is staged
other = os.urandom(300_000)
ocut = [other[i:i + 150_000] for i in range(0, len(other), 150_000)]
r = put_part(cn, other, 0, 2, ocut[0], cdev)
assert r[0] == 409 and bsha not in r[1] and stored.read_bytes() == big and not list(PARTS.iterdir())
# the file appears while parts of another version wait (assembly meets it): 409, staging dropped
tn = "2026-03-05_10-00-00_manual_0123456789c5.m4a"
assert put_part(tn, other, 0, 2, ocut[0], cdev)[0] == 200
(Path(tmp.name, cdev, "audio") / tn).write_bytes(big)
r = put_part(tn, other, 1, 2, ocut[1], cdev)
assert r[0] == 409 and bsha not in r[1] and not list(PARTS.iterdir())
# parts of a file whose whole hash is wrong: 422, staging dropped, nothing published
wn = "2026-03-02_10-00-00_manual_0123456789c2.m4a"
whole = big[:200_000]
assert put_part(wn, whole, 0, 2, big[:100_000])[0] == 200
r = put_part(wn, whole, 1, 2, big[:100_000])  # second part is not the second half: parts verify, the whole does not
assert r[0] == 422 and not (AUDIO / wn).exists() and not list(PARTS.iterdir()), r
# bad part headers
for bad in ({"X-Part": "x"}, {"X-Part": "3"}, {"X-Parts": "1"}, {"X-Parts": "65"}, {"X-Part-Sha256": "zz"}, {"X-Part": "-1"}):
    h = {"X-Part": "0", "X-Parts": "2", "X-Part-Sha256": hashlib.sha256(b"a").hexdigest(), **bad}
    assert req("PUT", wn, b"a", headers=h)[0] == 400, bad
assert req("PUT", wn, b"a", headers={"X-Part": "0"})[0] == 400  # half a header set
assert not list(PARTS.iterdir()) and not (AUDIO / wn).exists()
assert receiver.PART_MAX == 8 << 20  # what the phone sends; a bigger part is refused up front
saved_part, receiver.PART_MAX = receiver.PART_MAX, 10
assert put_part(wn, b"a" * 11, 0, 2, b"a" * 11)[0] == 413 and not list(PARTS.iterdir())  # one part over its cap
receiver.PART_MAX = saved_part
# staging is capped as a whole: a part that would take parts/ over the budget is refused (507) before its body is read
saved_budget, receiver.PARTS_BUDGET = receiver.PARTS_BUDGET, 150_000
bn, bbig = "2026-03-06_10-00-00_manual_0123456789c6.m4a", os.urandom(200_000)
assert put_part(bn, bbig, 0, 2, bbig[:100_000])[0] == 200
assert put_part("2026-03-06_10-00-01_manual_0123456789c7.m4a", bbig, 0, 2, bbig[:100_000])[0] == 507 and len(list(PARTS.iterdir())) == 1
assert put_part(bn, bbig, 1, 2, bbig[100_000:])[0] == 507 and len(list(PARTS.iterdir())) == 1  # even the set in progress waits: the budget is the budget
receiver.PARTS_BUDGET = saved_budget
assert put_part(bn, bbig, 1, 2, bbig[100_000:])[:2] == (200, hashlib.sha256(bbig).hexdigest()) and not list(PARTS.iterdir())  # room again: it completes
# a full staging area sweeps what expired before it refuses: a phone that never came back must not block the others
receiver.PARTS_BUDGET = 150_000
sa, sb = "2026-03-07_10-00-00_manual_0123456789c8.m4a", "2026-03-07_10-00-01_manual_0123456789c9.m4a"
sbig = os.urandom(200_000)
assert put_part(sa, sbig, 0, 2, sbig[:100_000])[0] == 200
for d in PARTS.iterdir():
    os.utime(d, (1, 1))  # the week is up
assert put_part(sb, sbig, 0, 2, sbig[:100_000])[0] == 200 and len(list(PARTS.iterdir())) == 1  # a's staging made room
receiver.PARTS_BUDGET = saved_budget
assert put_part(sb, sbig, 1, 2, sbig[100_000:])[0] == 200 and not list(PARTS.iterdir())
# a total over the cap is refused at assembly (cap lowered for the check) and leaves nothing
saved_max, receiver.MAX = receiver.MAX, 150_000
mn, mbig = "2026-03-03_10-00-00_manual_0123456789c3.m4a", os.urandom(200_000)
assert put_part(mn, mbig, 0, 2, mbig[:100_000])[0] == 200
assert put_part(mn, mbig, 1, 2, mbig[100_000:])[0] == 413 and not (AUDIO / mn).exists() and not list(PARTS.iterdir())
receiver.MAX = saved_max
# racing last parts: both complete the set, one assembles, both answer with the whole hash, one file
rn, rbig = "2026-03-04_10-00-00_manual_0123456789c4.m4a", os.urandom(200_000)
rc = [rbig[:100_000], rbig[100_000:]]
assert put_part(rn, rbig, 0, 2, rc[0])[0] == 200
with ThreadPoolExecutor(4) as ex:
    res = list(ex.map(lambda _: put_part(rn, rbig, 1, 2, rc[1]), range(4)))
assert all(r[0] in (200, 500) for r in res) and any(r[:2] == (200, hashlib.sha256(rbig).hexdigest()) for r in res), res
assert (AUDIO / rn).read_bytes() == rbig and settle(lambda: not list(INCOMING.iterdir()))
# the same name and bytes under two phones stay apart
assert put_part(rn, rbig, 0, 2, rc[0], "p-a")[0] == 200 and not (Path(tmp.name, "p-a", "audio", rn)).exists()
assert put_part(rn, rbig, 1, 2, rc[1], "p-b")[0] == 200 and have_of(rn, rbig, "p-a")[1] == "0" and not Path(tmp.name, "p-b", "audio", rn).exists()
# a restart keeps parts (resume) and drops only staging older than a week
srv3 = receiver.serve("127.0.0.1:0"); srv3.server_close()
assert have_of(rn, rbig, "p-a")[1] == "0"
old = next(PARTS.iterdir()); os.utime(old, (1, 1))
srv3 = receiver.serve("127.0.0.1:0"); srv3.server_close()
assert not old.exists() and len(list(PARTS.iterdir())) == 1
assert req("PUT", rn, rbig, headers={"X-Device": "parts"})[0] == 400  # "parts" is the staging folder, never a device

# --- texts: stored in the phone's own folder; a poll (HEAD) does not read the audio again ---
tn, tdata = "2026-04-01_10-00-00_manual_0123456789d1", "Hola, ¿qué tal? ñ".encode()
audio_b = b"audio-bytes" * 1000
asha = hashlib.sha256(audio_b).hexdigest()
TXT = Path(tmp.name, "phone-t", "texto", tn + ".txt")
assert req("PUT", tn + ".m4a", audio_b, headers={"X-Device": "phone-t"})[0] == 200 and req("PUT", tn + ".txt", tdata, headers={"X-Device": "phone-t"})[0] == 200
assert TXT.read_bytes() == tdata and req("HEAD", tn + ".m4a", audio_b, headers={"X-Device": "phone-t"})[0] == 200
assert req("PUT", tn + "e.m4a", audio_b)[0] == 200 and req("PUT", tn + "e.txt", b"")[0] == 200 and Path(tmp.name, DEV, "texto", tn + "e.txt").read_bytes() == b""  # a silent call: an empty text
# a HEAD does not read the audio again: its sha256 is kept by (path, inode, size, mtime); other bytes under that name (never done by the receiver, but a restore could) are hashed afresh
calls, real_sha = [], hashlib.sha256
hashlib.sha256 = lambda *a, **k: (calls.append(1), real_sha(*a, **k))[1]
try:
    calls.clear()
    assert req("HEAD", tn + ".m4a", sha=asha, headers={"X-Device": "phone-t"})[0] == 200; first = len(calls)
    calls.clear()
    assert req("HEAD", tn + ".m4a", sha=asha, headers={"X-Device": "phone-t"})[0] == 200 and req("HEAD", tn + ".m4a", sha=asha, headers={"X-Device": "phone-t"})[0] == 200
    assert len(calls) == 0 and first <= 1, (first, calls)  # at most one read, then none
finally:
    hashlib.sha256 = real_sha
swap = AUDIO.parent.parent / "phone-t" / "audio" / (tn + ".m4a")
new_audio = b"other-audio" * 1000
Path(tmp.name, "swap.m4a").write_bytes(new_audio); os.replace(Path(tmp.name, "swap.m4a"), swap)
assert req("HEAD", tn + ".m4a", audio_b, headers={"X-Device": "phone-t"})[0] == 409 and req("HEAD", tn + ".m4a", new_audio, headers={"X-Device": "phone-t"})[0] == 200

# --- a re-transcribed text replaces the stored one only with X-Replace: 1, and the old version is kept under its own name, never deleted ---
PT = {"X-Device": "phone-t"}
OLD = Path(tmp.name, "phone-t", "texto", "old")
def versions():
    return sorted(p.read_bytes() for p in OLD.iterdir()) if OLD.is_dir() else []
v2, v3 = "Texto de Gemini, otra versión".encode(), "Tercera versión".encode()
assert req("PUT", tn + ".txt", v2, headers=PT)[0] == 409 and TXT.read_bytes() == tdata  # without the flag nothing is ever replaced
assert req("PUT", tn + ".txt", v2, headers={**PT, "X-Replace": "1"})[:2] == (200, hashlib.sha256(v2).hexdigest())
assert TXT.read_bytes() == v2  # the name holds the newest
assert versions() == [tdata] and OLD.is_dir() and re.fullmatch(re.escape(tn) + r"\.\d{8}T\d{6}Z(-\d+)?\.txt", next(OLD.iterdir()).name), [p.name for p in OLD.iterdir()]
assert req("HEAD", tn + ".txt", v2, headers=PT)[0] == 200 and req("HEAD", tn + ".txt", tdata, headers=PT)[0] == 409  # HEAD knows the new bytes, not the old
assert req("PUT", tn + ".txt", v2, headers={**PT, "X-Replace": "1"})[0] == 200 and versions() == [tdata]  # the same text again: nothing new is archived
assert req("PUT", tn + ".txt", v3, headers={**PT, "X-Replace": "1"})[0] == 200 and sorted(versions()) == sorted([tdata, v2])  # two replacements in one second: -1 suffix, none lost
assert TXT.read_bytes() == v3
assert req("PUT", tn + ".txt", tdata, headers={**PT, "X-Replace": "1"})[0] == 200 and TXT.read_bytes() == tdata  # going back is a replacement too
assert sorted(versions()) == sorted([tdata, v2, v3])
with ThreadPoolExecutor(2) as ex:  # two phones' worth of racing replacements: every version stays somewhere
    r1, r2 = [f.result() for f in [ex.submit(req, "PUT", tn + ".txt", b, headers={**PT, "X-Replace": "1"}) for b in (b"race A", b"race B")]]
assert r1[0] == r2[0] == 200 and TXT.read_bytes() in (b"race A", b"race B") and {tdata, v2, v3} <= set(versions()) and len(versions()) == 5
assert req("PUT", tn + ".m4a", audio_b + b"x", headers={**PT, "X-Replace": "1"})[0] == 400  # audio is never replaced
assert req("PUT", tn + ".txt", v2, headers={**PT, "X-Replace": "yes"})[0] == 400 and req("PUT", tn + ".txt", v2, headers={**PT, "X-Replace": "1", "X-Part": "0", "X-Parts": "2", "X-Part-Sha256": "0" * 64})[0] == 400
assert req("PUT", tn + "n.txt", v2, headers={**PT, "X-Replace": "1"})[0] == 200 and len(versions()) == 5  # nothing stored under that name: a plain upload, nothing archived
assert get(f"/texto/old/{tn}.txt")[0] == 404 and get(f"/texto/{tn}.txt")[0] == 404 and get(f"/audio/{tn}.m4a")[0] == 404  # no text or audio is served back, archives included
assert req("PUT", tn + ".txt", v2, headers={**PT, "X-Replace": "1"}, auth=None)[0] == 401

# two identical replacements that both saw the old text before taking the lock: the second finds its bytes already there and archives nothing
dupf = Path(tmp.name, "phone-t", "texto", tn + "d.txt"); dupf.write_bytes(b"old d")
for i in range(2):
    t = Path(tmp.name, "incoming", f"dup{i}.part"); t.write_bytes(b"new d")
    receiver.H.supersede(None, t, dupf); t.unlink(missing_ok=True)
assert dupf.read_bytes() == b"new d" and [p.read_bytes() for p in OLD.iterdir() if p.name.startswith(tn + "d.")] == [b"old d"]
# notifications: JSON lines in their own folder, stored once, never replaced, in parts or served back
nd = {"Authorization": "Bearer t0k", "X-Device": "phone-n"}
row = b'{"type": "notification"}\n'
def notice(body, name="/avisos/1800000000000.jsonl", **h):
    k = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    k.request("PUT", name, body=body, headers={**nd, "X-Sha256": hashlib.sha256(body).hexdigest(), **h})
    return k.getresponse().status
assert notice(row) == 200 and notice(row) == 200 and Path(tmp.name, "phone-n", "avisos", "1800000000000.jsonl").read_bytes() == row
assert notice(b"other") == 409 and notice(b"other", **{"X-Replace": "1"}) == 400 and notice(b"") == 400 and notice(row, "/avisos/1.txt") == 400
assert get("/avisos/1800000000000.jsonl")[0] == 404
# a copied file: stored once, whole or in parts, never served back
assert notice(b"photo", "/archivos/ab12.bin") == 200 and Path(tmp.name, "phone-n", "archivos", "ab12.bin").read_bytes() == b"photo" and get("/archivos/ab12.bin")[0] == 404
for i, piece in enumerate((b"one", b"two")):
    code = notice(piece, "/archivos/cd34.bin", **{"X-Sha256": hashlib.sha256(b"onetwo").hexdigest(), "X-Part": str(i), "X-Parts": "2", "X-Part-Sha256": hashlib.sha256(piece).hexdigest()})
    assert code == 200, code
assert Path(tmp.name, "phone-n", "archivos", "cd34.bin").read_bytes() == b"onetwo"
# a text is one request (the phone sends it whole): parts could add up past TEXT_MAX
assert req("PUT", tn + "m.txt", b"x", headers={**PT, "X-Part": "0", "X-Parts": "2", "X-Part-Sha256": hashlib.sha256(b"x").hexdigest()})[0] == 400

# --- the phone's log files are a mirror: the current file takes the name, nothing is archived, no part uploads, GET never serves one ---
LOG = Path(tmp.name, "phone-t", "log")
def sha_of(b):
    return hashlib.sha256(b).hexdigest()
l1, l2 = b"2026-12-07 10:00:00.000 app start\n" * 50, b"2026-12-07 10:05:00.000 worker sync start\n"
assert req("PUT", "grabador.log", l1, headers=PT)[:2] == (200, sha_of(l1)) and (LOG / "grabador.log").read_bytes() == l1
assert req("PUT", "grabador.log", l2, headers=PT)[0] == 409 and (LOG / "grabador.log").read_bytes() == l1  # without the flag nothing is replaced
assert req("PUT", "grabador.log", l2, headers={**PT, "X-Replace": "1"})[:2] == (200, sha_of(l2)) and (LOG / "grabador.log").read_bytes() == l2
assert [p.name for p in LOG.iterdir()] == ["grabador.log"]  # no old/ folder, no leftover temp file
assert req("HEAD", "grabador.log", headers=PT, sha=sha_of(l2))[0] == 200 and req("HEAD", "grabador.log", headers=PT, sha=sha_of(l1))[0] == 409  # HEAD knows the current bytes only
assert req("PUT", "grabador.1.log", l1, headers=PT)[0] == 200 and sorted(p.name for p in LOG.iterdir()) == ["grabador.1.log", "grabador.log"]  # rotated names are just names
# one file a day, kept 30 days: the old ones go when a log arrives, by the day in the name or by when they were written, and nothing else does
day_ago = lambda n: time.strftime("%Y-%m-%d", time.localtime(time.time() - n * 86400))
old_t = time.time() - 31 * 86400
other = Path(tmp.name, "phone-u", "log"); other.mkdir(parents=True)
stay = [LOG / f"grabador-{day_ago(1)}.log", LOG / f"grabador-{day_ago(29)}-2.log", LOG / "notes.txt", other / f"grabador-{day_ago(40)}.log", LOG.parent / "texto" / "2020-01-01_10-00-00_manual_0a1b2c3d4e5f.txt", LOG.parent / "grabador-2020-01-01.log"]
gone = [LOG / f"grabador-{day_ago(32)}.log", LOG / f"grabador-{day_ago(40)}-3.log", LOG / f"grabador-{day_ago(2)}.log", LOG / "grabador.1.log"]
finish()  # or the last log's clean-up deletes the files made here
for p in stay + gone:
    p.write_bytes(b"x")
for p in (LOG / "grabador.log", LOG / "notes.txt", LOG / f"grabador-{day_ago(2)}.log", LOG / "grabador.1.log", stay[4], stay[5]):
    os.utime(p, (old_t, old_t))
assert req("PUT", "x.txt", b"x", headers=PT)[0] == 200 and all(p.exists() for p in stay + gone)  # a text is not a log
assert req("PUT", f"grabador-{day_ago(3)}.log", l1, headers=PT)[0] == 200
end = time.time() + 5
while any(p.exists() for p in gone) and time.time() < end:  # the answer goes out first
    time.sleep(0.01)
assert not any(p.exists() for p in gone) and all(p.exists() for p in stay) and (LOG / "grabador.log").read_bytes() == l2 and (LOG / f"grabador-{day_ago(3)}.log").read_bytes() == l1
assert req("PUT", "grabador.log", l1, headers={**PT, "X-Part": "0", "X-Parts": "2", "X-Part-Sha256": "0" * 64})[0] == 400  # a log is one request
assert req("PUT", "grabador.log", l2, headers={**PT, "X-Replace": "1"}, auth=None)[0] == 401
assert req("PUT", "grabador.log", b"x" * ((8 << 20) + 1), headers={**PT, "X-Replace": "1"})[0] == 413 and (LOG / "grabador.log").read_bytes() == l2
c = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
c.request("GET", "/log/grabador.log", headers={"Authorization": "Bearer t0k", "X-Device": "phone-t"})
assert c.getresponse().status == 404  # no route reads a log back
c.close()
c = http.client.HTTPConnection("127.0.0.1", port, timeout=10)  # a log name cannot reach the audio or text folders, nor the other way round
c.request("PUT", "/log/x.m4a", body=b"x", headers={"Authorization": "Bearer t0k", "X-Device": "phone-t", "X-Sha256": sha_of(b"x")})
assert c.getresponse().status == 400
c.close()

# --- server disk full: 507, nothing published, no leftovers; the phone retries later ---
import errno
real_fsync = os.fsync
def full(fd):
    raise OSError(errno.ENOSPC, "No space left on device")
dn2 = "2026-05-01_10-00-00_manual_0123456789e1.m4a"
os.fsync = full
try:
    r1 = req("PUT", dn2, data)
    r2 = put_part("2026-05-01_10-00-01_manual_0123456789e2.m4a", big, 0, 3, cut[0])
finally:
    os.fsync = real_fsync
assert r1[0] == 507 and r2[0] == 507, (r1, r2)
assert not (AUDIO / dn2).exists() and settle(lambda: not list(INCOMING.iterdir())) and req("PUT", dn2, data)[:2] == (200, sha)  # the same upload works once there is room

# --- /config: bearer only, no keys ever, the same answer for every server (phones read the field to know a receiver) ---
for a in (None, "Bearer no", "Bearer ñ", "t0k"):
    assert get("/config", a)[0] == 401, a
st, ct, b = get("/config")
assert st == 200 and ct == "application/json" and json.loads(b) == {"transcribes": False}, (st, ct, b)  # this server never transcribes, and says so
assert not any(v in b for v in ("acct1", "cftok", "gk1", "BROAD-NEVER-SERVED"))  # whatever is in the environment, nothing of it is handed out
assert get("/config?x=1")[0] == 404 and get("/audio/")[0] == 404 and get("/")[0] == 404 and get(f"/audio/{n}")[0] == 404  # no listing, no download
assert get("/audio/", None)[0] == 401

# --- passwords: GRABADOR_TOKEN plus a tokens file read at every request ---
TOKENS = Path(tmp.name, "grabador", "tokens")
TOKENS.parent.mkdir(exist_ok=True)
TOKENS.write_text("# phones\nalice tokenAlice-1234\nBob Two tokenBob-87654321\nshort short\nnolabelnotokenlonger\n  \n")
def opens(tok):
    return req("HEAD", n, auth="Bearer " + tok)[0] != 401
assert opens("tokenAlice-1234") and opens("tokenBob-87654321") and opens("t0k")  # a label may have spaces; the environment token still works
assert not opens("short") and not opens("nolabelnotokenlonger") and not opens("alice") and not opens("Two") and not opens("# phones") and not opens("tokenAlice-123")  # short tokens, labels, comments, prefixes
assert get("/config", "Bearer tokenAlice-1234")[0] == 200
TOKENS.write_text("alice tokenAlice-1234\n")  # Bob's line removed: revoked on the very next request, no restart
assert opens("tokenAlice-1234") and not opens("tokenBob-87654321")
TOKENS.unlink()
assert not opens("tokenAlice-1234") and opens("t0k")  # no file: only the environment token

# --- add-phone: a strong token appended (0600) and the link the app decodes, server only ---
RECV = str(Path(receiver.__file__))
ENV = {**os.environ}
def add_phone(*args):
    return subprocess.run([sys.executable, RECV, "add-phone", *args], env=ENV, capture_output=True, text=True)
def decode(link):
    assert link.startswith("grabador://config#")
    data = link.split("#", 1)[1]
    return json.loads(base64.urlsafe_b64decode(data + "=" * (-len(data) % 4)))  # the app's decoder is java.util.Base64.getUrlDecoder: padding optional
r = add_phone("Carol phone", "--url", "https://grabador.example.invalid:8443/")
assert r.returncode == 0, r.stderr
cfg = decode(r.stdout.strip())
assert cfg["v"] == 1 and cfg["server"]["url"] == "https://grabador.example.invalid:8443" and cfg.get("gemini", []) == [] and cfg.get("cf", []) == [] and set(cfg) <= {"v", "server", "gemini", "cf"}, cfg
tok = cfg["server"]["token"]
assert re.fullmatch(r"[A-Za-z0-9._~+/=-]{8,512}", tok) and len(tok) >= 40  # a token the app accepts, from 32 random bytes
assert TOKENS.read_text() == f"Carol phone {tok}\n" and oct(TOKENS.stat().st_mode & 0o777) == "0o600" and oct(TOKENS.parent.stat().st_mode & 0o777) == "0o700"
assert opens(tok) and tok not in r.stderr
r2 = add_phone("Dave", "--url", "https://grabador.example.invalid")
tok2 = decode(r2.stdout.strip())["server"]["token"]
assert r2.returncode == 0 and tok2 != tok and TOKENS.read_text() == f"Carol phone {tok}\nDave {tok2}\n" and opens(tok) and opens(tok2)
assert add_phone("carol PHONE", "--url", "https://grabador.example.invalid").returncode != 0  # a label has one password: delete its line to replace it
for bad in ("http://grabador.example.invalid", "https://grabador.example.invalid/path", "https://u@grabador.example.invalid", "https://grabador.example.invalid?x=1", "grabador.example.invalid", "https://h:0", "https://h:99999"):
    r = add_phone("Eve", "--url", bad)
    assert r.returncode != 0 and not r.stdout.strip(), bad
assert add_phone("", "--url", "https://grabador.example.invalid").returncode != 0 and add_phone("#x", "--url", "https://grabador.example.invalid").returncode != 0
assert TOKENS.read_text() == f"Carol phone {tok}\nDave {tok2}\n"  # refused calls changed nothing
TOKENS.write_text(TOKENS.read_text().rstrip("\n"))  # a file without its last newline still gets a clean new line
assert add_phone("Frank", "--url", "https://grabador.example.invalid").returncode == 0 and len(TOKENS.read_text().splitlines()) == 3

# --- the provisional text: only with a password, only a recording this phone sent, asked by its id ---
PID = "0a1b2c3d4e5f"
stem = f"2026-12-29_10-00-00_voip_{PID}"
here = Path(tmp.name, DEV)


def ask(rid=PID, auth="Bearer t0k", device=DEV):
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    c.request("GET", f"/provisional/{rid}", headers={**({"Authorization": auth} if auth else {}), **({"X-Device": device} if device else {})})
    r = c.getresponse()
    out = r.status, r.read().decode().strip()
    c.close()
    return out


(here / "provisional").mkdir(parents=True, exist_ok=True)
(here / "provisional" / f"{stem}.txt").write_text("hola provisional\n")
assert ask() == (404, "missing")  # a text whose audio is not here is no recording's
(here / "audio").mkdir(exist_ok=True)
(here / "audio" / f"{stem}.m4a").write_bytes(b"x")
assert ask() == (200, "hola provisional")
tok = decode(add_phone("Gina", "--url", "https://grabador.example.invalid").stdout.strip())["server"]["token"]
assert ask(auth=f"Bearer {tok}")[0] == 200  # a phone's own password, as for its uploads
for auth in (None, "Bearer no", "Bearer ", "t0k"):
    assert ask(auth=auth) == (401, "unauthorized"), auth
other = Path(tmp.name, "dev1")
(other / "audio").mkdir(parents=True)
(other / "audio" / "2026-12-29_11-00-00_voip_111111111111.m4a").write_bytes(b"x")
assert ask(device="dev1") == (404, "missing")  # the other phone's folder does not have it
assert ask("111111111111") == (404, "missing")
for device in (None, "..", ".", "audio", "a/b"):
    assert ask(device=device)[0] == 400, device
for rid in ("0a1b2c3d4e5", PID.upper(), "*", "????????????", f"{PID}.txt", f"../{PID}", stem):
    assert ask(rid)[0] == 404, rid
assert get(f"/provisional/{stem}.txt")[0] == 404 and get(f"/texto/{stem}.txt")[0] == 404  # still no other text
# --- the live text: PUT only, the phone's own folder, replaced in place, gone when a better text of that recording is here ---
LIVE = here / "en-directo" / f"{PID}.txt"
def live(data, device=DEV, auth="Bearer t0k", rid=PID, method="PUT", sha=None, extra=None):
    return req(method, "", data, sha, auth, {"X-Device": device, **(extra or {})}, path=f"/en-directo/{rid}.txt")
for auth in (None, "Bearer no", "t0k"):
    assert live(b"x", auth=auth)[0] == 401
assert not LIVE.parent.exists()
assert live(b"")[0] == 200 and LIVE.read_bytes() == b""  # there from the start of the recording, before anything is said
for text in (b"[00:01] hola\n", b"[00:01] hola\n[00:05] ~ y", b"[00:01] hola"):
    assert live(text)[:2] == (200, hashlib.sha256(text).hexdigest()) and LIVE.read_bytes() == text  # grows, shrinks: always the last one whole
assert live(b"[00:01] hola", method="HEAD")[0] == 200 and live(b"other", method="HEAD")[0] == 409
assert [p.name for p in LIVE.parent.iterdir()] == [f"{PID}.txt"] and not list(INCOMING.iterdir())  # no old version, nothing left over
assert live(b"x" * receiver.TEXT_MAX)[0] == 200 and live(b"x" * (receiver.TEXT_MAX + 1))[0] == 413 and LIVE.stat().st_size == receiver.TEXT_MAX
assert live(b"y", sha="0" * 64)[0] == 422 and LIVE.stat().st_size == receiver.TEXT_MAX
for bad in ("0a1b2c3d4e5", PID.upper(), stem, "../" + PID, ".hidden"):
    assert live(b"x", rid=bad)[0] == 400
for bad in (None, "..", "a/b", "audio", "texto", "incoming"):
    assert live(b"x", device=bad)[0] == 400
assert live(b"x", extra={"X-Part": "0", "X-Parts": "2", "X-Part-Sha256": "0" * 64})[0] == 400 and live(b"x", extra={"X-Replace": "1"})[0] == 400
assert get(f"/en-directo/{PID}.txt")[0] == 404  # never served
assert live(b"hers", device="dev1")[0] == 200
assert ask() == (200, "hola provisional") and not LIVE.exists()  # the phone has the provisional text
assert Path(tmp.name, "dev1", "en-directo", f"{PID}.txt").read_bytes() == b"hers"  # another phone's is not touched
assert live(b"again")[0] == 200
assert req("PUT", f"{stem}.txt", b"final", sha="0" * 64)[0] == 422 and LIVE.exists()  # nothing arrived: it stays
assert req("PUT", f"{stem}.txt", b"final")[0] == 200 and not LIVE.exists()
assert live(b"late")[0] == 200 and not LIVE.exists() and not list(INCOMING.iterdir())  # after the recording's text: dropped
LIVE.write_bytes(b"left over")
assert req("PUT", f"{stem}.txt", b"final")[0] == 200 and not LIVE.exists()  # the same text again (a retry) removes it too
assert req("PUT", "a_note_without_id.txt", b"t")[0] == 200  # a text whose name has no id removes nothing and fails nothing
forgotten = [Path(tmp.name, d, "en-directo", "111111111111.txt") for d in (DEV, "dev1")]
for p in forgotten:
    p.write_bytes(b"never got a text"); os.utime(p, (time.time() - 2 * 86400,) * 2)
assert live(b"new", rid="222222222222")[0] == 200
assert settle(lambda: not forgotten[0].exists()) and forgotten[1].exists() and (LIVE.parent / "222222222222.txt").exists()  # over a day old, this phone's only

log = subprocess.run([sys.executable, "-c", f"""
import http.client, os, sys, threading
sys.path.insert(0, {str(Path(__file__).parent)!r})
import receiver
s = receiver.serve("127.0.0.1:0"); threading.Thread(target=s.serve_forever, daemon=True).start()
c = http.client.HTTPConnection("127.0.0.1", s.server_address[1], timeout=10)
c.request("GET", "/provisional/{PID}", headers={{"Authorization": "Bearer t0k", "X-Device": "{DEV}"}}); print(c.getresponse().read().decode())
s.shutdown()
"""], capture_output=True, text=True, check=True)
assert log.stdout.strip() == "hola provisional" and log.stderr.strip() == "GET 200 -"  # the text, its name and the phone are in no log
TOKENS.unlink()
srv.shutdown()
srv.server_close()

subprocess.run([sys.executable, str(Path(__file__).parent / "e2e.py"), "--selftest"], check=True, stdout=subprocess.DEVNULL)  # stderr shows on failure  # the pre-publish check's word matching

print("ok")
tmp.cleanup()
