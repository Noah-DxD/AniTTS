"""Offline, desktop-only Japanese ASR and speaker comparison for the benchmark WAVs."""
import argparse
import csv
import json
import subprocess
from pathlib import Path

import numpy as np
import sherpa_onnx


def read_audio(path, ffmpeg, seconds=None):
    args = [ffmpeg, "-nostdin", "-v", "error", "-i", str(path)]
    if seconds is not None:
        args.extend(["-t", str(seconds)])
    args.extend(["-vn", "-ac", "1", "-ar", "16000", "-f", "f32le", "-"])
    return np.frombuffer(subprocess.check_output(args), dtype="<f4")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--asr", type=Path, required=True, help="SenseVoice July 2024 INT8 directory")
    p.add_argument("--speaker", required=True, help="WeSpeaker ResNet34 LM ONNX")
    p.add_argument("--ffmpeg", default="ffmpeg")
    p.add_argument("--references", type=Path, required=True)
    p.add_argument("--results", type=Path, required=True)
    p.add_argument("--plan", type=Path, help="Matrix JSON, defaults to matrix.json in the reference directory")
    args = p.parse_args()
    plan = json.loads((args.plan or args.references / "matrix.json").read_text(encoding="utf-8"))
    recognizer = sherpa_onnx.OfflineRecognizer.from_sense_voice(
        model=str(args.asr / "model.int8.onnx"), tokens=str(args.asr / "tokens.txt"),
        language="ja", use_itn=True, num_threads=4, provider="cpu")
    extractor = sherpa_onnx.SpeakerEmbeddingExtractor(
        sherpa_onnx.SpeakerEmbeddingExtractorConfig(model=args.speaker, num_threads=4, provider="cpu"))

    def recognize(samples):
        stream = recognizer.create_stream()
        stream.accept_waveform(16000, samples)
        recognizer.decode_stream(stream)
        return stream.result.text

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
    main()
