// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import test from "node:test";
import {
  ExploreSwap, FollowCamera, ZoomMotion, defaultTilt, explorePose, followMarker, handoverMillis, pageProjection,
  radiansPerDegree, screenPoint, wrapAngle
} from "../../main/resources/observatory-map/camera.js";

function scene(overrides = {}) {
  return {
    camera: { x: 0, y: 64, z: 0, scale: 4, azimuth: 0, tilt: defaultTilt },
    view: { width: 800, height: 600, pixelRatio: 1 }, mode: "3d", preferredMode: "3d",
    followOffset: { x: 0, z: 0 }, zoomFocus: null, overviewScale: 0, ...overrides
  };
}

function followCamera(view, ground = null) {
  return new FollowCamera(view, { heightAt: () => ground, relayout: () => {}, reducedMotion: () => false });
}

test("pageProjection ranks every visible rectangle ahead of off-screen ones, even with an off-centre focus", () => {
  const view = scene({ mode: "2d", camera: { x: 0, y: 64, z: 0, scale: 1, azimuth: 0, tilt: Math.PI / 2 } });
  const project = pageProjection(view, { x: 790, y: 300, until: Infinity });
  const visible = project(-24, 0, 1, 60, 70, 96);
  const offscreen = project(26, 0, 1, 60, 70, 96);
  assert.ok(Number.isFinite(offscreen), "the off-screen page is within the margin");
  assert.ok(visible < offscreen, "a visible page far from the focus still comes first");
  assert.equal(project(40, 0, 1, 60, 70, 96), Infinity, "a page beyond the margin is not planned");
  // A rectangle's depth is separate from its width: a deep page reaches the view where a shallow one doesn't.
  assert.ok(Number.isFinite(project(-30, -20, 10, 60, 70, 0)));
  assert.equal(project(-30, -20, 10, 60, 70, 0, 1), Infinity);
});

test("Orbit circles a followed craft and keeps it at the same viewport point", () => {
  const view = scene();
  const craft = { x: 10, y: 80, z: -5, yaw: 0, velocity: null };
  const camera = followCamera(view);
  camera.select("orbit");
  camera.follow(craft);
  followMarker(view, craft);
  const before = screenPoint(view, craft.x, craft.z, craft.y);
  camera.advance(craft, 1000);
  const result = camera.advance(craft, 1050);
  assert.ok(result.moved && result.animating);
  assert.ok(view.camera.azimuth > 0);
  const after = screenPoint(view, craft.x, craft.z, craft.y);
  assert.ok(Math.hypot(after.x - before.x, after.y - before.y) < 1e-6);
  assert.deepEqual(camera.advance(craft, 1100, true), { moved: false, animating: false }, "a held camera stays put");
});

test("Chase turns behind the course, keeps a manual offset, and settles", () => {
  const view = scene();
  const craft = { x: 0, y: 80, z: 0, yaw: 0, velocity: { x: 8, y: 0, z: 0 } };
  const camera = followCamera(view);
  camera.select("chase");
  camera.follow(craft);
  let now = 0;
  for (let frame = 0; frame < 200; frame++) camera.advance(craft, now += 16);
  assert.ok(Math.abs(wrapAngle(view.camera.azimuth - Math.PI / 2)) < .002, "east-bound flight faces east");
  assert.equal(camera.advance(craft, now += 16).animating, false, "a settled chase requests no frames");
  camera.turned(.5);
  view.camera.azimuth += .5;
  for (let frame = 0; frame < 200; frame++) camera.advance(craft, now += 16);
  assert.ok(Math.abs(wrapAngle(view.camera.azimuth - Math.PI / 2 - .5)) < .002, "a manual turn stays as an offset");
});

