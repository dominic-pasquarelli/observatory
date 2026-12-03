// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import test from "node:test";
import { pageProjection } from "../../main/resources/observatory-map/camera.js";
import { terrainQuality } from "../../main/resources/observatory-map/panels.js";
import {
  atlasPageBudget, atlasPageBlocks, atlasSpacing, terrainTier, texelPixels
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
