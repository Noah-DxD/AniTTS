"""Profile CPU execution of the pinned Fish stateful vocoder with private acoustic codes."""

import argparse
from collections import defaultdict
import gc
import json
import os
from pathlib import Path
import shutil
import statistics
import time

import numpy as np
import onnx
import onnxruntime as ort
from onnx import numpy_helper

from fish_dac_stateful import WINDOW, load_codes, pcm16, save_pcm
from fish_dac_validation import CONDITIONED_LATENTS, SAMPLES_PER_FRAME
from fish_dac_vocoder import cpu_options


PROVIDERS = ["CPUExecutionProvider"]


def square_candidate(original, output):
    model = onnx.load(original, load_external_data=False)
    graph = model.graph
    operators = {name: node.op_type for node in graph.node for name in node.output}
    constants = {i.name: i for i in graph.initializer}
    squares = [node for node in graph.node if node.op_type == "Pow"]
    if len(squares) != 29:
        raise ValueError(f"Expected 29 Snake squares, found {len(squares)}")
    for node in squares:
        bases, exponent = node.input
        scale = numpy_helper.to_array(constants[exponent])
        if operators.get(bases) != "Sin" or scale.size != 1 or scale.item() != 2.0:
            raise ValueError(f"Unexpected Snake square: {node.name}")
        node.op_type = "Mul"
        node.input[1] = bases
    for location in {
        field.value for tensor in graph.initializer for field in tensor.external_data if field.key == "location"
    }:
        if Path(location).name != location:
            raise ValueError("Expected external data beside the original graph")
        try:
            os.link(original.parent / location, output.parent / location)
        except OSError:
            shutil.copyfile(original.parent / location, output.parent / location)
    onnx.save(model, output)
    onnx.checker.check_model(output)


def open_vocoder(graph, options):
    return ort.InferenceSession(str(graph), options, providers=PROVIDERS)


def replay(session, latents, checkpoints):
    inputs = session.get_inputs()[1:]
    output_names = [o.name for o in session.get_outputs()]
    state = {i.name: np.zeros(i.shape, dtype=np.float32) for i in inputs}
    names = {name: name.replace("present_", "past_", 1) for name in output_names[1:]}
    if len(state) != 20 or set(names.values()) != state.keys() or output_names[0] != "tanh":
        raise ValueError("Unexpected vocoder input/output contract")
    timestamps = []
    waveform = []
    start = 0
    for end in checkpoints:
        feed = {
            CONDITIONED_LATENTS: np.ascontiguousarray(latents[:, :, start:end]),
            **state,
        }
        began = time.perf_counter()
        samples, *new_states = session.run(None, feed)
        timestamps.append((time.perf_counter() - began) * 1000)
        state = dict(zip(names.values(), new_states, strict=True))
        if samples.size != (end - start) * SAMPLES_PER_FRAME or not np.isfinite(samples).all():
            raise ValueError("Invalid vocoder waveform")
        waveform.append(samples.reshape(-1))
        start = end
    return np.concatenate(waveform), timestamps


