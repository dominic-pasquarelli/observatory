---
title: Current work and resume point
status: living
updated: 2026-11-28
---

# Current work and resume point

## Active focus

Verify alpha.4 using Minecraft 1.21.1, NeoForge 21.1.265 and Java 21. It adds [mob route recording](ONBOARDING.md#route-recording-controls), [skylight and slime chunk overlays](ONBOARDING.md#world-overlay-controls), and [selected-villager diagnostics](VILLAGER_TOOLS.md#breeding-and-housing). Install matching alpha.4 versions on the inspecting client and server for protocol 4.

## Current evidence

| Area | State |
| --- | --- |
| Alpha.4 local verification | 34 Java unit tests, 12 dedicated-server GameTests and 20 distribution tests passed. See the [audit log](audit-log.md). |
| Alpha.4 hosted verification | Linux target build, server GameTests, packaging and Windows installer passed. The integrated Survival client rendered the panel and a completed hostile-spawn heatmap. [Build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46113615502) · [Client smoke and screenshots](https://github.com/dominic-pasquarelli/observatory/actions/runs/46113615434) |
| Alpha.3 baseline | Linux exact-target build, nine Minecraft server GameTests, packaging and Windows installer tests passed. [Build run](https://github.com/dominic-pasquarelli/observatory/actions/runs/46111331322) |
| Connection to a dedicated server | Awaiting an in-game session |
| CurseForge and full Create/Aeronautics pack | Awaiting the cloned-profile playtest |
| Native CurseForge automatic updates | Awaiting an author project with an approved Release file. The [Windows updater](TESTING_AND_UPDATES.md#update-a-test-profile-on-windows) delivers verified GitHub builds to a selected profile. |
| Moving structures, other loaders and future Minecraft versions | Outside this alpha's validation scope |

## Resume in order

1. Read the latest [audit entry](audit-log.md) and inspect the current source before changing anything.
2. Run the [visual and connected-server checks](TESTING_AND_UPDATES.md#validation-gates), including route recording, sample age, the new light and slime chunk layers, more than one GUI scale, and permitted access in all four game modes.
3. Repeat in a cloned CurseForge profile with the current pack. Use the [enclosure playtest](MOB_TERRAIN.md) to check a gate and a trench on stationary terrain before investigating moving structures.

Build and install commands are in [onboarding](ONBOARDING.md) and [testing and updates](TESTING_AND_UPDATES.md). The [audit log](audit-log.md) records which version and environment each check covered.

## Deferred work and recall

| Work | Revisit when |
| --- | --- |
| More ground movement types and elevation controls | First pen and trench playtests show which terrain cases need better coverage |
| Bed reachability, bell effect regions and golem spawn surfaces | Selected-villager details and the basic overlays are validated in-game |
| Full-day capture, multiple recorded mobs and movement density | The short single-mob recorder has evidence for sampling fidelity and resource use |
| Fabric port; Forge/Quilt qualification | NeoForge's useful inspector is stable |
| Moving-structure adapter | Exact Aeronautics/Sable versions and an in-pack test case are available |
| Open-source licensing and public binary release | Owner separately chooses licensing and publishes a reviewed release; public source does not itself grant a license |

Move completed one-off work out of the active list; retain dated evidence in the audit log or git history. [ROADMAP](ROADMAP.md) owns the broader acceptance criteria.
