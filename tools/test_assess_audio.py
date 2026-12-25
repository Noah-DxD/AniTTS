import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import wave

from assess_audio import assess_bank, spoken_form


class AssessmentTest(unittest.TestCase):
    def test_decimals_units_ordinal_and_direction_order(self):
        self.assertEqual(spoken_form("約１．５km先、左折。"), spoken_form("約 1.5km 先 左折"))
        for actual in ["15km先左折", "約1.5m先左折", "約1.5km先右折", "約15km先左折"]:
            self.assertNotEqual(spoken_form("約1.5km先左折"), spoken_form(actual))
        self.assertNotEqual(spoken_form("右折、次に左折"), spoken_form("左折、次に右折"))
        self.assertNotEqual(spoken_form("第２出口"), spoken_form("第３出口"))

    def test_each_recording_once_and_mismatch_fails(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            pcm = b"\x00\x01" * 10000
            key = "a" * 64
            row = dict(key=key, sha256=hashlib.sha256(pcm).hexdigest(), sentence="出口は左側です。")
            manifest = root / "bank.jsonl"
            manifest.write_text((json.dumps(row) + "\n") * 2, encoding="utf-8")
            with wave.open(str(root / (key + ".wav")), "wb") as target:
                target.setparams((1, 2, 44100, 0, "NONE", "not compressed"))
                target.writeframes(pcm)
            checks = root / "checks.jsonl"
            self.assertEqual(assess_bank(manifest, root, lambda _: "出口は右側です", checks), 1)
            self.assertFalse(json.loads(checks.read_text(encoding="utf-8"))["passed"])
            self.assertEqual(assess_bank(manifest, root, lambda _: "出口は左側です", root / "match"), 0)
            row["sha256"] = "0" * 64
            manifest.write_text(json.dumps(row), encoding="utf-8")
            with self.assertRaises(ValueError):
                assess_bank(manifest, root, lambda _: "出口は左側です", root / "tampered")


if __name__ == "__main__":
    unittest.main()
