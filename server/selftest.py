#!/usr/bin/env python3
"""Offline check of the receiver, no network beyond 127.0.0.1: python3 server/selftest.py
Ephemeral port, temp dir; audio and text uploads, races, cut bodies, headers, 401, HEAD, X-Device folders, /config, chunked uploads,
the tokens file, add-phone, X-Languages, the transcription command (success, failure, timeout, restart) and the phone's log files (replaced in place, never archived or read back).
Every request carries X-Device (the phone always sends it) unless a test passes {"X-Device": None}."""
import base64, hashlib, http.client, io, json, os, re, shlex, shutil, socket, subprocess, sys, tempfile, threading, time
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


def req(method, name, data=b"", sha=None, auth="Bearer t0k", headers=None):
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    h = {"X-Sha256": sha or hashlib.sha256(data).hexdigest(), "X-Device": DEV, **({"Authorization": auth} if auth else {}), **(headers or {})}
    h = {k: v for k, v in h.items() if v is not None}
    folder = "texto" if name.endswith((".txt", ".md")) else "log" if name.endswith(".log") else "audio"
    try:
        c.request(method, f"/{folder}/{name}", body=data if method == "PUT" else None, headers=h)
    except (BrokenPipeError, ConnectionResetError):  # an early refusal (413) may close before the whole body is sent; the answer is still readable
        pass
    r = c.getresponse()
    out = r.status, r.read().decode().strip(), r.getheader("X-Sha256")
    c.close()
    return out


def raw(head_lines, body=b""):
    s = socket.create_connection(("127.0.0.1", port), timeout=10)
    s.sendall(("\r\n".join(head_lines) + "\r\n\r\n").encode() + body)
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

for cl in ("abc", "-5", "0", "1e3"):  # bad Content-Length
    s = raw([f"PUT /audio/{n} HTTP/1.1", "Host: x", "Authorization: Bearer t0k", f"X-Sha256: {sha}", f"Content-Length: {cl}"])
    assert status(s) == 400, cl
s = raw([f"PUT /audio/b{n} HTTP/1.1", "Host: x", "Authorization: Bearer t0k", f"X-Sha256: {sha}"])  # missing
assert status(s) == 400
s = raw([f"PUT /audio/b{n} HTTP/1.1", "Host: x", "Authorization: Bearer t0k", f"X-Sha256: {sha}", "Content-Length: 9", "Content-Length: 9"])
assert status(s) == 400
s = raw([f"PUT /audio/b{n} HTTP/1.1", "Host: x", "Authorization: Bearer t0k", f"X-Sha256: {sha}", f"Content-Length: {receiver.MAX + 1}"])
assert status(s) == 413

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
assert not list(INCOMING.iterdir())

# leftovers of a crash are removed at start
(INCOMING / "x.part").write_bytes(b"1")
srv2 = receiver.serve("127.0.0.1:0")
assert not list(INCOMING.iterdir())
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
assert have_of(cn, big, cdev) == (200, None, bsha) and not list(PARTS.iterdir()) and not list(INCOMING.iterdir())  # staging cleaned
assert put_part(cn, big, 2, 3, cut[2], cdev)[:2] == (200, bsha) and not list(PARTS.iterdir())  # a late repeat of a published file's part: its answer, no staging
# the file exists with other bytes: 409 with the stored hash at once, the stored file stays, nothing is staged
other = os.urandom(300_000)
ocut = [other[i:i + 150_000] for i in range(0, len(other), 150_000)]
r = put_part(cn, other, 0, 2, ocut[0], cdev)
assert r[0] == 409 and bsha not in r[1] and stored.read_bytes() == big and not list(PARTS.iterdir())
# same bytes again after publishing = 200 with the stored hash
assert put_part(cn, big, 0, 3, cut[0], cdev)[:2] == (200, bsha) and stored.read_bytes() == big and not list(PARTS.iterdir())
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
assert (AUDIO / rn).read_bytes() == rbig and not list(INCOMING.iterdir())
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

# --- GET /texto: a lost transcript comes back only to a caller that holds the audio (its sha256), same phone folder, same token ---
def get_text(name, proof, dev=None, auth="Bearer t0k", wait=None):
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=40)
    h = {**({"Authorization": auth} if auth else {}), **({"X-Audio-Sha256": proof} if proof else {}), "X-Device": dev or DEV, **({"X-Wait": str(wait)} if wait else {})}
    c.request("GET", f"/texto/{name}", headers=h)
    r = c.getresponse()
    out = r.status, r.read(), r.getheader("X-Sha256")
    c.close()
    return out


