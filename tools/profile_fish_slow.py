"""Summarize private ORT slow-decode traces without copying request data into reports."""

import argparse
import bisect
import collections
import json
import re
from pathlib import Path

import onnx


PROJECTION = re.compile(r"node_linear(?:_(\d+))?_(?:dq|mmi|cast|scales_mul|out_mul)")
SHARED_ATTENTION = re.compile(r"fish_shared_kv_attention_(\d+)")


def layer_lookup(path):
    model = onnx.load(path, load_external_data=False)
    nodes = list(model.graph.node)
    names = {node.name: i for i, node in enumerate(nodes)}
    producers = {output: i for i, node in enumerate(nodes) for output in node.output}
    anchors = [producers[nodes[names[f"node_linear{suffix}_dq"]].input[0]]
               for suffix in [""] + [f"_{i * 5}" for i in range(1, 29)]]
    if anchors != sorted(anchors):
        raise ValueError("Slow transformer blocks are not in the expected graph order")

    def layer_of(name):
        origin = name.split("/", 1)[0].removesuffix("_kernel_time")
        projection = PROJECTION.fullmatch(origin)
        if projection:
            return int(projection.group(1) or 0) // 5
        attention = SHARED_ATTENTION.fullmatch(origin)
        if attention:
            return int(attention.group(1))
        if origin in names:
            return bisect.bisect_right(anchors, names[origin]) - 1
        return None

    return layer_of


def summarize(trace_path, graph_path):
    layer_of = layer_lookup(graph_path)
    ops = collections.defaultdict(collections.Counter)
    layers = collections.defaultdict(collections.Counter)
    sessions = collections.Counter()
    providers = collections.Counter()
    largest = collections.Counter()
    with trace_path.open(encoding="utf-8") as source:
        for line in source:
            raw = line.strip().removesuffix(",")
            if raw in ("", "[", "]"):
                continue
            event = json.loads(raw)
            duration = event.get("dur", 0)
            name = event.get("name", "")
            if event.get("cat") == "Session":
                sessions[name] += duration
            if event.get("cat") != "Node" or not name.endswith("_kernel_time"):
                continue
            arguments = event.get("args", {})
            operation = arguments.get("op_name", "unknown")
            providers[arguments.get("provider", "unknown")] += 1
            ops[operation].update(calls=1, elapsed_us=duration,
                                  logical_output_bytes=int(arguments.get("output_size", 0)))
            layer = layer_of(name)
            label = "unattributed" if layer is None else "embedding" if layer < 0 else "head" if layer >= 28 else str(layer)
            layers[label][operation] += duration
            largest[name] += duration
    if not ops or not sessions.get("model_run"):
        raise ValueError("Missing ORT kernel or model-run events")
    return {
        "modelRunUs": sessions["model_run"],
        "sessionInitializationUs": sessions["session_initialization"],
        "providers": dict(providers),
        "operators": dict(sorted(ops.items(), key=lambda row: row[1]["elapsed_us"], reverse=True)),
        "layerOperatorUs": dict(layers),
        "topNodesUs": dict(largest.most_common(24)),
    }


def main():
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("trace", type=Path)
    args.add_argument("slow_decode_graph", type=Path)
    args.add_argument("--output", type=Path)
    options = args.parse_args()
    encoded = json.dumps(summarize(options.trace, options.slow_decode_graph), indent=2) + "\n"
    if options.output:
        options.output.write_text(encoded, encoding="utf-8")
    else:
        print(encoded, end="")


if __name__ == "__main__":
    main()
