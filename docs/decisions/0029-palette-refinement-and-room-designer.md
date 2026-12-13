# 0029. Let the player refine palette suggestions, and plan a room from required blocks

Date: 2026-12-13

Status: Accepted

## Context

By alpha.49 the Palette tab suggested gradients and texture mixes, but a suggestion was close to take-it-or-leave-it. The owner's review found:

- A gradient step could not be changed on its own, and the sample wall hid behind a **Preview** button.
- A mix had no way to keep the blocks the player liked while trying others. **Swap** changed one block; changing a rule replaced them all.
- Shares were whole "parts" from 1 to 9 with a 2:1:1:1 start. In a four-block mix one step was 20 points, and the smallest reachable share was large. It read as a 20% minimum.
- A mix held at most 6 blocks.
- Patches were hard-edged clumps with no gradation inside them.
- Nothing combined the tools for a room: blocks that must be there, and walls, floor and ceiling to suit them.

## Decision

- **One refining vocabulary.** **Lock** keeps a block, **Swap** takes the next one, **Choose** lists the candidates to pick by hand, and **Shuffle** replaces what is not locked. Gradient steps and mix blocks both use it. A block the player chose is locked or pinned automatically, because picking it by hand states intent.
- **Choices outlive rule changes.** Changing the spread, material, look or filters keeps the base, the locked blocks and the shares, and suggests again only around them. A locked block may therefore break the current rules; the padlock is the explanation. Gradient pins are dropped when the number of stops or steps changes, since a step index then names a different color.
- **Shares are whole percents that add up to 100, with a 1% minimum.** `Shares` owns the arithmetic. A draggable bar moves share between two neighbors; buttons move 1 or 5 points and scale the others in proportion. The 2:1:1:1 start is kept as a starting point only.
- **Up to 12 blocks in a mix**, resized one at a time so that adding or removing a block keeps the rest.
- **Gradient and Variation always show their wall.** The tiles sit above it and **Choose** borrows the wall's space for the candidate list. Gradient walls can run upward.
- **Fading patches.** The owner chose patches that fade into the base over patches that are each a slice of a wider gradient. `Variation.fadeOrder` orders the mix darkest-most-different … base … lightest-most-different, and `WallPattern.Style.FADE` maps ranked noise onto that order with a dither whose width is the **Fade** setting. Shares stay exact.
- **Room mode, as a first version.** `RoomPlan` takes required blocks with counts, a size, a scheme and blocks per surface. It derives a target color for walls, floor and ceiling from the required blocks' count-weighted average (floor darker, ceiling lighter, walls kept away from the required blocks' lightness) and builds each surface as a Variation mix with the default rules, never reusing a block. **Refine** hands one surface to Variation instead of duplicating its controls.
- **Domain logic stays pure.** `Shares`, `RoomPlan`, `Gradients` pins and `Variation` candidates have no Minecraft imports and are unit tested. `VariationMix`, `GradientPlan` and `RoomDesign` hold the tab's state; `ShareBar` and `RoomPreview` are widgets. No protocol or server change.

## Consequences

- `ObservatoryPalette.Mix.weights()` now holds percents, `Mix` gained `locked()`, and `changeMixWeight` moves percentage points. Integrations that compared weights or built a `Mix` must change. `Mode.ROOM` was added last so existing ordinals hold.
- The texture strip and ideal-color bar above gradient results are gone; the wall and each tile's target-color edge replace them.
- Room planning uses average colors only. It does not know about doors, windows, light, furniture placement or which blocks the player owns, always uses the default mix rules, and does not read a refined surface back from Variation.
- `PaletteSection` now lays out six modes and is the largest client class. Splitting it per mode is the next structural step before more palette features. [NEXT](../NEXT.md)
- Checked by unit tests and the graphical palette smoke in a clean world. Whether the suggestions look right with a real pack's blocks is the owner's call. [Gate 59](../TESTING_AND_UPDATES.md#validation-gates)
