// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import test from "node:test";
import { pageProjection } from "../../main/resources/observatory-map/camera.js";
import { terrainQuality } from "../../main/resources/observatory-map/panels.js";
import {
  DetailHold, Reveals, TextureColors, TexturePalette, atlasPageBudget, atlasPageBlocks, atlasSpacing, fadeAlpha, fadeMillis,
  seamBlocks, seamOpacity, seamWidth, terrainTier, texelPixels
} from "../../main/resources/observatory-map/terrain-detail.js";

const standard = terrainQuality.standard;
const reference = { width: 960, height: 720, pixelRatio: 1 };

test("the tier follows the on-screen block size, and relief needs blocks of at least two device pixels", () => {
  const tier = (pixels, threeD = true, previous = "overview") => terrainTier({ pixels, threeD, quality: standard, previous });
  assert.equal(tier(.3), "overview");
  assert.equal(tier(.6), "surface");
  // At one device pixel per block a wall is a pixel tall: the top surface already shows all there is.
  assert.equal(tier(1), "surface");
  assert.equal(tier(1.9), "surface");
  assert.equal(tier(2.1), "relief");
  assert.equal(tier(8, false), "surface", "the overhead map never needs vertical profiles");
  // A high-density display reaches the same tier at a smaller CSS scale: callers pass device pixels.
  assert.equal(terrainTier({ pixels: 1.2 * 2, threeD: true, quality: standard }), "relief");
  // Economy and Full move the relief boundary in the expected directions.
  assert.equal(terrainTier({ pixels: 2.1, threeD: true, quality: terrainQuality.economy }), "surface");
  assert.equal(terrainTier({ pixels: 1.6, threeD: true, quality: terrainQuality.full }), "relief");
});

test("a tier is kept a little past its threshold so a view at the boundary does not swap back and forth", () => {
  const tier = (pixels, previous) => terrainTier({ pixels, threeD: true, quality: standard, previous });
  assert.equal(tier(1.8, "relief"), "relief");
  assert.equal(tier(1.8, "surface"), "surface");
  assert.equal(tier(1.5, "relief"), "surface");
  assert.equal(tier(.42, "surface"), "surface");
  assert.equal(tier(.42, "overview"), "overview");
  assert.equal(tier(.35, "surface"), "overview");
});

test("an overview sample stays near one device pixel where the overview tier is chosen", () => {
  // Atlas samples are 4 blocks apart: from the overview's lower bound to the surface tier they stay
  // within a few pixels, while the 128-block preview would be tens of pixels.
  for (const pixels of [.19, .3, .44]) {
    assert.equal(terrainTier({ pixels, threeD: false, quality: standard }), "overview");
    assert.ok(texelPixels(atlasSpacing, pixels) <= 2, String(pixels));
    assert.ok(texelPixels(128, pixels) > 20, String(pixels));
  }
});

/** The atlas pages a north-up view overlaps, as the planner's projection counts them. */
function pagesInView(scale, view) {
  const camera = { x: 137, y: 70, z: -211, scale, azimuth: 0, tilt: Math.PI / 2 };
  const project = pageProjection({ camera, view, mode: "2d" }, null);
  const side = atlasPageBlocks / 16;
  const reach = Math.ceil(Math.max(view.width, view.height) / scale / atlasPageBlocks) + 2;
  let count = 0;
  for (let z = -reach; z <= reach; z++) for (let x = -reach; x <= reach; x++) {
    const pageX = (Math.floor(camera.x / atlasPageBlocks) + x) * side, pageZ = (Math.floor(camera.z / atlasPageBlocks) + z) * side;
    if (Number.isFinite(project(pageX, pageZ, side, 60, 80, 0))) count++;
  }
  return count;
}

test("a zoomed-out view's overview budget covers every page it shows, with no coarse ring", () => {
  for (const view of [reference, { width: 1920, height: 1080, pixelRatio: 1 }]) {
    const budget = atlasPageBudget(view, standard);
    // From about where a zoom out of the explored world settles up to the surface tier, every visible page fits.
    const from = view === reference ? .26 : .3;
    for (let scale = from; scale <= .5; scale += .02) {
      assert.ok(pagesInView(scale, view) <= budget, `${view.width}x${view.height} at ${scale.toFixed(2)}: `
        + `${pagesInView(scale, view)} pages > ${budget}`);
    }
  }
  // The previous fixed budget of 12 pages left a ring at the zoomed-out end of a reference view.
  assert.ok(pagesInView(.3, reference) > 12);
});

test("the overview budget grows with the window and stays bounded", () => {
  assert.equal(atlasPageBudget(reference, standard), standard.archivePages);
  assert.equal(atlasPageBudget({ width: 400, height: 300 }, standard), standard.archivePages);
  const wide = atlasPageBudget({ width: 1920, height: 1080 }, standard);
  assert.ok(wide > standard.archivePages * 1.5 && wide <= 112, String(wide));
  assert.equal(atlasPageBudget({ width: 7680, height: 4320 }, terrainQuality.full), 112);
  assert.ok(atlasPageBudget(reference, terrainQuality.economy) < atlasPageBudget(reference, terrainQuality.full));
});

