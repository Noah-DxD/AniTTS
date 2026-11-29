"""Rebuild the machine-readable contracts directly from the six external-data ONNX graphs.

Host-only dependency: python -m pip install onnx==1.20.1
Usage: python tools/inspect_graphs.py /path/to/int8 docs/graph-contracts.json
"""

import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path

import onnx


def tensor(value):
    info = value.type.tensor_type
    shape = [d.dim_value if d.HasField("dim_value") else d.dim_param for d in info.shape.dim]
    return {"name": value.name, "dtype": onnx.TensorProto.DataType.Name(info.elem_type), "shape": shape}


def inspect(path):
    model = onnx.load(path, load_external_data=False)
    locations = {
        entry.value
        for tensor_data in model.graph.initializer
        for entry in tensor_data.external_data
        if entry.key == "location"
    }
    return {
        "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
        "ir_version": model.ir_version,
        "opsets": {op.domain or "ai.onnx": op.version for op in model.opset_import},
        "external_weights": sorted(locations),
        "inputs": [tensor(v) for v in model.graph.input],
        "outputs": [tensor(v) for v in model.graph.output],
        "operators": dict(sorted(Counter(n.op_type for n in model.graph.node).items())),
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    names = ["slow_prefill", "slow_decode", "fast_prefill", "fast_decode", "dac_encoder", "dac_decoder"]
    graphs = {name: inspect(args.model / (name + ".onnx")) for name in names}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(graphs, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
