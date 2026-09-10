[CmdletBinding()]
param(
    [ValidateRange(4, 256)]
    [int]$MaxHeapGb = 30,

    [switch]$PreflightOnly,

    [switch]$SkipBuild,

    [ValidateRange(250, 30000)]
    [int]$MongoTimeoutMs = 2000
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Write-Section {
    param([Parameter(Mandatory = $true)][string]$Title)

    Write-Host ''
    Write-Host ("=== {0} ===" -f $Title) -ForegroundColor Cyan
}

function Read-JavaProperties {
    param([Parameter(Mandatory = $true)][string]$Path)

    $properties = [ordered]@{}
    foreach ($line in [System.IO.File]::ReadLines($Path)) {
        $trimmed = $line.Trim()
        if ($trimmed.Length -eq 0 -or $trimmed.StartsWith('#') -or $trimmed.StartsWith('!')) {
            continue
        }

        $match = [regex]::Match($line, '^\s*([^#!][^=:]*?)\s*[=:]\s*(.*?)\s*$')
        if ($match.Success) {
            $key = $match.Groups[1].Value.Trim()
            $value = $match.Groups[2].Value.Trim()
            $properties[$key] = $value
        }
    }

    return $properties
}

function Resolve-ResourcePath {
    param(
        [Parameter(Mandatory = $true)][string]$ResourceRoot,
        [Parameter(Mandatory = $true)][string]$ConfiguredPath
    )

    if ([System.IO.Path]::IsPathRooted($ConfiguredPath)) {
        return [System.IO.Path]::GetFullPath($ConfiguredPath)
    }

    return [System.IO.Path]::GetFullPath((Join-Path $ResourceRoot $ConfiguredPath))
}

function Test-TcpEndpoint {
    param(
        [Parameter(Mandatory = $true)][string]$HostName,
        [Parameter(Mandatory = $true)][int]$Port,
        [Parameter(Mandatory = $true)][int]$TimeoutMs
    )

    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $asyncResult = $client.BeginConnect($HostName, $Port, $null, $null)
        if (-not $asyncResult.AsyncWaitHandle.WaitOne($TimeoutMs, $false)) {
            return $false
        }

        $client.EndConnect($asyncResult)
        return $client.Connected
    }
    catch {
        return $false
    }
    finally {
        $client.Dispose()
    }
}

$repoRoot = [System.IO.Path]::GetFullPath($PSScriptRoot)
$moduleRoot = Join-Path $repoRoot 'CoreModule'
$pomPath = Join-Path $moduleRoot 'pom.xml'
$resourceRoot = Join-Path $moduleRoot 'src\main\resources'
$configPath = Join-Path $resourceRoot 'config.properties'
$outputRoot = Join-Path $resourceRoot 'Output'
$consoleLogPath = Join-Path $outputRoot 'full_validation_console.log'
$manifestPath = Join-Path $outputRoot 'full_validation_manifest.txt'

$issues = New-Object 'System.Collections.Generic.List[string]'
$warnings = New-Object 'System.Collections.Generic.List[string]'

Write-Section 'SmartSim full-validation preflight'
Write-Host ("Repository root : {0}" -f $repoRoot)
Write-Host ("Resource root   : {0}" -f $resourceRoot)
Write-Host ("Requested heap : {0} GiB" -f $MaxHeapGb)

if (-not (Test-Path -LiteralPath $pomPath -PathType Leaf)) {
    $issues.Add("Missing Maven project file: $pomPath")
}
if (-not (Test-Path -LiteralPath $configPath -PathType Leaf)) {
    $issues.Add("Missing simulator configuration: $configPath")
}

$mavenCommand = Get-Command 'mvn' -ErrorAction SilentlyContinue
if ($null -eq $mavenCommand) {
    $issues.Add('Maven command `mvn` was not found on PATH.')
}
else {
    Write-Host ("Maven command   : {0}" -f $mavenCommand.Source)
}

if ($issues.Count -gt 0) {
    Write-Section 'Preflight failed'
    $issues | ForEach-Object { Write-Host ("ERROR: {0}" -f $_) -ForegroundColor Red }
    exit 1
}

$properties = Read-JavaProperties -Path $configPath

Write-Section 'Effective config.properties'
foreach ($entry in ($properties.GetEnumerator() | Sort-Object Key)) {
    Write-Host ("{0}={1}" -f $entry.Key, $entry.Value)
}

