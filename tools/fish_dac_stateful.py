"""Probe actual KV reuse in the pinned Fish DAC. The app still uses its original decoder."""

import argparse
from pathlib import Path
import random
import time
import wave

import numpy as np
import onnx
from onnx import TensorProto, helper
import onnxruntime as ort

from fish_dac_validation import CONDITIONED_LATENTS, SAMPLES_PER_FRAME, export_graphs


HEADS = 16
WIDTH = 64
WINDOW = 128
HISTORY = 10
CHECKPOINTS = (8, 28, 68, 92, 132, 172)


def stateful_graph(head_file: Path, output: Path):
    model = onnx.load(head_file, load_external_data=False)
    graph = model.graph
    nodes = list(graph.node)
    producer = {value: node for node in nodes for value in node.output}
    softmaxes = [node for node in nodes if node.op_type == "Softmax"]
    if len(softmaxes) != 8:
        raise ValueError("Expected all eight attention layers in the pinned decoder")

    def tensor(name, shape, dtype=TensorProto.FLOAT):
        return helper.make_tensor_value_info(name, dtype, shape)

    graph.input.extend([
        tensor("positions", ["new_frames"], TensorProto.INT64),
        tensor("causal_window", [1, 1, "new_frames", "all_frames"], TensorProto.BOOL),
    ])
    # The pinned graph uses these position indices only for the RoPE table gather.
    position_indices = producer["val_200"]
    if position_indices.op_type != "Unsqueeze" or position_indices.input[0] != "arange":
        raise ValueError("Unexpected RoPE position input")
    position_indices.input[0] = "positions"

    insertions = {}
    masks = {}
    cache = []
    for index, softmax in enumerate(softmaxes):
        add = producer[softmax.input[0]]
        dot, mask = (producer[x] for x in add.input)
        sanitize = [n for n in nodes if n.op_type == "Where" and n.input[-1] == softmax.output[0]]
        if len(sanitize) != 1:
            raise ValueError(f"Unexpected softmax output in layer {index}")
        mixing = [n for n in nodes if n.op_type == "MatMul" and n.input[0] == sanitize[0].output[0]]
        if (add.op_type != "Add" or dot.op_type != "MatMul" or mask.op_type != "Where" or
                mask.input[0] != "unsqueeze_1" or len(mixing) != 1):
            raise ValueError(f"Unexpected attention layout in layer {index}")
        masks[mask.output[0]] = mask
        for kind, op, axis, past_shape, joined_shape in (
            ("key", dot, 3, [1, HEADS, WIDTH, "past_frames"], [1, HEADS, WIDTH, "all_frames"]),
            ("value", mixing[0], 2, [1, HEADS, "past_frames", WIDTH], [1, HEADS, "all_frames", WIDTH]),
        ):
            past = f"past_{kind}_{index}"
            joined = f"present_{kind}_{index}"
            graph.input.append(tensor(past, past_shape))
            graph.output.append(tensor(joined, joined_shape))
            new = op.input[1]
            op.input[1] = joined
            insertions[op.output[0]] = helper.make_node("Concat", [past, new], [joined], axis=axis)
            cache.append((past, joined, axis, past_shape))

    # All eight attention layers share the same mask node in this export.
    for mask in masks.values():
        mask.input[0] = "causal_window"

    # Extraction drops the original full-prefix mask and its Range/Trilu chain.
    del graph.node[:]
    del graph.value_info[:]
    for node in nodes:
        if node.output[0] in insertions:
            graph.node.append(insertions[node.output[0]])
        graph.node.append(node)
    model = onnx.utils.Extractor(model).extract_model(
        ["indices", "positions", "causal_window", *(past for past, _, _, _ in cache)],
        [CONDITIONED_LATENTS, *(present for _, present, _, _ in cache)],
    )
    onnx.save(model, output)
    return cache


def timed(session, inputs):
    started = time.perf_counter()
    outputs = session.run(None, inputs)
    return outputs, (time.perf_counter() - started) * 1000


def pcm16(values):
    # Match the app's rounding rule for signed PCM samples.
    return np.floor(np.clip(values, -1.0, 1.0) * 32767 + 0.5).astype(np.int32)


def sessions(model_dir, output, threads):
    options = ort.SessionOptions()
    options.intra_op_num_threads = threads
    options.inter_op_num_threads = 1
    options.enable_mem_pattern = False
    options.enable_cpu_mem_arena = False
    options.add_session_config_entry("session.intra_op.allow_spinning", "0")
    paths = [output / name for name in ("head.onnx", "head-kv.onnx", "tail.onnx")]
    paths.append(model_dir / "dac_decoder.onnx")
    return [ort.InferenceSession(str(path), options, providers=["CPUExecutionProvider"]) for path in paths]


