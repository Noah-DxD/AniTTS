"""Export connected fixed Fish regions and local real-code fixtures for provider tests."""

import argparse
import os
from pathlib import Path
import shutil
import sys
import tempfile

import numpy as np
import onnx
import onnxruntime as ort

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
from fish_dac_stateful import load_codes
from fish_dac_vocoder import cpu_options


LATENT = "transpose_43"
ENTRY = "view_110"
OVERLAP = ("convolution_4",)
REGIONS = {
    "overlap": ("slice_24", OVERLAP),
    "residual": ("add_3242", OVERLAP + ("conv1d_25",)),
    "waveform": ("tanh", OVERLAP + (
        "conv1d_25", "conv1d_27", "conv1d_29", "convolution_5",
        "conv1d_31", "conv1d_33", "conv1d_35", "conv1d_37",
    )),
}


def graph_info(model):
    return {entry.name: entry for entry in
            [*model.graph.input, *model.graph.output, *model.graph.value_info]}


def open_cpu(path, threads):
    return ort.InferenceSession(str(path), cpu_options(threads), providers=["CPUExecutionProvider"])


def save_region(model, weights, output, region, last, layers):
    inputs = [ENTRY, *(f"past_{name}" for name in layers)]
    outputs = [last, *(f"present_{name}" for name in layers)]
    selected = onnx.utils.Extractor(model).extract_model(inputs, outputs)
    if len(selected.graph.node) < 2:
        raise ValueError(f"{region} must contain a connected graph region")
    onnx.external_data_helper.load_external_data_for_model(selected, str(weights))
    path = output / f"{region}.onnx"
    onnx.save(selected, path)
    onnx.checker.check_model(path)
    return path, inputs, outputs


def capture(model, fixed, codes, output, threads):
    shapes = graph_info(model)
    frames = shapes[LATENT].type.tensor_type.shape.dim[2].dim_value
    if frames < 1:
        raise ValueError("The vocoder requires a positive static frame count")
    if codes.shape[2] < frames * 2:
        raise ValueError("The real-code fixture must contain at least two full chunks")
    head = open_cpu(fixed / "head.onnx", threads)
    latents, = head.run(None, {"indices": codes[:, :, :frames * 2]})
    del head

    original_outputs = {entry.name for entry in model.graph.output}
    taps = {ENTRY, *(last for last, _ in REGIONS.values())}
    with tempfile.TemporaryDirectory(dir=output) as temp:
        scratch = Path(temp)
        weight_file = "dac_decoder.onnx.data"
        try:
            os.link(fixed / weight_file, scratch / weight_file)
        except OSError:
            shutil.copyfile(fixed / weight_file, scratch / weight_file)
        original = onnx.ModelProto()
        original.CopyFrom(model)
        for name in sorted(taps - original_outputs):
            original.graph.output.append(shapes[name])
        tapped = scratch / "tapped.onnx"
        onnx.save(original, tapped)
        vocoder = open_cpu(tapped, threads)
        state = {arg.name: np.zeros(arg.shape, dtype=np.float32) for arg in vocoder.get_inputs()
                 if arg.name.startswith("past_")}
        outputs = [arg.name for arg in vocoder.get_outputs()]
        for index in range(2):
            chunk = np.ascontiguousarray(latents[:, :, index * frames:(index + 1) * frames])
            captured = dict(zip(outputs, vocoder.run(outputs, {LATENT: chunk, **state}), strict=True))
            yield index, captured[ENTRY], state, captured
            state = {name: captured["present_" + name[5:]] for name in state}
        del vocoder


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("fixed", type=Path, help="directory built with fish_dac_vocoder.py --fixed-frames")
    parser.add_argument("codes", type=Path, help="private int64 Fish acoustic-code fixture")
    parser.add_argument("output", type=Path, help="new private directory for weights and activation files")
    parser.add_argument("--threads", type=int, default=4)
    args = parser.parse_args()
    if args.threads < 1:
        parser.error("--threads must be positive")

    codes, _ = load_codes(args.codes.resolve(strict=True))
    fixed = args.fixed.resolve(strict=True)
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    model = onnx.shape_inference.infer_shapes(onnx.load(fixed / "vocoder-state.onnx", load_external_data=False))
    regions = {name: save_region(model, fixed, output, name, last, layers)
               for name, (last, layers) in REGIONS.items()}
    for index, excitation, state, captured in capture(model, fixed, codes, output, args.threads):
        for name, (path, inputs, outputs) in regions.items():
            fixture = output / f"{name}-{index}"
            fixture.mkdir()
            measured = open_cpu(path, args.threads)
            source = {ENTRY: excitation, **state}
            actual = measured.run(outputs, {value: source[value] for value in inputs})
            errors = np.asarray([np.max(np.abs(captured[value] - result))
                                 for value, result in zip(outputs, actual, strict=True)])
            error = float(np.max(errors))
            if not np.isfinite(errors).all() or error > 2e-6:
                raise ValueError(f"{name} chunk {index}: exported graph differed by {error}")
            for value in inputs:
                source[value].astype("<f4", copy=False).tofile(fixture / f"{value}.raw")
            for value in outputs:
                captured[value].astype("<f4", copy=False).tofile(fixture / f"expected-{value}.raw")
            print(f"{name} chunk {index}: {path.stat().st_size} bytes, "
                  f"{np.count_nonzero(np.concatenate([source[value].ravel() for value in inputs[1:]]))} "
                  f"nonzero states, max export delta {error:.8g}")


if __name__ == "__main__":
    main()
