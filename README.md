# Observatory

A visual Minecraft debugging toolkit, starting with villager navigation and village design.

Observatory is intended to make the world's behavior legible: select an entity, choose an overlay, and see its current state, destinations, and relevant mechanics directly in the world. The interface takes inspiration from management-game heatmaps and the breadth of Carpet's technical tools.

**Status: researched design and repository preparation. There is no implemented mod, compiled JAR, updater, or verified modpack compatibility in this package.** Proposed commands and screens below describe intended behavior.

## First target

| Item | Target |
| --- | --- |
| Edition | Minecraft Java |
| Game version | 1.21.1 |
| Loader | NeoForge 21.1.265 |
| Toolchain | 64-bit Java/JDK 21 |
| Initial test pack | Owner's customized All of Create pack, including Create Aeronautics |
| Environments | Singleplayer integrated server and dedicated multiplayer server |
| Visibility | Private initially; public release and licensing can be decided later |
| Display name | Observatory |
| Proposed technical ID | `observatory_debug` |

The technical ID avoids confusion with an existing unrelated Observatory structure mod. Public distribution could use an `observatory-debug` project slug while retaining the display name Observatory. No registry or platform name has been reserved.

## Intended first experience

1. Enter the proposed `/observatory` command or use a configurable keybind.
2. Enable inspection while flying in spectator or creative mode.
3. Select a villager with a dedicated inspect click, or select several from the nearby list.
4. See current paths, activity, and lines to the villager's remembered bed, workplace, and meeting point.
5. Choose a bounded reachability scan to see accessible terrain and an elevated boundary curtain.
6. Move a schedule-preview slider to inspect intended activities and currently assigned destinations at other times of day.

Normal observation should leave AI behavior, POI reservations, and the world clock unchanged. Spectator mode provides a useful viewpoint; it does not grant permission to inspect server-only information.

## Documents

- [Villager tools and overlay semantics](docs/VILLAGER_TOOLS.md)
- [Architecture and extension model](docs/ARCHITECTURE.md)
- [Compatibility scope](docs/COMPATIBILITY.md)
- [Testing and update workflow](docs/TESTING_AND_UPDATES.md)
- [Implementation milestones](docs/ROADMAP.md)
- [Contributor and agent instructions](AGENTS.md)

## Design principles

- Show live observations, estimates, recordings, and unavailable information distinctly.
- Prefer the game's current state over copied assumptions about vanilla mechanics.
- Keep expensive analyses bounded and cancellable, and mark unexplored terrain as unknown.
- Make server authorization and dedicated-server support part of the initial implementation.
- Keep the core extensible to other entities, spawning, chunks, redstone, farms, and performance tools.
- Make a private development build easy to install into a CurseForge testing profile.

## Evidence

Minecraft 1.21.1's existing debug brain payload includes paths, activities, memories, and POIs; this establishes useful data structures, not a guarantee that unmodified servers stream those fields. See [Fabric's versioned API reference](https://maven.fabricmc.net/docs/yarn-1.21.1%2Bbuild.3/net/minecraft/network/packet/s2c/custom/DebugBrainCustomPayload.Brain.html).

Carpet's [AI Tracker](https://github.com/gnembon/fabric-carpet/wiki/Built-in-Scarpet-apps) already demonstrates related overlays for pathfinding, villager breeding, hostile detection, and golem spawning. Observatory would provide its own interface and implementation, with village design as the first integrated workflow.

The exact [NeoForge version](https://maven.neoforged.net/releases/net/neoforged/neoforge/21.1.265/) is available. Its [1.21.1 development guide](https://docs.neoforged.net/docs/1.21.1/gettingstarted/) documents Java 21, mod builds, and dedicated-server testing.
