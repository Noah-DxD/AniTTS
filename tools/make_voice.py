"""Make a navigation voice library (.anv) on a PC from a voice exported by AniTTS.

Put the exported voice (.zip) alone in a new folder and run:  python tools/make_voice.py FOLDER
Run the same command again after every step. It always continues where it stopped.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from copy import deepcopy
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import uuid
import zipfile

import assess_audio
import irodori_render
import listen_bank
from take_plan import TakePlan

ROOT = Path(__file__).resolve().parents[1]
INSTRUCTIONS = ROOT / "app/src/main/assets/navigation/google-maps-ja.txt"
MORE = ROOT / "tools/google-maps-ja-more.txt"  # Lane and two-step wordings. Too many to record on a phone
MODEL = ROOT / "app/src/main/assets/model-int8.json"
SETUP = ROOT / ".work/make-voice.json"
PACKAGE = "dev.animetts.benchmark."
TAKES = 16  # The library format's limit per wording
PAGE = 40 << 20  # Audio per listening page
AUTOMATIC = 3  # New takes for recordings that fail the automatic check, before anyone has to listen


class Stop(Exception):
    """A plain-language reason to stop. Everything finished so far is kept."""


def rows(path):
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line]


def save(path, value):
    part = path.with_name(path.name + ".part")
    part.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")
    part.replace(path)


def lines(path, values):
    path.write_text("".join(v + "\n" for v in values), encoding="utf-8", newline="\n")


def instructions(which, text=None):
    """Exact lines. The bundled file has named sets, a personal list is one instruction per line."""
    out = []
    if not text:
        text = INSTRUCTIONS.read_text(encoding="utf-8")
        if which == "more":
            text += "\n" + MORE.read_text(encoding="utf-8")
    for line in text.removeprefix("\ufeff").splitlines():
        if line.startswith("## "):
            if out and which == "common":
                break
        elif line.strip() and not line.startswith("#"):
            out.append(line)
    if not out:
        raise Stop("The instruction list is empty.")
    return list(dict.fromkeys(out))


def read_voice(folder, engine="irodori"):
    """Turn the app's voice export into the settings and reference that the recorder needs."""
    identity, meta = folder / "identity.json", folder / "voice.json"
    reference = folder / "reference.bin"
    if identity.exists() and reference.exists():
        if json.loads(identity.read_text(encoding="utf-8"))["backend"] != engine.upper():
            raise Stop("This folder was started with another engine. Use a new folder, so one voice never mixes two engines.")
        return json.loads(meta.read_text(encoding="utf-8"))["name"], identity, reference
    found = sorted(folder.glob("*.zip"))
    if len(found) != 1:
        raise Stop(f"Put exactly one exported voice (.zip) in {folder}. In AniTTS: Voices, then Export.")
    with zipfile.ZipFile(found[0]) as archive:
        names = set(archive.namelist())
        if not {"profile.json", "reference.audio"} <= names <= {"profile.json", "reference.audio", "picture", "conditioning.bin"}:
            raise Stop(f"{found[0].name} isn't a voice exported by AniTTS.")
        sizes = {i.filename: i.file_size for i in archive.infolist()}
        if sizes["profile.json"] > 1 << 20 or sizes["reference.audio"] > 256 << 20 or sizes.get("conditioning.bin", 0) > 100_000:
            raise Stop("This voice export is too large.")
        profile = json.loads(archive.read("profile.json"))
        audio = archive.read("reference.audio")
        tokens = archive.read("conditioning.bin") if "conditioning.bin" in names else None
    digest = hashlib.sha256(audio).hexdigest()
    if profile.get("format") != 1 or digest != profile["audioHash"]:
        raise Stop("This voice export is damaged. Export it again.")
    if engine == "fish" and tokens is None and audio[:4] != b"RIFF":
        raise Stop("Play a test sentence with this voice in AniTTS, then export it again. The export needs its prepared reference.")
    settings = profile.get("settings", {})
    exported = folder / "voice-settings.json"
    if engine == "irodori":
        # A separate voice with its own identity. The Fish voice of the same speaker can stay installed beside it.
        value = irodori_identity(digest, profile["transcript"])
    elif exported.exists():  # From "Export settings for PC recordings": the library then belongs to that Studio voice.
        value = json.loads(exported.read_text(encoding="utf-8-sig"))
        value = value.get("identity", value)
        if value["audioHash"] != digest or value["transcript"] != profile["transcript"]:
            raise Stop("voice-settings.json belongs to another voice.")
    else:
        pack = json.loads(MODEL.read_text(encoding="utf-8"))
        value = dict(profileId=str(uuid.uuid5(uuid.NAMESPACE_OID, digest + profile["transcript"])),
                     audioHash=digest, transcript=profile["transcript"], backend="FISH",
                     modelRevision=pack["revision"], synthesisConfig=synthesis_key(), language="ja-JP",
                     speed=100, pitch=100, sampleRate=44100,
                     temperature=min(1.5, max(.1, settings.get("temperature", .8))),
                     topP=min(1, max(.1, settings.get("topP", .8))),
                     profileSettings=json.dumps(settings, separators=(",", ":")))
    reference.write_bytes(audio if engine == "irodori" else tokens or audio)
    save(meta, {"name": profile["name"]})
    save(identity, value)
    return profile["name"], identity, reference


