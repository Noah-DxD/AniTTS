"""Package the shared Fish graph as source byte ranges and data-free protobuf fields."""

import argparse
import base64
import hashlib
import json
from pathlib import Path

import onnx
from onnx import TensorProto, numpy_helper

from fish_slow_kv import CONTEXT, HEAD_SIZE, HEADS, KV_HEADS, PREFIX


SOURCE_NAME = "slow_decode.onnx"
TARGET_NAME = "slow_decode_shared.onnx"


def varint(data, position):
    value = 0
    for shift in range(0, 70, 7):
        item = data[position]
        position += 1
        value |= (item & 127) << shift
        if item < 128:
            return value, position
    raise ValueError("Invalid protobuf integer")


def fields(data, begin=0, end=None):
    end = len(data) if end is None else end
    while begin < end:
        number, payload = varint(data, begin)
        wire = number & 7
        if wire == 2:
            length, payload = varint(data, payload)
            finish = payload + length
        elif wire == 0:
            _, finish = varint(data, payload)
        elif wire in (1, 5):
            finish = payload + (8 if wire == 1 else 4)
        else:
            raise ValueError("Unsupported protobuf wire type")
        if finish > end:
            raise ValueError("Truncated protobuf field")
        yield number >> 3, begin, payload, finish
        begin = finish


def audit_graph_literal(number, payload, original_values):
    if number == 1:
        node = onnx.NodeProto.FromString(payload)
        if node.op_type == "GroupQueryAttention":
            valid = (node.name.startswith(PREFIX + "attention_") and node.domain == "com.microsoft"
                     and all(attr.type in (onnx.AttributeProto.INT, onnx.AttributeProto.FLOAT) for attr in node.attribute))
        else:
            valid = (node.op_type in {"Cast", "Squeeze", "Add", "Reshape"} and not node.domain
                     and all(name.startswith(PREFIX) for name in node.output)
                     and all(attr.type == onnx.AttributeProto.INT for attr in node.attribute))
    elif number == 2:
        valid = payload == b"Fish S1 mini slow decode with shared CPU KV buffers"
    elif number == 5:
        initializer = onnx.TensorProto.FromString(payload)
        expected = {
            PREFIX + "axes": [0], PREFIX + "one": 1,
            PREFIX + f"q_shape{HEADS}": [1, 1, HEADS * HEAD_SIZE],
            PREFIX + f"k_shape{KV_HEADS}": [1, 1, KV_HEADS * HEAD_SIZE],
            PREFIX + f"v_shape{KV_HEADS}": [1, 1, KV_HEADS * HEAD_SIZE],
        }
        valid = (initializer.name in expected and not initializer.external_data
                 and initializer.data_type in (TensorProto.INT64, TensorProto.INT32)
                 and numpy_helper.to_array(initializer).tolist() == expected[initializer.name])
    elif number in (11, 12):
        value = onnx.ValueInfoProto.FromString(payload)
        previous = original_values[value.name]
        patched = onnx.ValueInfoProto()
        patched.CopyFrom(previous)
        patched.type.tensor_type.shape.dim[2].dim_param = "capacity"
        valid = value == patched
    else:
        valid = False
    if not valid:
        raise ValueError(f"Unexpected inline Fish graph field {number}")


def package(original, variant, spec, revision):
    original_model = onnx.load_model_from_string(original)
    original_values = {value.name: value for value in (*original_model.graph.input, *original_model.graph.output)}
    original_fields = list(fields(original))
    graph_begin, graph_end = next((payload, end) for number, _, payload, end in original_fields if number == 7)
    source_fields = {original[start:end]: (start, end - start) for _, start, _, end in original_fields}
    source_graph = {original[start:end]: (start, end - start)
                    for _, start, _, end in fields(original, graph_begin, graph_end)}
    instructions = []

    def copy(start, length):
        if instructions and isinstance(last := instructions[-1], list) and last[0] + last[1] == start:
            last[1] += length
        else:
            instructions.append([start, length])

    def inline(data):
        if instructions and isinstance(instructions[-1], bytes):
            instructions[-1] += data
        else:
            instructions.append(data)

    for number, start, payload, end in fields(variant):
        raw = variant[start:end]
        if raw in source_fields:
            copy(*source_fields[raw])
        elif number == 7:
            inline(variant[start:payload])
            for sub, sub_start, sub_payload, sub_end in fields(variant, payload, end):
                value = variant[sub_start:sub_end]
                if value in source_graph:
                    copy(*source_graph[value])
                else:
                    audit_graph_literal(sub, variant[sub_payload:sub_end], original_values)
                    inline(value)
        elif number == 8 and onnx.OperatorSetIdProto.FromString(variant[payload:end]) == onnx.helper.make_opsetid("com.microsoft", 1):
            inline(raw)
        elif number == 14:
            value = onnx.StringStringEntryProto.FromString(variant[payload:end])
            if value.key != "source_graph_sha256" or value.value != spec["sha256"]:
                raise ValueError("Unexpected shared Fish model metadata")
            inline(raw)
        else:
            raise ValueError(f"Unexpected inline Fish model field {number}")

    rebuilt = b"".join(original[item[0]:item[0] + item[1]] if isinstance(item, list) else item
                       for item in instructions)
    literal_bytes = sum(len(item) for item in instructions if isinstance(item, bytes))
    if rebuilt != variant or literal_bytes > 64 * 1024:
        raise ValueError("Unexpected shared Fish patch payload")
    layout = [item if isinstance(item, list) else base64.b64encode(item).decode("ascii") for item in instructions]
    print(f"{len(instructions)} shared graph assembly ranges, {literal_bytes} audited literal bytes")
    return {
        "revision": revision,
        "sourceGraph": spec,
        "graph": {"name": TARGET_NAME, "bytes": len(variant), "sha256": hashlib.sha256(variant).hexdigest()},
        "context": CONTEXT,
        "assembly": layout,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model_dir", type=Path)
    parser.add_argument("variant", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--verify", action="store_true")
    args = parser.parse_args()
    assets = Path(__file__).resolve().parents[1] / "app/src/main/assets"
    manifest = json.loads((assets / "model-int8.json").read_text(encoding="utf-8"))
    spec, = (file for file in manifest["files"] if file["name"] == SOURCE_NAME)
    original = (args.model_dir / SOURCE_NAME).read_bytes()
    if hashlib.sha256(original).hexdigest() != spec["sha256"]:
        raise ValueError("Unrecognized Fish slow-decode graph")
    metadata = package(original, args.variant.read_bytes(), spec, manifest["revision"])
    assembly = metadata.pop("assembly")
    header = json.dumps(metadata, indent=2).removesuffix("\n}")
    body = ",\n".join("    " + json.dumps(item, separators=(",", ":")) for item in assembly)
    encoded = (header + ',\n  "assembly": [\n' + body + "\n  ]\n}\n").encode("utf-8")
    if args.verify:
        if args.output.read_bytes() != encoded:
            raise ValueError("Packaged shared Fish graph metadata differs")
    else:
        with args.output.open("xb") as output:
            output.write(encoded)


if __name__ == "__main__":
    main()
