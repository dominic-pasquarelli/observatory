---
title: Villager tools and overlay semantics
status: living
updated: 2026-11-27
---

# Villager tools

This is the intended behavior and interpretation contract. See [NEXT](NEXT.md) for which tools are implemented and how they have been verified.

Observatory is a general Minecraft inspection and debugging mod. Villager behavior is the first module because it can immediately help design villages in which residents use public paths, work, gather and return home. Other modules should later use the same inspector, layer controls and server permissions.

## Inspection experience

A command and configurable keybind open the Observatory panel. An explicit inspect mode lets the player point at and select a villager, including from spectator mode. Selection must work without sending a normal attack, trade or spectator-possession interaction. The nearby list provides an alternative when villagers overlap or are hidden. Selections use UUIDs and dimensions rather than relying on transient entity IDs.

The panel has a nearby list, selected-villager details and independently switchable world layers. Pinning several villagers supports comparing households or professions. Basic inspection must work while the world continues running. An unavailable entity remains identified as unloaded or out of range rather than silently appearing to have no bed or path.

Every result uses the evidence and completeness labels defined in [Architecture](ARCHITECTURE.md#subscription-and-data-quality), including observed state, estimates, recordings and unavailable information.

“No current path,” “no assigned home,” “failed within search budget” and “unknown” are different results.

## Layers and details

### Current movement and destinations

Show the navigation path actually held by each subscribed villager, including progress and its current destination when available. This is the live route, not a promise that the entity will finish it. Nearby villagers can display these relatively inexpensive observations; detailed analysis belongs to the selected villager.

Draw separately colored links to the selected villager's assigned home, job site and meeting point. Inspect the live brain memories and registered POIs rather than choosing the nearest bed, workstation or bell. Display absent, invalid and cross-dimension assignments explicitly. Add current activity, behavior, profession and relevant memory details to the inspector as the supported data collector grows.

### Traversability and borders

The heatmap asks: **what can this villager reach within the inspected terrain and analysis budget?** It must not claim to show the furthest point a villager could ever wander. Target selection, path search limits, doors, terrain changes, hazards and modded navigation can change the answer.

Render sampled reachable surfaces, failed candidates and unknown terrain distinctly. Preserve multiple elevations rather than collapsing bridges and interiors into a misleading single surface. Offer a height slice for dense buildings. Tall translucent curtains or sky lines make the inspected perimeter visible from above. The legend must identify whether a curtain marks the scan limit, known connectivity frontier or unloaded terrain.

A generic geometric flood-fill is an estimate. Accurate support requires validating the selected entity's path evaluator, dimensions, collision shapes, costs and movement capabilities. A failed bounded search is not proof that no route exists. Probes must not replace the current path, change brain targets or reserve POI tickets. Inspect candidate engine APIs for side effects before reusing them.

### Schedules and the time slider

Keep three capabilities separate:

1. **Schedule preview:** inspect the selected villager's configured schedule at the chosen time, then highlight its currently assigned relevant destination. Forecasts are estimated; panic, raids, competing POI claims and other events can interrupt the schedule.
2. **Recorded day:** capture observed positions, activities and assignments while entities tick. Scrub those observations later as ghost paths or movement-density heatmaps. Mark gaps when recording did not observe an entity.
3. **World simulation:** a later experimental capability in an isolated test world or copy. Changing daylight time alone neither simulates the intervening ticks nor provides a rewind of the world.

The preview slider must not change server time. Any future world-changing controls require explicit UI actions and server authorization.

### Breeding and housing

Expose observed maturity/cooldown, food and partner information when supported. Explain individual failing requirements instead of reducing readiness to one unexplained color. Housing analysis must read actual available bed POIs and test bounded reachability. Counting physically empty bed blocks is insufficient: an unused-looking bed can have a reservation.

Observation must not claim or release beds. Report inconsistent reservations as evidence for investigation; do not automatically repair them. Mods can cancel spawning or replace breeding behavior, so a vanilla checklist cannot guarantee a successful birth.

### Bells, villages and iron golems

Use separate layers for registered POIs and reservations, occupied village sections, meeting-point assignments, bell hearing/response areas and golem-related information. These are different mechanics and must not be merged into one authoritative circular village boundary.

For golems, distinguish summoning readiness, the potential search volume, candidate spawn surfaces and actual observed spawn events. Validate the supported version's runtime checks before publishing precise dimensions or declaring a block valid. Modded spawn vetoes can still prevent an otherwise plausible candidate. Store dimension and location with observed events.

## Runtime and server behavior

The server collects authoritative state; the client renders and controls subscriptions. In single player the integrated server performs the same role. A vanilla-server connection without the companion has reduced capabilities and must clearly describe the missing data.

Use configurable radius, entity and refresh limits, explicit subscription expiry and a per-tick analysis budget. Cache immutable snapshots for rendering. Do not silently generate or force-load terrain to complete a scan. Unsupported modded AI or moving-terrain behavior should produce qualified or unknown results. The first compatibility target is Java 1.21.1 with NeoForge 21.1.265 and the user's actual modpack.

## Source references

These are API references and implementation starting points, not proof of completed features or automatic vanilla packet delivery.

- [Minecraft 1.21.1 debug-brain payload](https://maven.fabricmc.net/docs/yarn-1.21.1%2Bbuild.3/net/minecraft/network/packet/s2c/custom/DebugBrainCustomPayload.Brain.html): paths, activities, memories, POIs and golem willingness.
- [Brain](https://maven.fabricmc.net/docs/yarn-1.21.1%2Bbuild.3/net/minecraft/entity/ai/brain/Brain.html) and [memory types](https://maven.fabricmc.net/docs/yarn-1.21.1%2Bbuild.3/net/minecraft/entity/ai/brain/MemoryModuleType.html): live schedules, destinations and behavior state.
- [Path search](https://maven.fabricmc.net/docs/yarn-1.21.1%2Bbuild.3/net/minecraft/entity/ai/pathing/PathNodeNavigator.html): bounded target and range parameters.
- [POI storage](https://maven.fabricmc.net/docs/yarn-1.21.1%2Bbuild.3/net/minecraft/world/poi/PointOfInterestStorage.html) and [villager breeding task](https://maven.fabricmc.net/docs/yarn-1.21.1%2Bbuild.3/net/minecraft/entity/ai/brain/task/VillagerBreedTask.html): occupation, reservations and reachable homes.
- [Villager API surface](https://maven.fabricmc.net/docs/yarn-1.21.1%2Bbuild.3/net/minecraft/entity/passive/VillagerEntity.html) and [bell API surface](https://maven.fabricmc.net/docs/yarn-1.21.1%2Bbuild.3/net/minecraft/block/entity/BellBlockEntity.html).
- [NeoForge issue #1606](https://github.com/neoforged/NeoForge/issues/1606): a historical example of cancelled breeding leaving bed reservations; applicability to the target build requires verification.
