#!/usr/bin/env python3
"""Offline check of the receiver, no network beyond 127.0.0.1: python3 server/selftest.py
Ephemeral port, temp dir; audio and text uploads, races, cut bodies, headers, 401, HEAD, X-Device folders, /config, chunked uploads.
Every request carries X-Device (the phone always sends it) unless a test passes {"X-Device": None}."""
import hashlib, http.client, json, os, re, shutil, socket, sys, tempfile, threading, time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

tmp = tempfile.TemporaryDirectory()
os.umask(0o077)  # what the unit sets
FAKE = dict(CLOUDFLARE_ACCOUNT_ID="acct1", CLOUDFLARE_WORKERS_AI_TOKEN="cftok", CLOUDFLARE_API_TOKEN="BROAD-NEVER-SERVED", TRANSCRIBE_GROQ_KEYS="FG_A,FG_B,FG_MISSING,FG_PAID_NOT_LISTED", FG_A="ga", FG_B="gb", FG_PAID="paid", GEMINI_API_KEY="gk1", TRANSCRIBE_GEMINI_KEYS="")  # names none: just GEMINI_API_KEY
os.environ.clear()
os.environ.update(GRABADOR_DIR=tmp.name, XDG_CONFIG_HOME=tmp.name, GRABADOR_TOKEN="t0k", **FAKE)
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
    folder = "texto" if name.endswith((".txt", ".md")) else "audio"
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


def settle(cond):
    for _ in range(50):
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
def get_text(name, proof, dev=None, auth="Bearer t0k"):
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    h = {**({"Authorization": auth} if auth else {}), **({"X-Audio-Sha256": proof} if proof else {}), "X-Device": dev or DEV}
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

# --- /config: bearer only, JSON with the fake env, keys named by TRANSCRIBE_GROQ_KEYS (missing ones skipped, unlisted never) ---
def get(path, auth="Bearer t0k"):
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    c.request("GET", path, headers={"Authorization": auth} if auth else {})
    r = c.getresponse()
    out = r.status, r.getheader("Content-Type"), r.read().decode()
    c.close()
    return out

for a in (None, "Bearer no", "Bearer ñ", "t0k"):
    st, _, b = get("/config", a)
    assert st == 401 and not any(v in b for v in ("acct1", "cftok", "ga", "gb")), (a, st)
st, ct, b = get("/config")
assert st == 200 and ct == "application/json" and "BROAD-NEVER-SERVED" not in b, (st, ct)
def recent(*names):  # only these device folders uploaded in the last 7 days
    for d in Path(tmp.name).iterdir():
        for sub in ("audio", "texto"):
            if d.is_dir() and d.name not in receiver.RESERVED and (d / sub).is_dir():
                os.utime(d / sub, (1, 1))
    for nm in names:
        os.utime(Path(tmp.name, nm, "audio"), None)


recent("dev0", "phone-t")  # two phones, one Gemini key: 300 requests a day shared between them
b = get("/config")[2]
assert json.loads(b) == {"cf": "acct1:cftok", "groq": ["ga", "gb"], "gemini": "gk1", "gemini_keys": ["gk1"], "retx_daily": 150}  # Gemini first, then the Workers AI free share (Groq only for phones before 1.9.2)
assert get("/config?x=1")[0] == 404 and get("/audio/")[0] == 404 and get("/")[0] == 404 and get(f"/audio/{n}")[0] == 404  # no listing, no download
assert get("/audio/", None)[0] == 401
saved = os.environ.pop("CLOUDFLARE_WORKERS_AI_TOKEN")  # without the narrow token the broad one is never a fallback: no `cf` at all, Gemini is still served
st, _, b = get("/config")
assert st == 200 and "cf" not in json.loads(b) and "cftok" not in b and json.loads(b)["gemini_keys"] == ["gk1"], st
gk = os.environ.pop("GEMINI_API_KEY")  # neither engine: 503
assert get("/config")[0] == 503
os.environ["GEMINI_API_KEY"] = gk
os.environ["CLOUDFLARE_WORKERS_AI_TOKEN"] = saved
saved = os.environ.pop("CLOUDFLARE_ACCOUNT_ID")  # the same with the account id missing
st, _, b = get("/config")
assert st == 200 and "cf" not in json.loads(b) and "acct1" not in b, st
os.environ["CLOUDFLARE_ACCOUNT_ID"] = saved
saved = os.environ.pop("TRANSCRIBE_GROQ_KEYS")  # Groq is optional: left out of the answer, the rest is served
st, _, b = get("/config")
assert st == 200 and "groq" not in json.loads(b) and json.loads(b)["gemini_keys"] == ["gk1"], st
os.environ["TRANSCRIBE_GROQ_KEYS"] = saved
os.environ.update(TRANSCRIBE_GEMINI_KEYS="FK_A,FK_MISSING,FK_B,FK_UNLISTED_NOT", FK_A="g1", FK_B="g2", FK_UNLISTED="never")  # several keys: the named ones that exist, in order; `gemini` stays the first as a string
st, _, b = get("/config")
assert st == 200 and json.loads(b) == {"cf": "acct1:cftok", "groq": ["ga", "gb"], "gemini": "g1", "gemini_keys": ["g1", "g2"], "retx_daily": 300} and "never" not in b and "gk1" not in b, st  # 2 keys x 300 / 2 phones
recent("dev0")
assert json.loads(get("/config")[2])["retx_daily"] == 600  # one phone alone gets both keys' share
recent()
assert json.loads(get("/config")[2])["retx_daily"] == 600  # nobody uploaded this week: counted as one phone
os.environ.update(FK_C="g3", FK_D="g4", TRANSCRIBE_GEMINI_KEYS="FK_A,FK_B,FK_C,FK_D")
assert json.loads(get("/config")[2])["retx_daily"] == 1000  # capped: never more than one project's day, five times over
os.environ["TRANSCRIBE_GEMINI_KEYS"] = "FK_MISSING"  # names that all resolve to nothing: GEMINI_API_KEY, as before
assert json.loads(get("/config")[2])["gemini_keys"] == ["gk1"]
del os.environ["TRANSCRIBE_GEMINI_KEYS"]  # unset: the receiver's own config file names the variables
cfg = Path(tmp.name, "grabador", "config")
cfg.parent.mkdir()
cfg.write_text("# comment\nTRANSCRIBE_GEMINI_KEYS=FK_C,FK_D\n")
assert json.loads(get("/config")[2])["gemini_keys"] == ["g3", "g4"]
cfg.unlink()
os.environ["TRANSCRIBE_GEMINI_KEYS"] = ""
saved = os.environ.pop("GEMINI_API_KEY")  # Gemini is optional: the rest is still served, and the fields are simply absent
st, _, b = get("/config")
assert st == 200 and json.loads(b) == {"cf": "acct1:cftok", "groq": ["ga", "gb"]}, st
os.environ["GEMINI_API_KEY"] = saved
srv.shutdown()

print("ok")
tmp.cleanup()
