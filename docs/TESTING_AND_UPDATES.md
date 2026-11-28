---
title: Testing and update workflow
status: living
updated: 2026-11-27
---

# Testing and update workflow

This is the validation and installation contract. [NEXT](NEXT.md) records the implemented subset, runnable commands, actual results and outstanding in-game checks. Plans below do not imply those checks have passed.

## A reproducible test setup

Use CurseForge's **Clone as…** action to create an Observatory test profile from the current customized pack. Keep Minecraft **1.21.1** and NeoForge **21.1.265** unchanged. Preserve a separate copy of the playthrough world; confirm the test instance points to that copy before experiments. A profile clone is not a substitute for an independent world backup.

Export a private profile ZIP containing the relevant mods/configuration and retain its manifest with a dated test record. Record manually installed mods, their versions, and configuration overrides that a generated manifest may not fully describe. Private pack testing and sharing remain independent of Observatory's public source repository.

Develop with a **64-bit JDK 21**. CI should build distributable JARs and record the commit, mod version, Minecraft version, NeoForge version, and SHA-256 checksum. A normal player installation should consume those artifacts without compiling Java locally.

## Validation gates

1. Start a minimal NeoForge client and inspect a controlled village and a livestock pen in singleplayer. Verify selection, paths, targets, villager schedules, overlay controls, GUI scaling and reconnect behavior. Follow the [enclosure playtest](MOB_TERRAIN.md) to check gate comparisons and excavation.
2. Start a dedicated server and connect an inspecting client. Verify client/server class separation, authorization, request bounds, subscription cleanup, and absent/mismatched protocol behavior.
3. Test the cloned full pack on ordinary terrain. Compare diagnostics against observed behavior, including blocked routes, changed beds/workstations, chunk unloads, and multiple nearby villagers. Record performance with overlays off and on.
4. Validate spectator selection separately. World-changing actions must require server authorization and explicit UI intent. Schedule preview must not silently change server time.
5. Treat Create Aeronautics moving structures as a separate compatibility gate. Do not infer moving-structure support from a successful launch or ground-village test.

Only report checks actually run. Where diagnostics estimate reachability or future behavior, validate their labels and limits as well as their rendering.

## Change-based validation and evidence

Start from the changed behavior and its consumers. Pure model, policy, schedule and codec changes need focused host tests for the affected contracts; client/server adapter changes additionally need a target-version build and relevant runtime smoke checks. Installer changes need staging, validation, rollback and unrelated-file preservation checks. Documentation-only edits need a link/status review, not an unrelated game build. Broaden testing when a shared dependency, failure or unresolved concern justifies it.

For each handoff, record scope, exact command, actual result, environment and deferred checks in the [audit log](audit-log.md). Distinguish these proof levels:

| Evidence | What it establishes |
| --- | --- |
| Code present | Implementation exists; no claim it compiles or runs |
| Host checks pass | The tested pure logic or tooling passed in the recorded environment |
| Target build passes | Sources compile and package against the pinned dependencies |
| Runtime smoke passes | The recorded integrated-client or dedicated-server workflow worked |
| Pack-qualified | The workflow worked with the recorded pack/configuration snapshot |

A stronger label requires its own evidence. A dependency download failure is a blocked build, not a passing or failing game test. If a layer cannot be exercised here, leave the precise command and a short observable checklist for the next session.

## Builds and installable bundles

The implementation provides a Gradle wrapper, a Python packaging validator and Windows PowerShell installation scripts. The repository is public; an open-source license has not been selected. The metadata's All Rights Reserved value is not an open-source permission grant.

From the repository root, with Java 21:

```sh
./gradlew --no-daemon check build --console=plain
./gradlew --no-daemon runGameTestServer --console=plain
python3 scripts/package_build.py --output-dir build/distribution
```

On Windows use `.\gradlew.bat` and `python` instead. Packaging needs Python 3.11 or later; installing a previously compiled bundle does not need Python or a JDK. The default bundle contains the distributable JAR, `build-metadata.json` and `SHA256SUMS`. Keep those files together. Build and runtime results belong in [NEXT](NEXT.md), not inferred from these commands.

## Install into one CurseForge profile

Keep `Install-Observatory.ps1` and `ObservatoryDistribution.psm1` together in the repository's `scripts` folder. In Windows PowerShell 5.1 or later, from the repository root:

```powershell
.\scripts\Install-Observatory.ps1 `
  -JarPath 'C:\Downloads\observatory-bundle\observatory-1.21.1-neoforge-0.1.0-alpha.2.jar' `
  -ProfilePath 'C:\Games\CurseForge\minecraft\Instances\Observatory Test' `
  -WhatIf
```

Replace both example paths with the actual bundle and cloned profile. Minecraft must be closed even for this preview. Remove `-WhatIf` to install after reviewing the selected destination. Keep the profile's original game and loader versions.

The installer validates bundle metadata, platform dependency declarations and checksums, stages and rechecks the JAR, and identifies installed Observatory files by mod metadata. It backs up those files to the profile's `observatory-backups` directory and restores them if the transaction fails. It refuses an unrecognized destination-file collision. **It never blanket-deletes the `mods` directory or changes unrelated mods, worlds or configuration.** Restart Minecraft after installation.

To roll back, close Minecraft and reinstall an earlier verified bundle using the same command. Previous Observatory JARs are also retained in the printed backup directory; do not remove other mods during recovery.

## Download a successful GitHub build

The updater uses GitHub CLI (`gh`); install it and run `gh auth login` once on the gaming PC. Do not embed credentials in a script. Once this repository has a successful `main` push build:

```powershell
.\scripts\Update-Observatory.ps1 `
  -ProfilePath 'C:\Games\CurseForge\minecraft\Instances\Observatory Test' `
  -WhatIf
```

Remove `-WhatIf` to download and install. Optionally add `-RunId 123456789` to select a particular eligible run. The script verifies the workflow identity, successful completion, `main` branch, push event and artifact commit before invoking the installer. A PR build or manual build run is not an eligible updater source. It refuses installation when no eligible artifact exists or the artifact has expired.

The [build workflow](../.github/workflows/build.yml) is configured for `main` pushes, pull requests and manual dispatch, including a real headless GameTest run and a Windows installer-test job. Installable artifacts are retained for 30 days. Downloading Actions artifacts requires GitHub sign-in even though the source repository is public; the updater uses local `gh` authentication. The [release workflow](../.github/workflows/release-draft.yml) is manual: an existing matching version tag is required, and the workflow creates an **unpublished prerelease draft**. It does not publish a release automatically. Workflow files existing is not evidence of a successful hosted run.

## Distribution test command

```sh
python3 -m unittest discover -s src/test/python -v
```

PowerShell installer tests require `pwsh` on PATH or its absolute path in `OBSERVATORY_PWSH`; report skipped tests when it is absent. Script logic has been exercised under Linux with PowerShell and mocked process discovery. Actual Windows/CurseForge installation and in-game integration remain separate validation gates.

## Primary references

- [CurseForge cloning](https://support.curseforge.com/support/solutions/articles/9000273156-cloning-a-modpack-and-setting-a-different-minecraft-version)
- [CurseForge private profile export/import](https://support.curseforge.com/support/solutions/articles/9000198501-exporting-modpacks)
- [NeoForge build and dedicated-server testing](https://docs.neoforged.net/docs/1.21.1/gettingstarted/)
- [Downloading GitHub Actions artifacts](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/download-workflow-artifacts)
- [GitHub CLI artifact downloads](https://cli.github.com/manual/gh_run_download)