tn, tdata = "2026-04-01_10-00-00_manual_0123456789d1", "Hola, ¿qué tal? ñ".encode()
audio_b = b"audio-bytes" * 1000
asha = hashlib.sha256(audio_b).hexdigest()
assert get_text(tn + ".txt", asha, "phone-t")[0] == 404  # nothing stored yet
assert req("PUT", tn + ".m4a", audio_b, headers={"X-Device": "phone-t"})[0] == 200
assert get_text(tn + ".txt", asha, "phone-t")[0] == 404  # audio there, text not yet
assert req("PUT", tn + ".txt", tdata, headers={"X-Device": "phone-t"})[0] == 200
assert get_text(tn + ".txt", asha, "phone-t") == (200, tdata, hashlib.sha256(tdata).hexdigest())
assert get_text(tn + ".txt", asha, "phone-t", auth=None)[0] == 401 and get_text(tn + ".txt", asha, "phone-t", auth="Bearer no")[0] == 401
for wrong in (None, "0" * 64, "zz", asha.upper()[:10], hashlib.sha256(tdata).hexdigest()):  # no proof, wrong proof, junk, the text's own hash
    assert get_text(tn + ".txt", wrong, "phone-t")[0] == 404, wrong
assert get_text(tn + ".txt", asha, "phone-other")[0] == 404 and get_text(tn + ".txt", asha)[0] == 404  # another phone's folder, or the default test device: not there
assert get_text(tn + ".m4a", asha, "phone-t")[0] == 404 and get_text("../x.txt", asha, "phone-t")[0] == 404 and get_text(tn + ".txt", asha, "..")[0] == 404
c = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
c.request("GET", f"/audio/{tn}.m4a", headers={"Authorization": "Bearer t0k", "X-Device": "phone-t", "X-Audio-Sha256": asha})
assert c.getresponse().status == 404  # the audio itself is never served
c.close()
# an empty transcript comes back as empty, with its own hash
assert req("PUT", tn + "e.m4a", audio_b)[0] == 200 and req("PUT", tn + "e.txt", b"")[0] == 200
# a poll does not read the audio again: its sha256 is kept by (path, inode, size, mtime); other bytes under that name (never done by the receiver, but a restore could) are hashed afresh
assert req("PUT", tn + "c.m4a", audio_b, headers={"X-Device": "phone-t"})[0] == 200 and req("PUT", tn + "c.txt", tdata, headers={"X-Device": "phone-t"})[0] == 200
calls, real_sha = [], hashlib.sha256
hashlib.sha256 = lambda *a, **k: (calls.append(1), real_sha(*a, **k))[1]
try:
    calls.clear()
    assert get_text(tn + "c.txt", asha, "phone-t")[0] == 200; first = len(calls)
    calls.clear()
    assert get_text(tn + "c.txt", asha, "phone-t")[0] == 200 and get_text(tn + "c.txt", asha, "phone-t")[0] == 200
    assert first == 2 and len(calls) == 2, (first, calls)  # first: the audio and the answer; the next two: only the answers
finally:
    hashlib.sha256 = real_sha
swap = AUDIO.parent.parent / "phone-t" / "audio" / (tn + "c.m4a")
new_audio = b"other-audio" * 1000
Path(tmp.name, "swap.m4a").write_bytes(new_audio); os.replace(Path(tmp.name, "swap.m4a"), swap)
assert get_text(tn + "c.txt", asha, "phone-t")[0] == 404 and get_text(tn + "c.txt", hashlib.sha256(new_audio).hexdigest(), "phone-t")[0] == 200
assert get_text(tn + "e.txt", asha) == (200, b"", hashlib.sha256(b"").hexdigest())

# --- a re-transcribed text replaces the stored one only with X-Replace: 1, and the old version is kept under its own name, never deleted ---
PT = {"X-Device": "phone-t"}
OLD = Path(tmp.name, "phone-t", "texto", "old")
def versions():
    return sorted(p.read_bytes() for p in OLD.iterdir()) if OLD.is_dir() else []
