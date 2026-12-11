param(
    [string]$Codec = '.work/pocket-codec',
    [string]$Libraries = '.work/pocket-jni/arm64-v8a',
    [string]$Ndk = '.work/sdk/ndk/android-ndk-r28b',
    [string]$Output = '.work/qwen-overlap-probe'
)

$ErrorActionPreference = 'Stop'
$revision = 'c82abc2498bd5931289e6719548310032887c647'
$checkout = (Resolve-Path $Codec).Path
$libDir = (Resolve-Path $Libraries).Path
$outDir = (New-Item -ItemType Directory -Path $Output -Force).FullName
$hostTag = if ($IsLinux) { 'linux-x86_64' } elseif ($IsMacOS) { 'darwin-x86_64' } else { 'windows-x86_64' }
$suffix = if ($IsLinux -or $IsMacOS) { '' } else { '.exe' }
$clang = (Resolve-Path "$Ndk/toolchains/llvm/prebuilt/$hostTag/bin/clang++$suffix").Path
if ((git -C $checkout rev-parse HEAD) -ne $revision -or
    (git -C "$checkout/ggml" rev-parse HEAD) -ne '9083956246f467b9317c69fdcff50829c7f95484') {
    throw 'Use the pinned codec.cpp and ggml checkouts with the matching Android native libraries'
}

function Replace-DecoderAnchor([string]$source, [string]$anchor, [string]$replacement) {
    if ([regex]::Matches($source, [regex]::Escape($anchor)).Count -ne 1) {
        throw "Unexpected pinned Qwen decoder source at $anchor"
    }
    return $source.Replace($anchor, $replacement)
}

# Build only a local copy of the exact pinned decoder region under the output directory.
$source = (git -C $checkout show "${revision}:src/models/qwen3_tts_tokenizer.cpp") -join "`n"
if ($LASTEXITCODE -ne 0) { throw 'Unable to read the pinned Qwen decoder' }
$includes = $source.Substring(0, $source.IndexOf('enum codec_status codec_qwen3_tts_tokenizer_init'))
$start = $source.IndexOf('struct q3t_decode_build {')
$end = $source.IndexOf('enum codec_status codec_qwen3_tts_tokenizer_encode(')
$body = $source.Substring($start, $end - $start)
$body = Replace-DecoderAnchor $body '    int32_t t;' "    int32_t t;`n    int32_t discard_latents;"
$body = Replace-DecoderAnchor $body '    x_tc = ggml_cont(ctx_eval, ggml_transpose(ctx_eval, x_ct)); // [t, latent_dim]' @'
    if (p->discard_latents > 0) {
        const int64_t left = p->discard_latents;
        x_ct = ggml_view_2d(ctx_eval, x_ct, x_ct->ne[0], x_ct->ne[1] - left,
                            x_ct->nb[1], left * x_ct->nb[1]);
    }
    x_tc = ggml_cont(ctx_eval, ggml_transpose(ctx_eval, x_ct)); // [t, latent_dim]
'@
$body = Replace-DecoderAnchor $body 'enum codec_status codec_qwen3_tts_tokenizer_decode(' 'enum codec_status codec_qwen_overlap_decode('
$body = Replace-DecoderAnchor $body '    struct codec_decode_params params) {' '    struct codec_decode_params params, int32_t discard_latents) {'
$body = Replace-DecoderAnchor $body '    codec_graph_cache_entry * entry = nullptr;' @'
    if (discard_latents < 0 || discard_latents >= build.t) return CODEC_STATUS_INVALID_ARG;
    build.discard_latents = discard_latents;
    codec_graph_cache_entry * entry = nullptr;
'@
$body = Replace-DecoderAnchor $body '/*n_in=*/0' '/*n_in=*/discard_latents'
$generated = Join-Path $outDir 'decoder-overlap.cpp'
[IO.File]::WriteAllText($generated, $includes + $body)

$flags = @(
    '--target=aarch64-linux-android29', '-std=c++17', '-O2', '-fPIE', '-pie', '-static-libstdc++',
    "-I$checkout/include", "-I$checkout/src/models", "-I$checkout/ggml/include",
    "$PSScriptRoot/qwen_overlap_probe.cpp", $generated, "-L$libDir",
    '-lcodec', '-lggml', '-lggml-base', '-lggml-cpu',
    '-Wl,-rpath,$ORIGIN', '-Wl,-z,max-page-size=16384'
)
$probe = Join-Path $outDir 'qwen-overlap-probe'
& $clang @flags -o $probe
if ($LASTEXITCODE -ne 0) { throw 'Could not build the standalone Qwen probe' }
$probe
