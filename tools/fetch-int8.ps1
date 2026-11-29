# Download the same immutable pack that the Android installer verifies.
param([string]$Destination = (Join-Path $PSScriptRoot '../.work/model'), [switch]$TokenizerOnly)
$ErrorActionPreference = 'Stop'
$curl = if ($IsLinux -or $IsMacOS) { 'curl' } else { 'curl.exe' }
$manifest = Get-Content (Join-Path $PSScriptRoot '../app/src/main/assets/model-int8.json') -Raw | ConvertFrom-Json
$null = New-Item -ItemType Directory -Force -Path $Destination
$verified = @{}
$files = @($manifest.files | Where-Object { !$TokenizerOnly -or $_.name -in @('tokenizer.tiktoken', 'special_tokens.json') })
foreach ($item in $files) {
    $path = Join-Path $Destination $item.name
    if ((Test-Path -LiteralPath $path) -and (Get-FileHash -LiteralPath $path).Hash -eq $item.sha256) {
        $verified[$item.sha256] = $path
        continue
    }
    $partial = "$path.part"
    if ($verified.ContainsKey($item.sha256)) {
        Copy-Item -LiteralPath $verified[$item.sha256] -Destination $partial -Force
    } else {
        $url = "https://huggingface.co/$($manifest.repo)/resolve/$($manifest.revision)/$($manifest.path)/$($item.name)"
        Write-Host "Fetching $($item.name) ($($item.bytes) bytes)"
        & $curl --fail --location --silent --show-error --retry 4 --continue-at - --output $partial $url
        if ($LASTEXITCODE -ne 0) { throw "Download failed for $($item.name). Run this command again to resume." }
    }
    if ((Get-Item -LiteralPath $partial).Length -ne $item.bytes -or (Get-FileHash -LiteralPath $partial).Hash -ne $item.sha256) {
        Remove-Item -LiteralPath $partial
        throw "Integrity check failed for $($item.name)"
    }
    Move-Item -LiteralPath $partial -Destination $path -Force
    $verified[$item.sha256] = $path
}
Write-Host "Verified $($files.Count) files at $Destination"