test("new detail fades in over the coarser terrain, and reduced motion shows it at once", () => {
  assert.equal(fadeAlpha(1000, 1000), 0);
  assert.equal(fadeAlpha(1000, 1000 + fadeMillis), 1);
  let previous = -1;
  for (let t = 0; t <= fadeMillis; t += 10) {
    const alpha = fadeAlpha(0, t);
    assert.ok(alpha >= previous && alpha >= 0 && alpha <= 1);
    previous = alpha;
  }
  assert.equal(fadeAlpha(1000, 1000, 0), 1);
  assert.equal(fadeAlpha(-Infinity, 0), 1);
});

test("detail fades in when it replaces coarser terrain on screen, not when it scrolls in or is rebuilt", () => {
  const reveals = new Reveals();
  const onScreen = new Set(["0/0", "1/0", "2/0"]);
  const wasVisible = id => onScreen.has(id);
  // The first frame of a view has nothing to compare with: the terrain already on screen stays put.
  reveals.update(["0/0"], () => false, 0);
  assert.equal(reveals.alpha("0/0", 1), 1);
  // A mesh ready frames after its data is first drawn now, where the overview was on screen.
  reveals.update(["0/0", "1/0"], wasVisible, 100);
  assert.equal(reveals.alpha("1/0", 100), 0);
  assert.equal(reveals.alpha("0/0", 100), 1, "terrain drawn in the previous frame does not fade again");
  assert.ok(reveals.fading(150));
  assert.ok(reveals.alpha("1/0", 175) > .5 && reveals.alpha("1/0", 175) < 1);
  // Terrain scrolling in, already built, was not on screen in the previous frame.
  reveals.update(["0/0", "1/0", "9/0"], wasVisible, 200);
  assert.equal(reveals.alpha("9/0", 200), 1);
  // A rebuilt mesh replacing one drawn in the previous frame keeps its place without a fade.
  reveals.update(["0/0", "1/0", "9/0"], wasVisible, 300);
  assert.equal(reveals.fading(300), false, "the fade has ended and needs no more frames");
  // Detail that left and comes back while its area is on screen, as after zooming out and in, fades again.
  reveals.update(["0/0"], wasVisible, 400);
  reveals.update(["0/0", "2/0"], wasVisible, 500);
  assert.equal(reveals.alpha("2/0", 500), 0);
  assert.equal(reveals.alpha("2/0", 500, 0), 1, "reduced motion shows it at once");
  assert.equal(reveals.fading(500, 0), false);
});

test("the blend is two chunks wide when zoomed out and narrows to a sharp edge up close", () => {
  assert.equal(seamBlocks(.3), 32);
  assert.equal(seamWidth(.3), 2);
  assert.equal(seamWidth(1), 2);
  assert.equal(seamWidth(2), 1);
  // At 4 px per block a chunk is 64 px wide: blending even one would wash out the view's edge.
  assert.equal(seamWidth(4), 0);
  assert.ok(seamBlocks(4) * 4 <= 32, "the 2D feather stays within about 32 px");
  assert.equal(seamBlocks(32), 0);
  // Widths change in steps, so a blended raster survives small zoom changes.
  assert.equal(seamBlocks(2.1), seamBlocks(2.9));
});

test("a finer level blends into the coarser one over two chunks at the edge of its coverage", () => {
  const detail = new Set();
  for (let z = 0; z < 7; z++) for (let x = 0; x < 7; x++) detail.add(x + "/" + z);
  // The coarser level covers the whole area around the detail.
  const opacity = seamOpacity(detail, () => true);
  assert.equal(opacity.get("0/3"), 1 / 3, "the outermost chunk mostly shows the coarser level");
  assert.equal(opacity.get("1/3"), 2 / 3);
  assert.equal(opacity.has("3/3"), false, "the interior is fully detailed");
  assert.equal(opacity.get("6/6"), 1 / 3, "a corner blends too");
  assert.equal(opacity.get("5/5"), 2 / 3);
  // An edge that faces unsampled terrain stays sharp.
  const westOnly = seamOpacity(detail, x => x < 0);
  assert.equal(westOnly.get("0/3"), 1 / 3);
  assert.equal(westOnly.has("6/3"), false);
  assert.equal(westOnly.has("5/3"), false);
  assert.equal(seamOpacity(detail, () => true, 0).size, 0);
});

