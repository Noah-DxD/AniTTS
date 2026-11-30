"""Run the original Pocket TTS checkpoint on desktop, with local audio only."""

import argparse
import csv
import json
import os
import re
import time
from pathlib import Path

import numpy as np
import sherpa_onnx
import torch
import yaml

from quality_matrix import decode, embedding, recognize, write_reference


def local_config(source, weights, tokenizer, output):
    config = yaml.safe_load(source.read_text(encoding="utf-8"))
    config["weights_path"] = str(weights.resolve(strict=True))
    config["flow_lm"]["lookup_table"]["tokenizer_path"] = str(tokenizer.resolve(strict=True))
    for part in (config, config["flow_lm"], config["mimi"]):
        for key, value in part.items():
            if key.endswith("weights_path") and value and "://" in str(value):
                raise ValueError(f"Supply local weights for {key}")
    destination = output / "local-config.yaml"
    # The upstream loader uses the process's default text encoding on Windows.
    destination.write_text(yaml.safe_dump(config, allow_unicode=False, sort_keys=False), encoding="ascii")
    return destination


def synthesize(model, voice, target, seed):
    torch.manual_seed(seed)
    started = time.perf_counter()
    first_ms = None
    max_gap_ms = 0.0
    samples = 0
    parts = []
    for piece in model.generate_audio_stream(voice, target):
        if not piece.numel():
            continue
        arrived = (time.perf_counter() - started) * 1000
        if first_ms is None:
            first_ms = arrived
        else:
            max_gap_ms = max(max_gap_ms, arrived - first_ms - samples * 1000 / model.sample_rate)
        parts.append(piece.detach().float().cpu().numpy().reshape(-1))
        samples += piece.numel()
    if first_ms is None:
        raise RuntimeError("The original model returned no audio")
    return np.concatenate(parts), first_ms, (time.perf_counter() - started) * 1000, len(parts), max_gap_ms


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("config", "weights", "tokenizer", "plan", "asr", "speaker", "output"):
        parser.add_argument("--" + key, type=Path, required=True)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    parser.add_argument("--threads", type=int, default=4)
    parser.add_argument("--seeds", type=int, nargs="+", default=(42, 73))
    args = parser.parse_args()
    if args.threads < 1 or any(not 0 <= seed < 2**32 - 1 for seed in args.seeds):
        parser.error("Use a positive thread count and unsigned 32-bit seeds below 4294967295")
    plan = json.loads(args.plan.read_text(encoding="utf-8"))
    names = [case["case"] for case in plan]
    if not names or len(set(names)) != len(names) or any(not re.fullmatch(r"[a-z0-9_-]+", name) for name in names):
        parser.error("Each case needs a unique filename-safe name")
    args.output.mkdir(parents=True, exist_ok=False)
    os.environ["HF_HUB_OFFLINE"] = "1"
    from pocket_tts import TTSModel

    torch.set_num_threads(args.threads)
    torch.set_num_interop_threads(1)
    config = local_config(args.config, args.weights, args.tokenizer, args.output)
    started = time.perf_counter()
    model = TTSModel.load_model(config=config, temp=0.30, sampler_decode_steps=1)
    model_load_ms = (time.perf_counter() - started) * 1000
    if model.sample_rate != 24000:
        raise ValueError("This evaluation needs the original 24 kHz model")
    asr = sherpa_onnx.OfflineRecognizer.from_sense_voice(
        model=str(args.asr / "model.int8.onnx"), tokens=str(args.asr / "tokens.txt"),
        language="ja", use_itn=True, num_threads=4)
    speaker = sherpa_onnx.SpeakerEmbeddingExtractor(sherpa_onnx.SpeakerEmbeddingExtractorConfig(
        model=str(args.speaker), num_threads=4))
    with (args.output / "comparison.csv").open("x", encoding="utf-8", newline="") as result:
        writer = csv.writer(result)
        writer.writerow(["case", "reference_seconds", "flow_temperature", "seed", "output_seconds",
                         "cosine_vs_full_ref", "asr", "model_load_ms", "voice_prepare_ms", "first_pcm_ms",
                         "synthesis_ms", "rtf", "chunks", "max_playback_gap_ms"])
        for item in plan:
            source = args.plan.parent / item["reference"]
            full = decode(args.ffmpeg, source, 24000)
            ref_embedding = embedding(speaker, decode(args.ffmpeg, source, 16000))
            short = round(item["short_seconds"] * 24000)
            if not 0 < short < len(full):
                raise ValueError(f"Short reference must be shorter than full recording for {item['case']}")
            for length, samples in (("full", full), ("short", full[:short])):
                name = f"{item['case']}-{length}"
                reference = args.output / f"{name}-source.wav"
                write_reference(reference, samples)
                started = time.perf_counter()
                voice = model.get_state_for_audio_prompt(reference)
                voice_ms = (time.perf_counter() - started) * 1000
                for index, seed in enumerate(args.seeds):
                    pcm, first, total, chunks, gap = synthesize(model, voice, item["text"], seed)
                    wav = args.output / f"{name}-temp0.3-seed{seed}.wav"
                    write_reference(wav, pcm)
                    generated = decode(args.ffmpeg, wav, 16000)
                    seconds = len(pcm) / 24000
                    writer.writerow([name, len(samples) / 24000, 0.3, seed, seconds,
                                     round(float(embedding(speaker, generated) @ ref_embedding), 4),
                                     recognize(asr, generated), round(model_load_ms, 1),
                                     round(voice_ms, 1) if index == 0 else 0, round(first, 1), round(total, 1),
                                     round(total / (seconds * 1000), 4), chunks, round(gap, 1)])
                    result.flush()
                    print(f"{name}, seed {seed}: first PCM {first:.0f} ms, synthesis {total:.0f} ms", flush=True)


if __name__ == "__main__":
    main()
