"""Replay Fish DAC codes through a vocoder that carries each convolution's state."""

import argparse
from collections import defaultdict
from dataclasses import dataclass
import os
from pathlib import Path
import shutil

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper
import onnxruntime as ort

from fish_dac_stateful import (
    HISTORY, decode_attention, empty_attention, load_codes, pcm16, save_pcm, stateful_graph, timed,
)
from fish_dac_validation import CONDITIONED_LATENTS, SAMPLES_PER_FRAME, export_graphs


@dataclass(frozen=True)
class LayerState:
    past: str
    present: str
    shape: tuple[int, int, int]


def export_stateful_vocoder(tail_path, output, frames=None):
    model = onnx.load(tail_path, load_external_data=False)
    graph = model.graph
    nodes = list(graph.node)
    values = {v.name: v for v in [*graph.value_info, *graph.input, *graph.output]}
    producer = {v: n for n in nodes for v in n.output}
    initializers = {v.name: v for v in graph.initializer}
    users = defaultdict(list)
    for node in nodes:
        for value in node.input:
            users[value].append(node)
    if [node.op_type for node in users["indices"]] != ["Shape"]:
        raise ValueError("The pinned suffix must use acoustic codes only to read the frame count")
    frame_count = users["indices"][0]
    if frames is None:
        frame_count.input[0] = CONDITIONED_LATENTS
    else:
        for value, length in ((CONDITIONED_LATENTS, frames), ("tanh", frames * SAMPLES_PER_FRAME)):
            values[value].type.tensor_type.shape.dim[2].dim_value = length
        graph.initializer.append(
            numpy_helper.from_array(np.array([frames], dtype=np.int64), frame_count.output[0])
        )
        # The remaining shapes derive from this constant and the fixed input states.
        nodes.remove(frame_count)

    states = []
    added = defaultdict(list)

    def constant(name, values):
        graph.initializer.append(numpy_helper.from_array(np.array(values, dtype=np.int64), name))
        return name

    def register_state(name, channels, width):
        state = LayerState(f"past_{name}", f"present_{name}", (1, channels, width))
        graph.input.append(helper.make_tensor_value_info(state.past, TensorProto.FLOAT, state.shape))
        graph.output.append(helper.make_tensor_value_info(state.present, TensorProto.FLOAT, state.shape))
        states.append(state)
        return state

    axis = constant("vocoder_time_axis", [2])
    zero = constant("vocoder_zero", [0])
    last = constant("vocoder_last", [np.iinfo(np.int64).max])

    for node in nodes:
        if node.op_type not in ("Conv", "ConvTranspose"):
            continue
        attributes = {a.name: helper.get_attribute_value(a) for a in node.attribute}
        kernel, = attributes["kernel_shape"]
        stride, = attributes["strides"]
        dilation, = attributes["dilations"]
        if attributes["auto_pad"] != b"NOTSET" or attributes["pads"] != [0, 0]:
            raise ValueError(f"Unexpected implicit padding in {node.name}")
        name = node.output[0]
        if node.op_type == "Conv":
            pad = producer[node.input[0]]
            if pad.op_type != "Pad" or numpy_helper.to_array(initializers[pad.input[2]]) != 0 or stride != 1:
                raise ValueError(f"Unexpected causal padding in {node.name}")
            signal = pad.input[0]
            history = (kernel - 1) * dilation
            left = producer[pad.input[1]].input[2]
            if numpy_helper.to_array(initializers[left]).tolist() != [history]:
                raise ValueError(f"Unexpected history length in {node.name}")
            if history == 0:
                node.input[0] = signal
                continue
            channels = values[signal].type.tensor_type.shape.dim[1].dim_value
            state = register_state(name, channels, history)
            joined = f"{name}_input"
            negative = constant(f"{name}_tail_start", [-history])
            added[name].extend([
                helper.make_node("Concat", [state.past, signal], [joined], axis=2),
                helper.make_node("Slice", [joined, negative, last, axis], [state.present]),
            ])
            node.input[0] = joined
            continue

        if kernel == stride:
            continue
        overlap = kernel - stride
        slices = [consumer for consumer in users[name] if consumer.op_type == "Slice"]
        if overlap != stride or dilation != 1 or attributes["output_padding"] != [0] or len(slices) != 1:
            raise ValueError(f"Unexpected overlap in {node.name}")
        crop = slices[0]
        if crop.input[1] != "val_47" or crop.input[3] != "val_1342":
            raise ValueError(f"Unexpected crop start or axis in {node.name}")
        channels, = initializers[node.input[2]].dims
        state = register_state(name, channels, overlap)
        start = constant(f"{name}_first_end", [overlap])
        end = constant(f"{name}_tail_start", [-overlap])
        bias_shape = constant(f"{name}_bias_shape", [1, channels, 1])
        bias = node.input.pop()
        additions = added[crop.output[0]]
        additions.extend([
            helper.make_node("Slice", [name, end, last, axis], [state.present]),
            helper.make_node("Slice", [name, zero, start, axis], [f"{name}_first"]),
            helper.make_node("Add", [state.past, f"{name}_first"], [f"{name}_mixed"]),
            helper.make_node("Slice", [name, start, end, axis], [f"{name}_middle"]),
            helper.make_node("Concat", [f"{name}_mixed", f"{name}_middle"], [f"{name}_valid"], axis=2),
            helper.make_node("Reshape", [bias, bias_shape], [f"{name}_bias"]),
        ])
        crop.CopyFrom(helper.make_node("Add", [f"{name}_valid", f"{name}_bias"], list(crop.output)))

    if len(states) != 20:
        raise ValueError("Expected 16 causal convolutions and four overlapping transposed convolutions")
    del graph.node[:]
    del graph.value_info[:]
    for node in nodes:
        graph.node.extend(added[node.output[0]])
        graph.node.append(node)
    exported = onnx.utils.Extractor(model).extract_model(
        [CONDITIONED_LATENTS, *(state.past for state in states)],
        ["tanh", *(state.present for state in states)],
    )
    onnx.save(exported, output)
    onnx.checker.check_model(output)
    return states


