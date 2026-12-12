<#
.SYNOPSIS
Collects local evidence while scrolling an already open RustGram list.
.DESCRIPTION
Open the screen to compare and leave the phone untouched during this check.
Uses eight vertical swipes, checks foreground before every swipe, and records
screenshots, installed version, frame statistics, memory, and new process crashes.
Does not install, launch, stop, clear logs, send messages, or change settings.
Results may contain personal information and must stay outside the repository.
Compare the same screen, theme, device settings, and content before/after a change.
Read raw frame percentiles and BOTH jank counters; a zero modern jank counter is
not proof of smooth rendering when legacy counters or frame times disagree.
.EXAMPLE
pwsh -File Tools/tests/android_smoke.ps1 -Adb D:\platform-tools\adb.exe `
  -Serial 192.168.0.179:42751 -ScreenLabel chats-before
#>
[CmdletBinding()]
param(
    [string]$Adb = 'adb',
    [Parameter(Mandatory = $true)][string]$Serial,
    [string]$OutputDirectory,
    [Parameter(Mandatory = $true)][string]$ScreenLabel
)
$ErrorActionPreference = 'Stop'
$rgPackage = 'me.s0nd3r.rustgram'
$rgAdbPath = (Get-Command $Adb -CommandType Application -ErrorAction Stop).Source
$rgStarted = [DateTime]::UtcNow
$rgRunId = $rgStarted.ToString('yyyyMMdd-HHmmss-fff')
if ([string]::IsNullOrWhiteSpace($OutputDirectory)) {
    $OutputDirectory = Join-Path ([IO.Path]::GetTempPath()) "rustgram-smoke-$rgRunId"
}
if (-not [IO.Path]::IsPathRooted($OutputDirectory)) {
    $OutputDirectory = Join-Path (Get-Location).Path $OutputDirectory
}
$OutputDirectory = [IO.Path]::GetFullPath($OutputDirectory)
$rgRepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path.TrimEnd('\', '/')
if ($OutputDirectory.Equals($rgRepoRoot, [StringComparison]::OrdinalIgnoreCase) -or
    $OutputDirectory.StartsWith($rgRepoRoot + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Choose an OutputDirectory outside the repository: screenshots and logs can contain personal data.'
}
if (Test-Path -LiteralPath $OutputDirectory) {
    if (Get-ChildItem -LiteralPath $OutputDirectory -Force | Select-Object -First 1) {
        throw 'OutputDirectory must be empty to avoid overwriting another run.'
    }
} else {
    New-Item -ItemType Directory -Path $OutputDirectory | Out-Null
}

function Invoke-RgAdb([string[]]$Arguments) {
    # adb prints successful transfer progress to stderr too.
    $ErrorActionPreference = 'Continue'
    $rgOutput = & $rgAdbPath -s $Serial @Arguments 2>&1
    $rgExit = $LASTEXITCODE
    $rgText = ($rgOutput | ForEach-Object { $_.ToString() }) -join "`n"
    if ($rgExit -ne 0) { throw "adb exited ${rgExit}: $rgText" }
    return $rgText
}

function Assert-RgForeground {
    $rgActivities = Invoke-RgAdb @('shell', 'dumpsys', 'activity', 'activities')
    $rgResumed = @($rgActivities -split "`n" | Where-Object { $_ -match '^\s*topResumedActivity=' })
    if ($rgResumed.Count -eq 0) {
        $rgResumed = @($rgActivities -split "`n" | Where-Object { $_ -match '^\s*mResumedActivity:' })
    }
    if ($rgResumed.Count -ne 1 -or $rgResumed[0] -notmatch 'me\.s0nd3r\.rustgram/') {
        throw 'RustGram is not the single resumed app. Open the intended list and run again.'
    }
    $rgWindows = Invoke-RgAdb @('shell', 'dumpsys', 'window')
    $rgFocus = @($rgWindows -split "`n" | Where-Object { $_ -match '^\s*mCurrentFocus=' })
    if ($rgFocus.Count -gt 0 -and $rgFocus[0] -notmatch 'me\.s0nd3r\.rustgram/') {
        throw 'Another window has focus; no swipe was sent.'
    }
}

function Save-RgScreenshot([string]$Name) {
    $rgRemote = "/sdcard/rustgram-smoke-$rgRunId-$Name.png"
    Invoke-RgAdb @('shell', 'screencap', '-p', $rgRemote) | Out-Null
    try {
        Invoke-RgAdb @('pull', $rgRemote, (Join-Path $OutputDirectory "$Name.png")) | Out-Null
    } finally {
        Invoke-RgAdb @('shell', 'rm', $rgRemote) | Out-Null
    }
}

