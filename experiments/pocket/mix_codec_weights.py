"""Assemble experimental Pocket Mimi precision variants without requantizing weights."""

import argparse
import tempfile
from pathlib import Path

import numpy as np
from gguf import GGMLQuantizationType, GGUFReader, GGUFValueType, GGUFWriter


ENCODER = ("pocket_mimi.enc.", "pocket_mimi.etr.", "pocket_mimi.downsample.")
DECODER = ("pocket_mimi.dec.", "pocket_mimi.dtr.", "pocket_mimi.upsample.", "pocket_mimi.quant.")
TRANSPOSED_CONVOLUTIONS = {
    "pocket_mimi.dec.l2.w",
    "pocket_mimi.dec.l5.w",
    "pocket_mimi.dec.l8.w",
    "pocket_mimi.upsample.w",
}


def compatible_layout(low, high):
    if np.array_equal(low.shape, high.shape):
        return True
    if low.tensor_type != GGMLQuantizationType.Q8_0 or low.shape.size != 3 or high.shape.size != 3:
        return False
    kernel, channels, outputs = map(int, high.shape)
    if low.name in TRANSPOSED_CONVOLUTIONS:
        return tuple(low.shape) == (outputs, channels, kernel)
    if low.name.startswith(ENCODER + DECODER) and low.name.endswith(".w"):
        return tuple(low.shape) == (kernel * channels, 1, outputs)
    return False


def assemble(q8_file, bf16_file, mode, output):
    q8 = GGUFReader(q8_file)
    bf16 = GGUFReader(bf16_file)
    if q8.endianess != bf16.endianess or q8.alignment != bf16.alignment:
        raise ValueError("The source packs must use the same byte order and alignment")
    if q8.fields.keys() != bf16.fields.keys():
        raise ValueError("The source packs must have matching metadata keys")
    for key, q8_field in q8.fields.items():
        bf16_field = bf16.fields[key]
        if q8_field.types != bf16_field.types or q8_field.contents() != bf16_field.contents():
            raise ValueError(f"Different source metadata for {key}")

    q8_tensors = {tensor.name: tensor for tensor in q8.tensors}
    bf16_tensors = {tensor.name: tensor for tensor in bf16.tensors}
    if q8_tensors.keys() != bf16_tensors.keys():
        raise ValueError("The source packs must contain identical tensor names")
    selected = {}
    use_encoder = mode == "bf16-mimi-encoder"
    changed = 0
    for name, low in q8_tensors.items():
        high = bf16_tensors[name]
        if not compatible_layout(low, high) or high.tensor_type != GGMLQuantizationType.BF16:
            raise ValueError(f"Unexpected BF16 tensor shape or type for {name}")
        if low.tensor_type not in (GGMLQuantizationType.Q8_0, GGMLQuantizationType.BF16):
            raise ValueError(f"Unexpected Q8-pack tensor type for {name}")
        use_bf16 = name.startswith(ENCODER) if use_encoder else not name.startswith(DECODER)
        selected[name] = high if use_bf16 else low
        changed += selected[name].tensor_type != low.tensor_type

    if not changed:
        raise ValueError("The selected configuration does not replace any quantized tensors")
    if output.exists():
        raise FileExistsError(output)
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        path = Path(temp) / output.name
        arch = q8.fields["general.architecture"].contents()
        writer = GGUFWriter(path, arch, endianess=q8.endianess)
        for key, field in q8.fields.items():
            if key.startswith("GGUF.") or key == "general.architecture":
                continue
            if key == "general.alignment":
                writer.add_custom_alignment(int(field.contents()))
                continue
            value_type = field.types[0]
            subtype = field.types[1] if value_type == GGUFValueType.ARRAY else None
            writer.add_key_value(key, field.contents(), value_type, subtype)
        for name, tensor in selected.items():
            writer.add_tensor(name, tensor.data, raw_dtype=tensor.tensor_type, tensor_endianess=q8.endianess)
        try:
            writer.write_header_to_file()
            writer.write_kv_data_to_file()
            writer.write_tensors_to_file()
        finally:
            writer.close()

        mixed = GGUFReader(path)
        tensor = None
        try:
            for key, field in q8.fields.items():
                if field.contents() != mixed.fields[key].contents():
                    raise ValueError(f"Verification failed for metadata {key}")
            if {tensor.name for tensor in mixed.tensors} != selected.keys():
                raise ValueError("Verification failed for tensor names")
            for tensor in mixed.tensors:
                source = selected[tensor.name]
                if tensor.tensor_type != source.tensor_type or not np.array_equal(tensor.shape, source.shape):
                    raise ValueError(f"Verification failed for tensor shape or type {tensor.name}")
                if not np.array_equal(tensor.data, source.data):
                    raise ValueError(f"Verification failed for tensor contents {tensor.name}")
        finally:
            del tensor, mixed
        path.rename(output)
    return changed


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--q8", required=True, type=Path)
    parser.add_argument("--bf16", required=True, type=Path)
    parser.add_argument("--mode", required=True, choices=("bf16-mimi-encoder", "q8-mimi-decoder"))
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    changed = assemble(args.q8, args.bf16, args.mode, args.output)
    print(f"Wrote {args.output.stat().st_size:,} bytes with {changed} BF16 upgrades over Q8")


if __name__ == "__main__":
    main()
