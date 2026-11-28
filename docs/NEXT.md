---
title: Current work and resume point
status: living
updated: 2026-11-28
---

# Current work and resume point

## Active focus

Prepare alpha.3 for a first visual playtest using Minecraft 1.21.1, NeoForge 21.1.265 and Java 21. It adds [world overlays](ONBOARDING.md#world-overlay-controls) for hostile spawn candidates, block light and chunk activity. Install matching alpha.3 versions on the inspecting client and server for protocol 3.

## Current evidence

| Area | State |
| --- | --- |
| Alpha.3 exact-target build | 24 Java unit tests, nine dedicated-server GameTests, and 20 distribution tests passed locally. See the [audit log](audit-log.md). |
| Alpha.3 hosted build | Linux target build, server GameTests, packaging, and Windows installer tests passed. [Installable artifact and checks](https://github.com/dominic-pasquarelli/observatory/actions/runs/46111331322) |
| Alpha.2 exact-target build and server GameTests | 21 Java unit tests and seven Minecraft server GameTests passed locally. See the [audit record](audit-log.md) for the fixtures. |
| Alpha.2 hosted build and distribution | Linux build, seven server GameTests, artifact upload and Windows installer tests passed. [Build run](https://github.com/dominic-pasquarelli/observatory/actions/runs/46108880143) |
| Visual client and connection to a dedicated server | Awaiting an in-game session |
| CurseForge and full Create/Aeronautics pack | Awaiting the cloned-profile playtest |
| Native CurseForge automatic updates | Awaiting an author project with an approved Release file. The [Windows updater](TESTING_AND_UPDATES.md#update-a-test-profile-on-windows) delivers verified GitHub builds to a selected profile. |
| Moving structures, other loaders and future Minecraft versions | Outside this alpha's validation scope |

## Resume in order

1. Read the latest [audit entry](audit-log.md) and inspect the current source before changing anything.
2. Run the [visual and connected-server checks](TESTING_AND_UPDATES.md#validation-gates), including a lit and unlit floor, more than one GUI scale, and permitted access in all four game modes.
3. Repeat in a cloned CurseForge profile with the current pack. Use the [enclosure playtest](MOB_TERRAIN.md) to check a gate and a trench on stationary terrain before investigating moving structures.

Build and install commands are in [onboarding](ONBOARDING.md) and [testing and updates](TESTING_AND_UPDATES.md). The audit log records which version and environment each check covered, including the [alpha.1 CI result](https://github.com/dominic-pasquarelli/observatory/actions/runs/46107565789).

## Deferred work and recall

| Work | Revisit when |
| --- | --- |
| More ground movement types and elevation controls | First pen and trench playtests show which terrain cases need better coverage |
| Full breeding/bell/golem explanations | Exact target mechanics are checked and basic overlays work |
| Recorded movement and villager-day playback | Observation fidelity and retention budgets are established |
| Fabric port; Forge/Quilt qualification | NeoForge's useful inspector is stable |
| Moving-structure adapter | Exact Aeronautics/Sable versions and an in-pack test case are available |
| Open-source licensing and public binary release | Owner separately chooses licensing and publishes a reviewed release; public source does not itself grant a license |

Move completed one-off work out of the active list; retain dated evidence in the audit log or git history. [ROADMAP](ROADMAP.md) owns the broader acceptance criteria.
