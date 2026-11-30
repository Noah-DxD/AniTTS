"""Compare the local Fish DAC with a fixed bucket and a bounded vocoder suffix."""

import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess

import onnx


GRAPH_SHA256 = "a6beea569bcb7845a22d3bc81bcd19f5d2dee43c5c15341a0843a334eda7bdae"
CONDITIONED_LATENTS = "transpose_43"
SAMPLES_PER_FRAME = 2048


def export_graphs(model_dir: Path, output: Path, bucket: int | None) -> None:
    graph = model_dir / "dac_decoder.onnx"
    if hashlib.sha256(graph.read_bytes()).hexdigest() != GRAPH_SHA256:
        raise ValueError("This experiment needs the pinned Anime Voice DAC ONNX graph")
    output.mkdir(parents=True)
    model = onnx.load(graph, load_external_data=False)
    extractor = onnx.utils.Extractor(model)
    head = extractor.extract_model(["indices"], [CONDITIONED_LATENTS])
    tail = extractor.extract_model(["indices", CONDITIONED_LATENTS], ["tanh"])
    if [n.op_type for n in tail.graph.node if "indices" in n.input] != ["Shape"]:
        raise ValueError("Expected the decoder suffix to use indices only for their shape")
    onnx.save(head, output / "head.onnx")
    onnx.save(tail, output / "tail.onnx")

    if bucket is None:
        return
    weights = model_dir / "dac_decoder.onnx.data"
    if not weights.is_file():
        raise FileNotFoundError(weights)
    try:
        os.link(weights, output / weights.name)
    except OSError:
        shutil.copyfile(weights, output / weights.name)
    del model.graph.value_info[:]
    model.graph.input[0].type.tensor_type.shape.dim[2].dim_value = bucket
    model.graph.output[0].type.tensor_type.shape.dim[2].dim_value = bucket * SAMPLES_PER_FRAME
    onnx.save(model, output / "bucket.onnx")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model_dir", type=Path)
    parser.add_argument("output", type=Path, help="new private directory for local test graphs and logs")
    action = parser.add_mutually_exclusive_group(required=True)
    action.add_argument("--ort-jar", type=Path, help="run the desktop comparison with this runtime JAR")
    action.add_argument("--prepare-only", action="store_true", help="extract only the two Android test graphs")
    parser.add_argument("--java", default="java")
    parser.add_argument("--bucket", type=int, choices=(32, 96), default=32)
    parser.add_argument("--threads", type=int, default=4)
    args = parser.parse_args()
    if args.threads < 1:
        parser.error("--threads must be positive")
    model_dir, output = args.model_dir.resolve(), args.output.resolve()
    export_graphs(model_dir, output, None if args.prepare_only else args.bucket)
    if args.prepare_only:
        return
    validator = Path(__file__).parent / "benchmark-common" / "FishDacValidation.java"
    command = [args.java, "-cp", str(args.ort_jar.resolve()), str(validator),
               str(model_dir), str(output), str(args.bucket), str(args.threads)]
    with (output / "timings.csv").open("x", encoding="ascii") as results:
        subprocess.run(command, check=True, stdout=results)


if __name__ == "__main__":
    main()
