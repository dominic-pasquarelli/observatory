#requires -Version 5.1
[CmdletBinding()]
param([string]$ProfilePath, [switch]$ConfigureOnly)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'ObservatoryDistribution.psm1') -Force

$configPath = Join-Path $PSScriptRoot 'observatory-profile.json'
$saveProfile = $ProfilePath -or $ConfigureOnly -or !(Test-Path -LiteralPath $configPath -PathType Leaf)
if (!$ProfilePath) {
    if ($saveProfile) {
        Write-Host 'Open the test profile in CurseForge and choose Open Folder from its menu.'
        $ProfilePath = (Read-Host 'Paste the full path to that profile folder').Trim().Trim('"')
    } else {
        $config = Get-Content -LiteralPath $configPath -Raw | ConvertFrom-Json
        if ($config.schemaVersion -ne 1) { throw 'Unsupported Observatory profile configuration' }
        $ProfilePath = $config.profilePath
    }
}
if (!$ProfilePath -or ![System.IO.Path]::IsPathRooted($ProfilePath)) {
    throw 'Enter the full path to your CurseForge test profile folder.'
}
Get-ObservatoryModsDirectory -ProfilePath $ProfilePath -RequireCurseForge | Out-Null
$ProfilePath = (Get-Item -LiteralPath $ProfilePath).FullName
if ($saveProfile) {
    @{ schemaVersion = 1; profilePath = $ProfilePath } | ConvertTo-Json |
        Set-Content -LiteralPath $configPath -Encoding UTF8
}
Write-Host "CurseForge profile $ProfilePath"
if ($ConfigureOnly) { return }
if (!(Get-Command gh -ErrorAction SilentlyContinue)) {
    throw 'Install the GitHub CLI from https://cli.github.com/, then run gh auth login once.'
}

& (Join-Path $PSScriptRoot 'Update-Observatory.ps1') -ProfilePath $ProfilePath
