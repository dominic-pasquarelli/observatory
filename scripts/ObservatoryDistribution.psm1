Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

function Read-ArchiveText {
    param([System.IO.Compression.ZipArchive]$Archive, [string]$Name)
    $entry = $Archive.GetEntry($Name)
    if ($null -eq $entry) { throw "Missing JAR entry: $Name" }
    if ($entry.Length -gt 131072) { throw "Oversized JAR metadata: $Name" }
    $stream = $entry.Open()
    $reader = [System.IO.StreamReader]::new($stream)
    try { return $reader.ReadToEnd() } finally { $reader.Dispose(); $stream.Dispose() }
}

function Get-ObservatoryJarInfo {
    [CmdletBinding()]
    param([Parameter(Mandatory)][string]$Path, [switch]$RequireTarget)
    $archive = [System.IO.Compression.ZipFile]::OpenRead($Path)
    try {
        $toml = Read-ArchiveText $archive 'META-INF/neoforge.mods.toml'
        $modTables = [regex]::Matches($toml, '(?ms)^\s*\[\[mods\]\]\s*$(.*?)(?=^\s*\[|\z)')
        $ids = @($modTables | ForEach-Object {
            $match = [regex]::Match($_.Groups[1].Value, '(?m)^\s*modId\s*=\s*"([^"]+)"\s*$')
            if ($match.Success) { $match.Groups[1].Value }
        })
        if ($ids.Count -ne 1 -or $ids[0] -ne 'observatory_debug') { return $null }
        $manifestText = Read-ArchiveText $archive 'META-INF/MANIFEST.MF'
        $unfolded = $manifestText -replace '\r?\n ', ''
        $manifest = @{}
        foreach ($line in ($unfolded -split '\r?\n')) {
            $parts = $line -split ': ', 2
            if ($parts.Count -eq 2) { $manifest[$parts[0]] = $parts[1] }
        }
        if ($RequireTarget) {
            $required = @{
                'Implementation-Title' = 'Observatory'
                'Observatory-Minecraft' = '1.21.1'
                'Observatory-Loader' = 'neoforge'
                'Observatory-NeoForge' = '21.1.265'
            }
            foreach ($key in $required.Keys) {
                if ($manifest[$key] -ne $required[$key]) { throw "Unsupported JAR $key" }
            }
            $modVersion = [regex]::Match($modTables[0].Groups[1].Value, '(?m)^\s*version\s*=\s*"([^"]+)"\s*$')
            if (!$modVersion.Success -or $manifest['Implementation-Version'] -ne $modVersion.Groups[1].Value) {
                throw 'JAR version metadata disagrees'
            }
            $dependencies = [regex]::Matches($toml, '(?ms)^\s*\[\[dependencies\.observatory_debug\]\]\s*$(.*?)(?=^\s*\[|\z)')
            $dependencyIds = @($dependencies | ForEach-Object {
                [regex]::Match($_.Groups[1].Value, '(?m)^\s*modId\s*=\s*"([^"]+)"\s*$').Groups[1].Value
            })
            if ($dependencyIds.Count -ne 2 -or 'minecraft' -notin $dependencyIds -or 'neoforge' -notin $dependencyIds) {
                throw 'Unexpected runtime dependencies'
            }
            foreach ($dependency in $dependencies) {
                $body = $dependency.Groups[1].Value
                $id = [regex]::Match($body, '(?m)^\s*modId\s*=\s*"([^"]+)"\s*$').Groups[1].Value
                $requiredRange = if ($id -eq 'minecraft') { '[1.21.1]' } else { '[21.1.265,21.2)' }
                foreach ($expected in @(@('type', 'required'), @('side', 'BOTH'), @('versionRange', $requiredRange))) {
                    $field = [regex]::Match($body, ('(?m)^\s*' + $expected[0] + '\s*=\s*"([^"]+)"\s*$'))
                    if (!$field.Success -or $field.Groups[1].Value -ne $expected[1]) { throw "Unexpected $id dependency metadata" }
                }
            }
            foreach ($entry in $archive.Entries) {
                if ($entry.FullName -match '(?i)\.jar$|^net/(minecraft|neoforged)/' -or
                    ($entry.FullName.EndsWith('.class') -and !$entry.FullName.StartsWith('dev/observatory/'))) {
                    throw 'Bundled platform classes or nested JARs are not permitted'
                }
            }
        }
        return [pscustomobject]@{ ModId = 'observatory_debug'; Version = $manifest['Implementation-Version']; Manifest = $manifest }
    } finally { $archive.Dispose() }
}