def irodori_identity(digest, transcript):
    made = dict(irodori_render.SETTINGS, code=irodori_render.CODE, codec=irodori_render.CODEC)
    return dict(profileId=str(uuid.uuid5(uuid.NAMESPACE_OID, digest + transcript + "IRODORI")),
                audioHash=digest, transcript=transcript, backend="IRODORI", modelRevision=irodori_render.MODEL,
                synthesisConfig="irodori-v5-small-rf40-fp32-v1", language="ja-JP", speed=100, pitch=100, sampleRate=44100,
                temperature=1.0, topP=1.0,  # Irodori has neither setting. The format needs a value.
                profileSettings=json.dumps(made, separators=(",", ":")))


_COMPASS = {"北東": "ほくとう", "北西": "ほくせい", "南東": "なんとう", "南西": "なんせい",
            "北": "きた", "南": "みなみ", "東": "ひがし", "西": "にし"}


# Other wordings use words with two readings, such as 通って (とおって or かよって). Google Maps' own sentences have none of these.
_KANA = {"の方": "のほう", "約 ": "やく ", "に入": "にはい", "に行": "にい", "を行": "をい", "ぐ行": "ぐい", "って行": "ってい", "ル行": "ルい",
         "ロ行": "ロい", "通": "とお", "使って": "つかって", "着い": "つい", "着く": "つく", "沿って": "そって", "抜け": "ぬけ"}


def irodori_reading(text, take):
    """How to say an instruction. Only the prompt changes, never the instruction itself.

    Irodori slurs digits and the を after 車線 most often, so every new take spells more of it out.
    """
    out = re.sub(r"([1-9]) つ目", lambda m: ("ひとつ", "ふたつ", "みっつ", "よっつ", "いつつ", "むっつ", "ななつ", "やっつ", "ここのつ")[int(m[1]) - 1] + "め", text)
    # Maps writes some distances as 800 m 先 or 1.5キロ, without the usual spaces.
    out = re.sub(r"(?<=[0-9])キロ", " キロ", re.sub(r"(?<=[0-9]) ?m ?(?=先|進みます)", " メートル", out))
    out = re.sub(r"([0-9])\.([0-9]) キロ", lambda m: f"{assess_audio._DIGITS[int(m[1])]}点{assess_audio._DIGITS[int(m[2])]}キロメートル",
                 out.replace("1.5 キロ", "いってん、ごキロ") if take % 3 != 1 else out)
    out = re.sub(r"(?<![0-9.])([1-9][0-9]{0,3}) ?(?=メートル|キロ|車線|番目)", assess_audio._counter, out).replace("U ターン", "ユーターン")
    if take % 3 != 1:
        out = re.sub("^(" + "|".join(_COMPASS) + ")に", lambda m: _COMPASS[m[1]] + "に", out)
        out = out.replace("車線を", "車線を、") if take % 3 == 2 else out.replace("車線を", "しゃせんを ")
    for word, kana in _KANA.items():
        out = out.replace(word, kana)
    return out


def irodori_plan(profile, texts, take, reading=None):
    """The same text, take and reading always give the same seed and file name."""
    out = []
    for text in texts:
        spoken = reading(text) if reading else text
        name = f"irodori-v1/{profile}/{take}/{text}/{spoken}".encode()
        digest = hashlib.sha256(name).digest()
        out.append(dict(text=text, take=take, reading=spoken, seed=int.from_bytes(digest[:8], "big") >> 1,
                        file=digest.hex()[:24] + ".wav"))
    return out


def synthesis_key():
    source = (ROOT / "app/src/main/java/dev/animetts/engine/BackendId.kt").read_text(encoding="utf-8")
    key = re.search(r'^    FISH\("[^"]+",\s*[\w.]+,\s*"([^"]+)"', source, re.M)
    if not key:
        raise Stop("Could not read the Fish engine's version. Update make_voice.py.")
    return key.group(1)


