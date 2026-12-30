import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import wave

from assess_audio import assess_bank, spoken_form


class AssessmentTest(unittest.TestCase):
    def test_japanese_metric_and_lane_counter_spellings(self):
        examples = [
            ("およそ 1 キロ先、、右側 2 車線", "およそ一キロメートル先、右側二車線"),
            ("そのまま 3 キロ進みます", "そのまま三キロメートル進みます。"),
            ("およそ １５０ メートル先、、左方向です", "およそ百五十メートル先左方向です。"),
            ("およそ 800 メートル先", "およそ八百メートル先"),
            ("およそ 800 メートル先", "およそ八00メートル先"),
            ("およそ 800 m 先、左方向です", "およそ八百メートル先、左方向です。"),
            ("そのまま 600 m 進みます", "そのまま六百メートル進みます。"),
            ("そのまま1.5キロ進みます", "そのまま一点五キロ進みます。"),
            ("そのまま 2 キロ進みます", "そのまま、2キロ進みます。"),
            ("およそ 1.5 キロ先、、出口を出ます", "およそ一点五キロメートル先、出口を出ます。"),
            ("U ターンします", "ユーターンします。"),
            ("その道路にはいります", "その道路に入ります。"),
            ("斜め右方向に曲がりランプにはいります", "斜め右方向に曲がり、ランプに入ります。"),
            ("ロータリーにはいります", "ロータリーに入ります。"),
            ("ロータリーの2 つ目の出口を出ます", "ロータリーの二つ目の出口を出ます。"),
            ("左から 2 番目の車線を使用して左方向です", "左から二番目の車線を使用して左方向です。"),
            ("およそ 1.5 キロ先、、出口を出ます", "およそ一点5キロ先、出口を出ます。"),
            ("およそ 1.5 キロ先、、出口を出ます", "およそ1点、5キロ先 出口を出ます。"),
            ("右車線を使用して出口を出ます", "右 斜線 を 使用 して 出口 を 出 ます。"),
            ("このまま 1.5 キロ行きましょう", "このまま一点五キロメートル行きましょう。"),
            ("1.5 キロ、そのまま進もうね", "一点五キロメートルそのまま進もうね。"),
            ("あと 1 キロくらいで、出口に進んでね", "あと1キロメートルくらいで出口に進んでね。"),
            ("目的地に着いたね。お疲れさま。", "目的地に着いたねお疲れ様。"),
            ("右の方、そのあとまっすぐですよ", "右の方、その後真っ直ぐですよ。"),
            ("およそ 500 メートル先、その道に入るよ", "およそ500メートル先、その道にはいるよ。"),
            ("約 600 メートル先、ロータリーは、1 つ目の出口ですよ", "約600メートル先 ロータリーは一つ目の出口ですよ。"),
            ("斜め右のランプに入るよ", "斜め右の ランプ に はいる よ。"),
            ("このまま 3 キロ行きましょう", "このまま3キロいきましょう。"),
            ("およそ 300 メートル先、U ターンだよ", "およそ300メートル先 ゆうターンだよ。"),
        ]
        for expected, heard in examples:
            self.assertEqual(spoken_form(expected), spoken_form(heard))
        for expected, heard in [
            ("右側 2 車線","右側に車線"), ("右側 2 車線","右側三車線"),
            ("100 メートル先", "試着メートル先"), ("1 キロ先","一メートル先"),
            ("2.5 キロ先","二十五キロ先"), ("1.5 キロ先","一点四キロメートル先"), ("1.5 キロ先","五キロメートル先"),
            ("U ターンします","ゆタンします"), ("その道路にはいります","その道路には入ります"), ("右折してランプにはいります","右折してランプには入ります"), ("右折してランプにはいります","右折してランプに参ります"),
            ("ロータリーの2 つ目の出口を出ます","ロータリーの三つ目の出口を出ます"), ("左から 2 番目の車線","左から三番目の車線"), ("およそ 1.5 キロ先","およそ十一点5キロ先"), ("およそ 1.5 キロ先","およそ一点6キロ先"), ("ロータリーの1 つ目の出口","ロータリーの目の出口"),
            ("約 200 メートル先","約20メートル先"), ("このまま 1.5 キロ行きましょう","このまま五キロ行きましょう"), ("そのまま 2 キロだよ","そのまま二メートルだよ"),
            ("ロータリーは、1 つ目の出口ですよ","ロータリーは二つ目の出口ですよ"), ("ロータリーは、2 つ目の出口ですよ","ロータリーは1、2つ目の出口ですよ"),
            ("その道に入るよ","その道には入るよ"), ("このまま 3 キロ行きましょう","このまま3キロいましょう"), ("U ターンだよ","ゆターンだよ"),
            ("およそ 200 メートル先、斜め右だよ","およそ二0メートル先斜め右だよ"), ("右の方、そのあと左の方ですよ","右の方、そのあ、左の方ですよ"),
            ("右の方ですよ","左の方ですよ"), ("右の方、そのあと左の方ですよ","左の方、その後右の方ですよ"), ("左だよ","右だよ"), ("左車線を進んで","左車線も進んで"),
            ("右車線を使用して","左斜線を使用して"), ("斜め右方向に曲がります","斜線右方向に曲がります"),
            ("02 車線","二車線"), ("300 メートル先","三0メートル先"), ("50 メートル先","五00メートル先"),
            ("2 キロ進みます","1、2キロ進みます"), ("2 キロ進みます","二、2キロ進みます"), ("そのまま 2 キロ進みます","そのまま、3キロ進みます"),
            ("第2出口","第二出口"), ("二キロ先","二キロ手前"),
            ("600 メートル先、、左方向です","六百メートル先右方向です"),
            ("600 メートル先","六百メートル差し"),
            ("およそ 800 m 先","およそ八キロメートル先"), ("およそ 800 m 先","およそ六百メートル先"), ("そのまま1.5キロ進みます","そのまま五キロ進みます"),
        ]:
            self.assertNotEqual(spoken_form(expected), spoken_form(heard))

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
