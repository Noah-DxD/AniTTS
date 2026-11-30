"""Build an offline blind listening page from a private JSON manifest."""

import argparse
import hashlib
import html
import json
import random
import shutil
from pathlib import Path


DIMENSIONS = ("Speaker resemblance", "Naturalness", "Japanese pronunciation", "Emotional expression")


def portable_audio(source, destination):
    if not source.is_file() or source.suffix.lower() not in {".wav", ".mp3"}:
        raise ValueError(f"Expected a local WAV or MP3: {source}")
    name = destination.with_suffix(source.suffix.lower())
    shutil.copyfile(source, name)
    return f"audio/{name.name}"


def audio(path):
    return f'<audio controls preload="none" src="{html.escape(path, quote=True)}"></audio>'


def render(manifest_path, output):
    manifest = manifest_path.read_bytes()
    cases = json.loads(manifest)
    if not cases or any(len(case["clips"]) < 2 for case in cases):
        raise ValueError("Each comparison needs a reference and at least two candidate clips")
    digest = hashlib.sha256(manifest).hexdigest()[:12]
    media = output / "audio"
    output.mkdir(parents=True, exist_ok=False)
    media.mkdir()
    sections = []
    mapping = {}
    escape = html.escape
    for number, case in enumerate(cases, 1):
        source = portable_audio(manifest_path.parent / case["reference"], media / f"reference-{number}")
        clips = list(case["clips"])
        random.Random(int(digest, 16) + number).shuffle(clips)
        cards = []
        for order, clip in enumerate(clips, 1):
            key = f"{number}-{order}"
            track = portable_audio(manifest_path.parent / clip["audio"], media / key)
            mapping[key] = clip["label"]
            rating = []
            for index, dimension in enumerate(DIMENSIONS):
                options = '<option value="">Unrated</option>' + "".join(f"<option>{i}</option>" for i in range(1, 6))
                rating.append(f'<label>{escape(dimension)}<select name="{key}-{index}">{options}</select></label>')
            details = " ".join(escape(str(clip.get(field, ""))) for field in ("label", "metrics"))
            cards.append(f'<article><h3>Clip {order}</h3>{audio(track)}<div class="ratings">{"".join(rating)}</div>'
                         f'<label>Listening notes<textarea name="{key}-notes" rows="2"></textarea></label>'
                         f'<details><summary>Reveal model and measurements</summary><p>{details}</p></details></article>')
        sections.append(f'<section><h2>{escape(case["title"])}</h2><p lang="ja">{escape(case["text"])}</p>'
                        f'<h3>Original recording</h3>{audio(source)}<div class="clips">{"".join(cards)}</div></section>')
    page = TEMPLATE.replace("%SECTIONS%", "".join(sections)).replace("%SET_ID%", digest)
    (output / "index.html").write_text(page, encoding="utf-8")
    (output / "clip-map.json").write_text(json.dumps(mapping, ensure_ascii=False, indent=2), encoding="utf-8")


TEMPLATE = """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>AniTTS voice comparison</title>
<style>
:root{color-scheme:dark;background:#101319;color:#eaf0f8;font:16px system-ui}
body{max-width:1100px;margin:32px auto;padding:0 18px 64px}
h1{font-size:2rem;margin:.5em 0} h2{color:#b9e2ff} p{line-height:1.5}
section{border-top:1px solid #374155;margin-top:28px;padding:10px 0}
.clips,.ratings{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,200px),1fr));gap:12px}
.clips{margin:16px 0;grid-template-columns:repeat(auto-fit,minmax(min(100%,300px),1fr))}
article{background:#1b2230;border:1px solid #374155;border-radius:10px;padding:14px}
article h3{margin:0 0 12px} audio{max-width:100%;width:100%;height:44px}
label{display:grid;gap:6px;margin-top:10px} select,textarea,button{border:1px solid #526482;border-radius:5px;font:inherit;padding:7px}
button{background:#234c68;color:#fff;cursor:pointer} details{margin-top:14px;color:#c9d9eb} summary{cursor:pointer}
</style></head><body>
<h1>AniTTS voice comparison</h1>
<p>Listen to the original recording, then rate each clip from 1 to 5. Reveal the model after rating. Save your ratings before closing this page.</p>
<button id="download" type="button">Save ratings JSON</button>
<form id="ratings">%SECTIONS%</form>
<script>
const players = Array.from(document.querySelectorAll('audio'));
for (const player of players) player.addEventListener('play', () => {
    for (const other of players) if (other !== player) other.pause();
});
document.getElementById('download').addEventListener('click', () => {
    const ratings = Object.fromEntries(new FormData(document.getElementById('ratings')));
    const url = URL.createObjectURL(new Blob([JSON.stringify({comparison: '%SET_ID%', ratings}, null, 2)],
        {type: 'application/json'}));
    const link = document.createElement('a');
    link.href = url;
    link.download = 'ratings-%SET_ID%.json';
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
});
</script></body></html>
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    render(args.manifest.resolve(), args.output.resolve())


if __name__ == "__main__":
    main()