class Tools:
    """The programs this needs. Paths given once are remembered in .work/make-voice.json."""

    def __init__(self, options):
        saved = json.loads(SETUP.read_text(encoding="utf-8")) if SETUP.exists() else {}
        self.engine = options.engine
        chosen = {k: getattr(options, k) for k in ("java", "model", "irodori", "asr", "asr_python", "asr_libs", "workers", "threads")}
        value = {**dict(java=shutil.which("java"), model=str(ROOT / ".work/model"), irodori=str(ROOT / ".work/irodori"), asr=str(ROOT / ".work/sensevoice"),
                        asr_python=sys.executable, asr_libs=None, workers=1, threads=4),
                 **saved, **{k: v for k, v in chosen.items() if v is not None}}
        self.value = value
        self.lib = ROOT / "benchmark/build/install/benchmark/lib"
        problems = []
        if not value["java"] or not Path(value["java"]).is_file():
            problems.append("Java 17 or later: install it or pass --java")
        if not any(self.lib.glob("benchmark*.jar")):
            problems.append("the recorder: run ./gradlew.bat :benchmark:installDist")
        home = Path(value["irodori"])
        self.irodori_python = next((p for p in (home / "repo/.venv/Scripts/python.exe", home / "repo/.venv/bin/python") if p.is_file()), None)
        if self.engine == "irodori" and not (self.irodori_python and (home / "hf").is_dir()):
            problems.append("Irodori-TTS and an NVIDIA GPU: see docs/voice-library.md, or pass --irodori. --engine fish needs no GPU")
        if self.engine == "fish" and not (Path(value["model"]) / "dac_decoder.onnx").is_file():
            problems.append("the voice model: run ./tools/fetch-int8.ps1 or pass --model")
        if not any(Path(value["asr"]).glob("*.onnx")):
            problems.append("the SenseVoice speech checker: pass --asr (see docs/voice-library.md)")
        if not shutil.which("ffmpeg"):
            problems.append("FFmpeg with libopus on the PATH")
        if problems:
            raise Stop("Still needed on this PC:\n  - " + "\n  - ".join(problems))
        SETUP.parent.mkdir(exist_ok=True)
        save(SETUP, value)

    def run(self, name, *args):
        command = [self.value["java"], "-Xmx2100m", "-cp", str(self.lib / "*"), PACKAGE + name, *map(str, args)]
        if subprocess.run(command, cwd=ROOT).returncode:
            raise Stop("The step above failed. Fix the message shown and run the same command again.")

    def record(self, identity, reference, work, texts, take, *args):
        self.run("VoiceBankKt", "--identity", identity, "--reference", reference, "--model", self.value["model"],
                 "--work", work, "--input", texts, "--variants", 1, "--takes", 1, "--first-take", take,
                 "--workers", self.value["workers"], "--threads", self.value["threads"], *args)

    def render(self, reference, plan, raw):
        """Speak every planned row with Irodori. Finished files are reused after an interruption."""
        home, listing = Path(self.value["irodori"]), raw.with_name(raw.name + "-plan.jsonl")
        listing.write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in plan), encoding="utf-8")
        sound = reference.with_name("reference.wav")  # Any format that the app accepted becomes a plain WAV
        if not sound.exists():
            part = sound.with_name("part-reference.wav")
            subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-y", "-i", str(reference), "-map_metadata", "-1", "-ac", "1",
                            "-c:a", "pcm_s16le", str(part)], check=True)
            part.replace(sound)
        log = raw.with_name(raw.name + ".log")
        with log.open("w", encoding="utf-8") as errors:
            if subprocess.run([str(self.irodori_python), "-X", "utf8", "-B", str(ROOT / "tools/irodori_render.py"), str(home),
                               str(sound), str(listing), str(raw)], cwd=ROOT, stderr=errors).returncode:
                raise Stop(f"Irodori stopped early. See {log}, then run the same command again.")

    def stage(self, identity, reference, work, plan, run):
        """Render, convert to the library's rate and prepare the review files. Returns the manifest and its WAV folder."""
        source = run / "source"
        if not (source / "recordings.jsonl").exists():
            shutil.rmtree(source, ignore_errors=True)
            self.render(reference, plan, run / "raw")
            (run / "native").mkdir(exist_ok=True)

            def convert(row):
                part = run / "native" / ("part-" + row["file"])
                subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-y", "-i", str(run / "raw" / row["file"]), "-map_metadata", "-1",
                                "-fflags", "+bitexact", "-ar", "44100", "-ac", "1", "-c:a", "pcm_s16le", str(part)], check=True)
                part.replace(run / "native" / row["file"])

            with ThreadPoolExecutor(os.cpu_count()) as pool:
                list(pool.map(convert, plan))
            rendered(run / "rendered.jsonl", plan)
            with tempfile.TemporaryDirectory(dir=run) as tmp:
                staged = Path(tmp) / "source"
                self.run("RenderedVoicePack", identity, run / "rendered.jsonl", work, staged)
                staged.replace(source)
        return source / "recordings.jsonl", source / "waves"

    def assess(self, manifest, waves, checks):
        """Transcribe every recording and compare it with its text. Returns the rows that match."""
        if not checks.exists():
            part = checks.with_name(checks.name + ".part")
            start = "import sys,runpy;p=sys.argv.pop(1);p and sys.path.insert(0,p);runpy.run_path(sys.argv.pop(1),run_name='__main__')"
            listed = manifest.read_text(encoding="utf-8").splitlines()
            count = max(1, min((os.cpu_count() or 4) // 4, len(listed) // 25))
            log = checks.with_suffix(".log")
            with tempfile.TemporaryDirectory(dir=checks.parent) as temp, log.open("w", encoding="utf-8") as errors:
                shares = [(Path(temp) / f"{n}.jsonl", Path(temp) / f"{n}-checks.jsonl") for n in range(count)]
                jobs = []
                for n, (share, result) in enumerate(shares):
                    share.write_text("".join(line + "\n" for line in listed[n::count]), encoding="utf-8")
                    jobs.append(subprocess.Popen(
                        [self.value["asr_python"], "-X", "utf8", "-c", start, self.value["asr_libs"] or "",
                         str(ROOT / "tools/assess_audio.py"), "--asr", self.value["asr"], "--bank", str(share),
                         "--results", str(waves), "--checks", str(result)], cwd=ROOT, stdout=subprocess.DEVNULL, stderr=errors))
                codes = [job.wait() for job in jobs]
                if any(c not in (0, 1) for c in codes) or not all(result.is_file() for _, result in shares):
                    raise Stop(f"The speech checker failed. See {log}")
                part.write_text("".join(result.read_text(encoding="utf-8") for _, result in shares), encoding="utf-8")
            part.replace(checks)
        entries = rows(manifest)
        wanted = {r["key"]: r for r in entries}
        found = rows(checks)
        if len(wanted) != len(entries) or len(found) != len(wanted) or {r["key"] for r in found} != wanted.keys() or any(
                r["key"] not in wanted or any(r[k] != wanted[r["key"]][k] for k in ("sentence", "sha256")) for r in found):
            raise Stop(f"{checks} doesn't belong to these recordings.")
        return [wanted[r["key"]] | r for r in found if r["passed"] is True]


def rendered(path, plan):
    path.write_text("".join(json.dumps(dict(text=r["text"], take=r["take"], reading=r["reading"], file="native/" + r["file"]),
                                       ensure_ascii=False) + "\n" for r in plan), encoding="utf-8")


def one_take(tools, folder, identity, reference, batch, texts, take):
    """Record one take of every text, keep those that pass before and after compression."""
    run = batch / f"take-{take}"
    done = run / "done.json"
    if not done.exists():
        run.mkdir(exist_ok=True)
        lines(run / "input.txt", texts)
        print(f"\nRecording {len(texts)} instructions, take {take}", flush=True)
        plan = None
        if tools.engine == "irodori":
            plan = irodori_plan(json.loads(identity.read_text(encoding="utf-8"))["profileId"], texts, take,
                                lambda text: irodori_reading(text, take))
            manifest, waves = tools.stage(identity, reference, folder / "recordings", plan, run)
        else:
            manifest, waves = run / "source.anv.jsonl", run / "waves"
            if not manifest.exists():
                tools.record(identity, reference, folder / "recordings", run / "input.txt", take, "--stage-only", "true",
                             "--waves", waves, "--output", run / "source.anv")
        good = tools.assess(manifest, waves, run / "source-checks.jsonl") if rows(manifest) else []
        for attempt in range(1, 6):
            if not good:
                break
            pack = run / f"pack-{attempt}"
            pack.mkdir(exist_ok=True)
            lines(pack / "input.txt", [r["source"] for r in good])
            (pack / "accepted.jsonl").write_text("".join(json.dumps(r) + "\n" for r in good), encoding="utf-8")
            if not (pack / "voice.anv").exists() and plan:
                keep = {r["source"] for r in good}
                rendered(run / f"rendered-{attempt}.jsonl", [r for r in plan if r["text"] in keep])
                tools.run("RenderedVoicePack", identity, run / f"rendered-{attempt}.jsonl", folder / "recordings",
                          pack / "voice.anv", pack / "accepted.jsonl")
            elif not (pack / "voice.anv").exists():
                tools.record(identity, reference, folder / "recordings", pack / "input.txt", take, "--pack-only", "true",
                             "--checks", pack / "accepted.jsonl", "--opus", "true", "--output", pack / "voice.anv")
            if not (pack / "decoded/decoded.jsonl").exists():
                shutil.rmtree(pack / "decoded", ignore_errors=True)
                tools.run("OpusReview", identity, pack / "voice.anv", pack / "decoded")
            heard = tools.assess(pack / "decoded/decoded.jsonl", pack / "decoded", pack / "decoded-checks.jsonl")
            kept = {r["source"] for r in heard}
            if len(heard) == len(good):
                save(done, {"pack": pack.name, "passed": sorted(kept)})
                return pack, kept
            good = [r for r in good if r["source"] in kept]
        save(done, {"pack": None, "passed": []})
    value = json.loads(done.read_text(encoding="utf-8"))
    return (run / value["pack"] if value["pack"] else None), set(value["passed"])


def make_batch(tools, folder, identity, reference, batch, texts, first):
    """Up to three automatic takes, then listening pages for everything that passed."""
    packs, left, take = [], texts, first
    while left and take < first + AUTOMATIC and take <= TAKES:
        pack, passed = one_take(tools, folder, identity, reference, batch, left, take)
        if pack:
            packs.append(pack)
        left = [t for t in left if t not in passed]
        take += 1
    count = review_pages(tools, identity, batch, packs)
    save(batch / "batch.json", {"next": take, "failed": left, "packs": [str(p.relative_to(folder)) for p in packs],
                                "pages": count})


def review_pages(tools, identity, batch, packs, selected=None):
    """Split checked clips into offline pages. Overlapping instructions stay in separate packs."""
    pages, size = [], 0
    for pack in packs:
        checks = {r["key"]: r for r in rows(pack / "decoded-checks.jsonl")}
        for row in rows(pack / "decoded/decoded.jsonl"):
            if selected is not None and row["key"] not in selected:
                continue
            wave = pack / "decoded" / (row["key"] + ".wav")
            if not pages or size + wave.stat().st_size > PAGE:
                pages.append([])
                size = 0
            size += wave.stat().st_size
            pages[-1].append((pack, row, checks[row["key"]], wave))
    for number, page in enumerate(pages, 1):
        target = batch / f"Listen-{number}.html"
        if target.exists():
            continue
        review = batch / f"review-{number}"
        shutil.rmtree(review, ignore_errors=True)
        (review / "decoded").mkdir(parents=True)
        merged = review / "kaoruko.anv"  # The listening page's fixed file name
        save(review / "keys.json", [row["key"] for _, row, _, _ in page])
        tools.run("CombineVoicePacks", identity, merged, "--approved", review / "keys.json",
                  *dict.fromkeys(pack / "voice.anv" for pack, _, _, _ in page))
        for name, column in (("decoded/decoded.jsonl", 1), ("decoded-checks.jsonl", 2)):
            (review / name).write_text("".join(json.dumps(item[column]) + "\n" for item in page), encoding="utf-8")
        for _, _, _, wave in page:
            shutil.copyfile(wave, review / "decoded" / wave.name)
        (review / "decoded/pack.sha256").write_text(hashlib.sha256(merged.read_bytes()).hexdigest())
        part = target.with_name(target.name + ".part")
        part.write_text(listen_bank.build(review), encoding="utf-8")
        part.replace(target)
    return len(pages)


def decisions(batch, number, downloads):
    """Approved and flagged keys from the decisions exported for this exact page, in the batch folder or Downloads."""
    digest = (batch / f"review-{number}/decoded/pack.sha256").read_text().strip()
    keep = batch / f"decisions-{number}.json"
    found = [p for place in (batch, downloads) if place.is_dir() for p in place.glob(f"AniTTS-review-{digest[:10]}*.json")]
    for path in [*sorted(found, key=lambda p: p.stat().st_mtime, reverse=True), keep]:
        if path.is_file():
            value = json.loads(path.read_text(encoding="utf-8"))
            if value.get("pack") == digest:
                save(keep, value)
                states = {k: v["state"] for k, v in value["decisions"].items()}
                return {k for k, v in states.items() if v == "approved"}, {k for k, v in states.items() if v == "flagged"}
    return set(), set()


def file_hash(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def pin(path, value):
    """Never reuse an interrupted render or review for different inputs."""
    if path.exists():
        if json.loads(path.read_text(encoding="utf-8")) != value:
            raise Stop(f"Inputs changed for {path}. Keep that work and use a new folder.")
    else:
        save(path, value)


def variation_pass(tools, folder, identity, reference, run, pairs, excluded):
    """Render a bounded group of distinct slots. Check each take separately, twice."""
    run.mkdir(parents=True, exist_ok=True)
    profile = json.loads(identity.read_text(encoding="utf-8"))["profileId"]
    plan = [irodori_plan(profile, [text], n, lambda t: irodori_reading(t, n))[0] for text, n in pairs]
    pin(run / "plan.json", plan)
    work = folder / "recordings"
    manifest, waves = tools.stage(identity, reference, work, plan, run)
    if not rows(manifest):
        return []
    good = tools.assess(manifest, waves, run / "source-checks.jsonl")
    # Identical PCM from two seeds would fail the ANV3 unique-recording check.
    by_audio = {}
    for r in good:
        by_audio.setdefault(r["sha256"], r)
    good = list(by_audio.values())
    keep = {(r["source"], r["take"]) for r in good}
    if not keep:
        return []
    if not keep <= set(pairs) or len(keep) != len(good):
        raise Stop("The speech checks do not match the requested take numbers.")
    accepted = run / "accepted.jsonl"
    lines(accepted, (json.dumps(r) for r in good))
    listing = run / "checked.jsonl"
    rendered(listing, [r for r in plan if (r["text"], r["take"]) in keep])
    pack = run / "voice.anv"
    if not pack.exists():
        tools.run("RenderedVoicePack", identity, listing, work, pack, accepted)
    decoded = run / "decoded"
    if not (decoded / "decoded.jsonl").exists():
        shutil.rmtree(decoded, ignore_errors=True)
        with tempfile.TemporaryDirectory(dir=run) as tmp:
            staged = Path(tmp) / "decoded"
            tools.run("OpusReview", identity, pack, staged)
            staged.replace(decoded)
    heard = tools.assess(decoded / "decoded.jsonl", decoded, run / "decoded-checks.jsonl")
    if {(r["source"], r["take"]) for r in rows(decoded / "decoded.jsonl")} != keep:
        raise Stop("Decoded recordings do not match the source checks.")
    # A repeated encoded payload cannot count as another variation.
    seen = set(excluded)
    distinct = []
    for r in heard:
        if r["key"] not in seen:
            distinct.append(r)
            seen.add(r["key"])
    return distinct


def variation_batch(tools, folder, identity, reference, batch, plan):
    batch.mkdir(exist_ok=True)
    pin(batch / "targets.json", plan.pending())
    # At most three render passes. Failed slots are spent, including those rejected after Opus.
    attempted, pages = [], []
    for attempt in range(1, AUTOMATIC + 1):
        todo = list(plan.schedule())
        if not todo:
            break
        for offset in range(0, len(todo), 512):
            run = batch / f"round-{attempt}-{offset // 512 + 1}"
            pairs = todo[offset:offset+512]
            plan.reserve(pairs)
            attempted.extend(pairs)
            print(f"{run.name} · checking {len(pairs)} new takes", flush=True)
            good = variation_pass(tools, folder, identity, reference, run, pairs, plan.payloads)
            plan.accept(good)
            if good:
                count = review_pages(tools, identity, run, [run], {r["key"] for r in good})
                pages.extend([run.name, n] for n in range(1, count+1))
    save(batch / "batch.json", dict(attempted=attempted, pages=pages, scope=len(plan.targets)))


def extend(tools, folder, base, ranking, history, limit, dry_run, again, downloads):
    if tools.engine != "irodori":
        raise Stop("Ranked expansion currently uses Irodori.")
    _, identity, reference = read_voice(folder)
    settings = json.loads(identity.read_text(encoding="utf-8"))
    if settings != irodori_identity(file_hash(reference), settings["transcript"]):
        raise Stop("The reference or Irodori settings changed. Use the original voice export.")
    dest = folder / "variations"
    dest.mkdir(exist_ok=True)
    if base.is_relative_to(dest):
        raise Stop("Keep the original pack outside the variations folder.")
    with tempfile.TemporaryDirectory(dir=dest) as temp:
        index = Path(temp) / "index.jsonl"
        tools.run("ExtendVoicePack", "index", base, index, identity)
        manifest = rows(index)
    try:
        plan = TakePlan(rows(ranking), manifest, rows(history) if history else [], limit, TAKES)
    except (ValueError, KeyError) as error:
        raise Stop(f"Check the ranked plan and history. {error}") from error
    needed = sum(plan.targets.values())
    available = sum(1 for _ in plan.schedule())
    summary = (f"{len(plan.targets)} ranked instructions · {plan.originals} existing recordings · "
               f"{needed} requested additions · {available} available slots for those additions")
    if dry_run or not available:
        return summary
    pin(dest / "inputs.json", dict(base=file_hash(base), ranking=file_hash(ranking),
                                   history=file_hash(history) if history else None, identity=file_hash(identity)))
    print(summary, flush=True)
    files, approved = [], []
    number = 1
    while True:
        batch = dest / f"batch-{number}"
        receipt = batch / "batch.json"
        if not receipt.exists():
            if not any(plan.schedule()) or (number > 1 and not again and not batch.exists()):
                break
            # Keep machine passes separate from human approvals until the pages are read.
            variation_batch(tools, folder, identity, reference, batch, deepcopy(plan))
            again = False
        value = json.loads(receipt.read_text(encoding="utf-8"))
        if len(plan.targets) < value["scope"]:
            raise Stop("This job already covers more instructions. Restore its original limit or increase it.")
        plan.reserve(value["attempted"])
        waiting = []
        for directory, page in value["pages"]:
            run = batch / directory
            review = run / f"review-{page}"
            records = rows(review / "decoded/decoded.jsonl")
            yes, no = decisions(run, page, downloads)
            keys = {r["key"] for r in records}
            if yes | no != keys:
                waiting.append(run / f"Listen-{page}.html")
                continue
            if yes:
                files.append(str(review / "kaoruko.anv"))
                approved.extend(sorted(yes))
                plan.accept(r for r in records if r["key"] in yes)
            plan.payloads.update(no)
        if waiting:
            return (f"Listening pages awaiting review: {len(waiting)}. Start with {waiting[0]}\n"
                    "Approve or flag each take, export the decisions and run the same command again.")
        number += 1
    retry = ("Use --again to record remaining takes." if any(plan.schedule()) else
             "No more unused take numbers for the remaining instructions.")
    if not approved:
        return "No new approved takes. The original library is unchanged. " + retry
    output = dest / "expanded.anv"
    receipt = dest / "library.json"
    prior = json.loads(receipt.read_text(encoding="utf-8")) if receipt.exists() else {}
    if output.exists() and prior.get("sha256") != file_hash(output):
        raise Stop("Unexpected expanded.anv. Move it to a safe place before continuing.")
    if not output.exists() or prior.get("approved") != approved:
        save(dest / "approved.json", approved)
        save(dest / "files.json", files)
        with tempfile.TemporaryDirectory(dir=dest) as tmp:
            part = Path(tmp) / "expanded.anv"
            tools.run("ExtendVoicePack", "merge", base, part, "--approved", dest / "approved.json",
                      "--files", dest / "files.json")
            part.replace(output)
        save(receipt, dict(approved=approved, sha256=file_hash(output)))
    text = f"{output}\n{len(approved)} new approved recordings."
    if plan.pending():
        text += f" {sum(plan.pending().values())} still missing. " + retry
    return text


def wordings(tools, folder, base, ranking, limit, dry_run):
    """Record the other wordings of the first instructions in the plan and add them to a copy of the pack."""
    if tools.engine != "irodori":
        raise Stop("Other wordings currently use Irodori.")
    _, identity, reference = read_voice(folder)
    dest = folder / "wordings"
    dest.mkdir(exist_ok=True)
    uses, listed = dest / "uses.jsonl", dest / "instructions.jsonl"
    wanted = rows(ranking)[:limit]
    pin(dest / "inputs.json", dict(base=file_hash(base), identity=file_hash(identity), sources=[r["source"] for r in wanted]))
    if not uses.exists():
        lines(listed, (json.dumps(dict(source=r["source"]), ensure_ascii=False) for r in wanted))
        tools.run("ExtendVoicePack", "wordings", listed, dest / "uses.part")
        (dest / "uses.part").replace(uses)
    texts = list(dict.fromkeys(r["sentence"] for r in rows(uses)))
    summary = f"{len(wanted)} instructions · {len(texts)} new sentences"
    if dry_run:
        return summary
    print(summary, flush=True)
    packs, left, take = [], texts, 1
    while left and take <= TAKES:
        pack, passed = one_take(tools, folder, identity, reference, dest, left, take)
        if pack:
            packs.append(pack / "voice.anv")
        left = [t for t in left if t not in passed]
        take += 1
    output = dest / "voice.anv"
    if not output.exists():
        save(dest / "files.json", [str(p) for p in packs])
        tools.run("ExtendVoicePack", "reword", base, output, uses, dest / "files.json")
    text = f"{output}\n{len(texts) - len(left)} new sentences in {take - 1} takes."
    return text + (f" {len(left)} never passed and are not in the pack:\n" + "\n".join(left) if left else "")


def make(tools, folder, which, again, downloads):
    name, identity, reference = read_voice(folder, tools.engine)
    personal = folder / "instructions.txt"
    wanted = instructions(which, personal.read_text(encoding="utf-8") if personal.exists() else None)
    approved, packs, take = {}, [], 1
    number = 0
    while True:
        number += 1
        batch = folder / f"batch-{number}"
        left = [t for t in wanted if t not in approved]
        info = batch / "batch.json"
        if not left or (number > 1 and not batch.exists() and not again) or take > TAKES:
            break
        if not info.exists():
            again = False
            plan = batch / "instructions.json"
            batch.mkdir(exist_ok=True)
            if not plan.exists():
                save(plan, {"take": take, "texts": left})
            value = json.loads(plan.read_text(encoding="utf-8"))
            make_batch(tools, folder, identity, reference, batch, value["texts"], value["take"])
        state = json.loads(info.read_text(encoding="utf-8"))
        take = state["next"]
        open_pages, reviewed, total = [], 0, 0
        for page in range(1, state["pages"] + 1):
            good, bad = decisions(batch, page, downloads)
            recorded = rows(batch / f"review-{page}/decoded/decoded.jsonl")
            total += len(recorded)
            reviewed += len(good | bad)
            if len(good | bad) < len(recorded):
                open_pages.append(batch / f"Listen-{page}.html")
            approved.update({r["source"]: r["key"] for r in recorded if r["key"] in good})
        if open_pages:
            return "\n".join([f"Ready to listen: {total} recordings, {reviewed} reviewed.", "  1. Open:",
                              *(f"       {p}" for p in open_pages),
                              "  2. Approve or flag every recording, then choose Export decisions on each page.",
                              "  3. Run this command again."])
        packs += [folder / p for p in state["packs"]]
    if not approved:
        return "No approved recordings yet. Run again with --again to record new takes."
    safe = "".join(c if c.isalnum() or c in " -_" else "_" for c in name).strip() or "voice"
    output = folder / f"{safe}.anv"
    keys = folder / "approved.json"
    save(keys, sorted(approved.values()))
    receipt = folder / "library.json"
    if not output.exists() or not receipt.exists() or json.loads(receipt.read_text())["approved"] != sorted(approved.values()):
        part = folder / "library.part"
        part.unlink(missing_ok=True)
        tools.run("CombineVoicePacks", identity, part, "--approved", keys, *(p / "voice.anv" for p in packs))
        part.replace(output)
        save(receipt, {"approved": sorted(approved.values())})
    left = len([t for t in wanted if t not in approved])
    text = [f"Finished: {output}", f"  {len(approved)} approved instructions, {output.stat().st_size / 1e6:.1f} MB"]
    if left:
        text.append(f"  {left} instructions are still missing. Maps uses its own voice for them. "
                    "Add --again to record new takes.")
    text.append("Copy the file to the phone and choose Voices, then Add from a file. Only share voices you have the rights to.")
    return "\n".join(text)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--set", choices=("common", "all", "more"), default="all",
                        help="instructions to record. more adds about 1,800 lane and two-step wordings. A file named instructions.txt in the folder wins")
    parser.add_argument("--again", action="store_true", help="record new takes for rejected or missing instructions")
    parser.add_argument("--extend", type=Path, help="existing Irodori .anv to preserve and expand")
    parser.add_argument("--plan", type=Path, help="ranked JSONL from rank_voices.py")
    parser.add_argument("--history", type=Path, help="previously attempted slots as JSONL with text and take")
    parser.add_argument("--limit", type=int, help="only expand the first N instructions in the ranked plan")
    parser.add_argument("--wordings", action="store_true",
                        help="with --extend and --plan, record other wordings of each instruction instead of more takes of the same one")
    parser.add_argument("--dry-run", action="store_true", help="check the expansion plan without rendering audio")
    parser.add_argument("--engine", choices=("irodori", "fish"), default="irodori",
                        help="irodori needs an NVIDIA GPU with 8 GB. fish is the voice model that phones use")
    parser.add_argument("--irodori", help="folder with Irodori's repo/ and hf/")
    parser.add_argument("--java"); parser.add_argument("--model"); parser.add_argument("--asr")
    parser.add_argument("--asr-python"); parser.add_argument("--asr-libs")
    parser.add_argument("--workers", type=int); parser.add_argument("--threads", type=int)
    options = parser.parse_args()
    folder = options.folder.resolve()
    try:
        if not folder.is_dir():
            raise Stop(f"{folder} doesn't exist. Make the folder and put the exported voice in it.")
        private = ROOT / ".work"
        if folder.is_relative_to(ROOT) and not folder.is_relative_to(private):
            raise Stop("Keep voice recordings out of the source folder. Use a folder elsewhere or under .work.")
        downloads = Path.home() / "Downloads"
        if options.extend or options.plan or options.history or options.limit is not None or options.dry_run or options.wordings:
            if not options.extend or not options.plan:
                raise Stop("Expansion needs both --extend BASE.anv and --plan PLAN.jsonl.")
            if any(not p.is_file() for p in (options.extend, options.plan, options.history) if p):
                raise Stop("Check the original pack, ranking and history paths.")
            if options.wordings:
                print(wordings(Tools(options), folder, options.extend.resolve(), options.plan, options.limit, options.dry_run))
                return
            print(extend(Tools(options), folder, options.extend.resolve(), options.plan, options.history,
                         options.limit, options.dry_run, options.again, downloads))
        else:
            print(make(Tools(options), folder, options.set, options.again, downloads))
    except Stop as reason:
        sys.exit(str(reason))


if __name__ == "__main__":
    os.environ.setdefault("PYTHONIOENCODING", "utf-8")
    sys.stdout.reconfigure(encoding="utf-8"); sys.stderr.reconfigure(encoding="utf-8")
    main()
