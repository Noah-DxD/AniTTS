"""Allocate Irodori take numbers for indexed library expansion. Never change a lookup key."""
from collections import Counter, defaultdict


class TakePlan:
    def __init__(self, ranked, index, history, limit, max_takes):
        counts = Counter(r["source"] for r in index)
        self.payloads = {r["key"] for r in index}
        self.used = defaultdict(set)
        self.max_takes = max_takes
        self.originals = sum(counts.values())
        self.targets = {}
        self.added = Counter()
        if not ranked or (limit is not None and limit < 1):
            raise ValueError("Provide a nonempty plan and a positive instruction limit.")
        for r in index:
            self.used[r["sentence"]].add(r["take"])
        for r in history:
            if not isinstance(r["text"], str) or type(r["take"]) is not int or not 1 <= r["take"] <= max_takes:
                raise ValueError("Invalid previously attempted take.")
            self.used[r["text"]].add(r["take"])
        for r in ranked[:limit]:
            text, target = r["source"], r["target"]
            if text in self.targets or not counts[text] or r.get("existing", counts[text]) != counts[text]:
                raise ValueError("Duplicate or unknown instruction, or counts from a different library.")
            if type(target) is not int or not 1 <= target <= max_takes:
                raise ValueError(f"Targets must be between 1 and {max_takes} recordings per instruction.")
            self.targets[text] = max(0, target - counts[text])
        if self.originals + sum(self.targets.values()) > 100_000:
            raise ValueError("Planned library exceeds the 100,000 recording limit.")

    def pending(self):
        return {s: n - self.added[s] for s, n in self.targets.items() if self.added[s] < n}

    def schedule(self):
        """One pass fills each deficit once. A failed slot gets a fresh number next pass."""
        for text, needed in self.pending().items():
            available = [n for n in range(1, self.max_takes + 1) if n not in self.used[text]]
            for n in available[:needed]:
                yield text, n

    def reserve(self, attempts):
        for text, number in attempts:
            if number in self.used[text] or text not in self.targets or not 1 <= number <= self.max_takes:
                raise ValueError("A take number was reused or the work folder does not match the plan.")
            self.used[text].add(number)

    def accept(self, rows):
        for r in rows:
            text = r["source"]
            if r["key"] in self.payloads or self.added[text] >= self.targets[text]:
                raise ValueError("Repeated payload or too many recordings for this instruction.")
            self.payloads.add(r["key"])
            self.added[text] += 1
