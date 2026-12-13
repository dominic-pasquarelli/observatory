---
title: Site plans
status: living
updated: 2026-12-13
---

# Site plans

The **Site** tab plans the look of a real part of a build. You mark its corners and pick the blocks that must stay, such as andesite shafts running through a wooden deck. Then you give each part of a style guide a material: the main field, trim along the edges, an accent ring around kept blocks, a pattern and details. Paint by hand where the rules aren't what you want. Then build it: see-through ghosts show what is still to place, and Palette build mode puts the planned block in your hand at each spot.

Sites are client-only planning. They need no server permission. Marking, keeping, styling, painting and ghosts never change the world. Building uses your own items and the game's normal placement, like [Palette build mode](PALETTE.md#build-with-a-mix-or-gradient). [Decision](decisions/0033-site-plans.md)

## Open the Site tab

Open the panel and choose **Site**, in the Display group under Palette. The tab has four pages: **Area**, **Style**, **Paint** and **Build**. The row under them shows the open site's name (type a new one and press Enter), switches between this world's sites with **<** and **>**, starts a **New site**, and deletes the open one with **Delete** (click twice). Deleting a site never changes blocks in the world.

## Mark a site

Click **New site**, or **Mark corners** on the Area page. The panel closes. Left-click one corner block, then the opposite corner. The panel comes back with the new site. Right-click cancels.

- A site is a box of at most 128 blocks on each side and 131,072 blocks in all.
- When a site is open, **Move corners** marks its box again. Paint outside the new box is dropped.
- Both corners must be in the world, or both on the same assembled ship (see [Ships](#ships)).

When a site is marked, Observatory reads its blocks once and keeps that reading with the plan. The plan is worked out from that reading, so a block you break later still belongs to the site. Blocks in chunks that weren't loaded are **unknown** and get nothing planned. Load them and click **Re-read blocks** to read the site again. Paint and kept blocks stay.

**Faces** chooses which surfaces count as the site's plane: **Auto** (the box's thinnest side), **Floor**, or a wall facing north–south or east–west. Trim, patterns, the brush and the layer editor use this plane.

## Keep blocks

Click **Pick blocks to keep**. The panel closes.

- Left-clicking a block in the site keeps every block of that kind in it, such as every polished andesite.
- Shift-clicking keeps just that one block. Shift-click it again to stop keeping it.
- Right-click returns to the panel.

**Keep nothing** stops keeping every kind; blocks kept one at a time stay kept. A site keeps at most 32 kinds. Kept blocks are outlined in the world and never planned over.

## Style guide

The Style page sets what each role is made of and where each role goes.

| Role | Where it goes | With no material |
| --- | --- | --- |
| **Base** | The main field of each surface | Nothing is planned |
| **Pattern** | The preset's second color, such as a checkerboard's other squares | Uses Base |
| **Trim** | A band along each surface's edges, **Trim** blocks wide (0 to 4) | Uses Base |
| **Accent** | A ring around kept blocks, **Ring** blocks wide (0 to 4) | Uses Trim |
| **Detail** | Only where you paint it | Uses Accent |

Choose a role, then **Take from Palette** to give it what the Palette tab shows now:

- **Variation:** its mix, with the same pattern, fade and layout.
- **Gradient:** its blocks, running across the site along the axis shown on **Gradients along**. Click that button to change the axis and direction.
- **Any other mode:** the selected block.

The site keeps its own copy, so changing the Palette tab later doesn't change the site. **Clear** removes a role's material.

The preset button cycles **Plain**, **Checker**, **Stripes**, **Diagonal**, **Grid**, **Brick** and **Herringbone**. **Size** sets the size of the squares, stripes or bricks (1 to 8; Shift-click for smaller), and **Turn** turns the pattern a quarter turn.

Only full solid blocks without a block entity or fluid count as surfaces: stairs, slabs, chests and glass panes are left as they are unless painted.

### Blend and ramp

**Blend** sets how much of the site the style changes, in steps of 10%. The rest of the styled blocks keep what stands there. Clicking the percentage picks a new arrangement. The ramp button fades the style in from nothing on one side to the full blend on the other (**East**, **West**, **Up**, **Down**, **South** or **North**); **Even** applies the blend everywhere. Painted blocks always change.

### Style packs

**Save as pack** keeps the style guide as a pack, under the guide's name. Packs are shared by every world. Choose a pack with the middle button and **Apply pack** to replace the open site's guide. Paint, kept blocks and the blend stay. **Delete pack** removes the chosen pack; sites that used it keep their guide. At most 64 packs are kept.

## Paint

The Paint page chooses a brush:

| Brush | What a painted block does |
| --- | --- |
| **Base**, **Pattern**, **Trim**, **Accent**, **Detail** | Takes that role's material |
| **Auto** | Is styled by the rules, even if it isn't a full surface block |
| **Keep** | Stays as it is |
| **Leave** | Never has anything planned |
| **Block** | Takes one exact block: the one the Palette tab shows |
| **Erase** | Loses its paint, so the rules decide again |

**3×3** paints a square in the site's plane instead of one block.

- **Paint in world** closes the panel. Hold left-click on blocks to paint; Shift paints the block in front of the face you aim at, to plan blocks where there is air now. Right-click returns.
- The **layer editor** below the buttons shows one slice of the site, as the plan has it. Click or drag to paint. **Layer −** and **Layer +** move between slices. Unknown blocks are red, blocks left as they are are darkened, kept blocks are outlined in yellow, and painted blocks have a colored corner. Hover over a block to see what is planned there.
- **Clear paint** removes all paint from the site.

## Build

The Build page shows how much of the site is built. It compares the plan with the live world twice a second. It lists the materials still to place against what you carry.

- **Build this site** turns on Palette build mode with the site. Place any block in the site and the planned block for that spot goes into your hand. Outside the site, or where the plan places nothing, you place what you hold. When you change the plan while building, build mode follows the new one.
- **Instant replace** refills a block you break in the site with the planned block, unless what you broke already was the planned block. Blocks outside the site or not planned are left empty.
- **Ghosts** shows see-through planned blocks where the world differs from the plan, nearest first (at most 1,024), and outlines kept blocks. Ghosts show while the Site tab's tools are on, even with **Ghosts** off.

Running low, Creative, hotbar slots and refusals work as in [Palette build mode](PALETTE.md#running-low).

## Ships

A site marked with both corners on the same assembled [Sable](https://modrinth.com/mod/sable) ship belongs to that ship. Its ghosts are drawn where the ship is now, and move with it. If the ship can't be found, for example while it is unloaded, the Build page says so and the ghosts are hidden. Sites in the world and on ships are separate, and a site can't span both.

Ship support goes through Sable's public companion API and turns itself off if the API is missing or different. It has not been tested on a real ship yet ([gate 63](TESTING_AND_UPDATES.md#validation-gates)).

## Where sites are kept

- **Sites:** `observatory/sites/<world>.json` in the game folder. There is one file per singleplayer save or server address, holding at most 32 sites.
- **Packs:** `observatory/style-packs.json`.

Two players on one server keep separate plans. Files from a newer Observatory are refused rather than overwritten.

## Limits

This is a first version.

- The plan comes from the blocks read when the site was marked. After large changes, use **Re-read blocks**.
- Patterns work on flat planes. A site's faces are one plane, so a box with a floor and walls styles them all by the same plane.
- Trim follows the site's edges and the edges of non-surface blocks in the plane, not the outline of the whole build.
- Ghosts are not drawn through other blocks, and very large sites show the nearest 1,024.
