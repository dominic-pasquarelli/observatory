---
title: Villager tools and overlay semantics
status: living
updated: 2026-12-11
---

# Villager tools

This is the intended behavior and interpretation contract. See [NEXT](NEXT.md) for which tools are implemented and how they have been verified. The [village check](VILLAGE_CHECK.md) is the first tool for predicting where villagers walk: the walk area and each villager's planned routes to its bed, workstation and bell.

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

1. **Schedule preview:** inspect the selected villager's configured schedule at the chosen time, then highlight its currently assigned relevant destination. The slider follows the current time of day until you move it; it then keeps your time for the session, notches mark the current time, and **Now** returns to following it. Forecasts are estimated; panic, raids, competing POI claims and other events can interrupt the schedule.
2. **Recorded route.** Capture a selected mob's observed positions and activities while it ticks. Scrub those observations in the separate [Routes tab](ONBOARDING.md#route-recording-controls). The current recording holds up to 6,000 ticks. Full-day capture and movement-density heatmaps are future work.
3. **World simulation:** a later experimental capability in an isolated test world or copy. Changing daylight time alone neither simulates the intervening ticks nor provides a rewind of the world.

The preview slider must not change server time. Any future world-changing controls require explicit UI actions and server authorization.

### Breeding and housing

With a villager selected, **Inspector** shows its individual breeding result. It names supported blockers such as age, cooldown, sleep or insufficient food. Carried items and internal food points appear separately against the vanilla threshold of 12. A villager that passes its individual check still needs a partner and a reachable bed with a free POI ticket.

The selected villager's housing sample counts free tickets on up to 256 cached home records in loaded terrain within up to 16 blocks, clipped to the player's inspection radius. Turn on the POI overlay to see the sampled records. The remembered home has its own status for bed presence, occupancy and reservation. An empty bed can still have a reserved ticket. The counter flags partial coverage and leaves reachability unchecked. A villager's breeding search can reach beyond the sample.

The inspector leaves bed reservations unchanged. Modded breeding rules can change eligibility or prevent a birth.

### Bells, villages and iron golems

The meeting-point note checks whether the remembered position contains a vanilla bell and whether the selected villager is within its nominal 32-block hearing radius. It shows free meeting POI tickets when cached. The villager's last heard bell time comes from its memory. That memory does not identify the bell it heard.

Turn on **Overlays → Bell range** for a selected villager with a verified, loaded meeting bell. The gold wireframe marks the nominal sphere inside which a ring can update a mob's bell memory. **POI markers** draw cyan boxes for points of interest with a free ticket and slate boxes when every ticket is claimed; the villager's meeting assignment keeps its violet line.
 Sound distance, hiding behavior, and raider highlighting have separate rules.

Select a villager and scan **World → Iron golem spawn** to see an attempt box extending eight blocks horizontally and six blocks vertically from the villager's position at scan start. The **Y** slider chooses the feet-height slice within that box. A scan distinguishes terrain candidates, blocked support or clearance, columns where a higher surface takes priority, and unknown cells. It checks terrain without making a spawn attempt. Villager group readiness, random column choice, live entity overlap, and modded spawn hooks can also affect where a golem actually appears.

Golem notes continue to report recent sleep and recently detected golem memory. Registered POIs, village sections, bell effects, golem terrain, and [generated structure borders](ONBOARDING.md#structure-borders) each track different information.

### Trades

For the selected villager, inspect its profession level, trade experience and up to 24 existing offers. Each offer shows the base payment items and quantities, output, uses and available stock. Enchantment details distinguish book and gear offers when present. Demand and player discounts can change the price in Minecraft's trading screen.

The collector reads only offers already generated by the game. Inspecting an uninitialized villager leaves its offers uninitialized. The tool leaves uses, stock, prices, experience and trading state alone.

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
