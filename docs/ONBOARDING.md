---
title: Cold-start development and playthrough testing
status: living
updated: 2026-11-27
---

# Cold-start development and playthrough testing

Read [NEXT](NEXT.md) first. It identifies the current implementation, what actually passed and what needs doing next. The [architecture](ARCHITECTURE.md) explains the boundaries; [AGENTS](../AGENTS.md) gives working agreements.

## Development prerequisites

Use a 64-bit JDK 21 and the project's included Gradle wrapper. Get the source from the [public repository](https://github.com/dominic-pasquarelli/observatory) using Git or **Code → Download ZIP**. Match Minecraft 1.21.1 and NeoForge 21.1.265; do not upgrade the pack to make a development environment easier. The [official target-version guide](https://docs.neoforged.net/docs/1.21.1/gettingstarted/) describes NeoForge's development toolchain.

```sh
./gradlew --no-daemon check build --console=plain
./gradlew --no-daemon runGameTestServer --console=plain
./gradlew runClient
./gradlew runServer
```

On Windows, use `.\gradlew.bat` instead. These are the configured development tasks; [NEXT](NEXT.md) records which have actually passed. `runServer` requires accepting Minecraft's EULA in its generated run directory before startup. Never turn a normal internet-facing server into an offline-mode test server to work around development authentication; use an isolated development instance.

The normal artifact name is `observatory-1.21.1-neoforge-0.1.0-alpha.1.jar` under `build/libs`. Follow [bundle packaging and installation](TESTING_AND_UPDATES.md#builds-and-installable-bundles) for validated distribution. Source availability, compilation, launch, multiplayer behavior and pack compatibility are separate proof levels.

## Playthrough testing

1. Clone the CurseForge profile, retaining its game and loader versions.
2. Back up the world independently and use a copied world in the testing instance.
3. Record the actual pack manifest, manually installed mods and configuration overrides.
4. Install only Observatory's matching artifact, with Minecraft closed.
5. Run the short integrated and dedicated-server checks before attempting the full pack pass.

The [update workflow](TESTING_AND_UPDATES.md) owns installation details and rollback requirements. The entire pack need not become public, and users should not need a Java development environment merely to install a compiled build.

## Inspector controls and server settings

The implemented bindings are **O** to open and **I** to toggle inspect click, with `/observatory` as a client command. The panel stays open without pausing singleplayer. Select through **Nearby** or enable inspect click, close the panel and left-click a villager. Inspect mode suppresses the normal left-click action; toggle it off before returning to normal play.

The inspector shows live activity, current navigation, remembered destinations, inventory food units, `canBreed`, sleep state, age/cooldown and a sampled schedule. Inventory food excludes internal stored food; the breeding flag does not prove that a reachable spare bed or partner exists. POI markers cover nearby observed assignments, not a census of every available bed or workstation.

**Scan selected** starts a collision-only surface estimate, bounded to a 24-block scan radius and 4,096 sampled tiles. The scan can stop sooner at the inspection boundary or work limit. Doors, slabs, hazards and moving structures are unsupported. Re-scan after terrain edits; the curtains mark scan coverage rather than a guaranteed village or wander border.

The server's `[inspection]` configuration currently declares:

| Setting | Default | Meaning |
| --- | --- | --- |
| `allowNonOperators` | `false` | Otherwise inspection requires operator level 2 or the integrated-server owner |
| `maxRadius` | `48` | Server cap on the requested observation radius; configurable 8–64 |
| `maxVillagers` | `32` | Maximum observed villagers per snapshot; configurable 1–48 |
| `refreshTicks` | `20` | Minimum snapshot interval; configurable 10–200 ticks |

The client may request a larger radius than the server allows. Spectator mode does not override authorization. Missing server support, permission denial, stale samples and out-of-range selections are reported rather than treated as empty results.

The current terrain legend is green for geometrically connected estimates, red for blocked samples, amber for unknown terrain and blue for scan bounds. Observations become explicitly stale after 15 seconds without a usable update; turning overlays off also clears the live display. These controls compile, but their appearance and behavior still need the first visual smoke test.

## Returning after a break

Check the latest source and audit entry, choose the active next step, and run the smallest checks that verify that step. Do not re-derive settled decisions: read the [ADR index](decisions/README.md). If an accepted decision no longer fits, record a superseding decision rather than silently rewriting history.
