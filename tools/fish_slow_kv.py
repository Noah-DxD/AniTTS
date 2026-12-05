"""Evaluate size-bucketed, aliased ORT CPU KV buffers for Fish S1-mini slow decode."""

import argparse
import hashlib
import json
import os
import shutil
import statistics
import time
from collections import defaultdict
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
from onnx import TensorProto, helper, numpy_helper

HEADS, KV_HEADS, HEAD_SIZE, LAYERS, CONTEXT = 16, 8, 128, 28, 4096
CACHE_SHAPE = (1, KV_HEADS, 0, HEAD_SIZE)
PREFIX = "fish_shared_kv_"


def only(items):
    result, = items
    return result


def graph_shape(value):
    return tuple(dim.dim_param or dim.dim_value for dim in value.type.tensor_type.shape.dim)


def live_nodes(nodes, outputs):
    providers = {name: index for index, node in enumerate(nodes) for name in node.output if name}
    live = set()
    pending = list(outputs)
    while pending:
        provider = providers.get(pending.pop())
        if provider is not None and provider not in live:
            live.add(provider)
            pending.extend(nodes[provider].input)
    # Keep a legal topological order even when the source places quantizers at the end.
    uses = defaultdict(list)
    in_degree = {}
    for index in sorted(live):
        deps = {providers[name] for name in nodes[index].input if name in providers}
        in_degree[index] = len(deps)
        for dep in deps:
            uses[dep].append(index)
    ready = sorted(index for index, count in in_degree.items() if not count)
    ordered = []
    for index in ready:
        ordered.append(nodes[index])
        for user in uses[index]:
            in_degree[user] -= 1
            if not in_degree[user]:
                ready.append(user)
    if len(ordered) != len(live):
        raise ValueError("Decoder dependencies contain a cycle")
    return ordered