v2, v3 = "Texto de Gemini, otra versión".encode(), "Tercera versión".encode()
assert req("PUT", tn + ".txt", v2, headers=PT)[0] == 409 and get_text(tn + ".txt", asha, "phone-t")[1] == tdata  # without the flag nothing is ever replaced
assert req("PUT", tn + ".txt", v2, headers={**PT, "X-Replace": "1"})[:2] == (200, hashlib.sha256(v2).hexdigest())
assert get_text(tn + ".txt", asha, "phone-t") == (200, v2, hashlib.sha256(v2).hexdigest())  # GET gives the newest
assert versions() == [tdata] and OLD.is_dir() and re.fullmatch(re.escape(tn) + r"\.\d{8}T\d{6}Z(-\d+)?\.txt", next(OLD.iterdir()).name), [p.name for p in OLD.iterdir()]
assert req("HEAD", tn + ".txt", v2, headers=PT)[0] == 200 and req("HEAD", tn + ".txt", tdata, headers=PT)[0] == 409  # HEAD knows the new bytes, not the old
assert req("PUT", tn + ".txt", v2, headers={**PT, "X-Replace": "1"})[0] == 200 and versions() == [tdata]  # the same text again: nothing new is archived
assert req("PUT", tn + ".txt", v3, headers={**PT, "X-Replace": "1"})[0] == 200 and sorted(versions()) == sorted([tdata, v2])  # two replacements in one second: -1 suffix, none lost
assert get_text(tn + ".txt", asha, "phone-t")[1] == v3
assert req("PUT", tn + ".txt", tdata, headers={**PT, "X-Replace": "1"})[0] == 200 and get_text(tn + ".txt", asha, "phone-t")[1] == tdata  # going back is a replacement too
assert sorted(versions()) == sorted([tdata, v2, v3])
with ThreadPoolExecutor(2) as ex:  # two phones' worth of racing replacements: every version stays somewhere
    r1, r2 = [f.result() for f in [ex.submit(req, "PUT", tn + ".txt", b, headers={**PT, "X-Replace": "1"}) for b in (b"race A", b"race B")]]
assert r1[0] == r2[0] == 200 and get_text(tn + ".txt", asha, "phone-t")[1] in (b"race A", b"race B") and {tdata, v2, v3} <= set(versions()) and len(versions()) == 5
assert req("PUT", tn + ".m4a", audio_b + b"x", headers={**PT, "X-Replace": "1"})[0] == 400  # audio is never replaced
assert req("PUT", tn + ".txt", v2, headers={**PT, "X-Replace": "yes"})[0] == 400 and req("PUT", tn + ".txt", v2, headers={**PT, "X-Replace": "1", "X-Part": "0", "X-Parts": "2", "X-Part-Sha256": "0" * 64})[0] == 400
assert req("PUT", tn + "n.txt", v2, headers={**PT, "X-Replace": "1"})[0] == 200 and len(versions()) == 5  # nothing stored under that name: a plain upload, nothing archived
assert get_text("old/" + tn + ".txt", asha, "phone-t")[0] == 404  # archives are not reachable through any route
assert req("PUT", tn + ".txt", v2, headers={**PT, "X-Replace": "1"}, auth=None)[0] == 401

# two identical replacements that both saw the old text before taking the lock: the second finds its bytes already there and archives nothing
dupf = Path(tmp.name, "phone-t", "texto", tn + "d.txt"); dupf.write_bytes(b"old d")
for i in range(2):
    t = Path(tmp.name, "incoming", f"dup{i}.part"); t.write_bytes(b"new d")
    receiver.H.supersede(None, t, dupf); t.unlink(missing_ok=True)
assert dupf.read_bytes() == b"new d" and [p.read_bytes() for p in OLD.iterdir() if p.name.startswith(tn + "d.")] == [b"old d"]
# a text is one request (the phone sends it whole): parts could add up past what GET serves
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
assert req("PUT", "grabador.log", l1, headers={**PT, "X-Part": "0", "X-Parts": "2", "X-Part-Sha256": "0" * 64})[0] == 400  # a log is one request
assert req("PUT", "grabador.log", l2, headers={**PT, "X-Replace": "1"}, auth=None)[0] == 401
assert req("PUT", "grabador.log", b"x" * ((8 << 20) + 1), headers={**PT, "X-Replace": "1"})[0] == 413 and (LOG / "grabador.log").read_bytes() == l2
c = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
c.request("GET", "/log/grabador.log", headers={"Authorization": "Bearer t0k", "X-Device": "phone-t", "X-Audio-Sha256": sha_of(l2)})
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
assert not (AUDIO / dn2).exists() and not list(INCOMING.iterdir()) and req("PUT", dn2, data)[:2] == (200, sha)  # the same upload works once there is room

