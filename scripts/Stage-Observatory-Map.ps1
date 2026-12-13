#requires -Version 5.1
[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'Medium')]
param([string]$ProfilePath, [switch]$RequireCurseForge)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'ObservatoryDistribution.psm1') -Force

$assets = @('index.html', 'app.css', 'app.js', 'protocol.js', 'feed.js', 'camera.js', 'overlay.js', 'panels.js', 'navigation.js', 'navigation-geometry.js', 'navigation-draw.js', 'approach-legs.js', 'navigation-areas.js', 'navigation-controls.js', 'procedure-draw.js', 'procedure-editor.js', 'airfields-panel.js', 'procedures.js', 'trail-camera.js', 'flight-instruments.js', 'relief.js', 'relief-mesh.js', 'relief-jobs.js', 'relief-worker.js', 'overhead.js', 'airship-top.js', 'web-update.js', 'terrain-schedule.js', 'ship-controls.js', 'panel-dom.js', 'map-pick.js', 'area-survey.js', 'terrain-detail.js', 'terrain-store.js', 'chart-svg.js', 'chart-viewer.js', 'map-edit.js', 'map-editor.js', 'seed-tiles.js', 'seed-palette.js', 'seed-client.js', 'seed-explorer.js', 'seed-panel.js')
$maxBytes = 2MB
$archivePath = Join-Path $PSScriptRoot 'browser.zip'
$checksumPath = Join-Path $PSScriptRoot 'SHA256SUMS'

function Assert-LocalPath {
    param([string]$Path)
    $item = Get-Item -LiteralPath $Path -Force -ErrorAction SilentlyContinue
    if ($null -ne $item -and ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint)) {
        throw "Choose a Minecraft config path without symbolic links or junctions: $Path"
    }
}

function Read-BrowserEntry {
    param([System.IO.Compression.ZipArchiveEntry]$Entry, [long]$Maximum)
    if ($Entry.Length -le 0 -or $Entry.Length -gt $Maximum) { throw "Invalid size for browser asset $($Entry.FullName)" }
    $stream = $Entry.Open()
    $memory = [System.IO.MemoryStream]::new()
    try {
        $buffer = New-Object byte[] 4096
        while (($count = $stream.Read($buffer, 0, $buffer.Length)) -gt 0) {
            if ($memory.Length + $count -gt $Maximum) { throw "Oversized browser asset $($Entry.FullName)" }
            $memory.Write($buffer, 0, $count)
        }
        if ($memory.Length -ne $Entry.Length) { throw "Truncated browser asset $($Entry.FullName)" }
        return ,$memory.ToArray()
    } finally {
        $memory.Dispose()
        $stream.Dispose()
    }
}

if (!(Test-Path -LiteralPath $checksumPath -PathType Leaf) -or (Get-Item -LiteralPath $checksumPath).Length -gt 256) {
    throw 'Missing or oversized map SHA256SUMS'
}
$line = Get-Content -LiteralPath $checksumPath -Raw
if ($line -cnotmatch '\A([0-9a-f]{64})  browser\.zip(\r?\n)?\z') { throw 'Invalid map SHA256SUMS' }
$expected = $Matches[1]
$zip = Get-Item -LiteralPath $archivePath
if ($zip.PSIsContainer -or $zip.Length -gt $maxBytes -or
    (Get-FileHash -LiteralPath $archivePath -Algorithm SHA256).Hash.ToLowerInvariant() -cne $expected) {
    throw 'Browser ZIP checksum mismatch'
}
$archive = [System.IO.Compression.ZipFile]::OpenRead($archivePath)
try {
    $expectedNames = @('browser.json') + $assets
    if ($archive.Entries.Count -ne $expectedNames.Count) { throw 'Invalid browser ZIP entries' }
    $total = 0
    foreach ($name in $expectedNames) {
        $matchesEntry = @($archive.Entries | Where-Object { $_.FullName -ceq $name })
        if ($matchesEntry.Count -ne 1) { throw "Missing or duplicated browser ZIP entry: $name" }
        $total += $matchesEntry[0].Length
    }
    if ($total -gt $maxBytes) { throw 'Browser assets exceed the map bundle size limit' }
    $utf8 = [System.Text.UTF8Encoding]::new($false, $true)
    $entry = $archive.GetEntry('browser.json')
    $manifest = $utf8.GetString((Read-BrowserEntry $entry 4096)) | ConvertFrom-Json
    if ($manifest.PSObject.Properties.Name.Count -ne 4 -or $manifest.schemaVersion -ne 1 -or $manifest.apiVersion -ne 1 -or
        $manifest.version -cnotmatch '\A[A-Za-z0-9][A-Za-z0-9._+-]{0,99}\z' -or
        $manifest.files.PSObject.Properties.Name.Count -ne $assets.Count) { throw 'Unsupported browser manifest' }
    $version = $manifest.version
    $digest = [System.Security.Cryptography.SHA256]::Create()
    try {
        foreach ($name in $assets) {
            $hash = $manifest.files.PSObject.Properties[$name].Value
            $entry = $archive.GetEntry($name)
            $bytes = Read-BrowserEntry $entry 1MB
            $null = $utf8.GetString($bytes)
            $actual = [System.BitConverter]::ToString($digest.ComputeHash($bytes)).Replace('-', '').ToLowerInvariant()
            if ($hash -cne $actual) { throw "Browser asset checksum mismatch for $name" }
        }
    } finally { $digest.Dispose() }
} finally { $archive.Dispose() }

if (!$ProfilePath) {
    Write-Host 'In CurseForge, open the profile menu and choose Open Folder.'
    $ProfilePath = (Read-Host 'Paste the full path of the Minecraft profile').Trim().Trim('"')
}
if (!$ProfilePath -or ![System.IO.Path]::IsPathRooted($ProfilePath)) {
    throw 'Enter the full path of the Minecraft profile folder.'
}
$mods = Get-ObservatoryModsDirectory -ProfilePath $ProfilePath -RequireCurseForge:$RequireCurseForge
$config = Join-Path (Split-Path -Parent $mods) 'config'
$directory = Join-Path $config 'observatory-map'
$destination = Join-Path $directory 'browser.zip'
foreach ($path in @($config, $directory, $destination)) { Assert-LocalPath $path }

if (!$PSCmdlet.ShouldProcess($destination, "Stage Observatory map $version")) { return }
$null = [System.IO.Directory]::CreateDirectory($directory)
$temporary = Join-Path $directory ([System.Guid]::NewGuid().ToString('N') + '.tmp')
$backup = $temporary + '.previous'
try {
    [System.IO.File]::Copy($archivePath, $temporary)
    if ((Get-FileHash -LiteralPath $temporary -Algorithm SHA256).Hash.ToLowerInvariant() -cne $expected) {
        throw 'Browser ZIP changed during staging'
    }
    if ([System.IO.File]::Exists($destination)) {
        [System.IO.File]::Replace($temporary, $destination, $backup)
    } else {
        [System.IO.File]::Move($temporary, $destination)
    }
} catch {
    if ([System.IO.File]::Exists($backup) -and ![System.IO.File]::Exists($destination)) {
        [System.IO.File]::Move($backup, $destination)
    }
    throw
} finally {
    if ([System.IO.File]::Exists($temporary)) { [System.IO.File]::Delete($temporary) }
    if ([System.IO.File]::Exists($destination) -and [System.IO.File]::Exists($backup)) { [System.IO.File]::Delete($backup) }
}
Write-Host "Staged Observatory map $version at $destination"
Write-Host 'Open Settings and choose Apply update in the management browser link, or run /observatory_map reload.'
