"""Transfer private test fixtures without sending binary data through a Windows terminal."""
import re
import subprocess


def push_fixture(adb, source, name):
    if not re.fullmatch(r"[A-Za-z0-9_.-]+", name):
        raise ValueError("Invalid fixture name")
    # adb push uses the binary sync protocol. adb shell on Windows can treat stdin as text.
    scratch = subprocess.check_output(adb + ["shell", "mktemp", "-d", "/data/local/tmp/animetts.XXXXXX"],
                                      text=True).strip()
    if not re.fullmatch(r"/data/local/tmp/animetts\.[A-Za-z0-9]+", scratch):
        raise RuntimeError("Unexpected device scratch path")
    staging = scratch + "/fixture"
    dest = "files/benchmark-input/" + name
    try:
        subprocess.run(adb + ["push", str(source), staging], check=True)
        subprocess.run(adb + ["shell", f"cat {staging} | run-as dev.animetts sh -c 'cat > {dest}'"], check=True)
        size = subprocess.check_output(adb + ["shell", "run-as", "dev.animetts", "stat", "-c", "%s", dest])
        if int(size) != source.stat().st_size:
            raise RuntimeError(f"Incomplete device transfer of {name}")
    finally:
        subprocess.run(adb + ["shell", "rm", "-f", staging], check=False)
        subprocess.run(adb + ["shell", "rmdir", scratch], check=False)