def prepare(model_dir, output, fixed_frames):
    export_graphs(model_dir, output, None)
    weights = model_dir / "dac_decoder.onnx.data"
    try:
        os.link(weights, output / weights.name)
    except OSError:
        shutil.copyfile(weights, output / weights.name)
    return export_stateful_vocoder(output / "tail.onnx", output / "vocoder-state.onnx", fixed_frames)


def replay(bounded, stateful, states, latents, codes, checkpoints, pass_number):
    inputs = {state.past: np.zeros(state.shape, dtype=np.float32) for state in states}
    baseline_audio = []
    streamed_audio = []
    timings = []
    start = 0
    for index, end in enumerate(checkpoints):
        context = max(0, start - HISTORY)
        old_inputs = {"indices": np.ascontiguousarray(codes[:, :, context:end]),
                      CONDITIONED_LATENTS: np.ascontiguousarray(latents[:, :, context:end])}
        new_inputs = {CONDITIONED_LATENTS: np.ascontiguousarray(latents[:, :, start:end]), **inputs}
        # Alternate order to distribute cache and scheduling effects over the two arms.
        if (index + pass_number) % 2:
            present, new_ms = timed(stateful, new_inputs)
            (baseline,), old_ms = timed(bounded, old_inputs)
        else:
            (baseline,), old_ms = timed(bounded, old_inputs)
            present, new_ms = timed(stateful, new_inputs)
        inputs = {state.past: value for state, value in zip(states, present[1:], strict=True)}
        baseline = baseline.reshape(-1)[(start - context) * SAMPLES_PER_FRAME:]
        streamed = present[0].reshape(-1)
        if streamed.size != (end - start) * SAMPLES_PER_FRAME or baseline.size != streamed.size:
            raise ValueError(f"Unexpected PCM length at {end} frames")
        error = float(np.max(np.abs(baseline - streamed)))
        if not np.isfinite(error) or error > 0.001:
            raise ValueError(f"Waveform parity failed at {end} frames: {error}")
        baseline_audio.append(baseline)
        streamed_audio.append(streamed)
        timings.append((old_ms, new_ms))
        print(f"{pass_number + 1},{end},{end-start},{old_ms:.3f},{new_ms:.3f},{error:.8g}", flush=True)
        start = end
    return pcm16(np.concatenate(baseline_audio)), pcm16(np.concatenate(streamed_audio)), np.array(timings)


def cpu_options(threads):
    options = ort.SessionOptions()
    options.intra_op_num_threads = threads
    options.inter_op_num_threads = 1
    options.enable_cpu_mem_arena = False
    options.enable_mem_pattern = False
    options.add_session_config_entry("session.intra_op.allow_spinning", "0")
    return options


