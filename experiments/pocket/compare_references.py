"""Host-only paired comparison of conditioning length and gain in Japanese Pocket Q8."""
import argparse
import csv
from pathlib import Path
import re
import subprocess
import wave

import numpy as np
import sherpa_onnx


def decode(path, rate):
    command = [args.ffmpeg, "-v", "error", "-nostdin", "-i", str(path), "-ac", "1",
               "-ar", str(rate), "-f", "f32le", "pipe:1"]
    return np.frombuffer(subprocess.check_output(command), dtype="<f4").copy()


def embedding(samples):
    stream = speaker.create_stream()
    stream.accept_waveform(16_000, samples)
    stream.input_finished()
    value = np.asarray(speaker.compute(stream), dtype="float64")
    return value / np.linalg.norm(value)


def recognize(samples):
    stream = asr.create_stream()
    stream.accept_waveform(16_000, samples)
    asr.decode_stream(stream)
    return stream.result.text


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ["cli", "model", "references", "output", "asr", "speaker"]:
        parser.add_argument("--" + arg, type=Path, required=True)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    asr = sherpa_onnx.OfflineRecognizer.from_sense_voice(
        model=str(args.asr / "model.int8.onnx"), tokens=str(args.asr / "tokens.txt"),
        language="ja", use_itn=True, num_threads=4)
    speaker = sherpa_onnx.SpeakerEmbeddingExtractor(
        sherpa_onnx.SpeakerEmbeddingExtractorConfig(model=str(args.speaker), num_threads=4))
    prompts = {
        "02": (6.6, "三百二十メートル先,次の信号を右折してください."),
        "03": (8.35, "わあ,夕焼けがきれいですね!明日も一緒に散歩しましょう."),
    }
    with (args.output / "comparison.csv").open("w", encoding="utf-8", newline="") as table:
        writer = csv.writer(table)
        writer.writerow(["case", "reference_seconds", "reference_peak_before_gain", "cosine_vs_full_ref",
                         "asr", "output_seconds", "model_load_ms", "voice_encode_ms", "generate_ms", "decode_ms"])
        for number, (cut, text) in prompts.items():
            original = args.references / f"reference_{number}.mp3"
            signal = decode(original, 24000)
            target = embedding(decode(original, 16000))
            for length, audio in [("full", signal), ("short", signal[:round(cut * 24000)])]:
                peak = float(np.abs(audio).max())
                for scale, gain in [("raw", 1.), ("norm", .95 / peak)]:
                    case = f"ref{number}-{length}-{scale}"
                    source = args.output / (case + "-source.wav")
                    output = args.output / (case + ".wav")
                    with wave.open(str(source), "wb") as wav:
                        wav.setparams((1, 2, 24000, 0, "NONE", ""))
                        wav.writeframes(np.rint(np.clip(audio * gain, -1., 1.) * 32767.).astype("<i2").tobytes())
                    cmd = [str(args.cli), "synthesize", "--model", str(args.model / "codec-q8_0-lm-q8_0.gguf"),
                           "--backbone", str(args.model / "pocket-tts-ja-q8_0.gguf"), "--ref-audio", str(source),
                           "--n-threads", "4", "--seed", "42", "--text", text, "--output", str(output)]
                    run = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, check=True)
                    times = re.search(rb"timing: load (\d+) ms, speaker (\d+) ms, generate (\d+) ms, decode (\d+) ms", run.stdout)
                    if times is None:
                        raise RuntimeError("Could not parse codec.cpp timings")
                    generated = decode(output, 16000)
                    writer.writerow([case, len(audio) / 24000, round(peak, 4),
                                     round(float(embedding(generated) @ target), 4), recognize(generated),
                                     len(generated) / 16000, *(int(v) for v in times.groups())])
                    table.flush()
