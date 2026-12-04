"""Screen the first fast decoder QKV projection with real acoustic tokens."""

import argparse
from pathlib import Path

import numpy as np
import onnx
from onnx import helper, numpy_helper

from fish_regions import open_cpu
from fish_dac_stateful import load_codes

ACTIVATION = "mul_2"
OUTPUT = "linear"


def extract(model, directory, source, target):
    part = onnx.utils.Extractor(model).extract_model([source], [target])
    onnx.external_data_helper.load_external_data_for_model(part, str(directory))
    return part


def uint8_parameters(values):
    low = min(float(np.min(values)), 0.0)
    span = max(float(np.max(values)), 0.0) - low
    if not np.isfinite(span) or span <= 0:
        raise ValueError("Calibration range must be finite and nonempty")
    scale = np.float32(span / 255)
    zero = np.uint8(np.clip(np.rint(-low / scale), 0, 255))
    return scale, zero


def static_qdq(projection, activations, outputs):
    initializers = {item.name: numpy_helper.to_array(item) for item in projection.graph.initializer}
    weight = initializers["val_35_quantized"]
    zero = initializers["val_35_zero_point"]
    if weight.shape != (1024, 2048) or weight.dtype != np.int8 or zero.dtype != np.int8:
        raise ValueError("Unexpected pinned projection weights")
    scales = {}
    for label, values in (("x", activations), ("y", outputs)):
        scales[label + "_scale"], scales[label + "_zero"] = uint8_parameters(values)
    # Move signed weights and their zero point together into the unsigned range.
    params = {**scales, "w_quantized": (weight.astype(np.int16) + 128).astype(np.uint8),
              "w_zero": (zero.astype(np.int16) + 128).astype(np.uint8),
              "w_scale": initializers["val_35_scale"]}
    graph = helper.make_graph([
        helper.make_node("QuantizeLinear", [ACTIVATION, "x_scale", "x_zero"], ["x_quantized"]),
        helper.make_node("DequantizeLinear", ["x_quantized", "x_scale", "x_zero"], ["x"]),
        helper.make_node("DequantizeLinear", ["w_quantized", "w_scale", "w_zero"], ["w"]),
        helper.make_node("MatMul", ["x", "w"], ["y"]),
        helper.make_node("QuantizeLinear", ["y", "y_scale", "y_zero"], ["y_quantized"]),
        helper.make_node("DequantizeLinear", ["y_quantized", "y_scale", "y_zero"], [OUTPUT]),
    ], "Fish fast decoder first QKV projection with static QDQ",
        list(projection.graph.input), list(projection.graph.output),
        initializer=[numpy_helper.from_array(np.asarray(array), name) for name, array in params.items()])
    return helper.make_model(graph, opset_imports=list(projection.opset_import), ir_version=projection.ir_version)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path, help="directory with the pinned Fish INT8 ONNX files")
    parser.add_argument("codes", type=Path, help="private int64 Fish acoustic-code fixture")
    parser.add_argument("output", type=Path, help="new private directory for weights and activation files")
    args = parser.parse_args()
    directory = args.model.resolve(strict=True)
    output = args.output.resolve()
    codes, _ = load_codes(args.codes.resolve(strict=True))
    if codes.shape[2] < 2:
        raise ValueError("The projection experiment needs at least two Fish frames")
    output.mkdir(parents=True, exist_ok=False)

    model = onnx.load(directory / "fast_decode.onnx", load_external_data=False)
    embedding = extract(model, directory, "in_0", ACTIVATION)
    original = extract(model, directory, ACTIVATION, OUTPUT)
    onnx.checker.check_model(embedding)
    onnx.checker.check_model(original)
    onnx.save(embedding, output / "embedding.onnx")
    onnx.save(original, output / "dynamic.onnx")
    embed = open_cpu(output / "embedding.onnx", 4)
    dynamic = open_cpu(output / "dynamic.onnx", 4)

    def samples(tokens):
        x = np.concatenate([embed.run(None, {"in_0": np.array([token], dtype=np.int64)})[0]
                            for token in np.unique(tokens)])
        y = np.concatenate([dynamic.run(None, {ACTIVATION: value[None]})[0] for value in x])
        return x, y

    middle = codes.shape[2] // 2
    train_x, train_y = samples(codes[:, :9, :middle])
    test_x, test_y = samples(codes[:, :9, middle:])
    calibrated = static_qdq(original, train_x, train_y)
    onnx.checker.check_model(calibrated)
    onnx.save(calibrated, output / "static-qdq.onnx")
    static = open_cpu(output / "static-qdq.onnx", 4)
    actual = np.concatenate([static.run(None, {ACTIVATION: x[None]})[0] for x in test_x])
    delta = actual.astype(np.float64) - test_y
    snr = -10 * np.log10(np.sum(delta ** 2) / np.sum(test_y.astype(np.float64) ** 2))
    fixture = output / "input"
    fixture.mkdir()
    test_x[0].astype("<f4", copy=False).tofile(fixture / f"{ACTIVATION}.raw")
    test_y[0].astype("<f4", copy=False).tofile(output / "expected-dynamic.raw")
    actual[0].astype("<f4", copy=False).tofile(output / "expected-static-qdq.raw")
    print(f"Static QDQ calibration {len(train_x)} embeddings, "
          f"evaluation {len(test_x)} embeddings from later frames, "
          f"peak error {np.max(np.abs(delta)):.8g}, SNR {snr:.2f} dB")


if __name__ == "__main__":
    main()
