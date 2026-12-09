# 0017. Edit navigation directly on the map, from the in-game link

Date: 2026-12-04

Status: Accepted

## Context

The browser map can already create and edit waypoints, landing zones, obstructions, approaches, airfields, SIDs and STARs ([ADR 0014](0014-landing-zones-curved-legs-and-obstructions.md), [ADR 0016](0016-airfields-sids-stars-and-charts.md)). Two things get in the way:

- **Access:** editing needs the management link from `/observatory_map manage`. The link that `/observatory_map` prints can only view, so the owner didn't find the editing tools.
- **Precision:** items are placed with **Pick on map** and then refined by typing numbers. Nothing on the map can be dragged, and in 3D a height can only be typed.

The owner wants to place waypoints, designate airfields and build approaches directly on the map, in 2D and 3D, with precise edits.

## Decision

### The in-game link opens with editing

- **Players:** `/observatory_map`, `start` and `link` give a player the management link, with a clickable copy of the view-only link for sharing.
  - Every form of the command already requires operator level 4 or the singleplayer owner, the same as `manage`. No one gains a right they didn't have.
- **Console and RCON:** they keep getting the view-only link unless they run `manage`. Console output goes to the server log, and a routine `start` shouldn't write the management key there.
- **Keys:** they are unchanged, and the regular map key stays view-only.

### Select, then drag

- **Selecting:** clicking an item on the map selects it and opens it in **Navigation**.
- **Dragging:** only the selected item shows handles, and only a handle drag edits it. A drag that starts anywhere else pans or orbits as before, so panning can't move an item by accident.
- **What has handles:** waypoints (including fixes), approach gates, a landing zone's centre and radius, and an obstruction's centre, radius or corners.
- **View-only link:** it can select and inspect, but shows no handles and sends no writes.

### Height above ground

- **Placing:** new placements land on the terrain.
- **Setting height:** use a vertical grip in 3D, or Shift and drag in either view. The map shows both absolute Y and height above the ground beneath.
- **Moving sideways:** this keeps absolute Y, because route altitudes are absolute. A landing zone is the exception: its Y is the touchdown surface, so it follows the terrain under its centre.

### Whole blocks

- **Snapping:** drags and nudges snap X, Y, Z and radii to whole blocks. Holding Alt moves freely in 0.1-block steps.
- **Arrow keys:** they move the selected item 1 block (10 with Shift) along the world axis closest to the screen direction.
- **Page Up and Page Down:** they change Y.
- **Nothing selected:** the keys pan as before.

### Save on release

- **Saving:** a saved item is saved when its drag ends. A run of nudges is saved once, after a short pause. The server's usual checks apply.
- **Refusals:** a refused save puts the item back and shows the server's reason.
- **Undo:** Ctrl+Z and Ctrl+Shift+Z save the previous or next state. If the item's revision has changed since, undo refuses instead of overwriting someone else's edit.
- **Open editor:** while an item's editor holds an unsaved draft, drags change the draft, and **Save** commits it as before.

### Routes stay valid

- **Arcs:** a point at either end of an arc leg slides along the arc's circle while dragged. A point held by two different circles can only move vertically.
- **Fix gates:** the horizontal handle of an approach gate that uses a fix moves the fix's waypoint, which moves every route using it. The gate's vertical handle changes only the gate's own Y.
- **Server:** it stays authoritative and refuses a move that would break any route.

## Consequences

- **Fewer steps:** the owner edits from the link Minecraft prints. Sharing a view-only map is now a deliberate copy.
- **Shared links:** a player who pastes their in-game link to someone else now shares edit access. The chat line says the link is private and offers the view-only link beside it.
- **Instant effect:** a dragged fix moves every route that uses it as soon as it's released. Undo and the server's route checks limit the damage of a mistaken drag.
- **No new rights or routes:** the protocol, the HTTP routes and their key scopes are unchanged.