def trace_totals(trace_file):
    operators = defaultdict(lambda: {"calls": 0, "ms": 0.0})
    providers = set()
    session_ms = 0.0
    for row in json.loads(trace_file.read_text(encoding="utf-8")):
        if row.get("name") == "model_run":
            session_ms += row["dur"] / 1000
        if row.get("cat") == "Node" and row.get("name", "").endswith("_kernel_time"):
            info = row.get("args", {})
            operator = operators[info.get("op_name", "unknown")]
            operator["calls"] += 1
            operator["ms"] += row["dur"] / 1000
            providers.add(info.get("provider", "unknown"))
    if providers != set(PROVIDERS):
        raise ValueError(f"Unexpected profiled providers: {providers}")
    return {"graphMs": session_ms, "providers": sorted(providers),
            "operators": dict(sorted(operators.items(), key=lambda item: -item[1]["ms"]))}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("graphs", type=Path, help="directory with the pinned vocoder-state.onnx and external data")
    parser.add_argument("codes", type=Path, help="existing private integer NPY of acoustic codes")
    parser.add_argument("output", type=Path, help="new, private working directory")
    parser.add_argument("--threads", type=int, default=4)
    parser.add_argument("--passes", type=int, default=3)
    parser.add_argument("--arena", action="store_true", help="screen the original graph with the CPU arena as a separate arm")
    args = parser.parse_args()
    if args.threads < 1 or args.passes < 2:
        parser.error("Use at least one thread and two measured passes")
    graphs, output = args.graphs.resolve(), args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    codes, checkpoints = load_codes(args.codes)
    head = ort.InferenceSession(str(graphs / "head-kv.onnx"), cpu_options(args.threads), providers=PROVIDERS)
    inputs = {i.name: np.zeros([0 if dim == "past_frames" else dim for dim in i.shape], dtype=np.float32)
              for i in head.get_inputs() if i.name.startswith("past_")}
    count = codes.shape[-1]
    query = np.arange(count, dtype=np.int64)
    window = (query[:, None] >= query[None, :]) & (query[:, None] - query[None, :] < WINDOW)
    latents, = head.run([CONDITIONED_LATENTS], {
        "indices": codes, "positions": query, "causal_window": window[None, None, :, :], **inputs,
    })
    del head
    gc.collect()

    original = graphs / "vocoder-state.onnx"
    square = output / "vocoder-square.onnx"
    square_candidate(original, square)
    arms = [("original", original, False), ("snake-square", square, False)]
    if args.arena:
        arms.append(("cpu-arena", original, True))
    summaries = {}
    sessions = {}
    for name, graph, arena in arms:
        options = cpu_options(args.threads)
        options.enable_cpu_mem_arena = arena
        begin = time.perf_counter()
        sessions[name] = open_vocoder(graph, options)
        summaries[name] = {"sessionOpenMs": (time.perf_counter() - begin) * 1000, "passes": []}
    waveforms = {}
    for index in range(-1, args.passes):
        for name, _, _ in arms[::1 if index % 2 == 0 else -1]:
            audio, times = replay(sessions[name], latents, checkpoints)
            if index >= 0:
                cached = waveforms.setdefault(name, audio)
                if not np.array_equal(cached, audio):
                    raise ValueError(f"Unstable output across passes for {name}")
                summaries[name]["passes"].append(times)
    sessions.clear()
    gc.collect()

    baseline = waveforms["original"]
    baseline_pcm = pcm16(baseline)
    for name, graph, arena in arms:
        report = summaries[name]
        report["firstMs"] = statistics.median(times[0] for times in report["passes"])
        report["totalMs"] = statistics.median(map(sum, report["passes"]))
        report["worstTotalMs"] = max(map(sum, report["passes"]))
        audio = waveforms[name]
        pcm = pcm16(audio)
        difference = np.abs(baseline_pcm - pcm)
        report["maxPcm16Delta"] = int(difference.max())
        report["changedPcm16Samples"] = int(np.count_nonzero(difference))
        report["maxFloatDelta"] = float(np.max(np.abs(audio - baseline)))
        save_pcm(output / f"{name}.wav", pcm)
        options = cpu_options(args.threads)
        options.enable_cpu_mem_arena = arena
        options.enable_profiling = True
        options.profile_file_prefix = str(output / f"profile-{name}")
        session = open_vocoder(graph, options)
        replay(session, latents, checkpoints)
        report["trace"] = trace_totals(Path(session.end_profiling()))
        del session
        print(f"{name}: first {report['firstMs']:.2f} ms, total {report['totalMs']:.2f} ms, "
              f"worst {report['worstTotalMs']:.2f} ms, max PCM16 delta {report['maxPcm16Delta']}", flush=True)
    result = {"runtime": ort.__version__, "threads": args.threads, "frames": count,
              "checkpoints": checkpoints, "samples": int(baseline.size), "arms": summaries}
    (output / "summary.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
