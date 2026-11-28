---
title: Current work and resume point
status: living
updated: 2026-11-27
---

# Current work and resume point

## Active focus

Build the first useful host-side Observatory foundation for Minecraft 1.21.1 / NeoForge 21.1.265 / Java 21, keeping villager inspection server-authoritative and the client GUI/rendering isolated.

The first alpha compiles and packages against the exact target. Host tests and real headless-server integration tests pass. The repository is [public](https://github.com/dominic-pasquarelli/observatory) by owner choice; no open-source license is selected, and the mod metadata currently retains All Rights Reserved. Visual, connected multiplayer, Windows and modpack qualification remain separate gates.

## Current evidence

| Area | State |
| --- | --- |
| Product and compatibility contracts | Written; see the [index](README.md) |
| Resumable documentation and decision structure | Present; documentation checks recorded in the [audit log](audit-log.md) |
| Model, request retention, request rate state, subscription policy, scheduler and bounded snapshot codec | All 21 JUnit tests pass with zero failures/errors |
| Exact-target build and distributable JAR | `check build` passed against Minecraft 1.21.1 / NeoForge 21.1.265; release JAR excludes test classes and platform libraries |
| Server inspection | Code present: authorized subscriptions, bounded nearby lists, live paths, remembered destinations, observed POIs, activity, food/sleep/age/readiness and sampled schedules |
| Client interface | Compiled: O/I bindings, `/observatory`, nearby selection, inspector, pinning, layer controls, overlays and schedule-preview slider; visual and connected-client proof pending |
| Selected terrain estimate | Collision-only scan code present; bounded radius/tiles/work with explicitly qualified results; not exact pathfinding |
| Real headless Minecraft server | All 3 required GameTests passed: authoritative collection without tested side effects, collision scan behavior, and selection/area bounds |
| Distribution tooling | Bundle validator, transactional installer and GitHub build updater present; all 13 Python/PowerShell tests pass under Linux and hosted Windows; real CurseForge installation/process discovery remain unverified |
| Hosted CI/release recipes | [First hosted run passed](https://github.com/dominic-pasquarelli/observatory/actions/runs/46107565789) for code commit `c9ef30f`: Linux build/GameTests/package upload and Windows installer tests; manual release draft remains unrun |
| Visual client, integrated workflow and network handshake | Not tested; virtual-display startup was blocked by the host's Unix socket restriction |
| Owner's full Create/Aeronautics pack | Unverified |
| Moving structures, other loaders and future MC versions | Unsupported until separately validated |

## Resume in order

1. Read the latest audit entry and inspect the current source before changing anything.
2. Package the final matching build into a verified installation bundle and inspect the hosted build after source publication.
3. Complete the first visual integrated-client and connected dedicated-server inspection pass using the [testing gates](TESTING_AND_UPDATES.md#validation-gates).
4. Install the built artifact into a cloned CurseForge test profile and validate ordinary terrain before investigating moving structures.

The included commands are documented in [onboarding](ONBOARDING.md) and [testing/installation](TESTING_AND_UPDATES.md). The [audit log](audit-log.md) records scope and limits of the checks; GameTests use controlled server fixtures, not a player's visual session or the full pack.

## Deferred work and recall

| Work | Revisit when |
| --- | --- |
| Selected-villager reachability heatmap | Live inspection and non-mutating collection are validated |
| Full breeding/bell/golem explanations | Exact target mechanics are checked and basic overlays work |
| Recorded-day playback | Observation fidelity and retention budgets are established |
| Fabric port; Forge/Quilt qualification | NeoForge's useful inspector is stable |
| Moving-structure adapter | Exact Aeronautics/Sable versions and an in-pack test case are available |
| Open-source licensing and public binary release | Owner separately chooses licensing and publishes a reviewed release; public source does not itself grant a license |

Move completed one-off work out of the active list; retain dated evidence in the audit log or git history. [ROADMAP](ROADMAP.md) owns the broader acceptance criteria.
