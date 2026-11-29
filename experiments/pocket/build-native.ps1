param(
    [string]$Codec = ".work/pocket-codec",
    [string]$Pack = ".work/pocket-bin/codec-v0.1.0-bin-android-arm64-vulkan",
    [string]$Ndk = ".work/sdk/ndk/android-ndk-r28b",
    [string]$Output = ".work/pocket-native",
    [string]$CMake = "cmake",
    [switch]$ProbeOnly
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../..").Path
$src = (Resolve-Path $Codec).Path
$libs = (Resolve-Path "$Pack/lib").Path
$hostTag = if ($IsLinux) { 'linux-x86_64' } elseif ($IsMacOS) { 'darwin-x86_64' } else { 'windows-x86_64' }
$toolSuffix = if ($IsLinux -or $IsMacOS) { '' } else { '.exe' }
$clang = (Resolve-Path "$Ndk/toolchains/llvm/prebuilt/$hostTag/bin/clang++$toolSuffix").Path
$out = (New-Item -ItemType Directory -Path $Output -Force).FullName
if ((git -C $src rev-parse HEAD) -ne 'c82abc2498bd5931289e6719548310032887c647') {
    throw "Use the codec.cpp v0.1.0 source and matching Android libraries"
}
$llama = "$src/common/third-party/llama.cpp"
if ((git -C $llama rev-parse HEAD) -ne 'f708a5b2caaee0226c0af220e366785699ba41e2' -or
    (git -C "$src/ggml" rev-parse HEAD) -ne '9083956246f467b9317c69fdcff50829c7f95484') {
    throw 'Use the pinned llama.cpp and ggml submodule revisions'
}
Push-Location $src
try {
    & $CMake -P cmake/SetupLlamaPatches.cmake
    if ($LASTEXITCODE) { throw "Could not apply pinned release header patches" }
} finally { Pop-Location }
$flags = @("--target=aarch64-linux-android28", "-std=c++17", "-O2", "-fPIC",
    "-I$src/include", "-I$src/common", "-I$llama/include", "-I$llama/ggml/include", "-I$llama/common")
$objects = @()
foreach ($unit in "tts_runner", "tts_runner_base", "utils/wav_io") {
    $obj = Join-Path $out (($unit -split '/')[-1] + ".o")
    & $clang @flags -c "$src/common/$unit.cpp" -o $obj
    if ($LASTEXITCODE) { throw "Failed to compile $unit" }
    $objects += $obj
}
# The published ARM build exports its STL through libggml-vulkan.so, including
# locale facet identities and the exception allocator. Resolve those symbols
# there (as tts-cli does) before falling back to any NDK static archive.
$link = @("-static-libstdc++", "-L$libs", "-Wl,-rpath-link,$libs", "-lcodec", "-lttsbackbone",
    "-lggml-vulkan", "-lggml-cpu", "-lggml-base", "-lggml",
    "-llog", "-lm", "-Wl,-z,max-page-size=16384", "-Wl,--no-undefined")
& $clang @flags "$root/tools/pocket_probe.cpp" @objects @link -o "$out/pocket-probe"
if ($LASTEXITCODE) { throw "Could not link pocket-probe" }
if (!$ProbeOnly) {
    # v0.1.0 exposes per-PCM cancellation. Pocket may decode a whole sentence
    # before PCM, so poll the application's stop flag once per acoustic frame too.
    # Apply the one-line adaptation only to our private build copy.
    $runner = [IO.File]::ReadAllText("$src/common/tts_runner.cpp")
    $loop = 'while (frames < max_frames) {'
    if ([regex]::Matches($runner, [regex]::Escape($loop)).Count -ne 1) { throw "Unexpected runner source" }
    $guard = 'if (animetts_pocket_stopped()) { out->error = "Cancelled"; return false; }'
    $adapted = 'extern "C" bool animetts_pocket_stopped();' + [Environment]::NewLine + $runner.Replace($loop, "$loop $guard")
    [IO.File]::WriteAllText("$out/tts_runner_android.cpp", $adapted)
    & $clang @flags -c "$out/tts_runner_android.cpp" -o "$out/tts_runner_android.o"
    if ($LASTEXITCODE) { throw "Failed to compile cancellable runner" }
    & $clang @flags -shared "$PSScriptRoot/pocket_jni.cpp" "$out/tts_runner_android.o" "$out/tts_runner_base.o" "$out/wav_io.o" @link -o "$out/libanimetts_pocket.so"
    if ($LASTEXITCODE) { throw "Could not link libanimetts_pocket.so" }
}