test("a view keeps the detail it shows until the detail it wants is ready everywhere in it", () => {
  const hold = new DetailHold(2500);
  const shown = { dimension: "overworld", tier: "surface", sample: { id: "a" } };
  assert.equal(hold.update(shown, () => false, 0), shown, "the first detail is shown at once");
  let asked = 0;
  assert.equal(hold.update({ ...shown }, () => asked++ > -1, 10), shown, "unchanged detail is not re-checked");
  assert.equal(asked, 0);
  const finer = { dimension: "overworld", tier: "relief", sample: { id: "b" } };
  assert.equal(hold.update(finer, () => false, 100), shown, "a finer tier waits for its pages");
  assert.equal(hold.due, 2600);
  assert.equal(hold.update(finer, () => false, 1000), shown);
  assert.equal(hold.update(finer, () => true, 1200), finer, "then the whole view swaps at once");
  assert.equal(hold.due, null);
});

test("a held view gives way to a change of dimension, to no detail and to pages that stay slow", () => {
  const hold = new DetailHold(2500);
  const overworld = { dimension: "overworld", tier: "surface", sample: { id: "a" } };
  hold.update(overworld, () => true, 0);
  const nether = { dimension: "nether", tier: "surface", sample: { id: "n" } };
  assert.equal(hold.update(nether, () => false, 10), nether, "another dimension's terrain is never drawn");
  const none = { dimension: "nether", tier: "overview", sample: null };
  assert.equal(hold.update(none, () => false, 20), none, "zooming out to the overview needs no pages");
  hold.update(nether, () => true, 30);
  const slow = { dimension: "nether", tier: "relief", sample: { id: "s" } };
  assert.equal(hold.update(slow, () => false, 100), nether);
  assert.equal(hold.update(slow, () => false, 2599), nether);
  assert.equal(hold.update(slow, () => false, 2600), slow, "after the hold limit the view takes what has arrived");
});

/** A decoded detail tile whose 256 columns all have one map colour and one block. */
function texturedTile(rgb, key) {
  const colors = new Uint8Array(768);
  for (let index = 0; index < 256; index++) colors.set(rgb, index * 3);
  return { colors, materialIndices: new Uint16Array(256), palette: [key] };
}

/** A 2 × 2 RGBA texture of one colour. */
function texture(rgb) {
  return Uint8Array.from({ length: 16 }, (_, index) => index % 4 === 3 ? 255 : rgb[index % 4]);
}

test("the overview learns texture colours for map colours from detail tiles that show both", () => {
  const colors = new TextureColors();
  const table = { materials: new Map([["minecraft:water", [0, 0, 1, 1, 1, 1]]]),
    textures: [texture([52, 92, 190]), texture([40, 70, 150])] };
  assert.equal(colors.resolve(table, 0), null, "nothing is learned before tiles are seen");
  colors.observe([texturedTile([55, 55, 219], "minecraft:water")]);
  const palette = colors.resolve(table, 0);
  assert.deepEqual(palette.top(55, 55, 219), [52, 92, 190]);
  assert.deepEqual(palette.side(55, 55, 219), [40, 70, 150]);
  // A colour never seen in detail is mapped by the gains fitted to the learned ones.
  assert.deepEqual(palette.top(55, 55, 219).map(Math.round), palette.fitted(55, 55, 219, palette.gain.top).map(Math.round));
  const { tops, sides } = palette.recolor(Uint8Array.of(55, 55, 219));
  assert.deepEqual([...tops], [52, 92, 190]);
  assert.deepEqual([...sides], [40, 70, 150]);
});

test("a learned palette changes at most once per interval, and only when what it draws moves", () => {
  const colors = new TextureColors();
  const table = { materials: new Map([["minecraft:water", [0, 0, 0, 0, 0, 0]], ["minecraft:sand", [1, 1, 1, 1, 1, 1]],
    ["minecraft:stone", [2, 2, 2, 2, 2, 2]]]), textures: [texture([52, 92, 190]), texture([219, 207, 163]), texture([125, 125, 125])] };
  colors.observe([texturedTile([55, 55, 219], "minecraft:water")]);
  const first = colors.resolve(table, 0);
  assert.equal(first.revision, 1);
  // More columns of the same colours draw the same: the overview is not rebuilt for them.
  colors.observe([texturedTile([55, 55, 219], "minecraft:water")]);
  assert.equal(colors.resolve(table, 3000), first, "a palette that would draw the same is kept");
  colors.observe([texturedTile([247, 233, 163], "minecraft:sand")]);
  const second = colors.resolve(table, 3100);
  assert.equal(second.revision, 2);
  assert.deepEqual(second.top(247, 233, 163), [219, 207, 163]);
  colors.observe([texturedTile([112, 112, 112], "minecraft:stone")]);
  assert.equal(colors.resolve(table, 3200), second, "a new colour waits for the publishing interval");
  assert.equal(colors.retryAt, 5600);
  const third = colors.resolve(table, 5600);
  assert.equal(third.revision, 3);
  assert.deepEqual(third.top(112, 112, 112), [125, 125, 125]);
});

test("a palette without a learned colour falls back to its fitted gains", () => {
  const palette = new TexturePalette(1, new Map(), new Map(), { top: [2, 1, .5], side: [1, 1, 1] });
  assert.deepEqual(palette.top(200, 100, 100), [255, 100, 50], "a gain never takes a channel past 255");
});