# --- /config: bearer only, no keys ever, only whether this server transcribes ---
def get(path, auth="Bearer t0k"):
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    c.request("GET", path, headers={"Authorization": auth} if auth else {})
    r = c.getresponse()
    out = r.status, r.getheader("Content-Type"), r.read().decode()
    c.close()
    return out

for a in (None, "Bearer no", "Bearer ñ", "t0k"):
    assert get("/config", a)[0] == 401, a
st, ct, b = get("/config")
assert st == 200 and ct == "application/json" and json.loads(b) == {"transcribes": False}, (st, ct, b)  # no command: it says so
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
TOKENS.unlink()
srv.shutdown()
srv.server_close()

# --- languages and the transcription command, in a root of their own ---
shutil.rmtree(tmp.name + "/hook", ignore_errors=True)
HOOK = Path(tmp.name, "hook"); HOOK.mkdir()
receiver.ROOT, receiver.INCOMING, receiver.PARTS = HOOK, HOOK / "incoming", HOOK / "parts"
script = Path(tmp.name, "fake-transcriber.py")
script.write_text(r"""
import os, sys, pathlib, time
audio = pathlib.Path(sys.argv[-1]); mode = os.environ.get("HOOK_MODE", "ok")
assert "GRABADOR_TOKEN" not in os.environ  # the command never sees the receiver's password
with open(os.environ["HOOK_LOG"], "a") as f: f.write(audio.name + "\n")
if mode == "ok": sys.stdout.buffer.write(("[00:00] hola ñ|%s|%d" % (os.environ["GRABADOR_LANGUAGES"], audio.stat().st_size)).encode())
elif mode == "fail": sys.stdout.write("half a text"); sys.stderr.write("".join("noise %d\n" % i for i in range(60)) + "Gemini answer discarded: line repeated: hola que tal esta llamada privada\nboom on %s for 34600123456 TAIL\nerror \"palabras secretas\" 'y estas' END\n" % audio); sys.exit(3)
elif mode == "flaky":
    n = sum(1 for l in open(os.environ["HOOK_LOG"]) if l.strip() == audio.name)
    if n < 3: sys.exit(1)
    sys.stdout.write("third time")
elif mode == "sleep": time.sleep(30)
elif mode == "orphan":  # a grandchild, as a shell wrapper would start: its pid goes to a file
    import subprocess
    with open(os.environ["HOOK_PIDS"], "a") as f: f.write("%d\n" % subprocess.Popen(["sleep", "30"]).pid)
    time.sleep(30)
elif mode == "slow": time.sleep(float(os.environ["HOOK_DELAY"])); sys.stdout.write("late text")
elif mode == "binary": sys.stdout.buffer.write(b"\xff\xfe")
elif mode == "silent": pass
""")
LOG = Path(tmp.name, "hook.log"); LOG.write_text("")
os.environ.update(HOOK_LOG=str(LOG), HOOK_MODE="ok")
def runs(name=None):
    return [l for l in LOG.read_text().splitlines() if name is None or l == name]

plain = receiver.serve("127.0.0.1:0")  # no command: not transcribing, and it says so
pp = plain.server_address[1]
threading.Thread(target=plain.serve_forever, daemon=True).start()
c = http.client.HTTPConnection("127.0.0.1", pp, timeout=10); c.request("GET", "/config", headers={"Authorization": "Bearer t0k"})
assert json.loads(c.getresponse().read()) == {"transcribes": False}; c.close()
plain.shutdown(); plain.server_close()

os.environ["GRABADOR_TRANSCRIBE_CMD"] = f"{shlex.quote(sys.executable)} {shlex.quote(str(script))} 'an argument with spaces; not a shell'"  # argv split, no shell: the `;` is just text
receiver.TX_BACKOFF, receiver.TX_TIMEOUT = (0.2, 0.2), 20
srv = receiver.serve("127.0.0.1:0")
port = srv.server_address[1]
threading.Thread(target=srv.serve_forever, daemon=True).start()
assert json.loads(get("/config")[2]) == {"transcribes": True}
HD = "phone-h"
H1 = {"X-Device": HD}
def up(name, body, headers=None):
    return req("PUT", name, body, headers={**H1, **(headers or {})})
