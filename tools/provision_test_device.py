"""Install Anime Voice, its local model and local voice profiles on a fresh test device."""
import argparse
import json
import subprocess
import time
from pathlib import Path
from device_files import push_fixture


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--zip", type=Path, required=True, help="Flat, pinned INT8 model ZIP")
    parser.add_argument("--references", type=Path, default=Path("references"))
    parser.add_argument("--profile-zips", type=Path, help="Directory containing prepared reference_02.zip and reference_03.zip")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    adb = [args.adb, "-s", args.serial]
    stems = ["reference_02", "reference_03"]
    if args.profile_zips is None:
        files = [(args.references / f"{stem}.{ext}", f"{stem}.{ext}")
                 for stem in stems for ext in ["mp3", "txt"]]
    else:
        files = [(args.profile_zips / f"{stem}.zip", f"{stem}.zip") for stem in stems]
    for src, _ in files:
        if not src.is_file():
            parser.error(f"Fixture is missing: {src}")

    def run(*cmd, **kwargs):
        return subprocess.run(adb + list(cmd), check=True, **kwargs)

    def shell(cmd):
        return subprocess.check_output(adb + ["shell", cmd], text=True, encoding="utf-8").strip()

    deadline = time.monotonic() + 150
    while time.monotonic() < deadline:
        booted = subprocess.run(adb + ["shell", "getprop", "sys.boot_completed"], capture_output=True)
        if booted.stdout.strip() == b"1":
            break
        time.sleep(2)
    else:
        raise SystemExit("Device did not finish booting")
    for apk in ("app/build/outputs/apk/debug/app-debug.apk",
                "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk",
                "probe/build/outputs/apk/debug/probe-debug.apk"):
        run("install", "-r", str(root / apk))
    app = "dev.animetts"
    if shell(f"run-as {app} sh -c 'ls no_backup/voices 2>/dev/null || true'"):
        raise SystemExit("Profiles exist; provision requires a fresh test installation.")
    run("shell", "run-as", app, "mkdir", "-p", "files/benchmark-input")
    manifest = json.loads((root / "app/src/main/assets/model-int8.json").read_text(encoding="utf-8"))
    verified = f"no_backup/models/{manifest['revision']}/.verified"
    if shell(f"run-as {app} sh -c 'test -f {verified} && echo yes || echo no'") == "no":
        staged = shell(f"run-as {app} sh -c 'stat -c %s files/benchmark-input/int8.zip 2>/dev/null || echo 0'")
        if staged == str(args.zip.stat().st_size):
            print("Reusing staged int8.zip; the device will verify every model file", flush=True)
        else:
            files.append((args.zip, "int8.zip"))
    for src, name in files:
        print(f"Transferring {name} ({src.stat().st_size} bytes)", flush=True)
        push_fixture(adb, src, name)
    prepared = "true" if args.profile_zips is not None else "false"
    result = shell(f"am instrument -w -r -e mode provision -e prepared {prepared} "
                   "dev.animetts.test/dev.animetts.test.MatrixInstrumentation")
    print(result, flush=True)
    if "INSTRUMENTATION_CODE: -1" not in result or "INSTRUMENTATION_RESULT: failure=" in result:
        raise SystemExit("Android failed model/profile provisioning")
    # Release the private ZIP copies after verification.
    archives = ["int8.zip"] + ([f"{stem}.zip" for stem in stems] if args.profile_zips is not None else [])
    run("shell", "run-as", app, "rm", "-f", *(f"files/benchmark-input/{name}" for name in archives))


if __name__ == "__main__":
    main()
