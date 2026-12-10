# 0023. Predict seed features from the server's own worldgen

Date: 2026-12-10

Status: Accepted

## Context

Players want a seed map: biomes, structures such as strongholds, slime chunks and the spawn, beyond explored terrain. Standalone seed tools reimplement vanilla worldgen, so they are wrong for modded worlds, whose mods add biome sources, biome placement hooks, structure sets and placements. Worldgen can also change during a playthrough while earlier chunks keep what they generated with. [ADR 0005](0005-seed-derived-overlays.md) requires seed-derived layers to be authorized separately from ordinary inspection.

## Decision

- **Use the running server's worldgen objects.** For each level, capture the chunk generator, biome source, random state, structure state, registries and template manager on the server thread. Background threads use only these objects, which vanilla's own chunk workers already use concurrently. Never read live chunks, entities or level state there.
- **Biomes from the public biome source API.** Call `BiomeSource.getNoiseBiome(x, y, z, sampler)` so biome placement hooks that wrap it still apply. The surface view samples at the top of the build height: in multi-noise tables surface biomes cover depth 0–1 and cave biomes lie deeper, so the top answers the surface biome without estimating terrain height. A fixed Y shows a horizontal slice, cave biomes included. Tiles are 64 × 64 samples at `4 << level` blocks.
- **Structures as `/locate` checks them.** Enumerate candidates per set: one per spacing cell for vanilla random-spread placement, the precomputed ring positions for concentric rings, and every chunk for any other placement, including modded subclasses, under a cap. For each candidate, ask the placement whether this is a structure chunk (frequency and exclusion zones included), then repeat the generator's weighted choice with its large-feature seed, checking each entry with `Structure.findValidGenerationPoint` against the structure's biomes, the check `/locate` uses. Sets that would need too many cells at a zoom level are omitted and reported, not truncated silently. Failures are reported per candidate.
- **Slime chunks from the vanilla formula**, shown only where some biome spawns slimes. Replaced spawn placement or heightmap is reported. A replaced spawn predicate can't be detected, because NeoForge wraps every predicate; the drawer states the vanilla rule.
- **Drift from loaded chunks only.** On the server thread, within a per-tick budget, read chunks with `getChunkNow` (never loading or generating) and copy their stored surface biomes and structure starts. A worker compares them with the prediction at the same quart positions and reports differing biomes and matched, missing and unexpected starts. Nothing is written or saved. Climate lookups keep the thread's previous answer on an exact tie, so the stored biome at a tie depends on generation order. Before reporting a difference, the worker repeats the four quarts generation filled just before it, in generation order (sections up, then X, Y, Z; `FillOrder`). This uses only `getNoiseBiome`, so modded lookups are included, and a GameTest pins the order to the engine's.
- **Access.** Seed routes are a separate HTTP scope. The management key opens them; `seedExplorer = "VIEWERS"` also admits the map key; `OFF` removes the routes. The seed number goes to the management key only. Authorized map responses carry `X-Observatory-Seed` (`manage` or `viewers`, absent when off), a negotiated capability: the browser asks for seed data only when its key qualifies, so a view-only link or a server without the seed explorer sees no refused requests. Seed requests stay apart from the map feeds, so a refused one never signs the map out.
- **Bounded work.** Requests are validated (exact parameters, dimension pattern, levels, tiles inside the world limit). Work runs on a small pool of low-priority daemon threads with a deduplicating newest-first queue of fixed capacity; tiles and outcomes live in bounded LRU caches; structure tiles advance in short slices and stop when no browser asks for 12 seconds.

## Consequences

- Datapack and mod worldgen is honored wherever it goes through the biome source, structure sets and placements. Structures a mod generates outside structure sets, and features (not structures), are not predicted.
- A predicted start can fail while its pieces are assembled during real generation; the comparison shows such cases in loaded chunks.
- Biome tiles don't replay generation order, so at exact climate ties a 4-block cell can show the other biome (about 1 in 2,000 cells on a vanilla test world).
- Predictions describe the current worldgen. The comparison is the only way the map reports what existing chunks hold, and it is labeled as observed.
- Seed routes are browser-only and 2D; the in-game panel and the Java SDK do not expose them yet.