function Test-ObservatoryBundle {
    [CmdletBinding()]
    param([Parameter(Mandatory)][string]$JarPath, [string]$MetadataPath, [string]$ChecksumPath)
    $jar = Get-Item -LiteralPath $JarPath
    if ($jar.PSIsContainer -or $jar.Extension -ne '.jar') { throw 'JarPath must name a JAR file' }
    if (!$MetadataPath) { $MetadataPath = Join-Path $jar.DirectoryName 'build-metadata.json' }
    if (!$ChecksumPath) { $ChecksumPath = Join-Path $jar.DirectoryName 'SHA256SUMS' }
    $metadata = Get-Content -LiteralPath $MetadataPath -Raw | ConvertFrom-Json
    if ($metadata.schemaVersion -ne 1 -or $metadata.modId -ne 'observatory_debug' -or
        $metadata.minecraftVersion -ne '1.21.1' -or $metadata.loader -ne 'neoforge' -or
        $metadata.neoForgeVersion -ne '21.1.265' -or $metadata.jar -ne $jar.Name) {
        throw 'Bundle does not match Observatory for Minecraft 1.21.1 / NeoForge 21.1.265'
    }
    $checksums = @{}
    foreach ($line in (Get-Content -LiteralPath $ChecksumPath)) {
        $match = [regex]::Match($line, '^([0-9a-fA-F]{64})  ([A-Za-z0-9][A-Za-z0-9._+-]*)$')
        if (!$match.Success) { throw 'Invalid SHA256SUMS entry' }
        $name = $match.Groups[2].Value
        if ($checksums.ContainsKey($name)) { throw 'Duplicate SHA256SUMS entry' }
        $checksums[$name] = $match.Groups[1].Value.ToLowerInvariant()
    }
    $hash = (Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    $metadataHash = (Get-FileHash -LiteralPath $MetadataPath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($hash -ne $metadata.sha256 -or $checksums[$jar.Name] -ne $hash -or
        $checksums['build-metadata.json'] -ne $metadataHash) { throw 'Bundle checksum mismatch' }
    $info = Get-ObservatoryJarInfo -Path $jar.FullName -RequireTarget
    if ($null -eq $info -or $info.Version -ne $metadata.modVersion) { throw 'JAR does not match bundle metadata' }
    return [pscustomobject]@{ Jar = $jar; Metadata = $metadata }
}

function Assert-MinecraftStopped {
    # Conservatively refuse all Java processes when command-line visibility is unavailable.
    $processes = @(Get-CimInstance Win32_Process -Filter "Name = 'java.exe' OR Name = 'javaw.exe'")
    foreach ($process in $processes) {
        if ([string]::IsNullOrWhiteSpace($process.CommandLine) -or
            $process.CommandLine -match '(?i)minecraft|neoforge|forgeclient|bootstraplauncher|launchwrapper') {
            throw 'Close Minecraft (client and server) before installing Observatory'
        }
    }
}

function Get-ObservatoryModsDirectory {
    param([Parameter(Mandatory)][string]$ProfilePath, [switch]$RequireCurseForge)
    $profile = Get-Item -LiteralPath $ProfilePath
    if (!$profile.PSIsContainer) { throw 'ProfilePath must be an existing Minecraft profile directory' }
    $mods = Join-Path $profile.FullName 'mods'
    if (!(Test-Path -LiteralPath $mods -PathType Container)) { throw 'Profile has no existing mods directory' }
    $instance = Join-Path $profile.FullName 'minecraftinstance.json'
    if (!(Test-Path -LiteralPath $instance -PathType Leaf)) { $instance = Join-Path $profile.FullName 'mcinstance.json' }
    if ($RequireCurseForge -and !(Test-Path -LiteralPath $instance -PathType Leaf)) {
        throw 'Select a CurseForge profile folder with instance metadata.'
    }
    if (Test-Path -LiteralPath $instance -PathType Leaf) {
        $data = Get-Content -LiteralPath $instance -Raw | ConvertFrom-Json
        $loader = $data.PSObject.Properties['baseModLoader']
        $versions = @()
        foreach ($name in @('minecraftVersion', 'gameVersion')) {
            $game = $data.PSObject.Properties[$name]
            if ($game -and $game.Value) {
                if ($game.Value -isnot [string]) { throw 'CurseForge profile has an invalid Minecraft version.' }
                $versions += $game.Value
            }
        }
        if ($loader -and $loader.Value) {
            $game = $loader.Value.PSObject.Properties['minecraftVersion']
            if ($game -and $game.Value) {
                if ($game.Value -isnot [string]) { throw 'CurseForge profile has an invalid Minecraft version.' }
                $versions += $game.Value
            }
        }
        if ($RequireCurseForge -and $versions.Count -eq 0) { throw 'CurseForge profile does not identify a Minecraft version.' }
        if (@($versions | Where-Object { $_ -cne $versions[0] }).Count -gt 0) {
            throw 'CurseForge profile has conflicting Minecraft versions.'
        }
        if ($versions.Count -gt 0 -and $versions[0] -cne '1.21.1') { throw 'CurseForge profile is not Minecraft 1.21.1' }
        $loaderName = $null
        if ($loader -and $loader.Value) {
            $loaderName = $loader.Value.PSObject.Properties['name']
        }
        if ($RequireCurseForge -and (!$loaderName -or !$loaderName.Value)) { throw 'CurseForge profile does not identify a modloader.' }
        if ($loaderName -and $loaderName.Value -and $loaderName.Value -notmatch '^(?i:neoforge)[- ]21\.1\.265$') {
            throw 'CurseForge profile loader is not NeoForge 21.1.265'
        }
    }
    return (Get-Item -LiteralPath $mods).FullName
}

Export-ModuleMember -Function Get-ObservatoryJarInfo, Test-ObservatoryBundle, Assert-MinecraftStopped, Get-ObservatoryModsDirectory
