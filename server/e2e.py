#!/usr/bin/env python3
"""One real end-to-end check of a running receiver, to run before publishing (never on a timer: it spends one real transcription).
Makes a unique Spanish speech clip, uploads it as a test device, waits for the transcript with `GET /texto` + `X-Wait` and checks the known words.
Settings (environment wins over the file ${XDG_CONFIG_HOME:-~/.config}/grabador/e2e, `KEY=value` lines, mode 600):
  GRABADOR_E2E_URL    the https address the phones use        GRABADOR_E2E_TOKEN  a password made with `receiver.py add-phone e2e --url ...`
  GRABADOR_E2E_DIR    receiver data folder when it runs on this machine (default GRABADOR_DIR or ~/.local/share/grabador): the test device's files go to the trash
Speech comes from espeak-ng, else an installed (pinned) edge-tts, which needs internet; AAC m4a by ffmpeg. Exit 0 pass, 1 failed, 2 not configured: python3 server/e2e.py [--selftest]"""
import hashlib, json, os, random, re, shutil, subprocess, sys, tempfile, time, unicodedata, urllib.error, urllib.request
from pathlib import Path

DEVICE, DEADLINE, WAIT = "e2e-test-000000", 600, 55  # a text takes 2-4 min on a loaded Gemini; 55 s is what the phones ask
NOUNS = "manzana tormenta ventana guitarra escalera bufanda naranja cuchillo mariposa tambor paraguas chocolate castillo semaforo cometa maleta".split()


def words(text):
    """Lowercase words without accents."""
    return re.findall(r"[a-z0-9]+", unicodedata.normalize("NFKD", text.lower()).encode("ascii", "ignore").decode())


def score(sentence, heard):
    """Share of the sentence's content words (5+ letters) found in the heard text."""
    want = {w for w in words(sentence) if len(w) >= 5}
    return len(want & set(words(heard))) / len(want)


def settings():
    path = Path(os.environ.get("XDG_CONFIG_HOME") or Path.home() / ".config") / "grabador" / "e2e"
    out = dict(l.strip().split("=", 1) for l in path.read_text().splitlines() if "=" in l and not l.startswith("#")) if path.exists() else {}
    return {**out, **{k: v for k, v in os.environ.items() if k.startswith("GRABADOR_E2E_")}}


def speak(sentence, wav):
    if shutil.which("espeak-ng"):
        subprocess.run(["espeak-ng", "-v", "es", "-w", wav, sentence], check=True)
        return
    exe = shutil.which("edge-tts") or sys.exit("e2e: no espeak-ng or edge-tts installed (install one, pinned)")
    mp3 = wav + ".mp3"
    env = {k: os.environ[k] for k in ("PATH", "HOME") if k in os.environ}  # the speech tool gets no secrets
    subprocess.run([exe, "--voice", "es-ES-AlvaroNeural", "--text", sentence, "--write-media", mp3], check=True, stdout=subprocess.DEVNULL, env=env)
    os.replace(mp3, wav)


def clip(sentence, out):
    wav = out + ".wav"
    speak(sentence, wav)
    pad = random.uniform(0.2, 1.2)  # random silence: the bytes differ even if the voice is deterministic
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", wav, "-af", f"adelay={int(pad * 1000)}:all=1,apad=pad_dur={pad:.2f}", "-ac", "1", "-ar", "24000",
                    "-c:a", "aac", "-b:a", "48k", out], check=True)


def call(cfg, method, path, data=None, headers=None, timeout=60):
    h = {"Authorization": "Bearer " + cfg["GRABADOR_E2E_TOKEN"], "X-Device": DEVICE, "User-Agent": "grabador-e2e", **(headers or {})}
    try:
        with urllib.request.urlopen(urllib.request.Request(cfg["GRABADOR_E2E_URL"].rstrip("/") + path, data, h, method=method), timeout=timeout) as r:
            return r.status, r.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, ""


def trash_device(cfg):
    folder = Path(cfg.get("GRABADOR_E2E_DIR") or os.environ.get("GRABADOR_DIR") or Path(os.environ.get("XDG_DATA_HOME") or Path.home() / ".local/share") / "grabador") / DEVICE
    if folder.exists():
        subprocess.run(["trash-put", str(folder)], check=True)  # only the last run's files are kept: the previous failed run's go now


def main():
    cfg = settings()
    if not (cfg.get("GRABADOR_E2E_URL") and cfg.get("GRABADOR_E2E_TOKEN")):
        print("e2e: GRABADOR_E2E_URL and GRABADOR_E2E_TOKEN are not set (see the docstring of server/e2e.py)", file=sys.stderr)
        sys.exit(2)
    code, body = call(cfg, "GET", "/config")
    if code in (401, 403):
        sys.exit(f"FAIL the receiver refused the test password (GET /config answered {code})")
    if code != 200 or not json.loads(body or "{}").get("transcribes"):
        sys.exit(f"FAIL the receiver does not transcribe or does not answer (GET /config answered {code}: {body[:80]})")
    trash_device(cfg)
    sentence = "Mañana compraremos " + ", ".join(random.sample(NOUNS, 3)) + " y " + random.choice(NOUNS) + " para llevarlas a la montaña junto al río."
    with tempfile.TemporaryDirectory() as d:
        audio = Path(d, "e2e.m4a")
        clip(sentence, str(audio))
        data = audio.read_bytes()
    sha = hashlib.sha256(data).hexdigest()
    name = f"e2e-{time.strftime('%Y%m%d-%H%M%S')}_{sha[:12]}"
    code, _ = call(cfg, "PUT", f"/audio/{name}.m4a", data, {"X-Sha256": sha, "X-Languages": "es", "Content-Type": "audio/mp4"})
    if code not in (200, 201, 204):  # a refusal before the body is read (401) may reach us as a proxy's 502
        sys.exit(f"FAIL upload: PUT /audio answered {code}")
    code, _ = call(cfg, "HEAD", f"/audio/{name}.m4a", headers={"X-Sha256": sha})
    if code != 200:
        sys.exit(f"FAIL upload: HEAD /audio answered {code} after the PUT")
    start = time.monotonic()
    while time.monotonic() - start < DEADLINE:
        t0 = time.monotonic()
        try:
            code, text = call(cfg, "GET", f"/texto/{name}.txt", headers={"X-Audio-Sha256": sha, "X-Wait": str(WAIT)}, timeout=90)
        except OSError:  # a dropped connection or a proxy timeout: ask again
            code, text = 0, ""
        if code == 200:
            break
        if code in (401, 403):
            sys.exit(f"FAIL the receiver refused the test password (GET /texto answered {code})")
        if time.monotonic() - t0 < 3:
            time.sleep(3)  # an answer that came at once held nothing: do not hammer the receiver
    else:
        sys.exit(f"FAIL no text after {DEADLINE} s (last answer {code})")
    elapsed, got = time.monotonic() - start, score(sentence, text)
    print(f"spoken:  {sentence}\nheard:   {text.strip()}\nelapsed: {elapsed:.0f} s, words found: {got:.0%}")
    if got < 0.6:
        sys.exit("FAIL the text does not match the speech (under 60% of the content words)")
    trash_device(cfg)
    print("PASS")


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        assert score("Mañana compraremos la manzana", "manana compraremos una MANZANA") == 1
        assert score("Mañana compraremos la manzana", "nada que ver") == 0
        assert 0.6 <= score("Mañana compraremos manzana tormenta", "mañana compraremos manzana") < 1
        print("ok")
    else:
        main()
