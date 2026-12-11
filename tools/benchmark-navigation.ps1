#requires -Version 7.0
param(
    [Parameter(Mandatory)] [string[]] $Suite,
    [Parameter(Mandatory)] [string] $Output,
    [string] $Serial,
    [string] $Adb = 'adb'
)

$ErrorActionPreference = 'Stop'
$Adb = (Get-Command $Adb -ErrorAction Stop).Source
$deviceArgs = @()
if ($Serial) { $deviceArgs = @('-s', $Serial) }
function Invoke-Device {
    & $Adb @deviceArgs @args
    if ($LASTEXITCODE -ne 0) { throw "ADB failed ($LASTEXITCODE)" }
}

function Wait-Radios([string] $AirplaneMode, [string] $WifiStatus) {
    for ($attempt = 0; $attempt -lt 12; $attempt++) {
        if ((Invoke-Device shell settings get global airplane_mode_on).Trim() -eq $AirplaneMode -and
            (Invoke-Device shell cmd wifi status | Select-Object -First 1) -eq $WifiStatus) { return $true }
        Start-Sleep -Milliseconds 500
    }
    return $false
}

function Read-AppFile([string] $Remote, [string] $Local) {
    $start = [System.Diagnostics.ProcessStartInfo]::new($Adb)
    foreach ($arg in ($deviceArgs + @('exec-out', 'run-as', 'dev.animetts', 'cat', $Remote))) {
        $start.ArgumentList.Add($arg)
    }
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $process = [System.Diagnostics.Process]::Start($start)
    try {
        $stream = [System.IO.File]::Create($Local)
        try { $process.StandardOutput.BaseStream.CopyTo($stream) }
        finally { $stream.Dispose() }
        $stderr = $process.StandardError.ReadToEnd()
        $process.WaitForExit()
        if ($process.ExitCode -ne 0) { throw "Could not read the app export. $stderr" }
    } finally { $process.Dispose() }
}

$suites = foreach ($source in $Suite) {
    $item = Get-Item -LiteralPath $source
    $name = $item.BaseName
    if ($name -cnotmatch '^[a-z0-9-]{1,60}$' -or $item.Extension -ne '.json') { throw 'Invalid suite filename' }
    [pscustomobject]@{ Name = $name; Path = $item.FullName }
}
$outputRoot = (New-Item -ItemType Directory -Force $Output).FullName
$airplane = (Invoke-Device shell settings get global airplane_mode_on).Trim()
$wifi = Invoke-Device shell cmd wifi status | Select-Object -First 1
if ($airplane -notin @('0', '1') -or $wifi -notin @('Wifi is enabled', 'Wifi is disabled')) {
    throw 'Unable to confirm current radio state'
}

try {
    Invoke-Device shell cmd connectivity airplane-mode enable
    Invoke-Device shell svc wifi disable
    if (-not (Wait-Radios '1' 'Wifi is disabled')) {
        throw 'Airplane mode with Wi-Fi off could not be verified'
    }
    foreach ($spec in $suites) {
        $name = $spec.Name
        $target = "files/benchmark-input/$name.json"
        & $Adb @deviceArgs shell run-as dev.animetts test -e $target
        if ($LASTEXITCODE -eq 0) { throw "A fixture named $name is already staged on the device" }
        $stage = "/data/local/tmp/animetts-nav-$([Guid]::NewGuid().ToString('N')).json"
        try {
            Invoke-Device push $spec.Path $stage
            Invoke-Device shell run-as dev.animetts mkdir -p files/benchmark-input
            Invoke-Device shell run-as dev.animetts cp $stage $target
            $log = Invoke-Device shell am instrument -w -r -e mode navigation-hybrid -e suite $name dev.animetts.test/dev.animetts.test.MatrixInstrumentation
            $directory = (New-Item -ItemType Directory -Force (Join-Path $outputRoot $name)).FullName
            $log | Set-Content -LiteralPath (Join-Path $directory 'instrumentation.log') -Encoding utf8
            if ($log -notcontains 'INSTRUMENTATION_CODE: -1') { throw "Instrumentation failed for $name" }
            $measurement = Join-Path $directory 'measurements.json'
            Read-AppFile "files/benchmark-output/$name/measurements.json" $measurement
            $report = Get-Content -LiteralPath $measurement -Raw | ConvertFrom-Json
            foreach ($case in $report.runs) {
                if ($case.id -cnotmatch '^[a-z0-9-]{1,60}$') { throw 'Invalid WAV name in measurement report' }
                Read-AppFile "files/benchmark-output/$name/$($case.id).wav" (Join-Path $directory "$($case.id).wav")
            }
            "Saved $($report.runs.Count) measured WAVs for $name"
        } finally {
            Invoke-Device shell rm -f -- $stage
            Invoke-Device shell run-as dev.animetts rm -f -- $target
        }
    }
} finally {
    if ($airplane -eq '0') { Invoke-Device shell cmd connectivity airplane-mode disable }
    else { Invoke-Device shell cmd connectivity airplane-mode enable }
    if ($wifi -eq 'Wifi is enabled') { Invoke-Device shell svc wifi enable }
    else { Invoke-Device shell svc wifi disable }
    if (-not (Wait-Radios $airplane $wifi)) {
        throw 'The original radio state could not be verified after the test'
    }
}
