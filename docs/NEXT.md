---
title: Current work and resume point
status: living
updated: 2026-11-28
---

# Current work and resume point

## Active focus

Install alpha.8 in a cloned CurseForge profile using the [offline Windows bundle](TESTING_AND_UPDATES.md#install-from-a-downloaded-bundle). Keep Minecraft 1.21.1 and NeoForge 21.1.265. In a copied world, [click a fence, locate an animal, and highlight a horse pair](MOB_TERRAIN.md#inspect-a-pen). Install the same build on the inspecting client and server when testing full server diagnostics.

## Current evidence

| Area | State |
| --- | --- |
| Alpha.8 local verification | 48 Java unit tests, 25 dedicated-server GameTests and 23 distribution tests passed. |
| Alpha.7 local verification | 48 Java unit tests, 25 dedicated-server GameTests and 20 distribution tests passed. See the [audit log](audit-log.md). |
| Alpha.7 hosted verification | Linux build, server GameTests, Windows installer and integrated Survival graphical checks passed. The client inspected a pen with a fence click, highlighted a horse pair and exercised Client view with the companion channel disabled for the test. [Build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46117603663) · [Client smoke and screenshots](https://github.com/dominic-pasquarelli/observatory/actions/runs/46117603634) |
| Alpha.6 local verification | 42 Java unit tests, 22 dedicated-server GameTests and 20 distribution tests passed. See the [audit log](audit-log.md). |
| Alpha.6 hosted verification | Linux build, server GameTests, packaging and Windows installer tests passed. The Survival client rendered the ordinary spawner panel, range outlines and blocked tiles. [Build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46115773860) · [Client smoke and screenshots](https://github.com/dominic-pasquarelli/observatory/actions/runs/46115773859) |
| Alpha.5 local verification | 37 Java unit tests, 15 dedicated-server GameTests and 20 distribution tests passed. See the [audit log](audit-log.md). |
| Alpha.5 hosted verification | Linux build, server GameTests, Windows installer and integrated Survival graphical checks passed. The client rendered the structure wireframe. [Build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46114648724) · [Client smoke and screenshots](https://github.com/dominic-pasquarelli/observatory/actions/runs/46114648717) |
| Alpha.4 local verification | 34 Java unit tests, 12 dedicated-server GameTests and 20 distribution tests passed. See the [audit log](audit-log.md). |
| Alpha.4 hosted verification | Linux target build, server GameTests, packaging and Windows installer passed. The integrated Survival client rendered the panel and a completed hostile-spawn heatmap. [Build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46113615502) · [Client smoke and screenshots](https://github.com/dominic-pasquarelli/observatory/actions/runs/46113615434) |
| Alpha.3 baseline | Linux exact-target build, nine Minecraft server GameTests, packaging and Windows installer tests passed. [Build run](https://github.com/dominic-pasquarelli/observatory/actions/runs/46111331322) |
| Connection to a dedicated server | The [multiplayer smoke](../.github/workflows/multiplayer-smoke.yml) exercises permission denial, authorized World scans and fallback on a separate vanilla server. Check the [audit log](audit-log.md) for observed results. |
| CurseForge and full Create/Aeronautics pack | Awaiting the cloned-profile playtest |
| Native CurseForge automatic updates | Awaiting an author project with an approved Release file. The [Windows updater](TESTING_AND_UPDATES.md#update-a-test-profile-on-windows) delivers verified GitHub builds to a selected profile. |
| Moving structures, other loaders and future Minecraft versions | Outside this alpha's validation scope |

## Resume in order

1. Read the latest [audit entry](audit-log.md) and inspect the current source before changing anything.
2. Review the [visual and connected-server checks](TESTING_AND_UPDATES.md#validation-gates). Include a closed pen with two eligible horses, an open gate followed by a rescan, and a client without an authorized Observatory channel.
3. Repeat in a cloned CurseForge profile with the current pack. Use the [enclosure playtest](MOB_TERRAIN.md) to check a gate and a trench on stationary terrain before investigating moving structures.

Build and install commands are in [onboarding](ONBOARDING.md) and [testing and updates](TESTING_AND_UPDATES.md). The [audit log](audit-log.md) records which version and environment each check covered.

## Deferred work and recall

| Work | Revisit when |
| --- | --- |
| More ground movement types and elevation controls | First pen and trench playtests show which terrain cases need better coverage |
| Trial spawners and more species' spawn rules | Farm playtests identify the next useful conditions and confirm the current layers' limits |
| Reachable bed checks, bell behavior and observed golem spawns | The terrain and nominal bell overlays have been validated in-game |
| Full-day capture and movement density across multiple mobs | The short single-mob recorder has evidence for sampling fidelity and resource use |
| Fabric port; Forge/Quilt qualification | NeoForge's useful inspector is stable |
| Moving-structure adapter | Exact Aeronautics/Sable versions and an in-pack test case are available |
| Open-source licensing and public binary release | Owner separately chooses licensing and publishes a reviewed release; public source does not itself grant a license |

Move completed one-off work out of the active list; retain dated evidence in the audit log or git history. [ROADMAP](ROADMAP.md) owns the broader acceptance criteria.
