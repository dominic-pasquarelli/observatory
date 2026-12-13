# 0027. Group the panel's tabs in a sidebar and make overlays say what they are

Date: 2026-12-13

Status: Accepted

## Context

By alpha.48 the panel had nine tabs in one row of small text buttons, in the order they were added. The owner found the menus hard to organize and the overlays hard to read. Screenshots from the graphical smoke runs showed why:

- The selected tab was drawn like a disabled button, **Export JSON** and **Navigation** crowded the title, and the game's HUD showed through the panel.
- **Overlays** was one flat grid of fifteen switches, with a color key in the footer far from the switches it explained.
- In the world every marker was a thin line of the same weight. Nothing named a box or a line, and the selected mob looked like every other mob. HUD hints were bare text over the world.

[ADR 0024](0024-bee-check.md) and [ADR 0025](0025-village-check.md) appended new tabs last so that number keys kept their meaning. That rule is what left related tabs apart.

## Decision

- **Sidebar.** Tabs sit in a column on the left in three groups: Mobs (Nearby, Inspector, Routes), Checks (World, Enclosure, Bees, Village) and Display (Overlays, Palette). `PanelTabs` owns the groups and display order. The column shows icons only when the window is too small for labels and full-width content. **Navigation** and **Export JSON** move to the bottom of the column.
- **Keys follow the visible order.** Keys 1–9 open the tabs from top to bottom, and Ctrl+Tab steps in the same order. This replaces the append-last rule: a new tab joins the group it belongs to and later keys shift. The public `ObservatoryPanel.Tab` enum keeps its order, so integrations are unaffected.
- **Overlays grouped by subject.** Inspection, Mob markers, Villagers, Terrain scan, Wander odds and Display, each color shown beside its switch.
- **Selected mob stands out.** Its markers use a thicker line and are also drawn faintly without the depth test. Everything else stays hidden behind blocks, so a busy scene doesn't turn into overlapping wireframes. The owner chose this over see-through for all markers.
- **Labels and legend.** `WorldLabels` draws short names at markers: at most 32, within 40 blocks, nearest first, stacked where they would overlap. `HudLegend` builds a legend of only the colors now drawn, and `HudCards` draws it with the inspect hint and aimed-tile readout on backed plates. **Labels** and **HUD legend** are client display preferences, on by default. They aren't part of the SDK's `ClientDisplay`.
- **No protocol change.** All of this is client display; protocol 14 is unchanged.

## Consequences

- Number keys changed for seven of nine tabs (only Nearby and Inspector kept theirs). Docs and smoke scripts use the new keys.
- Labels and the legend describe what the client draws from data it already has. They add no server queries and no new claims: a label repeats the name the panel already gives a marker.
- The custom line render types depend on NeoForge exposing `RenderType.create`. Shader mods that replace line rendering may draw the thicker and see-through lines differently; this is untested in the owner's pack and on a real GPU.
- The Navigation screen, the Palette tab's internals and the bee overlay were not restyled and have no labels yet.