def text_of(name):
    return Path(HOOK, HD, "texto", name.replace(".m4a", ".txt"))
def lang_of(name):
    return Path(HOOK, HD, "lang", name.replace(".m4a", ".txt"))

# X-Languages: validated on audio, lowercased, kept next to the audio, handed to the command
for bad in ("", "e", "es,", ",es", "es;ro", "es,ro,fr,de,it,pt", "español", "es ro", "es,,ro", "e1", "a-b"):
    assert up("2026-06-01_10-00-00_manual_0123456789a1.m4a", data, {"X-Languages": bad})[0] == 400, repr(bad)
assert not Path(HOOK, HD).exists() or not list(Path(HOOK, HD, "audio").iterdir())  # refused before anything was stored
a1 = "2026-06-01_10-00-01_manual_0123456789a2.m4a"
assert up(a1, data, {"X-Languages": "ES,Ro-md"})[:2] == (200, sha)
assert settle(lambda: text_of(a1).exists()), "no text"
assert text_of(a1).read_text() == f"[00:00] hola ñ|es,ro-md|{len(data)}" and lang_of(a1).read_text() == "es,ro-md"  # stdout is the text, languages as sent
assert oct(text_of(a1).stat().st_mode & 0o777) == "0o600" and runs(a1) == [a1] and (Path(HOOK, HD, "audio") / a1).read_bytes() == data  # one run, audio untouched
assert get_text(a1.replace(".m4a", ".txt"), sha, HD)[:2] == (200, text_of(a1).read_bytes())  # the phone fetches it with the proof of the audio
assert get_text(a1.replace(".m4a", ".txt"), "0" * 64, HD)[0] == 404
assert up(a1.replace(".m4a", ".txt"), b"phone text")[0] == 409  # a text is never replaced, not even by a phone
assert up(a1, data)[0] == 200 and runs(a1) == [a1]  # the same audio again: its text exists, the command is not run again
a2 = "2026-06-01_10-00-02_manual_0123456789a3.m4a"  # no header: no language, and the command still works
assert up(a2, data)[0] == 200 and settle(lambda: text_of(a2).exists()) and text_of(a2).read_text() == f"[00:00] hola ñ||{len(data)}" and not lang_of(a2).exists()
five = "es,en,ro,fr,de"
a3 = "2026-06-01_10-00-03_manual_0123456789a4.m4a"
assert up(a3, data, {"X-Languages": five})[0] == 200 and settle(lambda: text_of(a3).exists()) and f"|{five}|" in text_of(a3).read_text()  # five is the limit
# a text that exists first (the phone's own) is never overwritten, and the command is not even run
a4 = "2026-06-01_10-00-04_manual_0123456789a5.m4a"
assert up(a4.replace(".m4a", ".txt"), b"from the phone")[0] == 200 and up(a4, data)[0] == 200
time.sleep(0.5); assert text_of(a4).read_bytes() == b"from the phone" and runs(a4) == []
# chunked audio is transcribed once assembled, with its languages
big = os.urandom(300_000)
cut = [big[i:i + 100_000] for i in range(0, len(big), 100_000)]
a5 = "2026-06-01_10-00-05_manual_0123456789a6.m4a"
for i in (0, 1, 2):
    assert put_part(a5, big, i, 3, cut[i], HD, extra={"X-Languages": "ro"})[0] == 200
assert settle(lambda: text_of(a5).exists()) and text_of(a5).read_text() == f"[00:00] hola ñ|ro|{len(big)}" and runs(a5) == [a5]
# a silent call: exit 0 and nothing printed is an empty text, like the phone's own
os.environ["HOOK_MODE"] = "silent"
a6 = "2026-06-01_10-00-06_manual_0123456789a7.m4a"
assert up(a6, data)[0] == 200 and settle(lambda: text_of(a6).exists()) and text_of(a6).read_bytes() == b""
# failure: a non-zero exit publishes nothing, however much it printed; retried with the backoff, then it waits for a restart
os.environ["HOOK_MODE"] = "fail"
a7 = "2026-06-01_10-00-07_manual_0123456789a8.m4a"
log, sys.stderr = sys.stderr, io.StringIO()
try:
    assert up(a7, data)[0] == 200 and settle(lambda: len(runs(a7)) == 3)  # the first run and two retries
    time.sleep(0.8)
    logged = sys.stderr.getvalue()
finally:
    sys.stderr = log
