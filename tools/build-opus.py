"""Build the optional arm64 Android decoder from a pinned upstream release."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
NAME = "opus-1.6.1"
SHA = "6ffcb593207be92584df15b32466ed64bbec99109f007c82205f0194572411a1"
parser = argparse.ArgumentParser()
parser.add_argument("--ndk", required=True, type=Path)
parser.add_argument("--jobs", default=3, type=int)
opts = parser.parse_args()
ndk = opts.ndk.resolve()
if not (ndk / "build/cmake/android.toolchain.cmake").is_file():
    raise SystemExit("Pass the NDK root with --ndk")
work = ROOT / ".work/opus"
work.mkdir(exist_ok=True, parents=True)
archive = work / (NAME + ".tar.gz")
if not archive.is_file():
    url = "https://downloads.xiph.org/releases/opus/" + archive.name
    with urllib.request.urlopen(url,timeout=60) as stream:
        content = stream.read(32 * 1024 * 1024)
    if hashlib.sha256(content).hexdigest() != SHA:
        raise SystemExit("Unexpected libopus download")
    archive.write_bytes(content)
if hashlib.sha256(archive.read_bytes()).hexdigest() != SHA:
    raise SystemExit("Unexpected libopus archive")
with tarfile.open(archive) as source:
    source.extractall(work,filter="data")
build = work / "arm64"
cmake = shutil.which("cmake")
if not cmake or not shutil.which("ninja"):
    raise SystemExit("Install CMake and Ninja first")
subprocess.run([cmake, "-S", ROOT / "tools/opus", "-B", build, "-G", "Ninja",
    "-DCMAKE_TOOLCHAIN_FILE=" + (ndk / "build/cmake/android.toolchain.cmake").as_posix(),
    "-DANDROID_ABI=arm64-v8a", "-DANDROID_PLATFORM=android-29", "-DCMAKE_BUILD_TYPE=Release",
    "-DOPUS_SOURCE=" + (work/NAME).as_posix()],check=True)
subprocess.run([cmake,"--build",build,"--target","anitts_opus","--parallel",str(opts.jobs)],check=True)
dist = ROOT / ".work/opus-android"
for file, dest in [(work/NAME/"COPYING", dist/"assets"/"licenses"/"libopus.txt"),
                   (build/"libanitts_opus.so", dist/"jni"/"arm64-v8a"/"libanitts_opus.so")]:
    dest.parent.mkdir(parents=True,exist_ok=True)
    stage = dest.with_suffix(".tmp")
    shutil.copyfile(file,stage)
    os.replace(stage,dest)
print("Optional navigation decoder ready. Build with -PfastOpus=true.")