$requiredResources = @(
    [pscustomobject]@{ Key = 'file.taxi.request'; Kind = 'File'; Purpose = 'Taxi/private demand' },
    [pscustomobject]@{ Key = 'file.taxi.driver'; Kind = 'File'; Purpose = 'Taxi supply' },
    [pscustomobject]@{ Key = 'file.roadnetwork'; Kind = 'File'; Purpose = 'Road graph' },
    [pscustomobject]@{ Key = 'file.emissionTable'; Kind = 'File'; Purpose = 'Emission factors' },
    [pscustomobject]@{ Key = 'file.bus.networkTopology'; Kind = 'File'; Purpose = 'Bus graph' },
    [pscustomobject]@{ Key = 'file.bus.busRouteIds'; Kind = 'File'; Purpose = 'Bus route IDs' },
    [pscustomobject]@{ Key = 'file.bus.busRouteDirectory'; Kind = 'Directory'; Purpose = 'Bus route XML directory' },
    [pscustomobject]@{ Key = 'file.bus.busStationNames'; Kind = 'File'; Purpose = 'Bus station names' },
    [pscustomobject]@{ Key = 'file.bus.busPassengerInput'; Kind = 'File'; Purpose = 'Bus demand' },
    [pscustomobject]@{ Key = 'file.bus.busHeadway'; Kind = 'File'; Purpose = 'Bus headways' },
    [pscustomobject]@{ Key = 'file.mtr.networkTopology'; Kind = 'File'; Purpose = 'MTR topology' },
    [pscustomobject]@{ Key = 'file.mtr.untraveledStations'; Kind = 'File'; Purpose = 'MTR station routing data' },
    [pscustomobject]@{ Key = 'file.mtr.networkRouteplan'; Kind = 'File'; Purpose = 'MTR route plan' },
    [pscustomobject]@{ Key = 'file.mtr.adjacentStationETA'; Kind = 'File'; Purpose = 'MTR adjacent-station ETA' },
    [pscustomobject]@{ Key = 'file.mtr.passengerTravelplan'; Kind = 'File'; Purpose = 'MTR passenger route plans' },
    [pscustomobject]@{ Key = 'file.mtr.StationExits'; Kind = 'File'; Purpose = 'MTR station exits' }
)

Write-Section 'Required input resources'
foreach ($requirement in $requiredResources) {
    if (-not $properties.Contains($requirement.Key)) {
        $issues.Add("Missing config key: $($requirement.Key)")
        Write-Host ("MISSING CONFIG  {0} ({1})" -f $requirement.Key, $requirement.Purpose) -ForegroundColor Red
        continue
    }

    $configuredPath = [string]$properties[$requirement.Key]
    if ([string]::IsNullOrWhiteSpace($configuredPath)) {
        $issues.Add("Config key has an empty path: $($requirement.Key)")
        Write-Host ("EMPTY PATH      {0} ({1})" -f $requirement.Key, $requirement.Purpose) -ForegroundColor Red
        continue
    }

    $resolvedPath = Resolve-ResourcePath -ResourceRoot $resourceRoot -ConfiguredPath $configuredPath
    $pathType = if ($requirement.Kind -eq 'Directory') { 'Container' } else { 'Leaf' }
    if (-not (Test-Path -LiteralPath $resolvedPath -PathType $pathType)) {
        $issues.Add("Missing $($requirement.Kind.ToLowerInvariant()) for $($requirement.Key): $resolvedPath")
        Write-Host ("MISSING {0,-9} {1} -> {2}" -f $requirement.Kind.ToUpperInvariant(), $requirement.Key, $resolvedPath) -ForegroundColor Red
        continue
    }

    if ($requirement.Kind -eq 'File') {
        $sizeMiB = [math]::Round((Get-Item -LiteralPath $resolvedPath).Length / 1MB, 2)
        Write-Host ("OK FILE         {0} -> {1} ({2} MiB)" -f $requirement.Key, $resolvedPath, $sizeMiB) -ForegroundColor Green
    }
    else {
        $fileCount = (Get-ChildItem -LiteralPath $resolvedPath -File -ErrorAction Stop).Count
        Write-Host ("OK DIRECTORY    {0} -> {1} ({2} files)" -f $requirement.Key, $resolvedPath, $fileCount) -ForegroundColor Green
    }
}