$rgMetadata = [ordered]@{
    startedUtc = $rgStarted.ToString('o')
    screenLabel = $ScreenLabel
    serial = $Serial
    package = $rgPackage
    result = 'running'
    swipeCount = 0
    swipeDurationMs = 400
    collectionErrors = @()
    note = 'Raw frame times and modern/legacy jank counters must be assessed together. This is not a battery or network latency benchmark.'
}
$rgFailure = $null
$rgAppPid = $null
$rgLogStart = $null
try {
    Assert-RgForeground
    $rgMetadata.device = [ordered]@{}
    foreach ($rgProperty in @('ro.product.manufacturer', 'ro.product.model', 'ro.build.version.release', 'ro.build.version.sdk', 'ro.build.fingerprint')) {
        $rgMetadata.device[$rgProperty] = (Invoke-RgAdb @('shell', 'getprop', $rgProperty)).Trim()
    }
    $rgPackageInfo = Invoke-RgAdb @('shell', 'dumpsys', 'package', $rgPackage)
    $rgMetadata.installedPackage = @($rgPackageInfo -split "`n" | Where-Object { $_ -match 'versionCode=|versionName=|firstInstallTime=|lastUpdateTime=' } | ForEach-Object { $_.Trim() })
    $rgAppPid = (Invoke-RgAdb @('shell', 'pidof', $rgPackage)).Trim().Split(' ')[0]
    if ($rgAppPid -notmatch '^\d+$') { throw 'Cannot identify the running RustGram process.' }
    $rgMetadata.processId = $rgAppPid
    $rgLogStart = (Invoke-RgAdb @('shell', 'date', '+%m-%d_%H:%M:%S.000')).Trim().Replace('_', ' ')
    $rgMetadata.deviceLogStart = $rgLogStart
    Save-RgScreenshot 'before'
    # PNG dimensions reflect display rotation and overrides, unlike wm size.
    $rgPng = [IO.File]::ReadAllBytes((Join-Path $OutputDirectory 'before.png'))
    if ($rgPng.Length -lt 24 -or $rgPng[0] -ne 137 -or $rgPng[1] -ne 80) { throw 'Invalid screenshot PNG.' }
    $rgWidth = [int]($rgPng[16] * 16777216 + $rgPng[17] * 65536 + $rgPng[18] * 256 + $rgPng[19])
    $rgHeight = [int]($rgPng[20] * 16777216 + $rgPng[21] * 65536 + $rgPng[22] * 256 + $rgPng[23])
    if ($rgWidth -lt 320 -or $rgHeight -lt 320) { throw 'Unexpected display dimensions.' }
    $rgX = [int]($rgWidth * 0.5)
    $rgTop = [int]($rgHeight * 0.25)
    $rgBottom = [int]($rgHeight * 0.78)
    $rgMetadata.display = @{ width = $rgWidth; height = $rgHeight }
    $rgMetadata.gesture = @{ x = $rgX; top = $rgTop; bottom = $rgBottom; pairs = 4 }
    Invoke-RgAdb @('shell', 'dumpsys', 'gfxinfo', $rgPackage, 'reset') |
        Set-Content -LiteralPath (Join-Path $OutputDirectory 'gfx-reset.txt') -Encoding UTF8
    for ($rgPair = 0; $rgPair -lt 4; $rgPair++) {
        foreach ($rgDown in @($false, $true)) {
            Assert-RgForeground
            $rgFrom = if ($rgDown) { $rgTop } else { $rgBottom }
            $rgTo = if ($rgDown) { $rgBottom } else { $rgTop }
            Invoke-RgAdb @('shell', 'input', 'swipe', "$rgX", "$rgFrom", "$rgX", "$rgTo", '400') | Out-Null
            $rgMetadata.swipeCount++
            Start-Sleep -Milliseconds 250
        }
    }
    Assert-RgForeground
    Save-RgScreenshot 'after'
    $rgEndPid = (Invoke-RgAdb @('shell', 'pidof', $rgPackage)).Trim().Split(' ')[0]
    if ($rgEndPid -ne $rgAppPid) { throw 'RustGram process changed during the run; inspect crash logs.' }
    $rgMetadata.result = 'completed'
} catch {
    $rgFailure = $_
    $rgMetadata.result = 'failed'
    $rgMetadata.error = $_.Exception.Message
} finally {
    $rgCollections = @{
        'frames.txt' = @('shell', 'dumpsys', 'gfxinfo', $rgPackage, 'framestats')
        'memory.txt' = @('shell', 'dumpsys', 'meminfo', $rgPackage)
    }
    if ($rgAppPid -and $rgLogStart) {
        $rgCollections['crashes.txt'] = @('logcat', '-b', 'crash', '-d', '-v', 'threadtime', '-T', $rgLogStart, "--pid=$rgAppPid")
    }
    foreach ($rgCollection in $rgCollections.GetEnumerator()) {
        try {
            Invoke-RgAdb $rgCollection.Value |
                Set-Content -LiteralPath (Join-Path $OutputDirectory $rgCollection.Key) -Encoding UTF8
        } catch {
            $rgMetadata.collectionErrors += "$($rgCollection.Key): $($_.Exception.Message)"
        }
    }
    if ($rgMetadata.collectionErrors.Count -gt 0) { $rgMetadata.result = 'failed' }
    $rgMetadata.completedUtc = [DateTime]::UtcNow.ToString('o')
    $rgMetadata | ConvertTo-Json -Depth 6 |
        Set-Content -LiteralPath (Join-Path $OutputDirectory 'metadata.json') -Encoding UTF8
}
if ($rgFailure) { throw $rgFailure }
if ($rgMetadata.result -ne 'completed') { throw "Evidence collection failed. Inspect $OutputDirectory\metadata.json" }
Write-Output "Evidence saved to $OutputDirectory"
