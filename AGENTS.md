# Working on Observatory

## Project intent

Build a general visual debugging toolkit for Minecraft Java, with villager navigation and immersive village planning as its first complete workflow. Treat this repository's current documents as a proposal until implementation and validation establish otherwise.

## Priority and scope

- First support Minecraft 1.21.1 and NeoForge 21.1.265 using Java 21.
- Support both integrated singleplayer and headless dedicated servers from the initial usable release.
- Prepare for shared modules and loader adapters; implement NeoForge first. Do not advertise Fabric, Forge, Quilt, future game versions, or the owner's complete modpack as supported without testing them.
- Keep the repository private unless the owner explicitly changes that decision.
- No Minecraft source code, third-party mod binaries, private world saves, credentials, or pack exports belong in source control.

## Correctness

- Separate live navigation paths, bounded reachability analysis, schedule predictions, recordings, and real simulation in both data and UI.
- Never label a scan radius as a universal maximum villager wander distance.
- Keep village sections, POIs, bell effects, and golem spawn checks separate; avoid a fictitious universal village border.
- Read runtime schedules and registry identifiers. If a mod changes an inferred mechanic beyond support, show unknown/unsupported rather than a confident vanilla answer.
- Observation must not replace a villager's navigation path, reserve/release a POI, consume food, advance time, generate chunks, or change AI. Validate any engine query for side effects before using it as a probe.
- Normal diagnostics operate only within already available/ticking data. Mark unloaded, stale, truncated, and out-of-scope results explicitly.

## Architecture

- Server owns authoritative inspection and authorization. Client owns GUI and rendering.
- Keep all client-class references out of dedicated-server initialization.
- Use a typed, versioned protocol and negotiated capabilities. Do not parse debug text as a stable machine interface.
- Validate requests server-side, including permission, dimension, target, radius, rate, and resource budget.
- Snapshot world data on its owning thread; only process immutable data in background work. Do not read live world/entity objects from arbitrary worker or network threads.
- Use subscriptions, quotas, cache invalidation, cancellation, and render batching. Full area scans are explicit work, not repeated every render frame for every villager.
- Isolate optional integrations, including Create Aeronautics/Sable coordinate transforms.

## Validation and reporting

- Compile and test against the exact target, then run meaningful dedicated-server and in-game smoke tests.
- Report the distinction between compile success, a clean test world, and compatibility in the owner's actual pack.
- Never call a proposed command or overlay implemented until it works in a real build.
- Update the roadmap and installation instructions to match shipped behavior.
- Avoid tests that only repeat implementation. Prioritize permissions, protocol bounds, world side effects, and navigation edge cases.

## Distribution

- Build private downloadable JARs in CI once build code exists.
- An updater may replace only the verified Observatory artifact in an explicitly configured profile, with metadata checks and rollback. Never wildcard-delete other mods or rewrite the pack.
- Minecraft must be closed before swapping the mod JAR; do not promise live binary hot reload.
