"""Derive a Fish slow-decode projection patch from the pinned local INT8 pack."""

import argparse
import base64
import hashlib
import io
import json
from pathlib import Path

import onnx


START = 151616
END = 155776
GRAPH = "slow_decode.onnx"
WEIGHTS = "slow_decode.onnx.data"
OUTPUT_GRAPH = "slow_decode_compact.onnx"
OUTPUT_WEIGHTS = "slow_decode_compact.onnx.data"


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def varint(value):
    encoded = bytearray()
    while value >= 128:
        encoded.append((value & 127) | 128)
        value >>= 7
    encoded.append(value)
    return bytes(encoded)


def field(number, data):
    return varint(number << 3 | 2) + varint(len(data)) + data


def unique_offset(source, target):
    offset = source.find(target)
    if offset < 0 or source.find(target, offset + 1) >= 0:
        raise ValueError("Pinned protobuf field could not be located uniquely")
    return offset


def graph_patch(graph):
    model = onnx.load_model_from_string(graph)
    payload = model.graph.SerializeToString()
    enclosing = field(7, payload)
    payload_start = unique_offset(graph, enclosing) + len(enclosing) - len(payload)
    projection = next(node for node in model.graph.node if node.name == "node_linear_140_mmi")
    if projection.op_type != "MatMulInteger" or projection.output[0] != "linear_140_mmi":
        raise ValueError("Unexpected Fish logits projection")
    weight = next(tensor for tensor in model.graph.initializer if tensor.name == projection.input[1])
    if (weight.data_type != onnx.TensorProto.INT8 or tuple(weight.dims) != (1024, END)
            or weight.data_location != onnx.TensorProto.EXTERNAL or weight.raw_data):
        raise ValueError("Expected the pinned external INT8 matrix")
    location = {item.key: item.value for item in weight.external_data}
    if location["location"] != WEIGHTS or int(location["length"]) != 1024 * END:
        raise ValueError("Unexpected external matrix record")

    old_weight = field(5, weight.SerializeToString())
    width = END - START
    weight.dims[1] = width
    del weight.external_data[:]
    for key, value in (("location", OUTPUT_WEIGHTS), ("offset", "0"), ("length", str(1024 * width))):
        record = weight.external_data.add()
        record.key = key
        record.value = value
    new_weight = field(5, weight.SerializeToString())

    logits = next(item for item in model.graph.output if item.name == "linear_140")
    old_logits = field(12, logits.SerializeToString())
    if [dim.dim_value for dim in logits.type.tensor_type.shape.dim] != [1, 1, END]:
        raise ValueError("Unexpected Fish output dimensions")
    logits.type.tensor_type.shape.dim[2].dim_value = width
    new_logits = field(12, logits.SerializeToString())

    new_body_length = len(payload) + len(new_weight) - len(old_weight) + len(new_logits) - len(old_logits)
    old_length = varint(len(payload))
    edits = [(payload_start - len(old_length), old_length, varint(new_body_length)),
             (payload_start + unique_offset(payload, old_weight), old_weight, new_weight),
             (payload_start + unique_offset(payload, old_logits), old_logits, new_logits)]
    patched = graph
    for offset, old, new in reversed(edits):
        if patched[offset:offset + len(old)] != old:
            raise ValueError("Source fields overlap or are out of order")
        patched = patched[:offset] + new + patched[offset + len(old):]
    if onnx.load_model_from_string(patched) != model:
        raise ValueError("Patch changed an unrelated model field")
    return edits, patched, int(location["offset"]), width


def extract_weights(path, source_offset, width):
    output = io.BytesIO()
    with path.open("rb") as source:
        for row in range(1024):
            source.seek(source_offset + row * END + START)
            weights = source.read(width)
            if len(weights) != width:
                raise ValueError("Incomplete Fish projection row")
            output.write(weights)
    return output.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path)
    parser.add_argument("manifest", type=Path)
    parser.add_argument("--fixture-dir", type=Path, help="private output directory for an ORT comparison")
    parser.add_argument("--verify", action="store_true", help="compare the existing metadata asset")
    args = parser.parse_args()
    installed = json.loads((Path(__file__).resolve().parents[1] / "app/src/main/assets/model-int8.json").read_text())
    files = {item["name"]: item for item in installed["files"]}
    original = (args.model / GRAPH).read_bytes()
    if sha256(original) != files[GRAPH]["sha256"]:
        raise ValueError("Unrecognized Fish slow-decode graph")
    weight_path = args.model / WEIGHTS
    if weight_path.stat().st_size != files[WEIGHTS]["bytes"]:
        raise ValueError("Incomplete Fish slow-decode external data")
    edits, patched, row_offset, width = graph_patch(original)
    weights = extract_weights(weight_path, row_offset, width)
    manifest = {
        "revision": installed["revision"],
        "graph": {"name": OUTPUT_GRAPH, "bytes": len(patched), "sha256": sha256(patched)},
        "weights": {"name": OUTPUT_WEIGHTS, "bytes": len(weights), "sha256": sha256(weights)},
        "sourceGraph": files[GRAPH],
        "sourceWeights": WEIGHTS,
        "weightOffset": row_offset,
        "rowStride": END,
        "firstColumn": START,
        "columns": width,
        "rows": 1024,
        "edits": [{"offset": offset, "bytes": len(old), "insert": base64.b64encode(new).decode("ascii")}
                  for offset, old, new in edits],
    }
    encoded = (json.dumps(manifest, indent=2) + "\n").encode("utf-8")
    if args.verify:
        if args.manifest.read_bytes() != encoded:
            raise ValueError("Packaged Fish projection manifest differs from the pinned conversion")
    elif args.manifest.exists():
        raise FileExistsError("Use a new manifest path or pass --verify")
    else:
        args.manifest.parent.mkdir(parents=True, exist_ok=True)
        args.manifest.write_bytes(encoded)
    if args.fixture_dir:
        args.fixture_dir.mkdir(parents=True, exist_ok=False)
        (args.fixture_dir / OUTPUT_GRAPH).write_bytes(patched)
        (args.fixture_dir / OUTPUT_WEIGHTS).write_bytes(weights)
    print(f"{END} to {width} logits, {len(weights)} locally reconstructed bytes, {len(encoded)} metadata bytes")


if __name__ == "__main__":
    main()