def transform(model_dir, output):
    source = model_dir / "slow_decode.onnx"
    manifest_path = Path(__file__).resolve().parents[1] / "app/src/main/assets/model-int8.json"
    files = {item["name"]: item for item in json.loads(manifest_path.read_text(encoding="utf-8"))["files"]}
    source_hash = hashlib.sha256(source.read_bytes()).hexdigest()
    if source_hash != files[source.name]["sha256"]:
        raise ValueError("Unrecognized Fish slow-decode graph")
    model = onnx.load(source, load_external_data=False)
    graph = model.graph
    nodes = list(graph.node)
    values = {output: node for node in nodes for output in node.output}
    consumers = defaultdict(list)
    for node in nodes:
        for name in dict.fromkeys(node.input):
            consumers[name].append(node)

    def follow(name, op):
        return only(node for node in consumers[name] if node.op_type == op)

    def array(name):
        initializer = only(tensor for tensor in graph.initializer if tensor.name == name)
        return numpy_helper.to_array(initializer, base_dir=str(model_dir))

    if [v.name for v in graph.input] != [f"in_{i}" for i in range(2 + 2 * LAYERS)]:
        raise ValueError("Unexpected slow decoder input layout")
    if len(graph.output) != 2 + 2 * LAYERS or [v.name for v in graph.output[:2]] != ["linear_140", "slice_58"]:
        raise ValueError("Unexpected slow decoder output layout")
    if any(graph_shape(v) != (1, KV_HEADS, "P", HEAD_SIZE) for v in graph.input[2:]):
        raise ValueError("Unexpected slow decoder cache shape")
    original_mask = array("val_130")
    if original_mask.shape != (CONTEXT, CONTEXT) or original_mask.dtype != np.bool_ or any(
        not row[:index + 1].all() or row[index + 1:].any() for index, row in enumerate(original_mask)
    ):
        raise ValueError("Expected the full context causal mask")

    last_position = PREFIX + "position32"
    last_position_scalar = PREFIX + "scalar_position32"
    total = PREFIX + "total"
    one = PREFIX + "one"
    axes = PREFIX + "axes"
    additions = [
        helper.make_node("Cast", ["in_1"], [last_position], to=TensorProto.INT32),
        helper.make_node("Squeeze", [last_position, axes], [last_position_scalar]),
        helper.make_node("Add", [last_position_scalar, one], [total]),
    ]
    graph.initializer.extend([
        numpy_helper.from_array(np.array(1, dtype=np.int32), one),
        numpy_helper.from_array(np.array([0], dtype=np.int64), axes),
    ])
    replaced = set()
    for layer in range(LAYERS):
        past_key, past_value = (v.name for v in graph.input[2 + 2 * layer:4 + 2 * layer])
        present_key, present_value = (v.name for v in graph.output[2 + 2 * layer:4 + 2 * layer])
        key_concat, value_concat = values[present_key], values[present_value]
        for node, past in ((key_concat, past_key), (value_concat, past_value)):
            if node.op_type != "Concat" or list(node.input[:1]) != [past] or len(node.input) != 2:
                raise ValueError(f"Unexpected cache append in layer {layer}")
            if only(a.i for a in node.attribute if a.name == "axis") != 2:
                raise ValueError(f"Unexpected cache append axis in layer {layer}")

        def repeated(node):
            name = node.output[0]
            for op in ("Slice", "Unsqueeze", "Expand", "Reshape"):
                name = follow(name, op).output[0]
            return name

        transposed_key = follow(repeated(key_concat), "Transpose").output[0]
        qk = follow(transposed_key, "MatMul")
        scaled = follow(qk.output[0], "Mul")
        scale = float(array(only(name for name in scaled.input if name != qk.output[0])))
        plus_mask = follow(scaled.output[0], "Add")
        softmax = follow(plus_mask.output[0], "Softmax")
        av = follow(softmax.output[0], "MatMul")
        if qk.input[1] != transposed_key or list(av.input) != [softmax.output[0], repeated(value_concat)]:
            raise ValueError(f"Unexpected attention branch in layer {layer}")
        merge_heads = follow(follow(av.output[0], "Transpose").output[0], "Reshape")
        if tuple(array(merge_heads.input[1])) != (1, 1, HEADS * HEAD_SIZE):
            raise ValueError(f"Unexpected attention output layout in layer {layer}")
        qkv_names = (qk.input[0], key_concat.input[1], value_concat.input[1])
        gqa_inputs = []
        for stem, laid_out, count in zip("qkv", qkv_names, (HEADS, KV_HEADS, KV_HEADS), strict=True):
            transposed = values[laid_out]
            if transposed.op_type != "Transpose" or list(only(a.ints for a in transposed.attribute if a.name == "perm")) != [0, 2, 1, 3]:
                raise ValueError(f"Unexpected new cache layout in layer {layer}")
            shape = PREFIX + f"{stem}_shape{count}"
            if layer == 0 and not any(value.name == shape for value in graph.initializer):
                graph.initializer.append(numpy_helper.from_array(np.array([1, 1, count * HEAD_SIZE], np.int64), shape))
            name = PREFIX + f"{stem}_{layer}"
            additions.append(helper.make_node("Reshape", [transposed.input[0], shape], [name]))
            gqa_inputs.append(name)
        additions.append(helper.make_node(
            "GroupQueryAttention", [*gqa_inputs, past_key, past_value, last_position, total],
            [merge_heads.output[0], present_key, present_value], domain="com.microsoft",
            name=PREFIX + f"attention_{layer}", num_heads=HEADS, kv_num_heads=KV_HEADS, scale=scale, do_rotary=0,
        ))
        replaced.update((present_key, present_value, merge_heads.output[0]))

    for v in list(graph.input)[2:] + list(graph.output)[2:]:
        v.type.tensor_type.shape.dim[2].dim_param = "capacity"
    nodes = live_nodes([node for node in nodes if replaced.isdisjoint(node.output)] + additions,
                       [v.name for v in graph.output])
    consumed = {name for node in nodes for name in node.input}
    available = consumed | {name for node in nodes for name in node.output}
    declared = {value.name for value in (*graph.input, *graph.output)}
    kept = [v for v in graph.value_info if v.name in available - declared]
    initializers = [value for value in graph.initializer if value.name in consumed]
    del graph.node[:], graph.value_info[:], graph.initializer[:]
    graph.node.extend(nodes)
    graph.value_info.extend(kept)
    graph.initializer.extend(initializers)
    graph.name = "Fish S1 mini slow decode with shared CPU KV buffers"
    model.opset_import.append(helper.make_opsetid("com.microsoft", 1))
    helper.set_model_props(model, {"source_graph_sha256": source_hash})
    output.parent.mkdir(parents=True, exist_ok=True)
    for filename in {item.value for initializer in initializers for item in initializer.external_data if item.key == "location"}:
        if Path(filename).name != filename:
            raise ValueError("Expected external weights adjacent to the source")
        weights = model_dir / filename
        if weights.stat().st_size != files[filename]["bytes"]:
            raise ValueError("Incomplete Fish slow-decode external data")
        linked = output.parent / filename
        if linked.exists():
            if not weights.samefile(linked):
                raise ValueError(f"Choose a fresh output directory to avoid replacing {filename}")
        else:
            try:
                os.link(weights, linked)
            except OSError:
                shutil.copyfile(weights, linked)
    onnx.save(model, output)
    onnx.checker.check_model(output)
    print(f"Built isolated {LAYERS}-layer GQA experiment ({len(nodes)} nodes)")


