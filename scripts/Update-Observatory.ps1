#requires -Version 5.1
<#
.SYNOPSIS
Downloads a specific successful main-branch build, then invokes the verified installer.
.EXAMPLE
.\Update-Observatory.ps1 -ProfilePath 'C:\Games\CurseForge\minecraft\Instances\Observatory Test' -RunId 123456789
.NOTES
Requires GitHub CLI (gh) authenticated locally. Never put a token in this script.
Without RunId, selects the most recent successful main push build and prints its identity.
#>
[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'Medium')]
param(
    [Parameter(Mandatory)][string]$ProfilePath,
    [ValidatePattern('^\d+$')][string]$RunId,
    [ValidatePattern('^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$')][string]$Repository = 'dominic-pasquarelli/observatory'
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'ObservatoryDistribution.psm1') -Force
Get-Command gh -ErrorAction Stop | Out-Null
Get-ObservatoryModsDirectory -ProfilePath $ProfilePath | Out-Null
Assert-MinecraftStopped
if (!$RunId) {
    $runsText = & gh run list --repo $Repository --workflow build.yml --branch main --event push --status success --limit 1 --json databaseId
    if ($LASTEXITCODE -ne 0) { throw 'Cannot list builds; verify local gh authentication and repository access' }
    $runs = @($runsText | ConvertFrom-Json)
    if ($runs.Count -ne 1) { throw 'No successful main push build is available' }
    $RunId = [string]$runs[0].databaseId
}
$runText = & gh run view $RunId --repo $Repository --json conclusion,status,headBranch,headSha,event,workflowName,url
if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect the selected workflow run' }
$run = $runText | ConvertFrom-Json
$detailsText = & gh api "repos/$Repository/actions/runs/$RunId"
if ($LASTEXITCODE -ne 0) { throw 'Cannot verify workflow source' }
$details = $detailsText | ConvertFrom-Json
if ($details.path -ne '.github/workflows/build.yml' -or $details.head_repository.full_name -ne $Repository -or
    [string]$details.id -ne $RunId -or $details.head_sha -ne $run.headSha -or $run.headSha -notmatch '^[0-9a-f]{40}$') {
    throw 'The run is not a verified build from the Observatory repository'
}
if ($run.status -ne 'completed' -or $run.conclusion -ne 'success' -or $run.headBranch -ne 'main' -or
    $run.event -ne 'push' -or $run.workflowName -ne 'Build Observatory') {
    throw 'Only successful Observatory main-branch push builds may be installed'
}
Write-Host "Selected build $RunId at $($run.headSha)"
Write-Host $run.url
if (!$PSCmdlet.ShouldProcess($ProfilePath, "Download and install Observatory from $Repository build $RunId")) { return }

$temporary = Join-Path ([System.IO.Path]::GetTempPath()) ('observatory-update-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $temporary | Out-Null
try {
    & gh run download $RunId --repo $Repository --name observatory-neoforge-1.21.1 --dir $temporary
    if ($LASTEXITCODE -ne 0) { throw 'Download failed; build artifacts may have expired' }
    $metadata = Get-Content -LiteralPath (Join-Path $temporary 'build-metadata.json') -Raw | ConvertFrom-Json
    if ($metadata.commit -ne $run.headSha -or $metadata.jar -notmatch '^[A-Za-z0-9][A-Za-z0-9._+-]*\.jar$') {
        throw 'Artifact provenance does not match the selected build'
    }
    $jar = Join-Path $temporary $metadata.jar
    & (Join-Path $PSScriptRoot 'Install-Observatory.ps1') -JarPath $jar -ProfilePath $ProfilePath -Confirm:$false
} finally {
    # This GUID-named directory is created by this invocation and contains only its download.
    if (Test-Path -LiteralPath $temporary) { Remove-Item -LiteralPath $temporary -Recurse }
}
