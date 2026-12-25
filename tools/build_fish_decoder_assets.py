"""Build graph-only templates for the pinned Fish S1-mini incremental DAC."""

import argparse
import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import tempfile

import numpy as np
import onnx
from onnx import AttributeProto, TensorProto, helper, numpy_helper
from onnx.external_data_helper import set_external_data

from fish_dac_stateful import WINDOW, stateful_graph
from fish_dac_validation import GRAPH_SHA256, export_graphs
from fish_dac_vocoder import export_stateful_vocoder


DECODER = "dac_decoder.onnx"
WEIGHTS = "dac_decoder.onnx.data"
MODEL_REVISION = "d4190d8a5741586f4e4253ff358e8d5e90c33bb5"
WEIGHTS_SHA256 = "7341235f053e84284ecd7902eb643dd45eefe17d04fb69af92bb184b2b6a579a"
BIAS = "codec.decoder.model.6.conv.bias"
FLOAT_CONSTANTS = {
    "val_184": 1.0,
    "val_205": 1e-5,
    "val_312": 0.35355338,
    "val_316": 0.0,
    "val_317": np.finfo(np.float32).min,
    "val_1272": 1.4142135,
    "val_1277": 0.5,
    "val_1325": 2.0,
}


def sha256_file(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def cap_attention(model, cache):
    graph = model.graph
    names = {present: axis for _, present, axis, _ in cache}
    for node in graph.node:
        for field in (node.input, node.output):
            for index, name in enumerate(field):
                if name in names:
                    field[index] = name + "_joined"
    for name, value in (
        ("kv_last_start", -WINDOW), ("kv_last_end", np.iinfo(np.int64).max),
        ("kv_key_axis", 3), ("kv_value_axis", 2),
    ):
        graph.initializer.append(numpy_helper.from_array(np.array([value], dtype=np.int64), name))
    for value in graph.output:
        if value.name not in names:
            continue
        axis = names[value.name]
        value.type.tensor_type.shape.dim[axis].dim_param = "retained_frames"
        axis_name = "kv_key_axis" if axis == 3 else "kv_value_axis"
        graph.node.append(helper.make_node("Slice",
            [value.name + "_joined", "kv_last_start", "kv_last_end", axis_name], [value.name]))


def bias_range(original, bias):
    message = bias.SerializeToString(deterministic=True)
    if bias.dims != [1] or bias.data_type != TensorProto.FLOAT or len(bias.raw_data) != 4:
        raise ValueError("Unexpected inline final-convolution bias layout")
    # TensorProto field 9 (raw_data) has tag 0x4a and a 4-byte length prefix here.
    field = b"J" + bias.raw_data
    if original.count(message) != 1 or message.count(field) != 1:
        raise ValueError("Could not uniquely locate the inline bias in the pinned source graph")
    return original.index(message) + message.index(field) + 2, 4


def external_fields(tensor):
    return {entry.key: entry.value for entry in tensor.external_data}


def audit_metadata(model, expected_external, file_sizes):
    graph = model.graph
    if graph.sparse_initializer or model.functions or model.training_info:
        raise ValueError("Unexpected embedded ONNX data structure")
    tensor_attr = {
        AttributeProto.TENSOR, AttributeProto.TENSORS, AttributeProto.SPARSE_TENSOR,
        AttributeProto.SPARSE_TENSORS, AttributeProto.GRAPH, AttributeProto.GRAPHS,
    }
    if any(attribute.type in tensor_attr for node in graph.node for attribute in node.attribute):
        raise ValueError("Unexpected inline tensor or subgraph attribute")
    for tensor in graph.initializer:
        if tensor.data_location == TensorProto.EXTERNAL:
            fields = external_fields(tensor)
            if fields != expected_external.get(tensor.name):
                raise ValueError(f"Unexpected external data for {tensor.name}")
            if any(field.name.endswith("_data") and field.name != "external_data"
                   for field, _ in tensor.ListFields()):
                raise ValueError(f"Unexpected inline bytes for external tensor {tensor.name}")
            start = int(fields["offset"])
            length = int(fields["length"])
            if start < 0 or length <= 0 or start + length > file_sizes[fields["location"]]:
                raise ValueError(f"External range is outside the pinned file for {tensor.name}")
        elif tensor.data_type == TensorProto.FLOAT and tensor.name in FLOAT_CONSTANTS:
            value = numpy_helper.to_array(tensor)
            if value.size != 1 or value.item() != float(np.float32(FLOAT_CONSTANTS[tensor.name])):
                raise ValueError(f"Unexpected scalar graph constant {tensor.name}")
        elif (tensor.data_type != TensorProto.INT64 or numpy_helper.to_array(tensor).size > 64):
            raise ValueError(f"Unexpected inline initializer {tensor.name}")


def build(model_dir, output, verify):
    original = (model_dir / DECODER).read_bytes()
    weights = model_dir / WEIGHTS
    if hashlib.sha256(original).hexdigest() != GRAPH_SHA256 or sha256_file(weights) != WEIGHTS_SHA256:
        raise ValueError("Use the pinned Fish S1-mini DAC model and sidecar")
    source = onnx.load_from_string(original)
    bias = next(t for t in source.graph.initializer if t.name == BIAS)
    offset, length = bias_range(original, bias)
    expected_external = {t.name: external_fields(t) for t in source.graph.initializer
                         if t.data_location == TensorProto.EXTERNAL}
    expected_external[BIAS] = {"location": DECODER, "offset": str(offset), "length": str(length)}
    file_sizes = {DECODER: len(original), WEIGHTS: weights.stat().st_size}

    files = []
    assets = {}
    with tempfile.TemporaryDirectory(dir=model_dir.parent) as temp:
        staging = Path(temp) / "graphs"
        export_graphs(model_dir, staging, None)
        try:
            os.link(weights, staging / WEIGHTS)
        except OSError:
            shutil.copyfile(weights, staging / WEIGHTS)
        try:
            os.link(model_dir / DECODER, staging / DECODER)
        except OSError:
            shutil.copyfile(model_dir / DECODER, staging / DECODER)
        head_path, tail_path = staging / "head-kv.onnx", staging / "vocoder-state.onnx"
        cache = stateful_graph(staging / "head.onnx", head_path)
        export_stateful_vocoder(staging / "tail.onnx", tail_path)
        head = onnx.load(head_path, load_external_data=False)
        tail = onnx.load(tail_path, load_external_data=False)
        cap_attention(head, cache)
        final_bias = next(t for t in tail.graph.initializer if t.name == BIAS)
        set_external_data(final_bias, **expected_external[BIAS])
        final_bias.ClearField("raw_data")
        for path, model in ((head_path, head), (tail_path, tail)):
            audit_metadata(model, expected_external, file_sizes)
            # Upstream export traces include the builder's home directory.
            for node in model.graph.node:
                for prop in node.metadata_props:
                    if prop.key == "pkg.torch.onnx.stack_trace":
                        prop.value = re.sub(r"/home/[^/\s]+/", "/work/build/", prop.value)
            data = model.SerializeToString(deterministic=True)
            path.write_bytes(data)
            onnx.checker.check_model(path)
            name = path.with_suffix(".pb").name
            checksum = hashlib.sha256(data).hexdigest()
            files.append({"name": path.name, "asset": name, "bytes": len(data), "sha256": checksum})
            assets[name] = data
            print(f"{name} {len(data)} bytes SHA-256 {checksum}")
    manifest = json.dumps({"revision": MODEL_REVISION, "files": files}, indent=2) + "\n"
    assets["manifest.json"] = manifest.encode("utf-8")
    if not verify:
        output.mkdir(parents=True, exist_ok=True)
        if any((output / name).exists() for name in assets):
            raise FileExistsError("Use a new asset directory or pass --verify")
    for name, data in assets.items():
        asset = output / name
        if verify:
            if data != asset.read_bytes():
                raise ValueError(f"Graph template does not match regeneration: {asset}")
        else:
            with asset.open("xb") as stream:
                stream.write(data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model_dir", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--verify", action="store_true", help="compare regenerated data against existing assets")
    args = parser.parse_args()
    build(args.model_dir.resolve(strict=True), args.output.resolve(), args.verify)


if __name__ == "__main__":
    main()
