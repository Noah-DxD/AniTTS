import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import wave

from listen_bank import build


class ListeningPageTest(unittest.TestCase):
    def test_requires_matching_audio_and_escapes_text(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            d = root / "decoded"
            d.mkdir()
            bank = root / "kaoruko.anv"
            bank.write_bytes(b"test")
            (d / "pack.sha256").write_text(hashlib.sha256(b"test").hexdigest())
            text = "</script>test"
            pcm = b"\x00\x01" * 100
            row = dict(key="a"*64, source=text, sentence=text, style="ORIGINAL", take=1,
                       sha256=hashlib.sha256(pcm).hexdigest())
            (d / "decoded.jsonl").write_text(json.dumps(row))
            checks = root / "decoded-checks.jsonl"
            checks.write_text(json.dumps(dict(row, passed=True)))
            path = d / (row["key"] + ".wav")
            with wave.open(str(path), "wb") as f:
                f.setparams((1,2,44100,0,"NONE","not compressed"))
                f.writeframes(pcm)
            page = build(root)
            self.assertNotIn(text, page)
            self.assertIn("data:audio/wav;base64,",page)
            self.assertNotIn("/*DATA*/null",page)
            path.write_bytes(path.read_bytes()[:-2] + b"\x00\x00")
            with self.assertRaisesRegex(ValueError, "Wrong audio"):
                build(root)
            checks.write_text(json.dumps(dict(row, passed=False)))
            with self.assertRaisesRegex(ValueError,"failed check"):
                build(root)
            bank.write_bytes(b"replacement")
            with self.assertRaisesRegex(ValueError,"another pack"):
                build(root)
