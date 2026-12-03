param([switch]$WindowsTools, [switch]$RuntimeOnly,
    [ValidateSet("pocket", "pocket-bf16", "pocket-mixed", "qwen")][string]$ModelName = "pocket")
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../..").Path
$bin = (New-Item -ItemType Directory -Path "$root/.work/pocket-bin" -Force).FullName
$curl = if ($IsLinux -or $IsMacOS) { 'curl' } else { 'curl.exe' }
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

if (!$RuntimeOnly) {
    $pack = Get-Content -LiteralPath "$root/app/src/main/assets/model-$ModelName.json" -Raw | ConvertFrom-Json
    $prefix = if ($pack.path) { $pack.path.Trim('/') + '/' } else { '' }
    $model = (New-Item -ItemType Directory -Path "$root/.work/$ModelName-model" -Force).FullName
    foreach ($file in $pack.files) {
        $name = $file.name
        Get-VerifiedFile "https://huggingface.co/$($pack.repo)/resolve/$($pack.revision)/$prefix$name" "$model/$name" $file.sha256
        if ((Get-Item -LiteralPath "$model/$name").Length -ne $file.bytes) { throw "Wrong file size: $model/$name" }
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
