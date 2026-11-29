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
    "-I$src/include", "-I$src/common", "-I$llama/include", "-I$llama/ggml/include", "-I$llama/common", "-I$PSScriptRoot")

function Replace-RunnerAnchor([string]$source, [string]$anchor, [string]$replacement) {
    if ([regex]::Matches($source, [regex]::Escape($anchor)).Count -ne 1) {
        throw "Unexpected pinned runner source at: $anchor"
    }
    $source.Replace($anchor, $replacement)
}

$runner = '#include "runner_profile.h"' + "`n" + [IO.File]::ReadAllText("$src/common/tts_runner.cpp")
$runner = Replace-RunnerAnchor $runner '    const codec_audio_lm_tts_request req = tts_runner_request(a);' `
    "    animetts::profile_phase(animetts::Phase::prompt);`n    const codec_audio_lm_tts_request req = tts_runner_request(a);"
$runner = Replace-RunnerAnchor $runner '    llama_memory_clear(llama_get_memory(lctx), true);' `
    "    animetts::profile_phase(animetts::Phase::prefill);`n    llama_memory_clear(llama_get_memory(lctx), true);"
$runner = Replace-RunnerAnchor $runner '    while (frames < max_frames) {' `
    "    animetts::profile_phase(animetts::Phase::generation);`n    while (frames < max_frames) {"
$runner = Replace-RunnerAnchor $runner '    if (stop == nullptr) stop = codec_audio_lm_stop_reason(alm);' `
    "    animetts::profile_phase(animetts::Phase::finished);`n    if (stop == nullptr) stop = codec_audio_lm_stop_reason(alm);"
[IO.File]::WriteAllText("$out/tts_runner_probe.cpp", $runner)
$probeRunner = '#include "streaming_prefix.h"' + "`n" + $runner
$probeRunner = Replace-RunnerAnchor $probeRunner '                    stream_out * so) {' `
    '                    stream_out * so, bool single_segment, bool & pocket_used) {'
$probeRunner = Replace-RunnerAnchor $probeRunner '    bool sample = c.sample_first;' @'
    const int prefix_frames = !streaming && single_segment && a.on_audio && animetts::pocket_prefix_frames() > 0 &&
        animetts::PocketPrefixStream::supports(alm) ? animetts::pocket_prefix_frames() : 0;
    animetts::PocketPrefixStream pocket(alm, a, *out, prefix_frames, animetts::pocket_multiple_chunks());
    bool sample = c.sample_first;
'@
$probeRunner = Replace-RunnerAnchor $probeRunner '        if (v.frame_done && streaming && !so->poll()) return false;' @'
        if (v.frame_done && streaming && !so->poll()) return false;
        if (v.frame_done && !pocket.poll(frames)) return false;
'@
$probeRunner = Replace-RunnerAnchor $probeRunner '    if (streaming) return so->finish();' @'
    if (streaming) return so->finish();
    pocket_used = pocket.used();
    if (pocket_used) return pocket.finish(frames);
'@
$probeRunner = Replace-RunnerAnchor $probeRunner '        const bool ok = run_one(s, sl, ra, &r, so.get());' @'
        bool pocket_used = false;
        const bool ok = run_one(s, sl, ra, &r, so.get(), segments.size() == 1, pocket_used);
'@
$probeRunner = Replace-RunnerAnchor $probeRunner '        if (so && so->used()) continue;' `
    '        if ((so && so->used()) || pocket_used) continue;'
[IO.File]::WriteAllText("$out/tts_runner_probe.cpp", $probeRunner)
& $clang @flags -DANIMETTS_RUNNER_PROFILE -c "$out/tts_runner_probe.cpp" -o "$out/tts_runner_probe.o"
if ($LASTEXITCODE) { throw "Failed to compile profiled runner" }

$objects = @()
foreach ($unit in "tts_runner_base", "utils/wav_io") {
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
& $clang @flags -DANIMETTS_RUNNER_PROFILE "$root/tools/pocket_probe.cpp" "$out/tts_runner_probe.o" @objects @link -o "$out/pocket-probe"
if ($LASTEXITCODE) { throw "Could not link pocket-probe" }
if (!$ProbeOnly) {
    # v0.1.0 exposes per-PCM cancellation. Pocket may decode a whole sentence
    # before PCM, so poll the application's stop flag once per acoustic frame too.
    # Apply the one-line adaptation only to our private build copy.
    $loop = 'while (frames < max_frames) {'
    $guard = 'if (animetts_pocket_stopped()) { out->error = "Cancelled"; return false; }'
    $adapted = 'extern "C" bool animetts_pocket_stopped();' + "`n" + (Replace-RunnerAnchor $runner $loop "$loop $guard")
    [IO.File]::WriteAllText("$out/tts_runner_android.cpp", $adapted)
    & $clang @flags -c "$out/tts_runner_android.cpp" -o "$out/tts_runner_android.o"
    if ($LASTEXITCODE) { throw "Failed to compile cancellable runner" }
    & $clang @flags -shared "$PSScriptRoot/pocket_jni.cpp" "$out/tts_runner_android.o" "$out/tts_runner_base.o" "$out/wav_io.o" @link -o "$out/libanimetts_pocket.so"
    if ($LASTEXITCODE) { throw "Could not link libanimetts_pocket.so" }
}