assert len(runs(a7)) == 3 and not text_of(a7).exists() and not list(receiver.INCOMING.iterdir()) and (Path(HOOK, HD, "audio") / a7).exists()
# the command's stderr reaches the log as reasons only: lines cut at the first colon, quoted spans and the audio's path, name and number gone, at most 300 characters of it
assert "rc=3" in logged and "Gemini answer discarded" in logged and "boom on <audio> for # TAIL" in logged and "noise 0 " not in logged, logged
for spoken in ("line repeated", "hola que tal", "llamada privada", "palabras secretas", "y estas"):
    assert spoken not in logged, (spoken, logged)
assert max(len(l.split("stderr: ", 1)[1]) for l in logged.splitlines() if "stderr: " in l) <= 300 and "error END" in logged, logged
assert a7 not in logged and str(Path(HOOK, HD, "audio")) not in logged and "34600123456" not in logged, logged
# a phone that proves the audio and has no text wakes the worker after it gave up: ONE run (no new retry chain), at most once per TX_REQUEUE; a poll within the window does nothing; when the command works, the text arrives
receiver.TX_REQUEUE = 5
tx7 = a7.replace(".m4a", ".txt")
assert get_text(tx7, sha, HD)[0] == 404 and settle(lambda: len(runs(a7)) == 4)
time.sleep(1.0); assert len(runs(a7)) == 4, runs(a7)  # still failing: no retries after that single run (the backoff here is 0.2 s)
assert get_text(tx7, sha, HD)[0] == 404 and get_text(tx7, "0" * 64, HD)[0] == 404  # inside the window; a wrong proof never queues anything
time.sleep(0.8); assert len(runs(a7)) == 4
os.environ["HOOK_MODE"] = "flaky"  # 4 runs seen already for this audio in the log: the next run works
for _ in range(100):
    if get_text(tx7, sha, HD)[0] == 200:
        break
    time.sleep(0.1)
assert get_text(tx7, sha, HD)[:2] == (200, b"third time") and len(runs(a7)) == 5, runs(a7)
receiver.TX_REQUEUE = 3600
# recovery: fails twice, works the third time, with no help from outside
os.environ["HOOK_MODE"] = "flaky"
a8 = "2026-06-01_10-00-08_manual_0123456789a9.m4a"
assert up(a8, data)[0] == 200 and settle(lambda: text_of(a8).exists()) and text_of(a8).read_text() == "third time" and len(runs(a8)) == 3
# bytes that are not UTF-8 are not a transcript
os.environ["HOOK_MODE"] = "binary"
a9 = "2026-06-01_10-00-09_manual_0123456789aa.m4a"
assert up(a9, data)[0] == 200 and settle(lambda: len(runs(a9)) == 3)
time.sleep(0.8); assert not text_of(a9).exists()
# timeout: the run is killed, nothing is published, and the worker is still alive for the next audio
receiver.TX_TIMEOUT = 1
os.environ["HOOK_MODE"] = "sleep"
a10 = "2026-06-01_10-00-10_manual_0123456789ab.m4a"
t0 = time.time()
assert up(a10, data)[0] == 200 and settle(lambda: len(runs(a10)) >= 2) and time.time() - t0 < 25 and not text_of(a10).exists()
# timeout: the whole process group dies, a grandchild of the command included
os.environ.update(HOOK_MODE="orphan", HOOK_PIDS=str(Path(tmp.name, "pids")))
a10b = "2026-06-01_10-00-10_manual_0123456789ff.m4a"
assert up(a10b, data)[0] == 200 and settle(lambda: len(runs(a10b)) == 3, 200)  # first run + two retries, each killed after 1 s
time.sleep(1.5)
pids = [int(x) for x in Path(os.environ["HOOK_PIDS"]).read_text().split()]
assert len(pids) >= 3 and not any(os.path.exists(f"/proc/{p}") and Path(f"/proc/{p}/stat").read_text().rsplit(")", 1)[1].split()[0] != "Z" for p in pids), pids  # sleep 30 would still run: killed, or a zombie waiting for init
os.environ["HOOK_MODE"] = "ok"
a11 = "2026-06-01_10-00-11_manual_0123456789ac.m4a"
assert up(a11, data)[0] == 200 and settle(lambda: text_of(a11).exists())
receiver.TX_TIMEOUT = 20
# X-Wait (long poll): held while the audio is queued or running, released the moment the text lands, at the cap or when the run fails for good; no header answers at once; other requests are not blocked
assert [receiver.wait_seconds(h) for h in (None, "", "x", "-5", "1.5", "30", "9999")] == [0, 0, 0, 0, 0, 30, receiver.TX_WAIT_MAX]
os.environ.update(HOOK_MODE="slow", HOOK_DELAY="1.5")
a12 = "2026-06-01_10-00-14_manual_0123456789af.m4a"; tx12 = a12.replace(".m4a", ".txt")
assert up(a12, data)[0] == 200
t0 = time.time(); r = get_text(tx12, sha, HD, wait=30); t = time.time() - t0
assert r[:2] == (200, b"late text") and 0.5 < t < 8, (r, t)  # not the 30 s: it ends as the text lands
os.environ["HOOK_DELAY"] = "4"
a13 = "2026-06-01_10-00-15_manual_0123456789b0.m4a"; tx13 = a13.replace(".m4a", ".txt")
assert up(a13, data)[0] == 200
held = []
th = threading.Thread(target=lambda: held.append((time.time(), get_text(tx13, sha, HD, wait=1), time.time())))
th.start(); time.sleep(0.3)
t0 = time.time(); assert get_text(tx13, sha, HD)[0] == 404 and json.loads(get("/config")[2]) == {"transcribes": True} and time.time() - t0 < 0.8  # no header: at once, and the held one blocks nobody
th.join(); t0, r, t1 = held[0]; assert r[0] == 404 and 0.8 < t1 - t0 < 3, (r, t1 - t0)  # the wait ended before the text: 404 as today
assert settle(lambda: text_of(a13).exists(), 200) and get_text(tx13, sha, HD)[:2] == (200, b"late text")
os.environ["HOOK_MODE"] = "fail"
a14 = "2026-06-01_10-00-16_manual_0123456789b1.m4a"
log, sys.stderr = sys.stderr, io.StringIO()
try:
    assert up(a14, data)[0] == 200 and settle(lambda: len(runs(a14)) == 3)
    time.sleep(0.8)
    t0 = time.time(); assert get_text(a14.replace(".m4a", ".txt"), sha, HD, wait=30)[0] == 404; t = time.time() - t0  # the one requeued run fails too: the hold ends with it, not at 30 s
