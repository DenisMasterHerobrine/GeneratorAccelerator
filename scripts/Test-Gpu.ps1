<#
.SYNOPSIS
Runs a focused correctness or performance group with a total wall-clock budget below one hour.
.EXAMPLE
.\scripts\Test-Gpu.ps1 -Group Worldgen -Scenario perChunk -Precision auto
.EXAMPLE
.\scripts\Test-Gpu.ps1 -Group Perf -Scenario vanilla -Precision fp64
#>
[CmdletBinding()]
param(
    [ValidateSet('Cpu','Compiler','Device','Surface','Worldgen','Lifecycle','Perf','BuildPerf','All')]
    [string]$Group = 'Compiler',
    [ValidateSet('all','vanilla','perChunk','liquids','extern','empty','surface')]
    [string]$Scenario,
    [ValidateSet('all','fp64','auto')]
    [string]$Precision,
    [ValidateRange(1,55)][int]$BudgetMinutes = 55,
    [ValidateRange(2,64)][int]$Side = 32,
    [ValidateRange(1,20)][int]$Warmups = 5,
    [ValidateRange(3,20)][int]$Rounds = 5
)
$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$runLock = $null
trap { if ($runLock) { $runLock.Dispose() }; throw $_ }
$lockPath = Join-Path $repoRoot 'build/migration/gpu-test-run.lock'
New-Item -ItemType Directory -Force -Path (Split-Path $lockPath) | Out-Null
try { $runLock = [IO.File]::Open($lockPath, [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None) }
catch { throw 'Another Test-Gpu.ps1 run is active in this workspace; run GPU measurements sequentially.' }
$taskByGroup = @{Cpu='testCpu'; Compiler='testGpuCompiler'; Device='testGpuDevice'; Surface='testGpuSurface'; Worldgen='testGpuWorldgen'; Lifecycle='testGpuLifecycle'; Perf='testGpuPerf'; BuildPerf='testGpuBuildPerf'; All='testGpuAll'}
$runName = (Get-Date -Format 'yyyyMMdd-HHmmss-fff') + '-' + $Group.ToLowerInvariant()
$runDirectory = Join-Path $repoRoot "build/migration/runs/$runName"
New-Item -ItemType Directory -Force -Path $runDirectory | Out-Null
$arguments = @((':fabric:' + $taskByGroup[$Group]), '--no-configuration-cache', '--no-daemon')
if ($Scenario) { $arguments += '-PgpuScenario=' + $Scenario }
if ($Precision) { $arguments += '-PgpuPrecision=' + $Precision }
if ($Group -eq 'Worldgen' -and $Scenario) { $arguments += @('--tests', '*GpuBackendComparisonTest*') }
if ($Group -eq 'Perf') { $arguments += @("-Dga2.compare.side=$Side", "-Dga2.compare.warmups=$Warmups", "-Dga2.compare.rounds=$Rounds") }
$arguments += '-Dga2.compare.output=' + (Join-Path $runDirectory 'measurements')
# A PowerShell child avoids cmd.exe quoting ambiguities in repository and output paths containing spaces.
$quoted = $arguments | ForEach-Object { "'" + $_.Replace("'", "''") + "'" }
$body = "Set-Location -LiteralPath '" + $repoRoot.Replace("'", "''") + "'`n" + '$env:CI = ''true''' + "`n& './gradlew.bat' " + ($quoted -join ' ') + "`n" + 'exit $LASTEXITCODE'
$encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($body))
$shellPath = (Get-Process -Id $PID).Path
$outLog = Join-Path $runDirectory 'gradle.log'
$errLog = Join-Path $runDirectory 'stderr.log'
$stopwatch = [Diagnostics.Stopwatch]::StartNew()
$process = Start-Process -FilePath $shellPath -ArgumentList @('-NoProfile','-NonInteractive','-EncodedCommand',$encoded) -WorkingDirectory $repoRoot -WindowStyle Hidden -PassThru -RedirectStandardOutput $outLog -RedirectStandardError $errLog
Write-Host "Group $Group; budget $BudgetMinutes min; logs: $runDirectory"
while (-not $process.WaitForExit(1000)) {
    if ($stopwatch.Elapsed.TotalMinutes -ge $BudgetMinutes) {
        # /T kills this test's child process tree, including its Gradle client and test worker.
        & taskkill.exe /PID $process.Id /T /F | Out-Null
        @{group=$Group; status='timeout'; budgetMinutes=$BudgetMinutes; elapsedSeconds=$stopwatch.Elapsed.TotalSeconds} | ConvertTo-Json | Set-Content (Join-Path $runDirectory 'summary.json')
        throw "Group $Group exceeded its wall-clock budget. Partial logs: $runDirectory"
    }
}
$process.WaitForExit()
$logText = Get-Content -LiteralPath $outLog -Raw
Get-Content -LiteralPath $outLog -Tail 16
if ((Get-Item -LiteralPath $errLog).Length) { Get-Content -LiteralPath $errLog -Tail 8 }
$suiteNames = if ($Group -eq 'All') { @('testGpuCompiler','testGpuDevice','testGpuSurface','testGpuWorldgen','testGpuLifecycle') } else { @($taskByGroup[$Group]) }
$summary = [ordered]@{group=$Group; elapsedSeconds=[math]::Round($stopwatch.Elapsed.TotalSeconds,3); exitCode=$process.ExitCode; suites=0; tests=0; skipped=0; failures=0; errors=0}
foreach ($suiteName in $suiteNames) {
    $xmlRoot = Join-Path $repoRoot "fabric/build/test-results/$suiteName"
    $archiveRoot = Join-Path $runDirectory "junit/$suiteName"
    New-Item -ItemType Directory -Force -Path $archiveRoot | Out-Null
    Get-ChildItem -LiteralPath $xmlRoot -Filter 'TEST-*.xml' -ErrorAction SilentlyContinue | ForEach-Object {
        Copy-Item -LiteralPath $_.FullName -Destination $archiveRoot
        [xml]$report = Get-Content -LiteralPath $_.FullName -Raw
        $summary.suites++; $summary.tests += [int]$report.testsuite.tests; $summary.skipped += [int]$report.testsuite.skipped
        $summary.failures += [int]$report.testsuite.failures; $summary.errors += [int]$report.testsuite.errors
    }
}
$summary | ConvertTo-Json | Set-Content (Join-Path $runDirectory 'summary.json')
if ($process.ExitCode -ne 0 -or $logText -notmatch 'BUILD SUCCESSFUL' -or $summary.tests -eq 0 -or $logText -match ':fabric:testGpu\w* NO-SOURCE') { throw "Group $Group failed or discovered no tests. See $runDirectory" }
Write-Host "Completed $($summary.tests) cases in $($summary.elapsedSeconds) seconds. Results: $runDirectory"
$runLock.Dispose()
