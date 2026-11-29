---
title: Current work and resume point
status: living
updated: 2026-11-29
---

# Current work and resume point

## Active focus

Open the alpha.25 [browser map](WORLD_MAP.md) in a cloned profile on Minecraft 1.21.1 and NeoForge 21.1.265. Start it once with `/observatory_map`. Leave the tab open while you exit and reopen the save, then check that the map reconnects in the same view. [Install the offline Windows bundle](TESTING_AND_UPDATES.md#install-from-a-downloaded-bundle)

## Current evidence

| Area | State |
| --- | --- |
| Alpha.25 browser session continuity | 95 Java tests, 30 required GameTests and 23 distribution tests passed. A Chromium tab preserved its view and resumed live layers across a pinned dedicated process restart. The fixture also verified explicit stop, key revocation and copied-save access isolation. [Browser map](WORLD_MAP.md#keep-a-tab-open-across-world-restarts) · [Audit log](audit-log.md#2026-11-29--alpha25-browser-session-continuity) |
| Alpha.24 vine and grass rendering | 90 Java tests, 30 required GameTests and 23 distribution tests passed. Exact dedicated fixtures and Chromium verified wall and ceiling attachments, both grass halves, cutout textures and dense plant batching with and without supplied vanilla assets. [Browser map](WORLD_MAP.md) · [Audit log](audit-log.md#2026-11-29--alpha24-vines-and-grass) |
| Alpha.23 fullscreen map and live diagnostics | 87 Java tests, 29 required GameTests and 23 distribution tests passed. Dedicated and integrated Survival fixtures verified diagnostics, and Chromium checked recorded routes and structure bounds in both map views. [Browser map](WORLD_MAP.md) · [Audit log](audit-log.md#2026-11-29--alpha23-fullscreen-browser-diagnostics) |
| Alpha.22 camera and explored coverage | 86 Java tests, 29 required GameTests and 23 distribution tests passed. Chromium verified lower angles and 8,192 archived chunks, and a dedicated fixture verified terrain changes, restart persistence and save isolation. [Browser map](WORLD_MAP.md) · [Audit log](audit-log.md#2026-11-29--alpha22-camera-presets-and-explored-terrain-cache) |
| Alpha.21 ladders, torches, kelp and pumps | 80 Java tests, 29 required GameTests and 23 distribution tests passed. A dedicated fixture and Chromium checked unsupported ladders, torch cutouts, submerged kelp, connected fences and directional pumps on terrain and a turning craft. [Browser map](WORLD_MAP.md) · [Audit log](audit-log.md#2026-11-29--alpha21-ladders-torches-plants-and-pumps) |
| Alpha.20 Industrialized Architecture | 76 Java tests, 29 required GameTests and 23 distribution tests passed. A dedicated fixture covered all 164 add-on block IDs and Chromium drew dense catwalks, railing variants and architecture blocks on a turning craft. [Browser map](WORLD_MAP.md) · [Audit log](audit-log.md#2026-11-29--alpha20-industrialized-architecture) |
| Alpha.19 detailed block models | 72 Java tests, 29 required GameTests and 23 distribution tests passed. The pinned dedicated fixture and Chromium verified lily pads, connected pipes, Create water wheels and propellers on a moving craft. [Browser map](WORLD_MAP.md) · [Audit log](audit-log.md#2026-11-29--alpha19-detailed-mechanical-blocks-and-lily-pads) |
| Alpha.18 sampled terrain relief | 69 Java tests, 29 required GameTests and 23 distribution tests passed. Dedicated and Chromium fixtures verified an open overhang across chunks, textured supports and a moving Aeronautics hull. [Browser map](WORLD_MAP.md) · [Audit log](audit-log.md#2026-11-29--alpha18-sampled-overhangs-and-walls) |
| Alpha.17 textured browser map | 69 Java tests, 28 required GameTests and 23 distribution tests passed. Integrated Survival picked up an active resource pack texture. The dedicated fixture reproduced all 3,462 exposed faces of a 1,722-block craft and resolved vanilla and Create textures. [Browser map](WORLD_MAP.md) · [Audit log](audit-log.md#2026-11-29--alpha17-textured-browser-map-and-continuous-hulls) |
| Alpha.16 tilted browser map | 67 Java unit tests, 28 required GameTests, 23 distribution tests and hosted Survival and multiplayer checks passed. A real craft published colored exterior geometry, moved, turned 90 degrees and disappeared on removal. Chromium rendered the captured hull and pose in the tilted view. [Browser map](WORLD_MAP.md) · [Audit log](audit-log.md#2026-11-28--alpha16-tilted-map-and-craft-geometry) |
| Alpha.15 airship telemetry | 67 Java unit tests, 28 required GameTests and hosted distribution, Survival and multiplayer checks passed. The packaged dedicated fixtures verified scoped auth, stable UUID, parent-world quaternion, native motion, trajectory breaks and removal. The full-profile telemetry replay was interrupted by the host. [Airship API](AIRSHIP_TELEMETRY.md) · [Audit log](audit-log.md#2026-11-28--alpha15-airship-telemetry) |
| Alpha.14 browser map | 60 Java unit tests, 28 required server GameTests and hosted distribution, Survival and multiplayer checks passed. The integrated map opened without cheats. The required All of Create profile published terrain and player data and activated Aeronautics. The dedicated fixture tracked a moved sub-level and removed its marker when the sub-level was removed. [Browser map](WORLD_MAP.md) · [Audit log](audit-log.md#2026-11-28--alpha14-browser-map) |
| Alpha.13 verification | 57 Java unit tests, 27 required server GameTests and 23 distribution tests passed. The guard preserved a stationary Create result and identified the moved shaft's Sable plot coordinate as unsupported. [Build and installer](https://github.com/dominic-pasquarelli/observatory/actions/runs/46192635369) · [Survival](https://github.com/dominic-pasquarelli/observatory/actions/runs/46192635364) · [Dedicated and vanilla](https://github.com/dominic-pasquarelli/observatory/actions/runs/46192635357) |
| Alpha.12 verification | 57 Java unit tests, 27 required GameTests and 23 distribution tests passed. The Survival client exercised SDK controls with the panel open and closed, and the dedicated fixture read the axis of a stationary shaft with Create 6.0.10 installed. [Build and SDK](https://github.com/dominic-pasquarelli/observatory/actions/runs/46190593746) · [Survival](https://github.com/dominic-pasquarelli/observatory/actions/runs/46190593738) · [Dedicated and vanilla](https://github.com/dominic-pasquarelli/observatory/actions/runs/46190593729) · [Details](audit-log.md#2026-11-28--alpha12-client-controls-and-optional-create-inspection) |
| Alpha.11 verification | 54 Java unit tests, 27 required GameTests and 23 distribution tests passed. The SDK-only consumer, both Survival export sources, and the dedicated scan lifecycle passed. [Build and SDK](https://github.com/dominic-pasquarelli/observatory/actions/runs/46188682697) · [Survival](https://github.com/dominic-pasquarelli/observatory/actions/runs/46188682657) · [Dedicated scan jobs](https://github.com/dominic-pasquarelli/observatory/actions/runs/46188682655) |
| Alpha.10 verification | 52 Java unit tests, 27 required GameTests and 23 distribution tests passed. The standalone SDK consumer, integrated JSON exports and the separate example mod on a dedicated server all passed. [Build and SDK](https://github.com/dominic-pasquarelli/observatory/actions/runs/46186010506) · [Survival exports](https://github.com/dominic-pasquarelli/observatory/actions/runs/46186010466) · [Multiplayer SDK](https://github.com/dominic-pasquarelli/observatory/actions/runs/46186010609) |
| Alpha.9 verification | 49 Java unit tests, 27 required server GameTests and 23 distribution tests passed. Survival graphics verified both target markers before selection, and the Warden Inspector. Dedicated NeoForge and vanilla multiplayer smoke passed. [Build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46127622468) · [Survival](https://github.com/dominic-pasquarelli/observatory/actions/runs/46127622497) · [Multiplayer](https://github.com/dominic-pasquarelli/observatory/actions/runs/46127622470) |
| Alpha.8 local verification | 48 Java unit tests, 25 dedicated-server GameTests and 23 distribution tests passed. |
| Alpha.8 hosted verification | Build, Windows installer, credential-free CurseForge preview, Survival graphics and two real multiplayer connections passed. [Build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46118947862) · [Survival](https://github.com/dominic-pasquarelli/observatory/actions/runs/46118947836) · [Multiplayer](https://github.com/dominic-pasquarelli/observatory/actions/runs/46118947959) |
| Alpha.7 local verification | 48 Java unit tests, 25 dedicated-server GameTests and 20 distribution tests passed. See the [audit log](audit-log.md). |
| Alpha.7 hosted verification | Linux build, server GameTests, Windows installer and integrated Survival graphical checks passed. The client inspected a pen with a fence click, highlighted a horse pair and exercised Client view with the companion channel disabled for the test. [Build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46117603663) · [Client smoke and screenshots](https://github.com/dominic-pasquarelli/observatory/actions/runs/46117603634) |
| Alpha.6 local verification | 42 Java unit tests, 22 dedicated-server GameTests and 20 distribution tests passed. See the [audit log](audit-log.md). |
| Alpha.6 hosted verification | Linux build, server GameTests, packaging and Windows installer tests passed. The Survival client rendered the ordinary spawner panel, range outlines and blocked tiles. [Build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46115773860) · [Client smoke and screenshots](https://github.com/dominic-pasquarelli/observatory/actions/runs/46115773859) |
| Alpha.5 local verification | 37 Java unit tests, 15 dedicated-server GameTests and 20 distribution tests passed. See the [audit log](audit-log.md). |
| Alpha.5 hosted verification | Linux build, server GameTests, Windows installer and integrated Survival graphical checks passed. The client rendered the structure wireframe. [Build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46114648724) · [Client smoke and screenshots](https://github.com/dominic-pasquarelli/observatory/actions/runs/46114648717) |
| Alpha.4 local verification | 34 Java unit tests, 12 dedicated-server GameTests and 20 distribution tests passed. See the [audit log](audit-log.md). |
| Alpha.4 hosted verification | Linux target build, server GameTests, packaging and Windows installer passed. The integrated Survival client rendered the panel and a completed hostile-spawn heatmap. [Build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46113615502) · [Client smoke and screenshots](https://github.com/dominic-pasquarelli/observatory/actions/runs/46113615434) |
| Alpha.3 baseline | Linux exact-target build, nine Minecraft server GameTests, packaging and Windows installer tests passed. [Build run](https://github.com/dominic-pasquarelli/observatory/actions/runs/46111331322) |
| Connection to a dedicated server | Authorized scans and Client view both verified over loopback TCP in disposable Survival worlds. Live online-authenticated and full-pack server sessions remain untested. |
| Customized Create/Aeronautics profile | The required export files and supplied active settings ran in a fresh integrated Survival world with alpha.13 on a Linux software-rendered client. The modified shortcuts, live mob targets, hostile-spawn sampling, an Integrated Villages structure scan and authoritative export passed. The original playthrough, enabled Iris shaders, and dedicated multiplayer with the entire pack remain separate validation cases. [Audit log](audit-log.md#2026-11-28--alpha13-modpack-compatibility) |
| Native CurseForge automatic updates | The preview passed. App-managed updates await an author project and published file. See [CurseForge setup](TESTING_AND_UPDATES.md#curseforge-app-managed-updates). |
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
| Additional browser diagnostic layers | In-pack portal testing identifies the next views to expose, such as village points of interest or spawner conditions. [Map contract](WORLD_MAP.md) |
| Continuous diagnostics beyond the map and airship telemetry | An integration needs another observed data type. Use the [API and JSON exports](API.md) to define that data first. |
| Fabric port; Forge/Quilt qualification | NeoForge's useful inspector is stable |
| Moving-structure adapter | Exact Aeronautics/Sable versions and an in-pack test case are available |
| Open-source licensing and public binary release | Owner separately chooses licensing and publishes a reviewed release; public source does not itself grant a license |

Move completed one-off work out of the active list; retain dated evidence in the audit log or git history. [ROADMAP](ROADMAP.md) owns the broader acceptance criteria.