def compare(model_dir, output, threads, code_path, passes):
    codes, checkpoints = load_codes(code_path)
    states = prepare(model_dir, output, None)
    options = cpu_options(threads)

    def session(path):
        return ort.InferenceSession(str(path), options, providers=["CPUExecutionProvider"])

    head = session(output / "head.onnx")
    latents = head.run(None, {"indices": codes})[0]
    del head
    bounded = session(output / "tail.onnx")
    stateful = session(output / "vocoder-state.onnx")
    state_bytes = 4 * sum(np.prod(state.shape) for state in states)
    print(f"Vocoder states: {len(states)}, FP32 bytes: {state_bytes}", flush=True)
    print("pass,frames,new,bounded_vocoder_ms,stateful_vocoder_ms,max_float_error", flush=True)
    timings = []
    for number in range(passes):
        bounded_pcm, result, elapsed = replay(bounded, stateful, states, latents, codes, checkpoints, number)
        timings.append(elapsed)

    del bounded, stateful
    decoder = session(model_dir / "dac_decoder.onnx")
    original = decoder.run(None, {"indices": codes})[0].reshape(-1)
    reference = pcm16(original)
    difference = np.abs(reference - result)
    times = np.stack(timings)
    first = np.median(times[:, 0, :], axis=0)
    totals = np.median(times.sum(axis=1), axis=0)
    print(f"Median first PCM: bounded {first[0]:.2f} ms, stateful {first[1]:.2f} ms")
    print(f"Median vocoder total: bounded {totals[0]:.2f} ms, stateful {totals[1]:.2f} ms")
    print(f"PCM16 samples {len(result)}, changed {np.count_nonzero(difference)}, max LSB {difference.max()}, "
          f"stateful-vs-bounded max LSB {np.max(np.abs(bounded_pcm - result))}")
    if difference.max() > 2:
        raise ValueError("The stateful PCM exceeded the two-count parity tolerance")
    if code_path is not None:
        save_pcm(output / "original.wav", reference)
        save_pcm(output / "stateful.wav", result)


def compare_decoder(model_dir, output, threads, code_path):
    codes, checkpoints = load_codes(code_path)
    layers = prepare(model_dir, output, None)
    attention = stateful_graph(output / "head.onnx", output / "head-kv.onnx")
    options = cpu_options(threads)
    providers = ["CPUExecutionProvider"]
    head = ort.InferenceSession(str(output / "head-kv.onnx"), options, providers=providers)
    vocoder = ort.InferenceSession(str(output / "vocoder-state.onnx"), options, providers=providers)
    original = ort.InferenceSession(str(model_dir / "dac_decoder.onnx"), options, providers=providers)
    kv = empty_attention(attention)
    histories = {layer.past: np.zeros(layer.shape, dtype=np.float32) for layer in layers}
    baseline_audio = []
    streamed_audio = []
    totals = np.zeros(3)
    start = 0
    print("frames,new,original_ms,attention_ms,vocoder_ms,max_pcm16_delta", flush=True)
    for end in checkpoints:
        (baseline,), original_ms = timed(original, {"indices": codes[:, :, :end]})
        latents, attention_ms, _ = decode_attention(head, attention, kv, codes, start, end)
        (waveform, *state), vocoder_ms = timed(vocoder, {CONDITIONED_LATENTS: latents, **histories})
        histories = {layer.past: value for layer, value in zip(layers, state, strict=True)}
        pcm = waveform.reshape(-1)
        if pcm.size != (end - start) * SAMPLES_PER_FRAME or not np.isfinite(pcm).all():
            raise ValueError(f"Invalid streaming waveform at {end} frames")
        reference = pcm16(baseline.reshape(-1)[start * SAMPLES_PER_FRAME:])
        streamed = pcm16(pcm)
        delta = np.max(np.abs(reference - streamed))
        if delta > 2:
            raise ValueError(f"Streaming PCM exceeded parity tolerance at {end} frames: {delta}")
        totals += (original_ms, attention_ms, vocoder_ms)
        baseline_audio.append(reference)
        streamed_audio.append(streamed)
        print(f"{end},{end-start},{original_ms:.3f},{attention_ms:.3f},{vocoder_ms:.3f},{delta}", flush=True)
        start = end
    print(f"Total original {totals[0]:.2f} ms, streaming {totals[1:].sum():.2f} ms")
    if code_path is not None:
        save_pcm(output / "original.wav", np.concatenate(baseline_audio))
        save_pcm(output / "stateful.wav", np.concatenate(streamed_audio))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path)
    parser.add_argument("output", type=Path, help="new private directory for graphs and optional WAVs")
    parser.add_argument("--threads", type=int, default=4)
    parser.add_argument("--passes", type=int, default=1)
    parser.add_argument("--codes", type=Path, help="private integer .npy acoustic codes [1, 10, frames]")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--fixed-frames", type=int, help="only export a fixed-size graph for provider testing")
    mode.add_argument("--streaming-decoder", action="store_true", help="run attention KV and vocoder state together")
    args = parser.parse_args()
    if args.threads < 1 or args.passes < 1:
        parser.error("--threads and --passes must be positive")
    model, output = args.model.resolve(strict=True), args.output.resolve()
    if args.fixed_frames is not None:
        if args.fixed_frames < 1:
            parser.error("--fixed-frames must be positive")
        prepare(model, output, args.fixed_frames)
        return
    elif args.streaming_decoder:
        compare_decoder(model, output, args.threads, args.codes)
    else:
        compare(model, output, args.threads, args.codes, args.passes)


if __name__ == "__main__":
    main()
