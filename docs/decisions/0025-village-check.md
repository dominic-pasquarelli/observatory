# 0025. Check villages with the villagers' own path search, now and through a day

Date: 2026-12-11

Status: Accepted

## Context

Players building villages want to predict where villagers will walk and where they will end up: whether each villager can reach its bed, workstation and bell, which routes it takes, and where a route stops short. In Minecraft 1.21.1 the causes are mechanical:

- A villager walks to a remembered place until it is close enough (1 block for a bed or workstation, 6 for the bell), and walks straight to it only within 150 blocks (bed) or 100 (others); farther away it hops toward it at random.
- Each route comes from a ground path search with a visited-node budget (768 for a villager). A search that runs out returns a partial route to the closest spot it found.
- A villager whose routes keep falling short gives up its bed or workstation after 60 seconds and forgets the bell after 10.
- Its schedule decides when it heads for each place.

Asking the engine directly has side effects or is unavailable to an observer:

- `PathNavigation.createPath` sets the navigation's target.
- Setting a walk target or a memory changes the villager's AI. Claiming or releasing a POI changes the village.
- `WalkNodeEvaluator` reads the level's shared path type cache ([ADR 0021](0021-walking-rule-pen-check.md)).
- A real simulation would advance time and tick entities.

The owner chose a rules check first and a multi-day model replay later, vanilla rules only, and both a whole-village check from a bell and a single-villager check.

## Decision

- **Engine-equivalent route search.** `server.pathing.WalkSearch` copies the engine's ground path search over the existing `WalkRules` (which never touch the shared path cache). It also copies `GroundPathNavigation`'s target adjustment, and reads each villager's search range and visited-node budget from its own navigation. An access transformer exposes the budget fields. GameTests compare `WalkSearch` with `villager.getNavigation().createPath` node by node, across doors, iron doors, stairs, slabs, fences, water, cactus, berry bushes and a shortened follow range.
- **Mapping flood.** `WalkFlood` gains a mapping mode that floods from several starts and keeps going past exits, recording each step out of the box. The walk area is that flood with an adult villager's rules, seeded near the bell and at each villager.
- **Pure rules.** `dev.observatory.village` holds the rules with no Minecraft types. `VillageRoutes` covers day order, outcomes and when a villager searches again. `VillageWords` names villagers, places and clock times, shared by server findings and the client panel.
- **Server-thread scan.** `server.VillageScan` runs on the server thread in budgeted slices. It reads villagers through their public state and brain memories, and POIs from sections already in memory. Each route is a chain of up to four searches, each from where the last stopped, while each gets closer. Routes from where each villager stands are planned for every remembered place. Day routes follow the schedule's order and start only from places the villager reaches. A place past the straight-walk distance is reported as too far, not planned. `server.VillageReport` builds findings at three levels: warnings first, then an all-clear, then notes.
- **Bounds.** The survey is a box around the bell or villager: at most 48 blocks out on each side (bounded also by the server's `maxRadius`), 24 down and 24 up. The anchor must be within the viewer's inspection radius. Where walkable ground leaves the box is marked and said to continue, never as a wander limit.
- **Unsupported villagers.** Villagers whose class is not exactly `Villager`, or whose walking rules or body `WalkRules` doesn't support, are listed as unsupported, not planned. Schedules are read at runtime, so a modded schedule shows as written; activities other than the vanilla ones show as other.
- **Protocol 13.** The query carries the village request, and the snapshot the village view. Payload identifiers stay `query_v8` and `snapshot_v8`. Routes travel as signed byte steps, and POI type ids once in a table, to keep the worst-case snapshot under 1 MiB.
- **Rate and lifetime.** Each viewer may start a check at most every 100 ticks; clearing is immediate. A result expires after 6,000 ticks, or when its bell or villager leaves the viewer's inspection radius, with a notice. `ThrottledRequest` holds the latest pending bee and village requests.
- **Client.** A **Village** tab is appended last, so tab key 9 opens it and existing keys keep their meaning ([ADR 0027](0027-panel-navigation-and-readable-overlays.md) later regrouped the tabs; Village is now key 7). Inspect mode opens it when a bell is clicked. **Selected villager** checks the villager selected in Observatory. `PickedChecks` resets and filters every check started by picking something in the world. The overlay merges walk-area rows into strips so large areas draw as few quads.

## Consequences

- The result says what the rules allow on the blocks as they stand, and what the villagers' own search would plan. It is not a recording, and it doesn't time walking. Random wandering, strolls, gossip, panicking, pushing, doors other mobs or players close, and block changes are not part of it. The panel says routes are plans, not recordings.
- `WalkSearch` copies engine code. Each Minecraft or NeoForge update needs the walk parity GameTest and a review of `PathFinder`, `PathNavigation`, `GroundPathNavigation` and the villager brain behaviors named in [Village check](../VILLAGE_CHECK.md).
- A check reads only what is loaded and in memory: unloaded chunks make routes unknown, and POI sections not in memory are left out.
- The multi-day model replay, labelled as an estimate, is deferred to a later step. A Java SDK call, JSON export and a browser map layer wait for gate 56.