def load_codes(path):
    if path is None:
        rng = random.Random(20261215)
        codes = np.array([rng.randrange(4096 if book == 0 else 1024)
                          for book in range(10) for _ in range(CHECKPOINTS[-1])], dtype=np.int64)
        return codes.reshape(1, 10, -1), CHECKPOINTS
    codes = np.load(path, allow_pickle=False)
    if not isinstance(codes, np.ndarray):
        codes.close()
        raise ValueError("Expected a single .npy array of acoustic codes")
    if (codes.ndim != 3 or codes.shape[:2] != (1, 10) or not codes.shape[2]
            or codes.dtype.kind not in "iu"):
        raise ValueError("Expected integer acoustic codes with shape [1, 10, frames]")
    if codes.min() < 0 or codes[:, :1].max() >= 4096 or codes[:, 1:].max() >= 1024:
        raise ValueError("Acoustic codes are outside the pinned decoder's codebook ranges")
    frames = codes.shape[2]
    checkpoints = tuple(end for end in CHECKPOINTS[:3] if end < frames)
    checkpoints += tuple(range(CHECKPOINTS[2] + 40, frames, 40)) + (frames,)
    return np.ascontiguousarray(codes, dtype=np.int64), checkpoints


def save_pcm(path, samples):
    with wave.open(str(path), "wb") as stream:
        stream.setparams((1, 2, 44100, 0, "NONE", "not compressed"))
        stream.writeframes(samples.astype("<i2").tobytes())

def empty_attention(cache):
    return {past: np.zeros([0 if d == "past_frames" else d for d in dims], np.float32)
            for past, _, _, dims in cache}


def decode_attention(session, cache, states, codes, start, end):
    queries = np.arange(start, end, dtype=np.int64)
    keys = np.arange(max(0, start - WINDOW), end, dtype=np.int64)
    mask = (keys[None, :] <= queries[:, None]) & (keys[None, :] >= queries[:, None] - WINDOW + 1)
    outputs, ms = timed(session, {"indices": codes[:, :, start:end], "positions": queries,
                                  "causal_window": mask[None, None, :, :], **states})
    for (past, _, axis, _), value in zip(cache, outputs[1:], strict=True):
        keep = [slice(None)] * value.ndim
        keep[axis] = slice(-WINDOW, None)
        states[past] = np.ascontiguousarray(value[tuple(keep)])
    return outputs[0], ms, len(keys)


def compare(model_dir, output, threads, code_path):
    from os import link
    import shutil

    codes, checkpoints = load_codes(code_path)
    export_graphs(model_dir, output, None)
    sidecar = model_dir / "dac_decoder.onnx.data"
    try:
        link(sidecar, output / sidecar.name)
    except OSError:
        shutil.copyfile(sidecar, output / sidecar.name)
    cache = stateful_graph(output / "head.onnx", output / "head-kv.onnx")
    head, stateful, tail, decoder = sessions(model_dir, output, threads)
    states = empty_attention(cache)
    total = np.zeros(3)
    history_latents = np.zeros((1, HEADS * WIDTH, 0), np.float32)
    audio = []
    start = 0
    print("frames,new,kv_frames,full_head_ms,kv_head_ms,bounded_tail_ms,max_latent_error")
    for end in checkpoints:
        (baseline,), old_ms = timed(head, {"indices": codes[:, :, :end]})
        latents, new_ms, key_frames = decode_attention(stateful, cache, states, codes, start, end)
        history_frames = history_latents.shape[2]
        retained = np.concatenate((history_latents, latents), axis=2)
        (pcm,), tail_ms = timed(tail, {"indices": codes[:, :, start - history_frames:end],
                                     CONDITIONED_LATENTS: retained})
        audio.append(pcm.reshape(-1)[history_frames * SAMPLES_PER_FRAME:])
        history_latents = np.ascontiguousarray(retained[:, :, -HISTORY:])
        error = float(np.max(np.abs(baseline[:, :, start:end] - latents)))
        if error > 0.001 or not np.isfinite(error):
            raise ValueError(f"Latent parity failed at {end} frames: {error}")
        total += (old_ms, new_ms, tail_ms)
        print(f"{end},{end-start},{key_frames},{old_ms:.3f},{new_ms:.3f},{tail_ms:.3f},{error:.8g}", flush=True)
        start = end
    reference = decoder.run(None, {"indices": codes})[0].reshape(-1)
    output_pcm = np.concatenate(audio)
    if len(output_pcm) != len(reference) or not np.isfinite(output_pcm).all():
        raise ValueError("Unexpected PCM length or values from the stateful path")
    reference_pcm = pcm16(reference)
    stateful_pcm = pcm16(output_pcm)
    difference = np.abs(reference_pcm - stateful_pcm)
    print(f"Full head {total[0]:.2f} ms, stateful head {total[1]:.2f} ms, bounded vocoder {total[2]:.2f} ms")
    print(f"Samples {len(reference)}, changed PCM16 {np.count_nonzero(difference)}, max LSB {difference.max()}")
    if difference.max() > 2:
        raise ValueError("Stateful PCM exceeds the two-count parity tolerance")
    if code_path is not None:
        save_pcm(output / "original.wav", reference_pcm)
        save_pcm(output / "stateful.wav", stateful_pcm)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--threads", type=int, default=4)
    parser.add_argument("--codes", type=Path, help="Local .npy acoustic codes [1, 10, frames] for PCM comparison")
    args = parser.parse_args()
    if args.threads < 1:
        parser.error("--threads must be positive")
    compare(args.model.resolve(strict=True), args.output.resolve(), args.threads, args.codes)


if __name__ == "__main__":
    main()
