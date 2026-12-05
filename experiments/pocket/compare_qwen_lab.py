"""Compare local Qwen probe timings, acoustic codes and PCM16 outputs."""

import argparse
from array import array
import csv
import json
import math
from pathlib import Path
import statistics
import struct
import sys
import wave


def read_pcm(path):
    with wave.open(str(path), "rb") as wav:
        if (wav.getnchannels(), wav.getsampwidth(), wav.getframerate()) != (1, 2, 24000):
            raise ValueError(f"Expected a 24 kHz mono PCM16 WAV in {path.name}")
        frames = wav.getnframes()
        pcm = array("h", wav.readframes(frames))
    if sys.byteorder != "little":
        pcm.byteswap()
    if not pcm or len(pcm) != frames:
        raise ValueError(f"Incomplete WAV: {path.name}")
    return pcm


def read_codes(path):
    source = path.read_bytes()
    magic, frames, books = struct.unpack_from("<4sII", source)
    if magic != b"QTTS" or frames < 1 or books != 16 or len(source) != 12 + frames * books * 4:
        raise ValueError(f"Invalid acoustic code fixture: {path.name}")
    return frames, source


def compare_audio(original, candidate, case):
    pcm = read_pcm(original / f"{case}.wav")
    compared = read_pcm(candidate / f"{case}.wav")
    frames, codes = read_codes(original / f"{case}.codes")
    compared_frames, compared_codes = read_codes(candidate / f"{case}.codes")
    if len(pcm) != frames * 1920 or len(compared) != compared_frames * 1920:
        raise ValueError(f"Decoder output disagrees with frame count: {case}")
    output = {"case": case, "codes_equal": codes == compared_codes, "samples": len(pcm),
              "candidate_samples": len(compared)}
    if len(pcm) == len(compared):
        squared_difference = 0
        original_energy = 0
        peak_difference = 0
        different_samples = 0
        for sample, other in zip(pcm, compared):
            delta = abs(sample - other)
            peak_difference = max(peak_difference, delta)
            different_samples += delta != 0
            squared_difference += delta ** 2
            original_energy += sample ** 2
        output.update(peak_pcm16_delta=peak_difference, changed_samples=different_samples,
                      snr_db=(10 * math.log10(original_energy / squared_difference)
                              if squared_difference and original_energy else None))
    return output


def read_rows(directory, filename):
    with (directory / filename).open(newline="", encoding="utf-8") as source:
        rows = list(csv.DictReader(source))
    names = [row["case"] for row in rows]
    if not names or len(set(names)) != len(names):
        raise ValueError(f"Missing or duplicate benchmark cases in {filename}")
    return {row.pop("case"): row for row in rows}


def summarize(timings, stages, cases):
    stats = ("first_pcm_ms", "total_ms", "pcm_seconds", "rtf", "max_playback_gap_ms",
             "prefill_ms", "peak_rss_kib")
    stage_stats = ("backbone_decode_ms", "codec_heads_ms", "stream_decoder_ms", "input_copy_ms",
                   "callback_ms", "decode_windows")
    output = {}
    for rows, keys in ((timings, stats), (stages, stage_stats)):
        for name in keys:
            values = [float(rows[case][name]) for case in cases]
            output[name] = {"median": statistics.median(values), "max": max(values)}
    return output


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("candidate", type=Path)
    parser.add_argument("--case", action="append", help="compare one named case, repeat as needed")
    args = parser.parse_args()
    original_timings = read_rows(args.baseline, "timings.csv")
    candidate_timings = read_rows(args.candidate, "timings.csv")
    original_stages = read_rows(args.baseline, "qwen-stages.csv")
    candidate_stages = read_rows(args.candidate, "qwen-stages.csv")
    cases = args.case or list(original_timings)
    if not all(set(cases) <= rows.keys() for rows in (original_timings, candidate_timings, original_stages, candidate_stages)):
        raise ValueError("Compare completed cases available in both arms")
    for case in cases:
        original = original_timings[case]
        candidate = candidate_timings[case]
        for setting in ("threads", "requested_provider", "stream_chunk_ms", "seed"):
            if original[setting] != candidate[setting]:
                raise ValueError(f"Mismatched {setting}: {case}")
    comparisons = [compare_audio(args.baseline, args.candidate, case) for case in cases]
    warm = [case for case in cases if "-warm-" in case]
    output = {"waveforms": comparisons}
    if warm:
        output["warm_baseline"] = summarize(original_timings, original_stages, warm)
        output["warm_candidate"] = summarize(candidate_timings, candidate_stages, warm)
    print(json.dumps(output, indent=2, allow_nan=False))


if __name__ == "__main__":
    main()
