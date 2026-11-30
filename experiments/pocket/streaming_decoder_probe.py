"""Measure the pinned Pocket Mimi CPU decoder's causal-prefix parity on Windows.

Uses the release DLL and the actual codec GGUF with deterministic synthetic
latents unless given a local frame-major NumPy dump. It saves no audio.
"""

import argparse
import ctypes as C
import json
import os
import time
from pathlib import Path

import numpy as np


class ModelParams(C.Structure):
    _fields_ = [("use_gpu", C.c_bool), ("n_threads", C.c_int32)]


class ContextParams(C.Structure):
    _fields_ = [("seed", C.c_int32)]


class DecodeParams(C.Structure):
    _fields_ = [("n_threads", C.c_int32), ("n_q", C.c_int32), ("speaker", C.c_void_p)]


class Pcm(C.Structure):
    _fields_ = [("data", C.POINTER(C.c_float)), ("n_samples", C.c_int32),
                ("sample_rate", C.c_int32), ("n_channels", C.c_int32)]


def measure(codec_dll, model_file, latents, lengths, threads, lookback):
    with os.add_dll_directory(str(codec_dll.parent)):
        codec = C.CDLL(str(codec_dll))

    def binding(name, args, result):
        fun = getattr(codec, name)
        fun.argtypes = args
        fun.restype = result
        return fun

    load = binding("codec_model_load_from_file", [C.c_char_p, ModelParams], C.c_void_p)
    unload = binding("codec_model_free", [C.c_void_p], None)
    context = binding("codec_init_from_model", [C.c_void_p, ContextParams], C.c_void_p)
    close = binding("codec_free", [C.c_void_p], None)
    error = binding("codec_get_last_error", [C.c_void_p], C.c_char_p)
    decode = binding("codec_decode_quantized_representation",
                     [C.c_void_p, C.POINTER(C.c_float), C.c_int32, C.c_int32,
                      C.POINTER(Pcm), DecodeParams], C.c_int)
    release_pcm = binding("codec_pcm_buffer_free", [C.POINTER(Pcm)], None)

    model = load(os.fsencode(model_file), ModelParams(False, threads))
    if not model:
        raise RuntimeError("Could not load the Pocket Mimi model")
    ctx = context(model, ContextParams(0))

    def pcm(frames):
        # Match the runtime's audio_lm_decode_latents_frame_major adapter.
        channel_major = np.ascontiguousarray(frames.T, dtype=np.float32)
        buffer = Pcm()
        started = time.perf_counter()
        try:
            state = decode(ctx, channel_major.ctypes.data_as(C.POINTER(C.c_float)),
                           frames.shape[1], len(frames), C.byref(buffer), DecodeParams(threads))
            elapsed = (time.perf_counter() - started) * 1000.0
            if state != 0:
                raise RuntimeError(f"Decoder returned {state}: {error(ctx).decode(errors='replace')}")
            if (buffer.n_samples, buffer.sample_rate, buffer.n_channels) != (len(frames) * 1920, 24000, 1):
                raise RuntimeError("Unexpected Pocket Mimi PCM format")
            array = np.ctypeslib.as_array(buffer.data, shape=(buffer.n_samples,)).copy()
            if not np.isfinite(array).all():
                raise RuntimeError("Decoder returned non-finite samples")
            return array, round(elapsed, 3)
        finally:
            release_pcm(C.byref(buffer))

    def compare(name, chunk, expected, cold_ms, warm_ms):
        diff = chunk - expected
        # The Android bridge clips and uses lroundf, which rounds ties away from zero.
        def pcm16(samples):
            scaled = (np.clip(samples, -1, 1) * np.float32(32767)).astype(np.float64)
            return np.copysign(np.floor(np.abs(scaled) + 0.5), scaled)

        converted = pcm16(chunk)
        expected16 = pcm16(expected)
        return {"case": name, "cold_decode_ms": cold_ms, "warm_decode_ms": warm_ms,
                "max_abs": float(np.max(np.abs(diff))), "rmse": float(np.sqrt(np.mean(diff ** 2))),
                "float32_bit_mismatches": int(np.count_nonzero(chunk.view(np.uint32) != expected.view(np.uint32))),
                "pcm16_mismatches": int(np.count_nonzero(converted != expected16)),
                "pcm16_max_abs": int(np.max(np.abs(converted - expected16)))}

    try:
        if not ctx:
            raise RuntimeError("Could not create the Pocket Mimi decoder")
        whole, whole_cold = pcm(latents)
        _, whole_warm = pcm(latents)
        rows = [compare(f"full-{len(latents)}", whole, whole, whole_cold, whole_warm)]
        for end in lengths:
            chunk, cold_ms = pcm(latents[:end])
            _, warm_ms = pcm(latents[:end])
            rows.append(compare(f"prefix-{end}", chunk, whole[:len(chunk)], cold_ms, warm_ms))
        if lookback is not None and len(latents) > lookback * 2:
            start = len(latents) // 2 - lookback
            new_frame = start + lookback
            chunk, cold_ms = pcm(latents[start:])
            _, warm_ms = pcm(latents[start:])
            rows.append(compare(f"lookback-{lookback}", chunk[lookback * 1920:],
                                whole[new_frame * 1920:], cold_ms, warm_ms))
        return rows
    finally:
        if ctx:
            close(ctx)
        unload(model)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("codec_dll", type=Path)
    parser.add_argument("model_file", type=Path)
    parser.add_argument("--latents", type=Path, help="Optional local float32 [frames,32] NPY")
    parser.add_argument("--frames", type=int, default=63)
    parser.add_argument("--threads", type=int, default=4)
    parser.add_argument("--lookback", type=int, default=33)
    args = parser.parse_args()
    if args.frames < 1:
        parser.error("Frame count must be positive")
    latents = (np.load(args.latents, allow_pickle=False) if args.latents else
               np.random.default_rng(42).standard_normal((args.frames, 32), dtype=np.float32))
    if latents.ndim != 2 or latents.shape[1] != 32 or len(latents) == 0 or not np.isfinite(latents).all():
        parser.error("Expected non-empty, finite [frames,32] latents")
    if args.threads < 1 or args.lookback < 1:
        parser.error("Thread count and lookback must be positive")
    lengths = [end for end in (4, 8, 12, 20, 28, 40, 60) if end < len(latents)]
    print(json.dumps(measure(args.codec_dll.resolve(), args.model_file.resolve(), latents,
                             lengths, args.threads, args.lookback), indent=2))


if __name__ == "__main__":
    main()