Write-Section 'Output directory'
if (Test-Path -LiteralPath $outputRoot -PathType Container) {
    Write-Host ("OK DIRECTORY    {0}" -f $outputRoot) -ForegroundColor Green
}
elseif ($PreflightOnly) {
    $warnings.Add("Output directory does not exist yet; a normal run will create it: $outputRoot")
    Write-Host ("WILL CREATE     {0} (normal run only)" -f $outputRoot) -ForegroundColor Yellow
}
else {
    Write-Host ("WILL CREATE     {0}" -f $outputRoot) -ForegroundColor Yellow
}

Write-Section 'MongoDB dependency'
$mongoReady = Test-TcpEndpoint -HostName 'localhost' -Port 27016 -TimeoutMs $MongoTimeoutMs
if ($mongoReady) {
    Write-Host 'OK TCP           localhost:27016' -ForegroundColor Green
}
else {
    $issues.Add('MongoDB is not reachable at localhost:27016. Bus passenger route lookup requires bus_least_interchange.plan.')
    Write-Host 'UNREACHABLE      localhost:27016' -ForegroundColor Red
}

Write-Section 'Sampling settings'
$samplingKeys = @(
    'simulation.tInitial',
    'simulation.tEnd',
    'simulation.deltaT',
    'simulation.sampleByPercentage',
    'simulation.driverNum',
    'simulation.taxiOrderSampleSize',
    'simulation.privateOrderSampleSize',
    'simulation.taxiDriverSamplePercentage',
    'simulation.multimodal.transit',
    'log.logInterval',
    'log.vehicleStatistics',
    'log.trafficflow',
    'log.globalStatistics',
    'log.emission'
)
foreach ($key in $samplingKeys) {
    if ($properties.Contains($key)) {
        Write-Host ("{0}={1}" -f $key, $properties[$key])
    }
    else {
        $warnings.Add("Sampling/logging config key is absent: $key")
        Write-Host ("MISSING {0}" -f $key) -ForegroundColor Yellow
    }
}

if ($properties.Contains('simulation.sampleByPercentage') -and
    [string]$properties['simulation.sampleByPercentage'] -eq 'off') {
    $fullSampleMinimums = @(
        [pscustomobject]@{ Key = 'simulation.taxiOrderSampleSize'; Minimum = 471206; Label = 'taxi orders' },
        [pscustomobject]@{ Key = 'simulation.privateOrderSampleSize'; Minimum = 1649171; Label = 'private-vehicle orders' },
        [pscustomobject]@{ Key = 'simulation.driverNum'; Minimum = 24000; Label = 'taxi supply rows' }
    )

    foreach ($minimumCheck in $fullSampleMinimums) {
        if (-not $properties.Contains($minimumCheck.Key)) {
            continue
        }

        $configuredCount = 0
        if ([int]::TryParse([string]$properties[$minimumCheck.Key], [ref]$configuredCount) -and
            $configuredCount -lt $minimumCheck.Minimum) {
            $warnings.Add(
                "$($minimumCheck.Key)=$configuredCount is below the available full-data count " +
                "$($minimumCheck.Minimum) ($($minimumCheck.Label))."
            )
        }
    }

if ($properties.Contains('simulation.driverNum')) {
        $warnings.Add(
            'Taxi-supply caution: the source CSV has 24,000 rows but only 3,000 unique source driver_id values; ' +
            'the current loader creates one taxi agent per selected row.'
        )
    }

    $warnings.Add(
        'Bus-demand coverage: all 8,268,284 available records are loaded, but the source covers 06:00-24:00; 00:00-06:00 contains no bus-demand records.'
    )
}

if ($properties.Contains('log.vehicleStatistics') -and
    [string]$properties['log.vehicleStatistics'] -eq 'on') {
    $warnings.Add(
        'log.vehicleStatistics=on writes vehicle-level records at log.logInterval; a five-second full-data run can create a very large output file.'
    )
}

if ($SkipBuild) {
    $launcherClass = Join-Path $moduleRoot 'target\classes\MainFunction\SmartSimLauncher.class'
    if (-not (Test-Path -LiteralPath $launcherClass -PathType Leaf)) {
        $issues.Add("-SkipBuild was requested, but the compiled launcher is missing: $launcherClass")
    }
}

