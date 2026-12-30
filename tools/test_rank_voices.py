from collections import Counter
import hashlib
import json
from pathlib import Path
import tempfile
import unittest

import rank_voices as rv


def jsonl(*rows):
    return "".join(json.dumps(r) + "\n" for r in rows).encode("utf-8")


def step(text, n=0, total=1, generation=2, choices=None):
    if choices is None:
        choices = [(False, "~")]
    return dict(event="wording_definition", n=n, of=total, generation=generation, text=text,
                spoken=[[100, 0, flag, False, value] for flag, value in choices])


def clip(source, take):
    return dict(source=source, take=take, style="ORIGINAL")


class VoiceRankingTest(unittest.TestCase):
    def test_only_preferred_or_sole_options_preserve_spaces(self):
        data = jsonl(dict(event="route_start"),
                     step("右方向です", 0, 4, choices=[(True, "200  m、、~"), (False, "100 m、、~")]),
                     step("左方向です", 1, 4),
                     step("右方向です", 2, 4, choices=[(False, "a"), (False, "b")]),
                     step("", 3, 4, choices=[(True, "")]))
        self.assertEqual(rv.planned(data), {"200  m、、右方向です": 1, "左方向です": 1})

    def test_incomplete_or_duplicate_data_fails(self):
        for data in [b"", jsonl(step("a", total=2)),
                     jsonl(step("a", 0, 2), step("b", 0, 2)),
                     jsonl(step("a", 0, 2), step("b", 1, 2, generation=3)),
                     jsonl(step("a", choices=[("false", "a")]))]:
            with self.assertRaises(ValueError):
                rv.planned(data)
        for data in [b"", jsonl(clip("a", 17)), jsonl(clip("a", 1), clip("a", 1))]:
            with self.assertRaises(ValueError):
                rv.inventory(data)

    def test_no_downgrades_and_deterministic_order(self):
        counts = Counter(a=25, b=24, c=5, d=4, e=1, f=5, g=1)
        routes = Counter(a=4, b=4, c=1, d=3, e=1, f=2, g=1)
        plan = list(rv.rank(Counter("gfedcba" + "h"*4), counts, routes))
        self.assertEqual("".join(r["source"] for r in plan), "abfcdegh")
        self.assertEqual([r["target"] for r in plan], [10, 5, 5, 5, 3, 3, 3, 4])
        self.assertEqual(plan[-1]["additional"], 0)
        self.assertEqual(plan[-1]["tier"], 2)

    def test_selected_routes_only_and_no_unmatched_text_exported(self):
        with tempfile.TemporaryDirectory() as tmp:
            data = Path(tmp)
            manifest, names, out = data / "voices", data / "routes", data / "out"
            manifest.write_bytes(jsonl(clip("a", 2), clip("a", 16), clip("b", 1)))
            names.write_text("skip\nfirst\nlast\n")
            (data / "first.jsonl").write_bytes(jsonl(step("a", 0, 3), step("a", 1, 3), step("private", 2, 3)))
            (data / "last.jsonl").write_bytes(jsonl(step("a")))
            summary = rv.run(manifest, data, names, out, "first")
            self.assertEqual((summary["routes"], summary["planned"], summary["matched"]), (2, 4, 3))
            self.assertEqual((summary["unmatched_keys"], summary["additional"]), (1, 2))
            plan = (out / "plan.jsonl").read_bytes()
            self.assertEqual(hashlib.sha256(plan).hexdigest(), summary["plan_sha256"])
            report = (out / "Rankings.html").read_bytes()
            self.assertNotIn(b"private", plan + (out / "summary.json").read_bytes() + report)
            content = report.split(b'id="data">')[1].split(b"</script>")[0]
            self.assertEqual(json.loads(content), dict(summary=summary, plan=list(rv.lines(plan))))
            a, b = rv.lines(plan)
            self.assertEqual((a["occurrences"], a["routes"], a["existing"]), (3, 2, 2))
            self.assertEqual((b["occurrences"], b["target"]), (0, 2))
            for listing in ("first first", "first ../bad", "last", "first missing"):
                names.write_text(listing)
                with self.assertRaises((ValueError, FileNotFoundError)):
                    rv.run(manifest, data, names, out, "first")
                self.assertEqual(plan, (out / "plan.jsonl").read_bytes())


if __name__ == "__main__":
    unittest.main()
