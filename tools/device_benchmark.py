"""Run a local benchmark matrix on an Android test device with the model installed."""
import argparse
import csv
import hashlib
import json
import re
import subprocess
import threading
import time
from pathlib import Path
from device_files import push_fixture


def main():
    root = Path(__file__).resolve().parents[1]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", help="Device ID from adb devices")
    parser.add_argument("--references", type=Path, default=root / "references")
    parser.add_argument("--plan", type=Path, help="Matrix JSON, defaults to matrix.json in the reference directory")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--threads", type=int, choices=range(1, 9), default=4)
    parser.add_argument("--spin-us", type=int, default=0, help="Experimental bounded intra-op worker spin time")
    parser.add_argument("--cases", default="all", help="Comma-separated matrix case names")
    args = parser.parse_args()
    if not 0 <= args.spin_us <= 1000:
        parser.error("--spin-us must be between 0 and 1000")
    adb = [args.adb] + (["-s", args.serial] if args.serial else [])
    def run(*cmd, **kwargs):
        return subprocess.run(adb + list(cmd), check=True, **kwargs)
    app = "dev.animetts"
    plan = args.plan or args.references / "matrix.json"
    clips = json.loads(plan.read_text(encoding="utf-8"))["clips"]
    cases = {c["stem"] for c in clips}
    allowed = cases | {c + "-short" for c in cases} | {"combined"}
    if args.cases != "all" and not set(args.cases.split(",")).issubset(allowed):
        parser.error("Unknown case")
    args.out.mkdir(exist_ok=True, parents=True)
    run("shell", "run-as", app, "mkdir", "-p", "files/benchmark-input")
    selected = set(args.cases.split(","))
    stems = cases if selected & {"all", "combined"} else {case.removesuffix("-short") for case in selected}
    files = [plan] + [args.references / (stem + ext) for stem in sorted(stems) for ext in [".mp3", ".txt"]]
    if not all(re.fullmatch(r"[A-Za-z0-9_.-]+", src.name) for src in files):
        raise ValueError("Invalid benchmark fixture name")
    names = ["matrix.json"] + [src.name for src in files[1:]]
    paths = ["files/benchmark-input/" + name for name in names]
    hashes = subprocess.run(adb + ["shell", "run-as", app, "sha256sum", *paths],
                            capture_output=True, text=True).stdout.splitlines()
    installed = {}
    for line in hashes:
        fields = line.split(maxsplit=1)
        if len(fields) == 2:
            installed[Path(fields[1]).name] = fields[0]
    for src, name in zip(files, names):
        if installed.get(name) != hashlib.sha256(src.read_bytes()).hexdigest():
            push_fixture(adb, src, name)
    stop_samples = threading.Event()

    def diagnostic(output, phase, *service):
        output.write(f"\n--- {phase} at Unix time {time.time():.1f} ---\n")
        try:
            sample = run("shell", "dumpsys", *service, capture_output=True, timeout=5)
            output.write(sample.stdout.decode("utf-8", errors="replace"))
        except subprocess.TimeoutExpired:
            output.write("Diagnostic sample timed out\n")
        except subprocess.CalledProcessError as error:
            output.write(f"Diagnostic command exited with status {error.returncode}\n")
        output.flush()

    diagnostics = {"meminfo": ("meminfo", app), "thermalservice": ("thermalservice",), "battery": ("battery",)}

    def snapshot(phase):
        for name, service in diagnostics.items():
            prefix = "before-" if phase == "baseline" else ""
            with (args.out / (prefix + name + ".txt")).open("w", encoding="utf-8") as output:
                diagnostic(output, phase, *service)

    def sample_during():
        with (args.out / "memory-samples.txt").open("w", encoding="utf-8") as mem, \
                (args.out / "thermal-samples.txt").open("w", encoding="utf-8") as thermal:
            count = 0
            while not stop_samples.wait(5 if count == 0 else 10):
                diagnostic(mem, "during", *diagnostics["meminfo"])
                if count % 2 == 0:
                    diagnostic(thermal, "during", *diagnostics["thermalservice"])
                count += 1

    snapshot("baseline")
    sampler = threading.Thread(target=sample_during, daemon=True)
    sampler.start()
    try:
        call = run("shell", "am", "instrument", "-w", "-r", "-e", "threads", str(args.threads),
                   "-e", "spinUs", str(args.spin_us),
                   "-e", "cases", args.cases, "dev.animetts.test/dev.animetts.test.MatrixInstrumentation",
                   stdout=subprocess.PIPE)
    finally:
        stop_samples.set()
        sampler.join()
        snapshot("after")
    print(call.stdout.decode("utf-8", errors="replace"))
    if b"INSTRUMENTATION_CODE: -1" not in call.stdout or b"INSTRUMENTATION_RESULT: failure=" in call.stdout:
        raise SystemExit("Device benchmark did not complete")
    def fetch(name):
        target = args.out / name
        with target.open("wb") as f:
            run("exec-out", "run-as", app, "cat", "files/benchmark-output/" + name, stdout=f)
        return target
    with fetch("timings.csv").open(encoding="utf-8") as f:
        for row in csv.DictReader(f):
            if row["case"] not in allowed:
                raise ValueError("Unrecognized case in device report")
            fetch(row["case"] + ".wav")
    graph = subprocess.run(adb + ["exec-out", "run-as", app, "cat", "files/benchmark-output/graph-timings.csv"],
                           capture_output=True, check=False)
    if graph.returncode == 0 and graph.stdout.startswith(b"case,graph,"):
        (args.out / "graph-timings.csv").write_bytes(graph.stdout)


if __name__ == "__main__":
    main()
