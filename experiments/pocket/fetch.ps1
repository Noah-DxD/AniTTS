param([switch]$WindowsTools, [switch]$RuntimeOnly,
    [ValidateSet("pocket", "qwen")][string]$ModelName = "pocket")
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../..").Path
$bin = (New-Item -ItemType Directory -Path "$root/.work/pocket-bin" -Force).FullName
$curl = if ($IsLinux -or $IsMacOS) { 'curl' } else { 'curl.exe' }
$revision = "91b310ef9615d6ae585b38ef67a9e9e9a0f0a42d"
$repository = "BricksDisplay/Pocket-TTS-ja-GGUF"

function Get-VerifiedFile([string]$Url, [string]$Path, [string]$Sha) {
    if (Test-Path -LiteralPath $Path) {
        if ((Get-FileHash -LiteralPath $Path).Hash -ne $Sha) { throw "Unexpected existing contents: $Path" }
        return
    }
    & $curl -fLsS --retry 3 -C - -o "$Path.part" $Url
    if ($LASTEXITCODE) { throw "Download interrupted: $Path" }
    if ((Get-FileHash -LiteralPath "$Path.part").Hash -ne $Sha) { throw "Wrong SHA-256: $Path.part" }
    Move-Item -LiteralPath "$Path.part" -Destination $Path
}

$weights = @{
    'pocket-tts-ja-q8_0.gguf' = '0cb0aac189571719531899b23703913ede7a1127875e99b4110a3ae4e01bc413'
    'codec-q8_0-lm-q8_0.gguf' = '9ce9a7136ef5dc1d968330497db7784fee394a71790937862a796f2b9cf9cda6'
}
if ($ModelName -eq "qwen") {
    $repository = "BricksDisplay/Qwen3-TTS-12Hz-0.6B-GGUF"
    $revision = "9e8a80cfb3b3ecf273e3f4f6ae6f634c88d5787b"
    $weights = @{
        'qwen3-tts-0.6b-q4_0.gguf' = '8a6b644bafd7b3b95b6e9b0125d72de87626770ad559ab9b1f788ac867718679'
        'codec-q8_0-lm-q4_k_m.gguf' = '1689a633900cf5ceb3ed1c743350510b4acd0f87aa059c434c5bd8d48fa6b5c9'
    }
}
if (!$RuntimeOnly) {
    $model = (New-Item -ItemType Directory -Path "$root/.work/$ModelName-model" -Force).FullName
    foreach ($name in $weights.Keys) {
        Get-VerifiedFile "https://huggingface.co/$repository/resolve/$revision/$name" "$model/$name" $weights[$name]
    }
}
$archives = @{
    'codec-v0.1.0-bin-android-arm64-vulkan.tar.gz' = '9d9523afe8f701c0cff67b4c818d2972e9a6f53042ebaa3a2095ee3212cb96a3'
}
if ($WindowsTools) {
    $archives['codec-v0.1.0-bin-windows-x64-cpu.zip'] = '7e7c51f652436468fecbca767f2ca1064edf2083fa7ceab0e5fe1067f06033e2'
}
foreach ($name in $archives.Keys) {
    Get-VerifiedFile "https://github.com/mybigday/codec.cpp/releases/download/v0.1.0/$name" "$bin/$name" $archives[$name]
    & tar -xf "$bin/$name" -C $bin
    if ($LASTEXITCODE) { throw "Could not extract $name" }
}
if (!(Test-Path "$root/.work/pocket-codec/.git")) {
    & git clone --branch v0.1.0 --depth 1 https://github.com/mybigday/codec.cpp "$root/.work/pocket-codec"
    if ($LASTEXITCODE) { throw 'Could not fetch release sources' }
}
if ((git -C "$root/.work/pocket-codec" rev-parse HEAD) -ne 'c82abc2498bd5931289e6719548310032887c647') {
    throw 'Unexpected codec.cpp source revision'
}
& git -C "$root/.work/pocket-codec" submodule update --init --recursive --depth 1
if ($LASTEXITCODE) { throw 'Could not fetch pinned release submodules' }
