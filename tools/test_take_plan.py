import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import make_voice as mv
from take_plan import TakePlan
from test_make_voice import FakeTools


def original(text, take=1):
    return dict(source=text, sentence=text, key=f"{text}-{take}", take=take)


class TakePlanTest(unittest.TestCase):
    def test_sparse_slots_and_spent_attempts(self):
        history = [dict(text="a", take=2)]
        plan = TakePlan([dict(source="a", existing=2, target=4)],
                        [original("a"), original("a", 16)], history, None, 16)
        self.assertEqual(list(plan.schedule()), [("a", 3), ("a", 4)])
        plan.reserve(list(plan.schedule()))
        plan.accept([original("a", 4)])
        self.assertEqual(list(plan.schedule()), [("a", 5)])
        with self.assertRaises(ValueError):
            plan.accept([original("a", 4)])
        with self.assertRaises(ValueError):
            plan.reserve([("a", 3)])

    def test_exhaustion_and_invalid_targets(self):
        row = dict(source="a", existing=1, target=2)
        plan = TakePlan([row], [original("a")], [dict(text="a", take=2)], None, 2)
        self.assertEqual(plan.pending(), {"a": 1})
        self.assertFalse(list(plan.schedule()))
        for rows in ([], [row, row], [dict(row, source="b")], [dict(row, existing=2)],
                     [dict(row, target=17)], [dict(row, target=True)]):
            with self.assertRaises(ValueError):
                TakePlan(rows, [original("a")], [], None, 16)


class MultiTools(FakeTools):
    """Keep the real offline review, resume and approval code. Simulate audio and pack IO."""
    def stage(self, identity, reference, work, plan, run):
        self.recorded.append([(r["text"], r["take"]) for r in plan])
        return self.samples(run / "source", plan)

    def samples(self, folder, plan):
        manifest = folder / "decoded.jsonl"
        data = []
        for row in plan:
            self.waves(manifest, folder, [row["text"]], row["take"])
            data.extend(mv.rows(manifest))
        mv.lines(manifest, map(json.dumps, data))
        return manifest, folder

    def run(self, name, *args):
        if name == "ExtendVoicePack":
            if args[0] == "index":
                mv.lines(args[2], map(json.dumps, [original("右方向です"), original("左方向です")]))
            else:
                args[2].write_bytes(args[4].read_bytes())
        elif name == "RenderedVoicePack":
            listed = mv.rows(args[1])
            assert [(r["source"], r["take"]) for r in mv.rows(args[4])] == [(r["text"], r["take"]) for r in listed]
            mv.save(args[3], listed)
        elif name == "OpusReview":
            self.samples(args[2], json.loads(args[1].read_text(encoding="utf-8")))
        else:
            super().run(name, *args)

    def assess(self, manifest, waves, checks):
        # Fail take 2 at source, and take 3 only after compression.
        bad = 2 if checks.name == "source-checks.jsonl" else 3
        data = [dict(r, passed=r["take"] != bad) for r in mv.rows(manifest)]
        mv.lines(checks, map(json.dumps, data))
        return [r for r in data if r["passed"]]


class ExtendTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)
        self.tools = MultiTools()
        self.base = self.folder / "base.anv"
        self.base.write_bytes(b"base")
        self.rank = self.folder / "plan.jsonl"
        mv.lines(self.rank, [json.dumps(dict(source=t, existing=1, target=3)) for t in ("右方向です", "左方向です")])
        reference = self.folder / "reference.bin"
        reference.write_bytes(b"reference")
        mv.save(self.folder / "voice.json", dict(name="Test"))
        mv.save(self.folder / "identity.json", mv.irodori_identity(mv.file_hash(reference), "voice"))
        self.work = self.folder / "variations"

    def extend(self, limit=1, again=False, dry_run=False):
        return mv.extend(self.tools, self.folder, self.base, self.rank, None, limit, dry_run, again, self.folder)

    def review(self, path, flag=None):
        location = self.work / path / "review-1/decoded"
        digest = (location / "pack.sha256").read_text()
        marks = {r["key"]: dict(state="flagged" if r["take"] == flag else "approved")
                 for r in mv.rows(location / "decoded.jsonl")}
        mv.save(self.folder / f"AniTTS-review-{digest[:10]}.json", dict(pack=digest, decisions=marks))

    def test_retries_both_checks_review_and_growth(self):
        self.assertIn("2 requested", self.extend(dry_run=True))
        self.assertFalse(self.tools.recorded)
        self.assertIn("awaiting review", self.extend())
        self.assertIn("awaiting review", self.extend(again=True))
        self.assertEqual(self.tools.recorded, [[("右方向です", 2), ("右方向です", 3)],
                                               [("右方向です", 4), ("右方向です", 5)]])
        self.assertFalse((self.work / "expanded.anv").exists())
        self.review("batch-1/round-2-1", flag=4)
        self.assertIn("1 still missing", self.extend())
        self.assertIn("awaiting review", self.extend(again=True))
        self.assertEqual(self.tools.recorded[-1], [("右方向です", 6)])
        self.review("batch-2/round-1-1")
        self.assertIn("2 new approved", self.extend())
        self.assertIn("awaiting review", self.extend(limit=2, again=True))
        self.assertEqual(self.tools.recorded[-1], [("左方向です", 4), ("左方向です", 5)])
        self.review("batch-3/round-2-1")
        self.assertIn("4 new approved", self.extend(limit=2))
        self.assertEqual(self.base.read_bytes(), b"base")
        with self.assertRaisesRegex(mv.Stop, "original limit"):
            self.extend()

    def test_changed_inputs_block_resumption(self):
        self.extend()
        self.base.write_bytes(b"different")
        with self.assertRaisesRegex(mv.Stop, "Inputs changed"):
            self.extend()

    def test_interrupted_review_reuses_the_same_pack(self):
        with patch.object(mv, "review_pages", side_effect=InterruptedError):
            with self.assertRaises(InterruptedError):
                self.extend()
        batch = self.work / "batch-1"
        self.assertFalse((batch / "batch.json").exists())
        with self.assertRaisesRegex(mv.Stop, "Inputs changed"):
            self.extend(limit=2)
        with patch.object(self.tools, "run", wraps=self.tools.run) as called:
            self.assertIn("awaiting review", self.extend())
            operations = [c.args[0] for c in called.call_args_list]
            self.assertNotIn("RenderedVoicePack", operations)
            self.assertNotIn("OpusReview", operations)
        self.assertTrue((batch / "batch.json").exists())

    def test_multiple_chunks_and_retry_only_the_missing_slot(self):
        plan = TakePlan([dict(source=str(i), target=2) for i in range(513)],
                        [original(str(i)) for i in range(513)], [], None, 16)
        groups = []

        def check(tools, folder, identity, reference, run, pairs, excluded):
            groups.append(pairs)
            return [original(t, n) for t, n in pairs if (t, n) != ("0", 2)]

        with patch.object(mv, "variation_pass", check), patch.object(mv, "review_pages", return_value=1):
            mv.variation_batch(self.tools, self.folder, None, None, self.work, plan)
        self.assertEqual([len(g) for g in groups], [512, 1, 1])
        self.assertEqual(groups[-1], [("0", 3)])
        self.assertFalse(plan.pending())


if __name__ == "__main__":
    unittest.main()
