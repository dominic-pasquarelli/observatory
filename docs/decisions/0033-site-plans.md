# 0033. Plan the look of a real place with site plans, style guides and build mode

Date: 2026-12-13

Status: Accepted

## Context

The owner wanted to mark the corners of a real place, mark blocks that must stay, and style the whole thing. Their example is an airship's wooden deck with andesite shafts running through it. They want accent colors and materials that follow a style guide across the build. They also want to paint the plan by hand, then get help placing the blocks for real.

Palette already had mixes, gradients, a room designer and build mode ([ADR 0029](0029-palette-refinement-and-room-designer.md), [ADR 0030](0030-palette-build-mode-and-color-picker.md)). Build mode puts the pattern's block in hand from a `WorldPattern`, which covers the whole world and has no edges. `PaletteSection` was already about 2,000 lines long, with six modes in one class.

The owner chose:

- **Frames:** the world and assembled Sable ships must both work.
- **Painting:** both an in-world brush and a panel layer editor.
- **Style guide:** role-based rules, pattern presets with a blend, and reusable style packs.
- **Keep blocks:** keep by type, plus single clicks.
- **Storage:** on the client, one file per world.

## Decision

- **Pure core.** `dev.observatory.palette.site` holds the model and decides every block without game classes.
  - **`SiteBox`:** an inclusive box of at most 128 per side and 131,072 blocks.
  - **`SiteCapture`:** the blocks read when the site was marked or re-read. It is kept with the plan, so a block broken later still counts as part of the site and ghosts compare the plan with the live world.
  - **`SitePlan`:** the plan itself, holding:
    - the frame and box;
    - kept block types (at most 32);
    - per-block paint (at most 65,536);
    - a `StyleGuide`;
    - the faces, blend, ramp and seed.
  - **`SiteLayout`:** decides each block. The order is paint first, then unloaded blocks (unknown), then kept types, then styled surfaces; anything else is left.
- **Roles, not colors.** A `StyleGuide` gives each role a `Material`: one block, a mix or a gradient, taken from what the Palette tab shows.
  - **Roles:** Base, Pattern, Trim, Accent and Detail.
  - **Fallbacks:** a role with no material uses its fallback: Pattern and Trim use Base, Accent uses Trim, and Detail uses Accent.
  - **Accent:** a ring around kept blocks, measured in 3D.
  - **Trim:** a band along the edges of each surface, measured in the site's plane.
  - **Pattern:** the second color of a preset: checker, stripes, diagonal, grid, brick or herringbone.
  - **Detail:** only where painted.
- **Blend and ramp.** The blend leaves a seeded share of unpainted styled blocks as they are. A ramp fades the style in along an axis. Painted blocks always change.
- **Paint wins.** Paint can force a role, an exact block, Auto (style by the rules even when the block is not a full surface), Keep or Leave. Erasing returns a block to the rules.
- **One build path.** `BlockPattern` is the interface build mode reads, so build mode follows mixes, gradients and site plans alike.
  - **Bounded:** a site's pattern is bounded. Outside the site, or where the plan places nothing, hand swap leaves the held item alone.
  - **Instant replace:** refills only blocks the plan names, and never with the block just broken.
  - **Edits:** an armed site is re-armed when the plan changes.
- **Frames.** A site is stored in the frame it was marked in: `world:<dimension>`, or `sable:<sub-level id>` when both corners are on the same assembled ship.
  - **Isolation:** `integration.SableSiteFrames` reaches the Sable Companion API by reflection, so Observatory needs no Sable classes, and it turns itself off if the API is missing or changes.
  - **Ships:** ghosts on a ship are drawn through the ship's current transform. A ship site whose transform is unavailable hides its ghosts and says so.
- **Client only.** Sites are client-side planning and need no protocol change. Reading the capture is bounded by the box limits and done on the client thread from loaded chunks only; unloaded blocks are unknown.
  - **Files:** `observatory/sites/<world key>.json` (at most 32 sites and 16 MiB) and `observatory/style-packs.json` (shared by every world, at most 64 packs).
  - **Codec:** `SiteJson` refuses a newer format and skips broken entries.
- **A Site tab.** The tab is new rather than a seventh Palette mode, so `PaletteSection` doesn't grow. It has four pages: Area, Style, Paint and Build. Each page is its own `SitePane`, and `SiteSection` holds only what they share.
  - **Layer editor:** `SiteLayerGrid` paints from the panel.
  - **World tools:** `SiteTools` holds the corner, keep and paint tools.
  - **Ghosts:** `SiteGhosts` draws them.

## Consequences

- A site's layout comes from its capture, not the live world. After large changes, **Re-read blocks** rebuilds it. Paint and kept types stay.
- Ship sites depend on Sable's API names. Whether a block on an assembled ship reports plot coordinates through the raycast, as assumed, is unverified in game. Each Sable update needs the ship part of the site gate.
- Surface detection uses a full collision cube with no block entity or fluid. Stairs, slabs and other partial blocks are left unless painted Auto.
- The site tab adds a client-only persistent file per world. Two clients on one server keep separate plans.
- Splitting `PaletteSection` per mode remains open work. The Site tab avoided adding to it, but did not shrink it.
