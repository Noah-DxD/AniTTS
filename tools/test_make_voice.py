import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
import wave
import zipfile

import make_voice as mv


class FakeTools:
    """Stands in for the recorder and the speech checker. A pack is a JSON file of its payload keys."""

    def __init__(self, fail=(), engine="irodori"):
        self.engine = engine
        self.fail = dict(fail)  # text -> number of takes that fail the automatic check
        self.recorded = []

    def pcm(self, text, take):
        return hashlib.sha256(f"{text}/{take}".encode()).digest() * 40

    def waves(self, manifest, folder, texts, take):
        folder.mkdir(parents=True, exist_ok=True)
        manifest.parent.mkdir(parents=True, exist_ok=True)
        with manifest.open("w", encoding="utf-8") as out:
            for text in texts:
                data = self.pcm(text, take)
                key = hashlib.sha256(b"key" + data).hexdigest()
                with wave.open(str(folder / f"{key}.wav"), "wb") as f:
                    f.setparams((1, 2, 44100, 0, "NONE", "not compressed"))
                    f.writeframes(data)
                out.write(json.dumps(dict(key=key, source=text, sentence=text, style="ORIGINAL", take=take,
                                          sha256=hashlib.sha256(data).hexdigest())) + "\n")

    def record(self, identity, reference, work, texts, take, *args):
        options = dict(zip(args[::2], args[1::2]))
        wanted = texts.read_text(encoding="utf-8").splitlines()
        if "--stage-only" in options:
            self.recorded.append((take, wanted))
            self.waves(Path(str(options["--output"]) + ".jsonl"), options["--waves"], wanted, take)
        else:
            options["--output"].write_text(json.dumps({"take": take, "texts": wanted}))

    def stage(self, identity, reference, work, plan, run):
        take, = {r["take"] for r in plan}
        self.recorded.append((take, [r["text"] for r in plan]))
        manifest, folder = run / "source/recordings.jsonl", run / "source/waves"
        self.waves(manifest, folder, [r["text"] for r in plan], take)
        return manifest, folder

    def run(self, name, *args):
        if name == "RenderedVoicePack":
            listed = mv.rows(args[1])
            assert {r["source"] for r in mv.rows(args[4])} == {r["text"] for r in listed}
            args[3].write_text(json.dumps({"take": listed[0]["take"], "texts": [r["text"] for r in listed]}))
        elif name == "OpusReview":
            pack = json.loads(args[1].read_text())
            args[2].mkdir()
            self.waves(args[2] / "decoded.jsonl", args[2], pack["texts"], pack["take"])
        elif name == "ExtendVoicePack" and args[0] == "wordings":
            mv.lines(args[2], (json.dumps(dict(source=r["source"], style=style, sentence=f"{r['source']} {style}"))
                               for r in mv.rows(args[1]) for style in ("WARM", "GENTLE")))
        elif name == "ExtendVoicePack" and args[0] == "reword":
            packs = [json.loads(Path(p).read_text()) for p in json.loads(args[4].read_text())]
            args[2].write_text(json.dumps([[t, p["take"]] for p in packs for t in p["texts"]]))
        elif name == "CombineVoicePacks":
            keep = json.loads(args[3].read_text())
            args[1].write_text(json.dumps(sorted(keep)))

    def assess(self, manifest, waves, checks):
        good = [r for r in mv.rows(manifest) if r["take"] > self.fail.get(r["source"], 0)]
        checks.write_text("".join(json.dumps(dict(r, passed=True)) + "\n" for r in good))
        return good


class MakeVoiceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name) / "voice"
        self.downloads = Path(temp.name) / "Downloads"
        self.folder.mkdir()
        self.downloads.mkdir()

    def voice(self, tokens=b"tokens", audio=b"RIFF-reference", **changes):
        meta = {"format": 1, "name": "Test voice", "transcript": "参照です。",
                "audioHash": hashlib.sha256(audio).hexdigest(), "settings": {"temperature": .7}} | changes
        with zipfile.ZipFile(self.folder / "export.zip", "w") as f:
            f.writestr("profile.json", json.dumps(meta))
            f.writestr("reference.audio", audio)
            if tokens:
                f.writestr("conditioning.bin", tokens)

    def make(self, tools, again=False):
        return mv.make(tools, self.folder, "all", again, self.downloads)

    def review(self, batch, page, flag=()):
        review = self.folder / f"batch-{batch}/review-{page}"
        digest = (review / "decoded/pack.sha256").read_text()
        marks = {r["key"]: {"state": "flagged" if r["source"] in flag else "approved", "note": ""}
                 for r in mv.rows(review / "decoded/decoded.jsonl")}
        (self.downloads / f"AniTTS-review-{digest[:10]}.json").write_text(json.dumps({"pack": digest, "decisions": marks}))

    def test_bundled_instructions_and_engine_version(self):
        common, everything = mv.instructions("common"), mv.instructions("all")
        self.assertEqual(everything[:len(common)], common)
        self.assertGreater(len(everything), 200)
        self.assertEqual(mv.instructions("all", "\ufeff右方向です\n\n右方向です\n左方向です\n"), ["右方向です", "左方向です"])
        self.assertRegex(mv.synthesis_key(), "^s1mini-")

    def test_voice_export_is_checked_and_gives_a_stable_identity(self):
        with self.assertRaisesRegex(mv.Stop, "exactly one"):
            mv.read_voice(self.folder)
        self.voice(audioHash="0" * 64)
        with self.assertRaisesRegex(mv.Stop, "damaged"):
            mv.read_voice(self.folder)
        self.voice(tokens=None, audio=b"ID3")
        with self.assertRaisesRegex(mv.Stop, "Play a test sentence"):
            mv.read_voice(self.folder, "fish")
        self.voice()
        name, identity, reference = mv.read_voice(self.folder, "fish")
        value = json.loads(identity.read_text(encoding="utf-8"))
        self.assertEqual((name, reference.read_bytes(), value["temperature"]), ("Test voice", b"tokens", .7))
        identity.unlink()
        mv.read_voice(self.folder, "fish")
        self.assertEqual(json.loads(identity.read_text(encoding="utf-8")), value)
        with self.assertRaisesRegex(mv.Stop, "another engine"):
            mv.read_voice(self.folder)
        identity.unlink()
        (self.folder / "voice-settings.json").write_text(json.dumps(value | {"transcript": "別"}))
        with self.assertRaisesRegex(mv.Stop, "another voice"):
            mv.read_voice(self.folder, "fish")

    def test_irodori_gets_its_own_identity_and_repeatable_plans(self):
        self.voice(tokens=None, audio=b"ID3")
        _, identity, reference = mv.read_voice(self.folder)
        value = json.loads(identity.read_text(encoding="utf-8"))
        self.assertEqual((value["backend"], reference.read_bytes()), ("IRODORI", b"ID3"))
        fish = str(mv.uuid.uuid5(mv.uuid.NAMESPACE_OID, value["audioHash"] + value["transcript"]))
        self.assertNotEqual(value["profileId"], fish)
        with self.assertRaisesRegex(mv.Stop, "another engine"):
            mv.read_voice(self.folder, "fish")
        plan = mv.irodori_plan(value["profileId"], ["右方向です", "左方向です"], 1)
        self.assertEqual(plan, mv.irodori_plan(value["profileId"], ["右方向です", "左方向です"], 1))
        self.assertEqual([r["reading"] for r in plan], ["右方向です", "左方向です"])
        other = [*mv.irodori_plan(value["profileId"], ["右方向です"], 2), *mv.irodori_plan("x", ["右方向です"], 1),
                 *mv.irodori_plan(value["profileId"], ["右方向です"], 1, lambda t: "みぎほうこうです")]
        self.assertEqual(len({r["seed"] for r in plan + other}), 5)
        self.assertEqual(len({r["file"] for r in plan + other}), 5)
        self.assertTrue(all(0 <= r["seed"] < 1 << 63 for r in plan + other))

    def test_retries_waits_for_every_decision_and_keeps_only_approved(self):
        for engine in ("irodori", "fish"):
            with self.subTest(engine):
                self.setUp()
                self.review_and_retry(engine)

    def review_and_retry(self, engine):
        self.voice()
        texts = ["右方向です", "左方向です", "直進します", "出口を出ます"]
        (self.folder / "instructions.txt").write_text("\n".join(texts), encoding="utf-8")
        tools = FakeTools({"直進します": 1, "出口を出ます": 99}, engine)
        self.assertIn("Ready to listen: 3 recordings, 0 reviewed", self.make(tools))
        self.assertEqual([len(t) for _, t in tools.recorded], [4, 2, 1])
        self.assertIn("0 reviewed", self.make(tools))
        self.assertEqual(len(tools.recorded), 3)  # Nothing is recorded twice

        self.review(1, 1, flag=["左方向です"])
        result = self.make(tools)
        self.assertIn("Finished", result)
        self.assertIn("2 approved instructions", result)
        self.assertIn("2 instructions are still missing", result)
        library = self.folder / "Test voice.anv"
        self.assertEqual(len(json.loads(library.read_text())), 2)

        self.assertIn("Ready to listen: 1 recordings", self.make(tools, again=True))
        self.assertEqual(tools.recorded[3], (4, ["左方向です", "出口を出ます"]))
        self.assertEqual(len(json.loads(library.read_text())), 2)  # The finished library stays until the next one is approved
        self.review(2, 1)
        self.assertIn("3 approved instructions", self.make(tools))
        self.assertEqual(len(json.loads(library.read_text())), 3)

    def test_splits_long_reviews_into_pages(self):
        self.voice()
        (self.folder / "instructions.txt").write_text("右方向です\n左方向です\n直進します", encoding="utf-8")
        before, mv.PAGE = mv.PAGE, 3000
        self.addCleanup(setattr, mv, "PAGE", before)
        tools = FakeTools()
        self.assertIn("Listen-2.html", self.make(tools))
        self.review(1, 1)
        waiting = self.make(tools)
        self.assertNotIn("Listen-1.html", waiting)
        self.assertIn("Listen-2.html", waiting)
        self.review(1, 2)
        self.assertIn("3 approved instructions", self.make(tools))

    def test_other_wordings_are_recorded_until_they_pass_and_never_added_without(self):
        self.voice()
        base, plan = self.folder / "base.anv", self.folder / "plan.jsonl"
        base.write_bytes(b"base")
        mv.lines(plan, (json.dumps(dict(source=s)) for s in ("右方向です", "左方向です", "直進します")))
        tools = FakeTools({"左方向です WARM": 2, "右方向です GENTLE": 99})
        self.assertIn("2 instructions · 4 new sentences", mv.wordings(tools, self.folder, base, plan, 2, True))
        self.assertEqual(tools.recorded, [])
        report = mv.wordings(tools, self.folder, base, plan, 2, False)
        self.assertIn("3 new sentences in 16 takes", report)
        self.assertIn("右方向です GENTLE", report)
        self.assertEqual(json.loads((self.folder / "wordings/voice.anv").read_text()),
                         [["右方向です WARM", 1], ["左方向です GENTLE", 1], ["左方向です WARM", 3]])
        again = FakeTools()
        self.assertEqual(mv.wordings(again, self.folder, base, plan, 2, False), report)
        self.assertEqual(again.recorded, [])
        with self.assertRaises(mv.Stop):
            mv.wordings(FakeTools(), self.folder, base, plan, 3, False)
        with self.assertRaises(mv.Stop):
            mv.wordings(FakeTools(engine="fish"), self.folder, base, plan, 2, False)
        self.assertEqual(mv.irodori_reading("約 200 メートル先、左の方ですよ", 1), "やく 二百メートル先、左のほうですよ")
        self.assertEqual(mv.irodori_reading("右車線を通って、その道に入って、左に行きましょう", 1), "右車線をとおって、その道にはいって、左にいきましょう")

    def test_clearer_readings_say_the_same_instruction(self):
        counts = {"ひとつめ": "一つ目", "ふたつめ": "二つ目", "みっつめ": "三つ目", "よっつめ": "四つ目"}
        texts = mv.instructions("more")
        self.assertEqual(texts[:len(mv.instructions("all"))], mv.instructions("all"))
        self.assertGreater(len(texts), 2000)
        for text in texts:
            spoken = mv.irodori_reading(text, 1)
            for kana, kanji in counts.items():
                spoken = spoken.replace(kana, kanji)
            self.assertEqual(mv.assess_audio.spoken_form(spoken), mv.assess_audio.spoken_form(text))
        lane = "西に進みます、続いて 左から 2 番目の車線を使用して出口を出ます"
        self.assertEqual([mv.irodori_reading(lane, n) for n in (1, 2, 3)],
                         ["西に進みます、続いて 左から 二番目の車線を使用して出口を出ます",
                          "にしに進みます、続いて 左から 二番目の車線を、使用して出口を出ます",
                          "にしに進みます、続いて 左から 二番目のしゃせんを 使用して出口を出ます"])
        self.assertEqual(mv.irodori_reading("およそ 1.5 キロ先、、U ターンします", 1), "およそ 一点五キロメートル先、、ユーターンします")
        self.assertEqual(mv.irodori_reading("およそ 1.5 キロ先、、U ターンします", 2), "およそ いってん、ごキロ先、、ユーターンします")
        self.assertEqual(mv.irodori_reading("およそ 800 m 先、左方向です", 1), "およそ 八百メートル先、左方向です")
        self.assertEqual(mv.irodori_reading("そのまま1.5キロ進みます", 1), "そのまま一点五キロメートル進みます")
        self.assertEqual(mv.irodori_reading("そのまま 135 キロ進みます", 1), "そのまま 百三十五キロ進みます")


if __name__ == "__main__":
    unittest.main()
