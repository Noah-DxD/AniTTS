param(
    [string]$Release = ".work/pocket-bin/codec-v0.1.0-bin-android-arm64-vulkan",
    [string]$Bridge = ".work/pocket-native/libanimetts_pocket.so",
    [string]$Ndk = ".work/sdk/ndk/android-ndk-r28b"
)
$ErrorActionPreference = "Stop"
$hostTag = if ($IsLinux) { 'linux-x86_64' } elseif ($IsMacOS) { 'darwin-x86_64' } else { 'windows-x86_64' }
$toolSuffix = if ($IsLinux -or $IsMacOS) { '' } else { '.exe' }
$strip = (Resolve-Path "$Ndk/toolchains/llvm/prebuilt/$hostTag/bin/llvm-strip$toolSuffix").Path
$verifiedArchive = "$Release.tar.gz"
if ((Get-FileHash $verifiedArchive).Hash -ne "9d9523afe8f701c0cff67b4c818d2972e9a6f53042ebaa3a2095ee3212cb96a3") {
    throw "codec.cpp Android package checksum mismatch"
}
$output = (New-Item -ItemType Directory -Force ".work/pocket-jni/arm64-v8a").FullName
$libs = @($Bridge) + @("libcodec.so", "libggml-base.so", "libggml-cpu.so", "libggml-vulkan.so", "libggml.so", "libttsbackbone.so" |
    ForEach-Object { Join-Path "$Release/lib" $_ })
foreach ($lib in $libs) {
    $destination = Join-Path $output (Split-Path -Leaf $lib)
    & $strip --strip-unneeded -o $destination (Resolve-Path $lib).Path
    if ($LASTEXITCODE) { throw "Could not stage $lib" }
}
