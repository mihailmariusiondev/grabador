#!/usr/bin/env python3
"""One real upload check of a running receiver, to run before publishing (never on a timer). `GRABADOR_E2E=0` skips it (exit 0), the convention of a pre-push hook.
Uploads a small synthetic audio, a text and a live text as a test device, then checks HEAD answers 200 with the stored sha256 (and 409 for other bytes); no speech, no transcription, no waiting.
Settings (environment wins over the file ${XDG_CONFIG_HOME:-~/.config}/grabador/e2e, `KEY=value` lines, mode 600):
  GRABADOR_E2E_URL    the https address the phones use        GRABADOR_E2E_TOKEN  a password made with `receiver.py add-phone e2e --url ...`
  GRABADOR_E2E_DIR    receiver data folder when it runs on this machine (default GRABADOR_DIR or ~/.local/share/grabador): the test device's files go to the trash
Exit 0 pass or skipped, 1 failed, 2 not configured: python3 server/e2e.py [--selftest]"""
import hashlib, os, subprocess, sys, time, urllib.error, urllib.request
from pathlib import Path

DEVICE = "e2e-test-000000"


def settings():
    path = Path(os.environ.get("XDG_CONFIG_HOME") or Path.home() / ".config") / "grabador" / "e2e"
    out = dict(l.strip().split("=", 1) for l in path.read_text().splitlines() if "=" in l and not l.startswith("#")) if path.exists() else {}
    return {**out, **{k: v for k, v in os.environ.items() if k.startswith("GRABADOR_E2E_")}}


def payloads():
    """A unique small audio-looking file and a text: the receiver stores bytes, so these are enough."""
    audio = b"\x00\x00\x00\x18ftypM4A \x00\x00\x00\x00M4A mp42isom" + os.urandom(2048)
    return audio, f"prueba de subida {time.time()}\n".encode()


def call(cfg, method, path, data=None, headers=None):
    h = {"Authorization": "Bearer " + cfg["GRABADOR_E2E_TOKEN"], "X-Device": DEVICE, "User-Agent": "grabador-e2e", **(headers or {})}
    try:
        with urllib.request.urlopen(urllib.request.Request(cfg["GRABADOR_E2E_URL"].rstrip("/") + path, data, h, method=method), timeout=60) as r:
            return r.status, r.read().decode().strip()
    except urllib.error.HTTPError as e:
        return e.code, ""


def trash_device(cfg):
    folder = Path(cfg.get("GRABADOR_E2E_DIR") or os.environ.get("GRABADOR_DIR") or Path(os.environ.get("XDG_DATA_HOME") or Path.home() / ".local/share") / "grabador") / DEVICE
    if folder.exists():
        subprocess.run(["trash-put", str(folder)], check=True)  # the previous run's files go before and after this one


def main():
    if os.environ.get("GRABADOR_E2E") == "0":
        print("e2e: skipped (GRABADOR_E2E=0)")
        return
    cfg = settings()
    if not (cfg.get("GRABADOR_E2E_URL") and cfg.get("GRABADOR_E2E_TOKEN")):
        print("e2e: GRABADOR_E2E_URL and GRABADOR_E2E_TOKEN are not set (see the docstring of server/e2e.py)", file=sys.stderr)
        sys.exit(2)
    code, _ = call(cfg, "GET", "/config")
    if code != 200:
        sys.exit(f"FAIL the receiver does not answer the test password (GET /config answered {code})")
    trash_device(cfg)
    audio, text = payloads()
    name = f"e2e-{time.strftime('%Y%m%d-%H%M%S')}_{hashlib.sha256(audio).hexdigest()[:12]}"
    live = f"/en-directo/{name.rsplit('_', 1)[1]}.txt"
    for data in (b"[00:01] prueba", b"[00:01] prueba\n[00:02] otra"):  # the text of a recording being made: each one takes the place of the one before
        sha = hashlib.sha256(data).hexdigest()
        if call(cfg, "PUT", live, data, {"X-Sha256": sha}) != (200, sha) or call(cfg, "HEAD", live, headers={"X-Sha256": sha})[0] != 200:
            sys.exit("FAIL live text: not stored (an older receiver?)")
    for folder, ext, data in (("audio", "m4a", audio), ("texto", "txt", text)):
        sha, path = hashlib.sha256(data).hexdigest(), f"/{folder}/{name}.{ext}"
        code, body = call(cfg, "PUT", path, data, {"X-Sha256": sha})
        if code != 200 or body != sha:  # a refusal before the body is read (401) may reach us as a proxy's 502
            sys.exit(f"FAIL upload: PUT {folder} answered {code}")
        if call(cfg, "HEAD", path, headers={"X-Sha256": sha})[0] != 200:
            sys.exit(f"FAIL upload: HEAD {folder} did not confirm the stored sha256")
        if call(cfg, "HEAD", path, headers={"X-Sha256": hashlib.sha256(data + b"x").hexdigest()})[0] != 409:
            sys.exit(f"FAIL upload: HEAD {folder} with other bytes was not a conflict")
    if call(cfg, "HEAD", live, headers={"X-Sha256": sha})[0] != 404:
        sys.exit("FAIL live text: still there after the recording's text arrived")
    trash_device(cfg)
    print("PASS")


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        (a1, t1), (a2, t2) = payloads(), payloads()
        assert a1 != a2 and t1.endswith(b"\n") and a1[4:8] == b"ftyp"
        print("ok")
    else:
        main()