finally:
    sys.stderr = log
assert t < 5, t
os.environ["HOOK_MODE"] = "ok"
# restart: audio without a text (a crash, a failure that ran out of retries) is found again at start, never deleted
srv.shutdown(); srv.server_close()
assert not text_of(a9).exists()
before = {p.name: p.read_bytes() for p in Path(HOOK, HD, "audio").iterdir()}
orphan = "2026-06-01_10-00-12_manual_0123456789ad.m4a"
(Path(HOOK, HD, "audio") / orphan).write_bytes(b"left over by a crash")
srv = receiver.serve("127.0.0.1:0")
port = srv.server_address[1]
threading.Thread(target=srv.serve_forever, daemon=True).start()
assert settle(lambda: text_of(orphan).exists() and text_of(a9).exists() and text_of(a14).exists())  # a9 and a14 come back with a working command
assert text_of(orphan).read_text().endswith(f"|{len(b'left over by a crash')}") and all((Path(HOOK, HD, "audio") / k).read_bytes() == v for k, v in before.items())
assert settle(lambda: not list(receiver.INCOMING.iterdir())), list(receiver.INCOMING.iterdir())  # the temp file goes a moment after the text appears
# a restart does not run the command again for audio that has a text
before_runs = len(runs())
srv.shutdown(); srv.server_close()
srv = receiver.serve("127.0.0.1:0"); time.sleep(0.6); srv.server_close()
assert len(runs()) == before_runs
# the reserved folders of the root are never scanned as devices
Path(HOOK, "audio").mkdir(); (Path(HOOK, "audio") / "2026-06-01_10-00-13_manual_0123456789ae.m4a").write_bytes(b"legacy")
srv = receiver.serve("127.0.0.1:0"); time.sleep(0.6); srv.server_close()
assert len(runs()) == before_runs and not Path(HOOK, "texto").exists()

subprocess.run([sys.executable, str(Path(__file__).parent / "e2e.py"), "--selftest"], check=True, stdout=subprocess.DEVNULL)  # stderr shows on failure  # the pre-publish check's word matching

print("ok")
tmp.cleanup()
