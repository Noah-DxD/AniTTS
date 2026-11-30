"""Run a local, paired Pocket reference-length and flow-temperature comparison."""

import argparse
import csv
import json
import math
import re
import subprocess
import time
from pathlib import Path
import wave

import numpy as np
import sherpa_onnx


def decode(ffmpeg, source, rate, duration=None):
    command = [ffmpeg, "-nostdin", "-v", "error", "-i", str(source), "-vn"]
    if duration is not None:
        command += ["-t", str(duration)]
    command += ["-ac", "1", "-ar", str(rate), "-f", "f32le", "pipe:1"]
    return np.frombuffer(subprocess.check_output(command), dtype="<f4")


def write_reference(path, samples):
    pcm = np.rint(np.clip(samples, -1.0, 1.0) * 32767).astype("<i2")
    with wave.open(str(path), "wb") as wav:
        wav.setparams((1, 2, 24000, 0, "NONE", ""))
        wav.writeframes(pcm.tobytes())


def preprocess(samples, mode):
    if mode == "raw":
        return samples
    rms = np.sqrt(np.mean(np.square(samples, dtype=np.float64)))
    peak = np.max(np.abs(samples), initial=0.0)
    if rms == 0 or peak == 0:
        raise ValueError("Cannot normalize a silent reference")
    # One constant gain keeps dynamics intact and avoids clipping.
    return samples * min(10 ** (-23 / 20) / rms, 0.95 / peak)


def embedding(speaker, samples):
    stream = speaker.create_stream()
    stream.accept_waveform(16000, samples)
    stream.input_finished()
    if not speaker.is_ready(stream):
        raise ValueError("The clip is too short for speaker assessment")
    value = np.asarray(speaker.compute(stream), dtype=np.float64)
    return value / np.linalg.norm(value)


def recognize(asr, samples):
    stream = asr.create_stream()
    stream.accept_waveform(16000, samples)
    asr.decode_stream(stream)
    return stream.result.text


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("cli", "backbone", "codec", "plan", "asr", "speaker", "output"):
        parser.add_argument("--" + name, required=True, type=Path)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    parser.add_argument("--threads", type=int, default=4)
    parser.add_argument("--temperatures", type=float, nargs="+", default=[0.30, 0.15, 0.45])
    parser.add_argument("--seeds", type=int, nargs="+", default=[42, 73])
    parser.add_argument("--preprocess", choices=("raw", "rms-23"), default="raw")
    parser.add_argument("--flow-steps", type=int, help="Override the checkpoint's flow integration steps")
    args = parser.parse_args()
    if any(not math.isfinite(t) or t < 0 for t in args.temperatures):
        parser.error("Temperatures must be finite and nonnegative")
    if len(set(args.temperatures)) != len(args.temperatures) or len(set(args.seeds)) != len(args.seeds):
        parser.error("Temperatures and seeds must be unique")
    if any(not 0 <= seed < 2**32 - 1 for seed in args.seeds):
        parser.error("Seeds must be reproducible unsigned 32-bit values below 4294967295")
    if args.threads < 1:
        parser.error("Use at least one inference thread")
    if args.flow_steps is not None and args.flow_steps < 1:
        parser.error("Use at least one flow step")
    plan = json.loads(args.plan.read_text(encoding="utf-8"))
    labels = [case["case"] for case in plan]
    if not labels or len(set(labels)) != len(labels) or any(not re.fullmatch(r"[a-z0-9_-]+", label) for label in labels):
        parser.error("Use at least one case with a unique filename-safe identifier")
    args.output.mkdir(parents=True, exist_ok=False)
    asr = sherpa_onnx.OfflineRecognizer.from_sense_voice(
        model=str(args.asr / "model.int8.onnx"), tokens=str(args.asr / "tokens.txt"),
        language="ja", use_itn=True, num_threads=4)
    speaker = sherpa_onnx.SpeakerEmbeddingExtractor(
        sherpa_onnx.SpeakerEmbeddingExtractorConfig(model=str(args.speaker), num_threads=4))
    base = [str(args.cli.resolve()), "synthesize", "--model", str(args.codec), "--backbone", str(args.backbone),
            "--n-threads", str(args.threads)]
    fields = ["case", "reference_seconds", "flow_temperature", "seed", "output_seconds", "cosine_vs_full_ref", "asr",
              "model_load_ms", "voice_prepare_ms", "generation_ms", "decode_ms", "process_wall_ms", "preprocessing",
              "flow_steps"]
    timing = re.compile(rb"timing: load (\d+) ms, speaker (\d+) ms, generate (\d+) ms, decode (\d+) ms")
    with (args.output / "comparison.csv").open("x", encoding="utf-8", newline="") as result:
        writer = csv.writer(result)
        writer.writerow(fields)
        for case in plan:
            label = case["case"]
            source = args.plan.parent / case["reference"]
            full = decode(args.ffmpeg, source, 24000)
            target = embedding(speaker, decode(args.ffmpeg, source, 16000))
            clip = case["short_seconds"]
            if not 0 < clip < len(full) / 24000:
                raise ValueError(f"Short reference must be shorter than the full recording for {label}")
            for kind, samples in (("full", full), ("short", full[:round(clip * 24000)])):
                name = f"{label}-{kind}"
                reference = args.output / f"{name}-source.wav"
                cache = args.output / f"{name}-conditioning.gguf"
                write_reference(reference, preprocess(samples, args.preprocess))
                for temperature in args.temperatures:
                    for seed in args.seeds:
                        stem = f"{name}-temp{temperature}-seed{seed}"
                        audio = args.output / f"{stem}.wav"
                        conditioning = ["--speaker-file", str(cache)] if cache.is_file() else [
                            "--ref-audio", str(reference), "--save-speaker", str(cache)]
                        command = base + conditioning + ["--override-kv", f"codec.lm.temperature=float:{temperature}",
                                                          "--seed", str(seed), "--text", case["text"],
                                                          "--output", str(audio)]
                        if args.flow_steps is not None:
                            command += ["--timesteps", str(args.flow_steps)]
                        started = time.perf_counter()
                        run = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
                        process_ms = round((time.perf_counter() - started) * 1000, 1)
                        (args.output / f"{stem}.log").write_bytes(run.stdout)
                        run.check_returncode()
                        times = timing.search(run.stdout)
                        if times is None:
                            raise RuntimeError(f"Missing stage timings for {stem}")
                        generated = decode(args.ffmpeg, audio, 16000)
                        writer.writerow([name, len(samples) / 24000, temperature, seed, len(generated) / 16000,
                                         round(float(embedding(speaker, generated) @ target), 4),
                                         recognize(asr, generated), *(int(t) for t in times.groups()), process_ms,
                                         args.preprocess, args.flow_steps if args.flow_steps is not None else "model"])
                        result.flush()


if __name__ == "__main__":
    main()
