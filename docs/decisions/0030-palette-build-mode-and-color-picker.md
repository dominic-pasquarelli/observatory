# 0030. Help place palette patterns from the inventory, and pick colors with a full picker

Date: 2026-12-13

Status: Accepted

## Context

The owner's second sweep of the Palette tab asked for:

- a full color picker behind the color swatch, with hue, saturation and RGB controls, to find the blocks closest to a target;
- a **build mode**: while placing, use the blocks of a mix or gradient from the player's own inventory, so the pattern lands on a wall or floor without looking up which block goes where. Gradients need a direction;
- **instant replace**: break a block in a surface being redone and have its place refilled at once with a pattern block from the inventory.

Until now Observatory never changed the world: observation must not alter AI, POIs, time or terrain ([AGENTS](../../AGENTS.md)). Build mode is not observation. It is a placing helper the player turns on, and each block it places comes from what they carry.

The owner chose, when asked:

- **Hand swap:** blocks are placed by the player's own clicks, through the game's normal placement, with no server component.
- **Running out:** when a block runs out, the closest-colored block of the plan that the player carries stands in. A warning shows when a block is getting low, judged by how much of the build it covers, so a small accent does not warn all the time.
- **Gradient span:** either between two marked blocks, or from a start block in a direction with a step thickness.
- **Creative:** blocks are free.
- **Instant replace:** the first block broken after turning it on sets what gets replaced. After that only that kind of block, and the plan's own blocks, are refilled, so an ore or a torch broken on the way leaves a gap.

## Decision

- **Client-only, vanilla packets only.** Build mode sends nothing a player could not send by hand:
  - **Inventory moves:** a hotbar selection, or a swap from the main inventory into a hotbar slot, the same container click the inventory screen sends with a number key. A Creative slot set, as the Creative pick sends.
  - **Placement:** the ordinary place-block click.

  The server checks reach, permission and the item as for any placement. There is no protocol change, and it works on servers without Observatory.
- **Never displace tools.** Items are swapped only into a hotbar slot that is empty or already holds one of the plan's blocks. The vanilla middle-click pick (`pickSlot`) was rejected because it may push an unenchanted tool into the main inventory.
- **Hand swap triggers only while holding a plan block** (or holding nothing in the slot build mode last filled), so using a door, chest or tool behaves normally.
- **Patterns are fixed to world coordinates.** `WorldPattern` decides each block from its coordinates alone, so the order of placing doesn't matter and a build can continue later. Mixes use three-dimensional value noise with the preview wall's patch scales. Each block's share comes from noise quantiles sampled once when a plan is made, so it holds on average. A single 64-block surface can stray by up to about ten points, because patches are clumps. Gradients follow a `GradientSpan` (`Ends` or `Thickness`), with **Noisy blend** mixing only neighboring steps.
- **Low stock is measured in placements.** `BuildStock` divides each block's count by its share of the plan. Fewer than 64 placements left is low. An accent at 5% with 4 blocks lasts 80 placements and is not low; a base at 50% with 20 blocks lasts 40 and is. Gradient steps count as equal shares.
- **Instant replace** watches the aimed block at the start of each tick. If the player's attack acted that tick and the block is gone at the end, `ReplaceRule` decides whether to refill it. The refill is a place click against a neighboring full block with no menu, no block entity and no use action; a plan block or the replaced kind is preferred. The player's previous hotbar slot is selected again afterwards. A refilled spot ignores a held attack for 15 ticks, so sweeping across a wall does not break each refill.
- **The color picker is its own screen** over the world (`ColorPickerScreen`). The panel has no popup layer: widgets placed later draw on top but receive clicks last. The color is applied while it is picked, at most every 3 ticks while dragging. **Cancel** restores the previous color or block. Clicking one of the closest blocks uses that block. `Hsv` keeps the hue while a color passes through grey.
- **Modules.** Pure and unit tested in `dev.observatory.palette`:
  - `WorldPattern`, `GradientSpan`, `BuildPlan`, `BuildStock`, `ReplaceRule`, `Hsv` and `PatternNoise`;
  - `Variation.wallOrder`, shared by the preview wall and the world.

  The client side lives in `client.palette.buildmode`: `BuildMode` holds the state, `HandSwap` and `InstantReplace` move the items, `BuildInput` handles ticks, keys and the HUD, and `PanelPlans` takes plans from the tab. `PaletteBuildControls` holds the panel widgets.

## Consequences

- Observatory now has a feature that changes the world, but only through the player's own inventory and normal placement, and only while they turn it on. Observation features are unchanged.
- Some multiplayer anti-cheat plugins may flag fast inventory swaps or automated placement from instant replace. That is untested; the owner plays with it in mind.
- A placement or refill that the server rejects (out of reach, protected area, lag) simply doesn't happen; nothing retries. Client-side prediction may briefly show a block the server then removes.
- Instant replace infers a break from the aimed block vanishing after the player's attack. A block that disappears for another reason in the same tick, such as a piston, could be refilled too.
- A plan is a snapshot. Changing the mix or gradient while building needs **Stop building**, then **Build** again.
- `PaletteSection` lost its labels and three widgets to new files, and the new features live outside it. A per-mode split is still the next structural step. [NEXT](../NEXT.md)
- Checked by unit tests and `scripts/build-smoke.sh` in a clean Survival world. Real builds, other GUI scales, dedicated servers, anti-cheat plugins and the owner's pack are open. [Gate 60](../TESTING_AND_UPDATES.md#validation-gates)