if ($warnings.Count -gt 0) {
    Write-Section 'Warnings'
    $warnings | ForEach-Object { Write-Host ("WARN: {0}" -f $_) -ForegroundColor Yellow }
}

if ($issues.Count -gt 0) {
    Write-Section 'Preflight failed'
    $issues | ForEach-Object { Write-Host ("ERROR: {0}" -f $_) -ForegroundColor Red }
    Write-Host 'No build or simulation was started. This script does not copy or link missing data files.' -ForegroundColor Yellow
    exit 1
}

if ($PreflightOnly) {
    Write-Section 'Preflight passed'
    Write-Host 'All required files and MongoDB are available. No build or simulation was started.' -ForegroundColor Green
    exit 0
}

if (-not (Test-Path -LiteralPath $outputRoot -PathType Container)) {
    New-Item -ItemType Directory -Path $outputRoot -Force | Out-Null
    Write-Host ("Created output directory: {0}" -f $outputRoot) -ForegroundColor Green
}

$previousMavenOpts = $env:MAVEN_OPTS
$normalizedOutputRoot = $outputRoot.Replace('\', '/')
$env:MAVEN_OPTS = "-Xms2g -Xmx$($MaxHeapGb)g -XX:+UseG1GC -Dfile.encoding=UTF-8 -Dsmartsim.outputDir=$normalizedOutputRoot"

Write-Section 'Launch'
Write-Host ("MAVEN_OPTS={0}" -f $env:MAVEN_OPTS)
Write-Host 'Main class=MainFunction.SmartSimLauncher'
Write-Host ("Build skipped={0}" -f [bool]$SkipBuild)

$mavenArguments = @(
    '--no-transfer-progress',
    '-f', $pomPath,
    '-DskipTests'
)
if (-not $SkipBuild) {
    $mavenArguments += 'compile'
}
$mavenArguments += '-Dexec.mainClass=MainFunction.SmartSimLauncher'
$mavenArguments += '-Dexec.classpathScope=runtime'
$mavenArguments += 'org.codehaus.mojo:exec-maven-plugin:3.1.0:java'

Push-Location $repoRoot
$runId = [DateTime]::Now.ToString('yyyyMMdd-HHmmss')
$manifestLines = @(
    "run_id=$runId",
    "status=STARTED",
    "started_at=$([DateTime]::Now.ToString('o'))",
    "branch=$(git -C $repoRoot branch --show-current)",
    "simulation_window=$($properties['simulation.tInitial'])-$($properties['simulation.tEnd'])",
    "delta_t=$($properties['simulation.deltaT'])",
    "taxi_orders=$($properties['simulation.taxiOrderSampleSize'])",
    "private_orders=$($properties['simulation.privateOrderSampleSize'])",
    "taxi_supply=$($properties['simulation.driverNum'])"
)
$manifestLines | Set-Content -LiteralPath $manifestPath -Encoding UTF8
$transcriptStarted = $false
try {
    Start-Transcript -LiteralPath $consoleLogPath -Force | Out-Null
    $transcriptStarted = $true
    & $mavenCommand.Source @mavenArguments
    if ($LASTEXITCODE -ne 0) {
        throw "SmartSim Maven launch failed with exit code $LASTEXITCODE."
    }
    Add-Content -LiteralPath $manifestPath -Encoding UTF8 -Value @(
        'status=COMPLETED',
        "completed_at=$([DateTime]::Now.ToString('o'))"
    )
}
catch {
    Add-Content -LiteralPath $manifestPath -Encoding UTF8 -Value @(
        'status=FAILED',
        "failed_at=$([DateTime]::Now.ToString('o'))",
        "error=$($_.Exception.Message)"
    )
    throw
}
finally {
    if ($transcriptStarted) {
        Stop-Transcript | Out-Null
    }
    Pop-Location
    $env:MAVEN_OPTS = $previousMavenOpts
}

Write-Section 'Completed'
Write-Host ("SmartSim finished successfully. Outputs are under: {0}" -f $outputRoot) -ForegroundColor Green
Write-Host ("Console log: {0}" -f $consoleLogPath) -ForegroundColor Green
Write-Host ("Run manifest: {0}" -f $manifestPath) -ForegroundColor Green
