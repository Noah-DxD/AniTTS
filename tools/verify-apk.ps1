param([Parameter(Mandatory)][string]$Apk)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

$assetsRoot = (Resolve-Path "$PSScriptRoot/../app/src/main/assets").Path
$assets = @('model-int8.json', 'model-pocket.json', 'model-pocket-bf16.json', 'model-pocket-mixed.json', 'model-qwen.json')
$assets += @('fish-dac/manifest.json', 'fish-dac/head-kv.pb', 'fish-dac/vocoder-state.pb')
$assets += @('fish-projection.json', 'fish-shared-slow.json')
$assets += @('navigation/google-maps-ja.txt', 'licenses/libopus.txt')
$assets += Get-ChildItem -LiteralPath "$assetsRoot/licenses" -File -Filter '*.txt' | ForEach-Object { "licenses/$($_.Name)" }
$libraries = @(
    'libanitts_opus.so', 'libanimetts_pocket.so', 'libcodec.so', 'libggml-base.so', 'libggml-cpu.so',
    'libggml-vulkan.so', 'libggml.so', 'libonnxruntime.so', 'libonnxruntime4j_jni.so',
    'libttsbackbone.so'
)

$zip = [IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath $Apk).Path)
try {
    $entries = @($zip.Entries.FullName)
    if (@($entries | Sort-Object -Unique).Count -ne $entries.Count) { throw 'Duplicate APK entry' }
    $expected = @($assets | ForEach-Object { "assets/$_" }) + @($libraries | ForEach-Object { "lib/arm64-v8a/$_" })
    $actual = @($entries | Where-Object { $_ -match '^(assets|lib)/.*[^/]$' })
    if (Compare-Object $expected $actual) { throw 'Unexpected APK assets, native libraries or ABI' }

    foreach ($entry in $zip.Entries) {
        if ($entry.FullName -notmatch '^(assets/.+|lib/arm64-v8a/[^/]+\.so|res/.+|META-INF/[^/]+\.(SF|RSA|DSA|EC)|META-INF/[^/]+\.kotlin_module|META-INF/MANIFEST\.MF|META-INF/com/android/build/gradle/app-metadata\.properties|kotlin/.+\.kotlin_builtins|kotlin-tooling-metadata\.json|AndroidManifest\.xml|resources\.arsc|classes\d*\.dex|.*/)$') {
            throw "Unexpected APK entry: $($entry.FullName)"
        }
        if ($entry.FullName -match '\.(onnx(\.data)?|gguf|safetensors|ort|tflite|pt|wav|mp3|ogg|flac|zip|jks|p12|pem)$') {
            throw "Prohibited APK entry: $($entry.FullName)"
        }
    }
    # libopus can embed absolute source paths in its diagnostic strings.
    $stream = $zip.GetEntry('lib/arm64-v8a/libanitts_opus.so').Open()
    $reader = [IO.StreamReader]::new($stream, [Text.Encoding]::ASCII, $false)
    try {
        if ($reader.ReadToEnd() -match '(?:[A-Z]:[\\/]|/(?:home|Users)/)[^\x00\r\n]{0,512}[\\/]opus[\\/][^\x00\r\n]+\.[ch]\x00') {
            throw 'Absolute build path in the Opus decoder. Rebuild with the source path mapping enabled.'
        }
    } finally { $reader.Dispose() }
    foreach ($asset in $assets) {
        $source = if ($asset -eq 'licenses/libopus.txt') {
            "$PSScriptRoot/../.work/opus-android/assets/$asset"
        } else { "$assetsRoot/$asset" }
        $expectedHash = (Get-FileHash -LiteralPath $source).Hash
        $stream = $zip.GetEntry("assets/$asset").Open()
        try { $actualHash = (Get-FileHash -InputStream $stream).Hash } finally { $stream.Dispose() }
        if ($expectedHash -ne $actualHash) { throw "APK asset differs from source: $asset" }
    }
    Write-Output "Verified $($libraries.Count) ARM64 libraries and $($assets.Count) source assets. No model weights or voice material in the APK asset inventory."
} finally {
    $zip.Dispose()
}
