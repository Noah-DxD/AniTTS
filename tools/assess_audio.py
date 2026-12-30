"""Offline, desktop-only Japanese ASR and speaker comparison for the benchmark WAVs."""
import argparse
import csv
import hashlib
import json
import re
import subprocess
import unicodedata
import wave
from pathlib import Path


def read_audio(path, ffmpeg, seconds=None):
    args = [ffmpeg, "-nostdin", "-v", "error", "-i", str(path)]
    if seconds is not None:
        args.extend(["-t", str(seconds)])
    args.extend(["-vn", "-ac", "1", "-ar", "16000", "-f", "f32le", "-"])
    import numpy as np
    return np.frombuffer(subprocess.check_output(args), dtype="<f4")


_DIGITS = "〇一二三四五六七八九"


def _counter(match):
    # Only conventional integer readings, never a digit string or a route number.
    n = int(match[1])
    return "".join(("" if digit == 1 and suffix else _DIGITS[digit]) + suffix
                   for unit, suffix in ((1000, "千"), (100, "百"), (10, "十"), (1, ""))
                   if (digit := n // unit % 10))


# What may follow a distance. Only there is a short unit read in full.
_AFTER = "(?=先|進み|進んでね|行きましょう|だよ|くらいで|、?そのまま進もう)"
# Spellings of the same words that a transcript may use instead of ours.
_SPELLINGS = {"お疲れ様": "お疲れさま", "真っ直ぐ": "まっすぐ", "真っすぐ": "まっすぐ", "その後": "そのあと",
              "いきましょう": "行きましょう", "ゆーターン": "ユーターン", "ゆうターン": "ユーターン"}


def spoken_form(text):
    # ASR comparison only. Never change a lookup key, sentence or generation prompt.
    value = re.sub(r"\s+", "", unicodedata.normalize("NFKC", text))
    # Maps writes its own distances as 800 m 先, which is spoken in full.
    value = re.sub("(?<=[0-9])m" + _AFTER, "メートル", value)
    # Transcripts sometimes mix the two scripts inside one number, such as 八00メートル for 800.
    value = re.sub(r"(?<![0-9〇一二三四五六七八九十百千点.,・、])([一二三四五六七八九])(0{1,3})(?=メートル|キロ)",
                   lambda m: str(_DIGITS.index(m[1])) + m[2], value)
    # A comma is only part of the number when a digit comes before it. そのまま、2キロ is a pause.
    value = re.sub(r"(?<![0-9〇一二三四五六七八九十百千点.,・])(?<![0-9〇一二三四五六七八九十百千]、)([1-9][0-9]{0,3})(?=メートル|キロ|車線)",
                   _counter, value)
    # 1.5 キロ is written 一点五キロメートル in transcripts. Digits after the point are read one by one.
    value = re.sub(r"(?<![0-9〇一二三四五六七八九十百千点.,・、])([0-9])\.([0-9]{1,2})(?=キロ)",
                   lambda m: ("零" if m[1] == "0" else _DIGITS[int(m[1])]) + "点" + "".join(_DIGITS[int(d)] for d in m[2]), value)
    # A transcript can also mix the scripts around 点, such as 一点5キロ or 1点、5キロ.
    value = re.sub(r"(?<![0-9〇一二三四五六七八九十百千点.,・、])([0-9一二三四五六七八九])点、?([0-9一二三四五六七八九])(?=キロ)",
                   lambda m: "点".join(_DIGITS[int(d)] if d.isdigit() and d.isascii() else d for d in m.groups()), value)
    value = value.replace("Uターン", "ユーターン")
    for heard, ours in _SPELLINGS.items():
        value = value.replace(heard, ours)
    # はいります is only the kana spelling of 入ります here, and はいるよ that of 入るよ. には入ります stays different.
    value = re.sub(r"(道路|ランプ|ロータリー)にはいります", r"\1に入ります", value)
    value = re.sub(r"(道|ランプ)にはいるよ", r"\1に入るよ", value)
    # 2 つ目 and 二つ目 are both ふたつめ, 2 番目 and 二番目 are both にばんめ. 車線 and 斜線 are both しゃせん, and only a lane fits between a side and を.
    value = re.sub(r"(?<![0-9〇一二三四五六七八九十百千点.,・])(?<![0-9〇一二三四五六七八九十百千]、)([1-9])(?=つ目|番目)", _counter, value)
    value = re.sub(r"(?<=[左右央二三四])斜線(?=を)", "車線", value)
    # Fish reads the Japanese distance abbreviation in full before 先 and 進みます.
    value = re.sub("(?<=[一二三四五六七八九十百千])キロ" + _AFTER, "キロメートル", value)
    return re.sub(r"[、。！？!?]+", "", value)


def assess_bank(manifest, directory, recognize_pcm, output):
    seen = {}
    rejected = 0
    with manifest.open(encoding="utf-8-sig") as rows, output.open("x", encoding="utf-8") as checks:
        for line in rows:
            row = json.loads(line)
            key, digest, text = row["key"], row["sha256"], row["sentence"]
            if not re.fullmatch("[0-9a-f]{64}", key) or not text:
                raise ValueError("Invalid voice manifest")
            if key in seen:
                if seen[key] != (digest, text):
                    raise ValueError("Conflicting voice key")
                continue
            path = directory / (key + ".wav")
            with wave.open(str(path), "rb") as wav:
                if (wav.getframerate(), wav.getsampwidth(), wav.getnchannels()) != (44100, 2, 1):
                    raise ValueError("Wrong audio format")
                pcm = wav.readframes(44100 * 30 + 1)
            if not 0 < len(pcm) <= 44100 * 60 or hashlib.sha256(pcm).hexdigest() != digest:
                raise ValueError("Stale or corrupt WAV")
            recognized = recognize_pcm(pcm)
            match = bool(spoken_form(text)) and spoken_form(text) == spoken_form(recognized)
            rejected += int(not match)
            seen[key] = digest, text
            checks.write(json.dumps(dict(key=key, sha256=digest, sentence=text,
                                         recognized=recognized, passed=match), ensure_ascii=False) + "\n")
    if not seen:
        raise ValueError("No recordings")
    return rejected


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--asr", type=Path, required=True, help="SenseVoice July 2024 INT8 directory")
    p.add_argument("--speaker", help="WeSpeaker ResNet34 LM ONNX")
    p.add_argument("--ffmpeg", default="ffmpeg")
    p.add_argument("--references", type=Path)
    p.add_argument("--bank", type=Path, help="Indexed library review JSONL. --results holds the WAVs")
    p.add_argument("--checks", type=Path, help="New output JSONL for --bank")
    p.add_argument("--results", type=Path, required=True)
    p.add_argument("--plan", type=Path, help="Matrix JSON, defaults to matrix.json in the reference directory")
    args = p.parse_args()
    if args.bank and not args.checks:
        p.error("--bank requires --checks")
    if not args.bank and not (args.references and args.speaker):
        p.error("Matrix assessment requires --references and --speaker")
    import numpy as np
    import sherpa_onnx
    recognizer = sherpa_onnx.OfflineRecognizer.from_sense_voice(
        model=str(args.asr / "model.int8.onnx"), tokens=str(args.asr / "tokens.txt"),
        language="ja", use_itn=True, num_threads=4, provider="cpu")

    def recognize(samples, rate=16000):
        stream = recognizer.create_stream()
        stream.accept_waveform(rate, samples)
        recognizer.decode_stream(stream)
        return stream.result.text

    if args.bank:
        def recognize_pcm(pcm):
            return recognize(np.frombuffer(pcm, dtype="<i2").astype(np.float32) / 32768, 44100)

        rejected = assess_bank(args.bank, args.results, recognize_pcm, args.checks)
        print(f"{rejected} recording(s) require review")
        return int(rejected != 0)

    plan = json.loads((args.plan or args.references / "matrix.json").read_text(encoding="utf-8"))
    extractor = sherpa_onnx.SpeakerEmbeddingExtractor(
        sherpa_onnx.SpeakerEmbeddingExtractorConfig(model=args.speaker, num_threads=4, provider="cpu"))

    def embed(samples):
        stream = extractor.create_stream()
        stream.accept_waveform(16000, samples)
        stream.input_finished()
        if not extractor.is_ready(stream):
            raise ValueError("Recording is too short for speaker embedding")
        vector = np.array(extractor.compute(stream))
        return vector / np.linalg.norm(vector)

    reference_vectors, clips, results = {}, {}, {}
    for clip in plan["clips"]:
        name = clip["stem"]
        source = args.references / (name + ".mp3")
        reference_vectors[name] = embed(read_audio(source, args.ffmpeg))
        clips[name] = recognize(read_audio(source, args.ffmpeg, clip["clipEnd"]))
    prefix_targets = {}
    prefix_csv = args.results / "prefix.csv"
    if prefix_csv.is_file():
        with prefix_csv.open(encoding="utf-8", newline="") as table:
            prefix_targets = {row["case"]: row["text"] for row in csv.DictReader(table)}
    for wav in sorted(args.results.glob("*.wav")):
        samples = read_audio(wav, args.ffmpeg)
        vec = embed(samples)
        results[wav.stem] = {
            "recognized": recognize(samples),
            "requested": prefix_targets.get(
                wav.stem, plan["expressive" if wav.stem.startswith("reference_03") else "navigation"]),
            "cosine_vs_full_references": {k: round(float(v @ vec), 4) for k, v in reference_vectors.items()}}
    report = {
        "short_reference_asr": clips,
        "reference_pair_cosines": {a + "_" + b: round(float(v @ reference_vectors[b]), 4)
                                   for a, v in reference_vectors.items() for b in reference_vectors if a < b},
        "outputs": results}
    args.results.mkdir(exist_ok=True, parents=True)
    (args.results / "audio-assessment.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    raise SystemExit(main())
