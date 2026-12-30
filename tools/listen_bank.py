"""Make a private offline listening page from a small checked Opus review batch."""
import argparse
import base64
import hashlib
import io
import json
from pathlib import Path
import re
import wave


def build(folder):
    folder = folder.resolve()
    decoded = folder / "decoded"
    with (folder / "kaoruko.anv").open("rb") as stream:
        pack = hashlib.file_digest(stream, "sha256").hexdigest()
    if pack != (decoded / "pack.sha256").read_text().strip():
        raise ValueError("Readback belongs to another pack")
    checks = {}
    with (folder / "decoded-checks.jsonl").open(encoding="utf-8") as lines:
        for line in lines:
            row = json.loads(line)
            if row["passed"] is not True or row["key"] in checks:
                raise ValueError("Duplicate or failed check")
            checks[row["key"]] = row
    rows = []
    total = 0
    with (decoded / "decoded.jsonl").open(encoding="utf-8") as lines:
        for line in lines:
            row = json.loads(line)
            key = row["key"]
            check = checks.pop(key, None)
            if (not re.fullmatch("[0-9a-f]{64}",key) or not check or
                any(check[k] != row[k] for k in ("sentence", "sha256"))):
                raise ValueError("Missing or stale take")
            path = decoded / (key + ".wav")
            total += path.stat().st_size
            if total > 64*1024*1024 or path.stat().st_size > 44100*60+1024:
                raise ValueError("Use a smaller review batch")
            data = path.read_bytes()
            with wave.open(io.BytesIO(data), "rb") as wav:
                pcm = wav.readframes(wav.getnframes())
                if ((wav.getnchannels(), wav.getsampwidth(), wav.getframerate()) != (1, 2, 44100)
                        or not pcm or len(pcm) != 2 * wav.getnframes()
                        or hashlib.sha256(pcm).hexdigest() != row["sha256"]):
                    raise ValueError("Wrong audio")
            rows.append({**{k: row[k] for k in ("key","source","sentence","style","take")},
                         "audio": base64.b64encode(data).decode("ascii")})
    if checks or not rows:
        raise ValueError("Incomplete review batch")
    payload = json.dumps(dict(pack=pack,rows=rows),ensure_ascii=False).replace("<","\\u003c")
    return Path(__file__).with_name("listen_bank.html").read_text(encoding="utf-8").replace("/*DATA*/null",payload)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder",type=Path)
    args = parser.parse_args()
    folder = args.folder.resolve()
    if not folder.is_relative_to(Path(__file__).resolve().parents[1] / ".work"):
        parser.error("Use a private batch under .work")
    page = build(folder)
    with (folder / "Listen.html").open("x", encoding="utf-8") as output:
        output.write(page)
