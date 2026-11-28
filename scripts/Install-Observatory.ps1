#requires -Version 5.1
<#
.SYNOPSIS
Installs a verified Observatory bundle into one explicitly selected profile.
.EXAMPLE
.\Install-Observatory.ps1 -JarPath .\bundle\observatory-1.21.1-neoforge-0.1.0-alpha.1.jar -ProfilePath 'C:\Games\CurseForge\minecraft\Instances\Observatory Test' -WhatIf
#>
[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'Medium')]
param(
    [Parameter(Mandatory)][string]$JarPath,
    [Parameter(Mandatory)][string]$ProfilePath,
    [string]$MetadataPath,
    [string]$ChecksumPath,
    [switch]$RequireCurseForge
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'ObservatoryDistribution.psm1') -Force

$bundle = Test-ObservatoryBundle -JarPath $JarPath -MetadataPath $MetadataPath -ChecksumPath $ChecksumPath
$mods = Get-ObservatoryModsDirectory -ProfilePath $ProfilePath -RequireCurseForge:$RequireCurseForge
Assert-MinecraftStopped
$existing = @()
foreach ($file in (Get-ChildItem -LiteralPath $mods -File -Filter '*.jar')) {
    try { $info = Get-ObservatoryJarInfo -Path $file.FullName } catch { continue }
    if ($null -ne $info) { $existing += $file }
}
$destination = Join-Path $mods $bundle.Jar.Name
if ((Test-Path -LiteralPath $destination) -and $destination -notin @($existing | ForEach-Object FullName)) {
    throw 'Destination filename belongs to an unrecognized JAR; refusing replacement'
}
if ($existing.Count -eq 1 -and (Get-FileHash -LiteralPath $existing[0].FullName -Algorithm SHA256).Hash -eq $bundle.Metadata.sha256) {
    Write-Host "Observatory $($bundle.Metadata.modVersion) is already installed."
    return
}
if (!$PSCmdlet.ShouldProcess($mods, "Install Observatory $($bundle.Metadata.modVersion); back up $($existing.Count) previous Observatory JAR(s)")) { return }

$profile = (Get-Item -LiteralPath $ProfilePath).FullName
$backupRoot = Join-Path $profile 'observatory-backups'
$backup = Join-Path $backupRoot ((Get-Date -Format 'yyyyMMdd-HHmmss-fff') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$stage = Join-Path $mods ('.observatory-' + [guid]::NewGuid().ToString('N') + '.tmp')
$installed = $false
$moved = @()
try {
    # Stage and recheck before touching any installed artifact.
    Copy-Item -LiteralPath $bundle.Jar.FullName -Destination $stage
    $stagedHash = (Get-FileHash -LiteralPath $stage -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($stagedHash -ne $bundle.Metadata.sha256) { throw 'Staged JAR checksum mismatch' }
    New-Item -ItemType Directory -Path $backup -Force | Out-Null
    foreach ($old in $existing) {
        $saved = Join-Path $backup $old.Name
        Move-Item -LiteralPath $old.FullName -Destination $saved
        $moved += [pscustomobject]@{ Original = $old.FullName; Backup = $saved }
    }
    Move-Item -LiteralPath $stage -Destination $destination
    $installed = $true
    $bundle.Metadata | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $backup 'installed-build.json') -Encoding UTF8
} catch {
    # Roll back only files this transaction positively identified or created.
    if ($installed -and (Test-Path -LiteralPath $destination)) { Remove-Item -LiteralPath $destination }
    foreach ($old in $moved) {
        if (Test-Path -LiteralPath $old.Backup) { Move-Item -LiteralPath $old.Backup -Destination $old.Original }
    }
    throw
} finally {
    if (Test-Path -LiteralPath $stage) { Remove-Item -LiteralPath $stage }
}
Write-Host "Installed Observatory $($bundle.Metadata.modVersion) ($($bundle.Metadata.commit))"
Write-Host "Profile: $profile"
Write-Host "Previous Observatory files: $backup"
Write-Host 'Restart Minecraft. Other mods, worlds, and configuration were not changed.'
