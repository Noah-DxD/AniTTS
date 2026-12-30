"""Rank an existing .anv library's instructions from local route plans.

Run from the engine checkout with private inputs, for example
  python tools/rank_voices.py --manifest PACK/decoded/decoded.jsonl \
      --routes DATA --names DATA/frozen-routes.txt --first FIRST_ROUTE --out .work/plan

The route list has one file stem per entry. --first includes that exact entry and
everything after it. Use a separate set of routes for subsequent evaluation.
Only existing voice keys enter the plan. Unmatched text stays in the source files.
"""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import tempfile


# Minimum planned occurrences, total desired takes. Unseen keys get a baseline
# of two so they can alternate. The most useful additions come first in the plan.
TIERS = ((25, 10), (5, 5), (1, 3), (0, 2))


def lines(data):
    for line in data.decode("utf-8-sig").splitlines():
        if line.strip():
            yield json.loads(line)


def inventory(data):
    """Count each existing recording once, including sparse take numbers."""
    counts = Counter()
    slots = set()
    for row in lines(data):
        source, take = row["source"], row["take"]
        if not isinstance(source, str) or not source.strip() or type(take) is not int or not 1 <= take <= 16:
            raise ValueError("Invalid source or take number in the decoded manifest")
        key = source, row["style"], take
        if key in slots:
            raise ValueError("Duplicate recording slot in the decoded manifest")
        slots.add(key)
        counts[source] += 1
    if not counts:
        raise ValueError("Empty decoded manifest")
    return counts


def planned(data):
    """Count preferred sentences, or a sole option even when unmarked.

    A definition can offer a warning at many distances. Counting all of them
    would inflate frequency. Preserve exact wording, including internal spaces.
    """
    rows = [r for r in lines(data) if r["event"] == "wording_definition"]
    if not rows or len({r["generation"] for r in rows}) != 1:
        raise ValueError("Expected one nonempty route generation")
    if any(r["of"] != len(rows) for r in rows) or {r["n"] for r in rows} != set(range(len(rows))):
        raise ValueError("Incomplete or duplicated route definitions")
    counts = Counter()
    for row in rows:
        choices = row["spoken"]
        if not isinstance(choices, list):
            raise ValueError("Invalid spoken options")
        for _, _, preferred, _, template in choices:
            if type(preferred) is not bool or not isinstance(template, str) or not isinstance(row["text"], str):
                raise ValueError("Invalid spoken option")
            if preferred or len(choices) == 1:
                text = template.replace("~", row["text"]) if row["text"] else template
                if text:
                    counts[text] += 1
    return counts


def rank(have, occurrences, routes):
    ordered = sorted(have, key=lambda x: (-occurrences[x], -routes[x], x))
    for i, source in enumerate(ordered, 1):
        count = occurrences[source]
        tier = next(t for minimum, t in TIERS if count >= minimum)
        existing = have[source]
        target = max(tier, existing)
        yield dict(rank=i, source=source, occurrences=count, routes=routes[source],
                   existing=existing, tier=tier, target=target, additional=target-existing)


def write(path, content):
    f = tempfile.NamedTemporaryFile(dir=path.parent, delete=False)
    tmp = Path(f.name)
    try:
        with f:
            f.write(content.encode("utf-8"))
        tmp.replace(path)
    finally:
        tmp.unlink(missing_ok=True)


def run(manifest, routes, names, out, first=None):
    data = manifest.read_bytes()
    have = inventory(data)
    selected = names.read_text(encoding="utf-8-sig").split()
    if first is not None:
        if selected.count(first) != 1:
            raise ValueError("The first route must appear once in the route list")
        selected = selected[selected.index(first):]
    if not selected or len(set(selected)) != len(selected):
        raise ValueError("Provide a nonempty route list without duplicates")

    occurrences, distinct = Counter(), Counter()
    route_hash = hashlib.sha256()
    if out.resolve() == routes.resolve() or {manifest.resolve(), names.resolve()} & {
        (out / filename).resolve() for filename in ("plan.jsonl", "summary.json", "Rankings.html")
    }:
        raise ValueError("Use a separate folder for output")
    for position, name in enumerate(selected, 1):
        if not re.fullmatch(r"[a-zA-Z0-9_-]+", name):
            raise ValueError("Expected route file stems, without paths or extensions")
        raw = (routes / (name + ".jsonl")).read_bytes()
        route_hash.update(hashlib.sha256(raw).digest())
        try:
            counts = planned(raw)
        except (KeyError, TypeError, ValueError) as e:
            raise ValueError(f"Invalid route at position {position}") from e
        occurrences.update(counts)
        distinct.update(counts.keys())

    plan = list(rank(have, occurrences, distinct))
    body = "".join(json.dumps(row, ensure_ascii=False) + "\n" for row in plan)
    summary = dict(routes=len(selected), planned=sum(occurrences.values()),
                   matched=sum(row["occurrences"] for row in plan),
                   matched_keys=len(occurrences.keys() & have.keys()),
                   unmatched_keys=len(occurrences.keys() - have.keys()),
                   instructions=len(have), existing=sum(have.values()),
                   target=sum(row["target"] for row in plan),
                   additional=sum(row["additional"] for row in plan),
                   manifest_sha256=hashlib.sha256(data).hexdigest(),
                   routes_sha256=route_hash.hexdigest(),
                   plan_sha256=hashlib.sha256(body.encode("utf-8")).hexdigest(),
                   tiers=[])
    for minimum, tier in TIERS:
        subset = [row for row in plan if row["tier"] == tier]
        stats = {k: sum(row[k] for row in subset) for k in ("occurrences", "existing", "target", "additional")}
        summary["tiers"].append(dict(minimum=minimum, tier=tier, instructions=len(subset), **stats))

    template = Path(__file__).with_name("voice_ranking.html").read_text(encoding="utf-8")
    report = json.dumps(dict(plan=plan, summary=summary), ensure_ascii=False).replace("<", "\\u003c")
    out.mkdir(exist_ok=True, parents=True)
    write(out / "plan.jsonl", body)
    write(out / "summary.json", json.dumps(summary, indent=2) + "\n")
    write(out / "Rankings.html", template.replace("<!--DATA-->", report))
    return summary


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    cli.add_argument("--manifest", type=Path, required=True, help="Decoded recording manifest (.jsonl)")
    cli.add_argument("--routes", type=Path, required=True, help="Directory of saved route definition files")
    cli.add_argument("--names", type=Path, required=True, help="Ordered list of route file stems")
    cli.add_argument("--first", help="Include routes starting at this exact file stem")
    cli.add_argument("--out", type=Path, required=True, help="Private output folder for the plan, summary and offline report")
    try:
        print(json.dumps(run(**vars(cli.parse_args())), indent=2))
    except (OSError, KeyError, TypeError, ValueError) as error:
        cli.error(str(error))
