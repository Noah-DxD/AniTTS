"""Capture a real slow-transformer activation and build private INT8 and INT4 probes."""

import argparse
import json
import os
import shutil
from pathlib import Path

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper

from fish_slow_kv import make_session, prefill


def build(model_dir, prompt_file, code_file, output, frame_count):
    output.mkdir(parents=True, exist_ok=False)
    model = onnx.load(model_dir / "slow_decode.onnx", load_external_data=False)
    nodes = {node.name: node for node in model.graph.node}
    chain = [nodes[f"node_linear_{suffix}"] for suffix in ("dq", "mmi", "cast", "scales_mul", "out_mul")]
    quantize, integer, *_, final = chain
    name = quantize.input[0]
    weight_name, scale_name, zero_name = integer.input[1], chain[3].input[1], integer.input[3]
    constants = {item.name: item for item in model.graph.initializer}
    needed = {value for node in chain for value in node.input} & constants.keys()
    tensors = {key: numpy_helper.to_array(constants[key], base_dir=str(model_dir)) for key in needed}
    weight, scale, zero = tensors[weight_name], tensors[scale_name], tensors[zero_name]
    if weight.dtype != np.int8 or tuple(weight.shape) != (1024, 4096) or scale.ndim or zero.ndim:
        raise ValueError("Unexpected pinned QKV projection format")
    width, channels = weight.shape
    activation = helper.make_tensor_value_info(name, TensorProto.FLOAT, [1, 1, width])
    projection = helper.make_tensor_value_info(final.output[0], TensorProto.FLOAT, [1, 1, channels])

    linked = output / "slow_decode.onnx.data"
    try:
        os.link(model_dir / linked.name, linked)
    except OSError:
        shutil.copyfile(model_dir / linked.name, linked)
    model = onnx.load(model_dir / "slow_decode.onnx", load_external_data=False)
    model.graph.output.extend([activation, projection])
    capture = output / "capture.onnx"
    onnx.save(model, capture)

    packed = np.fromfile(prompt_file, dtype=">i8").astype(np.int64).reshape(1, 11, -1)
    codes = np.fromfile(code_file, dtype=">i8").astype(np.int64).reshape(1, 10, -1)
    if not 1 <= frame_count <= codes.shape[2]:
        raise ValueError("Frame count exceeds captured codes")
    position = packed.shape[2]
    cache = prefill(model_dir, packed, 4)
    activations, expected = [], []
    session = make_session(capture, 4)
    for frame in range(frame_count):
        semantic = codes[0, 0, frame] + 151658
        row = np.concatenate((np.array([[[semantic]]], dtype=np.int64), codes[:, :, frame:frame + 1]), axis=1)
        feeds = {f"in_{i + 2}": value for i, value in enumerate(cache)}
        output_values = session.run(None, {"in_0": row, "in_1": np.array([position + frame], np.int64), **feeds})
        cache, actual, result = output_values[2:-2], output_values[-2], output_values[-1]
        activations.append(actual)
        expected.append(result)
    del session, cache, output_values

    def save(filename, graph_nodes, graph_initializers):
        graph = helper.make_graph(graph_nodes, filename, [activation], [projection], graph_initializers)
        candidate = helper.make_model(graph, ir_version=10,
                                      opset_imports=[helper.make_opsetid("", 18), helper.make_opsetid("com.microsoft", 1)])
        onnx.checker.check_model(candidate)
        onnx.save(candidate, output / filename)

    save("dynamic-int8.onnx", chain, [numpy_helper.from_array(array, key) for key, array in tensors.items()])

    block_size = 32
    dequantized = ((weight.astype(np.float32) - zero) * scale).T.reshape(channels, width // block_size, block_size)
    blocks = np.max(np.abs(dequantized), axis=2) / np.float32(7)
    blocks[blocks == 0] = 1
    shifted = (np.rint(dequantized / blocks[:, :, None]).clip(-8, 7) + 8).astype(np.uint8)
    nibbles = shifted[:, :, ::2] | (shifted[:, :, 1::2] << 4)
    operator = helper.make_node("MatMulNBits", [name, "q4", "block_scales"], [projection.name],
                                domain="com.microsoft", K=width, N=channels, bits=4, block_size=block_size)
    save("weight-only-int4.onnx", [operator],
         [numpy_helper.from_array(nibbles, "q4"), numpy_helper.from_array(blocks, "block_scales")])

    original = make_session(output / "dynamic-int8.onnx", 4)
    reduced = make_session(output / "weight-only-int4.onnx", 4)
    error, signal, peak = 0.0, 0.0, 0.0
    for actual, baseline in zip(activations, expected, strict=True):
        old = original.run(None, {name: actual})[0]
        np.testing.assert_array_equal(old, baseline)
        new = reduced.run(None, {name: actual})[0]
        delta = new.astype(np.float64) - baseline
        error += float(np.sum(delta ** 2))
        signal += float(np.sum(baseline.astype(np.float64) ** 2))
        peak = max(peak, float(np.max(np.abs(delta))))
    activations[-1].tofile(output / "activation.f32")
    capture.unlink()
    linked.unlink()
    print(json.dumps({"realFrames": frame_count, "int8Exact": True, "int4PeakError": peak,
                      "int4SnrDb": float(10 * np.log10(signal / error)) if error else None}))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path)
    parser.add_argument("prompt", type=Path)
    parser.add_argument("codes", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--frames", type=int, default=8)
    args = parser.parse_args()
    build(args.model, args.prompt, args.codes, args.output, args.frames)


if __name__ == "__main__":
    main()