def make_session(path, threads):
    options = ort.SessionOptions()
    options.intra_op_num_threads = threads
    options.inter_op_num_threads = 1
    options.enable_cpu_mem_arena = False
    options.enable_mem_pattern = False
    options.add_session_config_entry("session.intra_op.allow_spinning", "0")
    options.add_session_config_entry("session.inter_op.allow_spinning", "0")
    return ort.InferenceSession(str(path), options, providers=["CPUExecutionProvider"])


def prefill(model_dir, prompt, threads):
    session = make_session(model_dir / "slow_prefill.onnx", threads)
    empty = np.empty(CACHE_SHAPE, dtype=np.float32)
    positions = np.arange(prompt.shape[-1], dtype=np.int64)
    inputs = {arg.name: empty for arg in session.get_inputs()[2:]}
    return session.run(None, {"in_0": prompt, "in_1": positions, **inputs})[2:]


def replay(session, reference, frames, shared, bucket, padding):
    position = reference[0].shape[2]
    cache = [ort.OrtValue.ortvalue_from_numpy(value) for value in reference]
    input_names = [v.name for v in session.get_inputs()][2:]
    output_names = [v.name for v in session.get_outputs()]
    logits, hidden, elapsed = [], [], []
    capacity = 0
    for row in frames:
        if position >= CONTEXT:
            raise ValueError("The Fish slow transformer does not allow eviction past its full context")
        if shared and position >= capacity:
            capacity = min(CONTEXT, (position // bucket + 1) * bucket)
            grown = []
            for state in cache:
                storage = np.full((1, KV_HEADS, capacity, HEAD_SIZE), padding, dtype=np.float32)
                storage[:, :, :position] = state.numpy()[:, :, :position]
                grown.append(ort.OrtValue.ortvalue_from_numpy(storage))
            cache = grown
        binding = session.io_binding()
        binding.bind_cpu_input("in_0", row)
        binding.bind_cpu_input("in_1", np.array([position], dtype=np.int64))
        for name, state in zip(input_names, cache, strict=True):
            binding.bind_ortvalue_input(name, state)
        for name in output_names[:2]:
            binding.bind_output(name, "cpu")
        for name, state in zip(output_names[2:], cache, strict=True):
            if shared:
                binding.bind_ortvalue_output(name, state)
            else:
                binding.bind_output(name, "cpu")
        start = time.perf_counter()
        session.run_with_iobinding(binding)
        elapsed.append(time.perf_counter() - start)
        outputs = binding.get_outputs()
        if shared:
            if [v.data_ptr() for v in outputs[2:]] != [v.data_ptr() for v in cache]:
                raise RuntimeError("The shared cache lost buffer aliasing")
            # Keep the original OrtValues, which own the Python backing arrays.
            # An I/O binding output wrapper aliases their data without owning it.
        else:
            cache = outputs[2:]
        logits.append(outputs[0].numpy())
        hidden.append(outputs[1].numpy())
        position += 1
    return np.concatenate(logits, axis=1), np.concatenate(hidden, axis=1), elapsed, cache


def evaluate(model_dir, variant_path, prompt_path, codes_path, threads, steps, bucket, passes):
    prompt = np.fromfile(prompt_path, dtype=">i8").astype(np.int64).reshape(1, 11, -1)
    codes = np.fromfile(codes_path, dtype=">i8").astype(np.int64).reshape(10, -1)
    if not 1 <= steps <= codes.shape[-1] or prompt.shape[-1] + steps > CONTEXT:
        raise ValueError("Invalid number of replay steps")
    if not (0 <= codes[0].min() <= codes[0].max() < 4096 and 0 <= codes[1:].min() <= codes[1:].max() < 1024):
        raise ValueError("Unexpected acoustic tokens")
    semantic = 151658 + codes[0]
    frames = [row.reshape(1, 11, 1).copy() for row in np.vstack((semantic, codes)).T[:steps]]
    cached = prefill(model_dir, prompt, threads)
    original = make_session(model_dir / "slow_decode.onnx", threads)
    variant = make_session(variant_path, threads)
    first_shared = None
    for repetition in range(passes):
        order = (False, True) if repetition % 2 == 0 else (True, False)
        results = {}
        for shared in order:
            started = time.perf_counter()
            logits, hidden, elapsed, kv = replay(variant if shared else original, cached, frames, shared, bucket,
                                                 -1024.0 if repetition % 2 else 1024.0)
            wall = time.perf_counter() - started
            length = prompt.shape[-1] + steps
            results[shared] = logits, hidden, [value.numpy()[:, :, :length].copy() for value in kv]
            name = "shared" if shared else "original"
            print(f"{name} pass {repetition + 1} first {elapsed[0] * 1000:.2f} ms, "
                  f"median {statistics.median(elapsed) * 1000:.2f} ms, total {sum(elapsed) * 1000:.2f} ms, "
                  f"including buffer setup and result access {wall * 1000:.2f} ms", flush=True)
        original_logits, original_hidden, original_kv = results[False]
        shared_logits, shared_hidden, shared_kv = results[True]
        if not all(np.isfinite(value).all() for value in (shared_logits, shared_hidden, *shared_kv)):
            raise RuntimeError("A shared-buffer result contains non-finite elements")
        if first_shared is None:
            first_shared = shared_logits, shared_hidden, shared_kv
        elif not all(np.array_equal(before, after) for before, after in zip(
            (first_shared[0], first_shared[1], *first_shared[2]), (shared_logits, shared_hidden, *shared_kv), strict=True
        )):
            raise RuntimeError("Changing padding or run order changed the shared-buffer result")
        semantic_slice = slice(151658, 155754)
        identical = ((original_logits[..., semantic_slice].argmax(axis=-1)) ==
                     (shared_logits[..., semantic_slice].argmax(axis=-1))).sum()
        delta = np.abs(original_logits - shared_logits)
        sampled_delta = max(np.max(delta[..., semantic_slice]), np.max(delta[..., 151647]))
        valid_delta = max(np.max(np.abs(a - b)) for a, b in zip(original_kv, shared_kv, strict=True))
        print(f"Max absolute deltas: all logits {delta.max():.7g}, sampled logits {sampled_delta:.7g}, "
              f"hidden {np.max(np.abs(original_hidden - shared_hidden)):.7g}, valid KV {valid_delta:.7g}; "
              f"semantic winners {identical}/{steps}; identical to first shared run {repetition > 0}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path, help="directory with the pinned Fish INT8 ONNX files")
    parser.add_argument("output", type=Path, help="new private output model path")
    parser.add_argument("--prompt", type=Path, help="private channel-major 11-row big-endian INT64 prompt")
    parser.add_argument("--codes", type=Path, help="private channel-major 10-row big-endian INT64 acoustic codes")
    parser.add_argument("--steps", type=int, default=24)
    parser.add_argument("--bucket", type=int, default=64)
    parser.add_argument("--threads", type=int, default=4)
    parser.add_argument("--passes", type=int, default=2)
    args = parser.parse_args()
    if bool(args.prompt) != bool(args.codes) or min(args.bucket, args.threads, args.passes) < 1:
        parser.error("Provide both prompt and codes for replay, with positive bucket size, threads, and passes")
    directory = args.model.resolve(strict=True)
    output = args.output.resolve()
    if output.parent == directory or output.exists():
        parser.error("Choose a new private output path outside the model directory")
    transform(directory, output)
    if args.prompt:
        evaluate(directory, output, args.prompt, args.codes, args.threads, args.steps, args.bucket, args.passes)


if __name__ == "__main__":
    main()
