# Testing and update plan

**Status: proposed and unimplemented.** No build workflow, updater, release JAR, or automated test suite is supplied by this document.

## A reproducible test setup

Use CurseForge's **Clone as…** action to create an Observatory test profile from the current customized pack. Keep Minecraft **1.21.1** and NeoForge **21.1.265** unchanged. Preserve a separate copy of the playthrough world; confirm the test instance points to that copy before experiments. A profile clone is not a substitute for an independent world backup.

Export a private profile ZIP containing the relevant mods/configuration and retain its manifest with a dated test record. Record manually installed mods, their versions, and configuration overrides that a generated manifest may not fully describe. Neither the pack nor Observatory's source needs to become public for private testing or distribution.

Develop with a **64-bit JDK 21**. CI should build distributable JARs and record the commit, mod version, Minecraft version, NeoForge version, and SHA-256 checksum. A normal player installation should consume those artifacts without compiling Java locally.

## Validation gates

1. Start a minimal NeoForge client and inspect controlled villages in singleplayer. Verify selection, paths, destinations, schedule display, disabled overlays, and clean disconnect/reconnect behavior.
2. Start a dedicated server and connect an inspecting client. Verify client/server class separation, authorization, request bounds, subscription cleanup, and absent/mismatched protocol behavior.
3. Test the cloned full pack on ordinary terrain. Compare diagnostics against observed behavior, including blocked routes, changed beds/workstations, chunk unloads, and multiple nearby villagers. Record performance with overlays off and on.
4. Validate spectator selection separately. World-changing actions must require server authorization and explicit UI intent. Schedule preview must not silently change server time.
5. Treat Create Aeronautics moving structures as a separate compatibility gate. Do not infer moving-structure support from a successful launch or ground-village test.

Only report checks actually run. Where diagnostics estimate reachability or future behavior, validate their labels and limits as well as their rendering.

## Private builds and simple updates

The proposed pipeline is: commit → GitHub Actions build → versioned artifact or release → local updater → restart Minecraft. Private repository downloads require authenticated repository access. GitHub CLI can reuse local sign-in, avoiding a token embedded in a script or the mod.

A future PowerShell updater should:

- Store one explicitly selected CurseForge test-profile path.
- Resolve a specific successful build from the intended repository, branch, and workflow, or an explicitly selected release.
- Download into staging, validate expected Minecraft/loader metadata and checksum, and show the selected version before installation.
- Require Minecraft to be closed before replacing its mod JAR.
- Back up the currently installed Observatory JAR and atomically install the replacement where possible.
- Replace only files it positively identifies as Observatory artifacts. **Never blanket-delete a `mods` directory, use broad deletion patterns, or touch unrelated mods, worlds, or configuration.**
- Retain the previous working version for rollback and report the installed commit/version.

An updater shortcut could make this a single action after initial setup. Java mod changes require a Minecraft restart; do not promise hot loading through a resource reload. Use persistent versioned releases for convenient rollback because Actions artifacts expire according to repository retention settings.

## Primary references

- [CurseForge cloning](https://support.curseforge.com/support/solutions/articles/9000273156-cloning-a-modpack-and-setting-a-different-minecraft-version)
- [CurseForge private profile export/import](https://support.curseforge.com/support/solutions/articles/9000198501-exporting-modpacks)
- [NeoForge build and dedicated-server testing](https://docs.neoforged.net/docs/1.21.1/gettingstarted/)
- [Downloading GitHub Actions artifacts](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/download-workflow-artifacts)
- [GitHub CLI artifact downloads](https://cli.github.com/manual/gh_run_download)