test("Adaptive zoom widens the framing with height and speed and returns when the craft settles", () => {
  const view = scene({ mode: "2d" });
  const craft = { x: 0, y: 70, z: 0, yaw: 0, velocity: null };
  const camera = followCamera(view, 64);
  camera.setAdaptive(true);
  camera.follow(craft);
  const framing = view.camera.scale;
  let now = 0;
  const settle = () => { for (let frame = 0; frame < 400; frame++) camera.advance(craft, now += 16); };
  settle();
  assert.ok(Math.abs(view.camera.scale - framing) < 1e-3, "near the ground the framing holds");
  craft.y = 64 + 10 + 144;
  settle();
  assert.ok(Math.abs(view.camera.scale - framing / 2) < .01, "144 blocks above the threshold halves the scale");
  craft.y = 70;
  craft.velocity = { x: 48.5, y: 0, z: 0 };
  settle();
  assert.ok(Math.abs(view.camera.scale - framing / 2) < .01, "48 blocks per second above the threshold halves it too");
  craft.velocity = null;
  settle();
  assert.ok(Math.abs(view.camera.scale - framing) < 1e-3);
});

test("a manual zoom while following changes the framing that Adaptive zoom keeps", () => {
  const view = scene({ mode: "2d" });
  const craft = { x: 0, y: 70, z: 0, yaw: 0, velocity: null };
  const camera = followCamera(view, 64);
  camera.setAdaptive(true);
  camera.follow(craft);
  const zoom = new ZoomMotion(view, { heightAt: () => null, relayout: () => {}, reducedMotion: () => true,
    settled: start => camera.zoomed(start) });
  zoom.zoom(2, 400, 300);
  assert.equal(zoom.active, false, "reduced motion applies the zoom at once");
  assert.ok(Math.abs(view.camera.scale - 8) < 1e-9);
  let now = 0;
  for (let frame = 0; frame < 400; frame++) camera.advance(craft, now += 16);
  assert.ok(Math.abs(view.camera.scale - 8) < 1e-3, "the zoomed framing is kept");
  const saved = camera.save();
  const restored = followCamera(view, 64);
  restored.follow(craft);
  restored.restore({ ...saved, mode: "orbit", headingOffset: 7 });
  assert.equal(restored.mode, "orbit");
  assert.equal(restored.session.framingScale, saved.framingScale);
  assert.ok(Math.abs(restored.session.headingOffset - wrapAngle(7)) < 1e-12);
  restored.restore({ mode: "sideways" });
  assert.equal(restored.mode, "orbit", "an unknown mode is ignored");
  assert.equal(radiansPerDegree * 180, Math.PI);
});

test("Explore hands over between the overhead map and 3D at one zoom, with a margin against flicker", () => {
  // start .28 and blend end .57 put the hand-over at their geometric mean, about .4.
  assert.equal(explorePose(.41, 0).threeD, true);
  assert.equal(explorePose(.39, 0).threeD, false);
  assert.equal(explorePose(.39, 0, true).threeD, true, "3D stays a little below the hand-over");
  assert.equal(explorePose(.41, 0, false).threeD, false, "and the overhead map a little above it");
  assert.equal(explorePose(.37, 0, true).threeD, false);
  // The view keeps leaning further from straight down as the zoom goes on after the hand-over.
  assert.ok(explorePose(2, 0).tilt < explorePose(.6, 0).tilt);
});

test("the Explore hand-over waits briefly for the incoming terrain, then fades in a fixed time", () => {
  const swap = new ExploreSwap();
  swap.set(0);
  assert.equal(swap.active, false);
  swap.aim(1, 1000);
  assert.equal(swap.advance(1100, false), true);
  assert.equal(swap.mix, 0, "the view on screen stays whole while the 3D terrain is built");
  swap.advance(1200, true);
  assert.equal(swap.mix, 0, "the fade starts once the terrain is ready");
  swap.advance(1200 + handoverMillis / 2, true);
  assert.ok(swap.mix > .4 && swap.mix < .6);
  assert.equal(swap.advance(1200 + handoverMillis, true), false);
  assert.equal(swap.mix, 1, "a view at rest is never a blend of the two");
  swap.aim(0, 5000);
  swap.advance(5000, false);
  swap.advance(5460, false);
  swap.advance(5460 + handoverMillis / 2, false);
  assert.ok(swap.mix < 1 && swap.mix > 0, "terrain that is slow to build does not hold the swap back for long");
  const reduced = new ExploreSwap();
  reduced.aim(1, 0);
  reduced.advance(10, true, 0);
  assert.equal(reduced.mix, 1, "with reduced motion the swap is immediate");
});
