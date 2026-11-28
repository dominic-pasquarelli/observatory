#requires -Version 5.1
[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'Medium')]
param([string]$ProfilePath)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$metadata = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'build-metadata.json') -Raw | ConvertFrom-Json
if ($metadata.jar -notmatch '^[A-Za-z0-9][A-Za-z0-9._+-]*\.jar\z') {
    throw 'The bundle metadata must identify a JAR filename.'
}
if (!$ProfilePath) {
    Write-Host 'In CurseForge, open the test profile menu and choose Open Folder.'
    $ProfilePath = (Read-Host 'Paste the full path of your CurseForge test profile').Trim().Trim('"')
}
if (!$ProfilePath -or ![System.IO.Path]::IsPathRooted($ProfilePath)) {
    throw 'Enter the full path of your CurseForge test profile folder.'
}

$PSBoundParameters['ProfilePath'] = $ProfilePath
$jarPath = Join-Path $PSScriptRoot $metadata.jar
& (Join-Path $PSScriptRoot 'Install-Observatory.ps1') -JarPath $jarPath -RequireCurseForge @PSBoundParameters
