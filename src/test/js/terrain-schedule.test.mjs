// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import test from "node:test";
import { ZoomMotion, defaultTilt, pageProjection, worldPoint } from "../../main/resources/observatory-map/camera.js";
import {
  PageLanes, TerrainMotion, leadMillis, leadingProjection, nextPage, shiftedCamera
} from "../../main/resources/observatory-map/terrain-schedule.js";

const view = { width: 800, height: 600, pixelRatio: 1 };

function scene(overrides = {}) {
  return {
    camera: { x: 0, y: 64, z: 0, scale: 2, azimuth: 0, tilt: Math.PI / 2 }, view, mode: "2d", preferredMode: "2d",
    followOffset: null, zoomFocus: null, overviewScale: 0, ...overrides
  };
}

function track(motion, velocity, { from = 0, frames = 30, step = 16, start = { x: 0, z: 0 } } = {}) {
  let now = from;
  const camera = { ...start, scale: 2 };
  for (let frame = 0; frame <= frames; frame++, now += step) {
    camera.x = start.x + velocity.x * (now - from) / 1000;
    camera.z = start.z + velocity.z * (now - from) / 1000;
    motion.observe(camera, now);
  }
  return { camera, now: now - step };
}

test("a steadily moving camera is predicted ahead along its velocity, and not once it stops", () => {
  const motion = new TerrainMotion();
  const { camera, now } = track(motion, { x: 120, z: -40 });
  const velocity = motion.velocity(now);
  assert.ok(Math.abs(velocity.x - 120) < 1 && Math.abs(velocity.z + 40) < 1, JSON.stringify(velocity));
  const ahead = motion.predict(camera, view, now);
  assert.ok(Math.abs(ahead.x - camera.x - 120 * leadMillis / 1000) < 1);
  assert.ok(Math.abs(ahead.z - camera.z + 40 * leadMillis / 1000) < 1);
  assert.equal(ahead.scale, camera.scale, "a lead moves the view without changing its scale");
  // Frames stop arriving when the camera stops; a later plan must not look ahead of a still view.
  assert.equal(motion.predict(camera, view, now + 400), null);
  motion.observe(camera, now + 400);
  assert.equal(motion.velocity(now + 420), null);
});

test("a jump such as Fit or selecting a distant marker is not taken for motion", () => {
  const motion = new TerrainMotion();
  const { camera, now } = track(motion, { x: 30, z: 0 });
  camera.x += 5000;
  motion.observe(camera, now + 16);
  assert.equal(motion.velocity(now + 16), null);
  // Motion after the jump is measured from the new place.
  camera.x += 1;
  motion.observe(camera, now + 32);
  assert.ok(Math.abs(motion.velocity(now + 32).x - 62.5) < 1e-9);
});

test("a declared lead, such as a followed craft's velocity, wins over observed motion until it expires", () => {
  const motion = new TerrainMotion();
  const { now } = track(motion, { x: 10, z: 0 });
  motion.lead("follow", { x: 0, z: 50 }, now, 300);
  assert.deepEqual(motion.velocity(now), { x: 0, z: 50 });
  assert.deepEqual(motion.velocity(now + 301), null, "an expired lead and a still camera predict nothing");
  motion.lead("follow", { x: 0, z: 50 }, now, 300);
  motion.release("follow");
  assert.ok(Math.abs(motion.velocity(now).x - 10) < .5, "releasing the lead returns to the observed motion");
  motion.lead("follow", { x: NaN, z: 0 }, now);
  assert.equal(motion.leads.size, 0, "an invalid velocity clears the lead");
  // A camera trailing its craft by 40 blocks looks ahead from the craft, not from itself.
  motion.lead("follow", { x: 20, z: 0 }, now, 300, { x: 40, z: 0 });
  const ahead = motion.predict({ x: 0, y: 0, z: 0, scale: 2 }, view, now);
  assert.ok(Math.abs(ahead.x - (40 + 20 * leadMillis / 1000)) < 1e-9);
});

test("a prediction never moves the view further than part of a viewport", () => {
  const camera = { x: 0, y: 0, z: 0, scale: 4 };
  const ahead = shiftedCamera(camera, view, { x: 100000, z: 0 }, 1000);
  assert.ok(Math.abs(ahead.x - .8 * Math.hypot(800, 600) / 4) < 1e-9);
  assert.equal(ahead.z, 0);
});

test("the leading plan loads visible pages, then pages the motion reveals, then the margin", () => {
  const current = scene();
  const ahead = scene({ camera: { ...current.camera, x: 400 } });
  const penalty = Math.hypot(view.width, view.height);
  const project = leadingProjection(pageProjection(current, null), pageProjection(ahead, null), penalty);
  // 2 px per block: the current view spans x -200..200 blocks, the predicted one 200..600.
  const visible = project(10, 0, 1, 60, 70, 96);
  const revealed = project(20, 0, 1, 60, 70, 96);
  const behind = project(-14, 0, 1, 60, 70, 96);
  assert.ok(visible < penalty, "a page on screen keeps its rank");
  assert.ok(revealed > visible && revealed < behind, "a page the motion reveals precedes the margin behind");
  assert.ok(Number.isFinite(behind) && behind >= penalty * 2);
  assert.equal(project(-40, 0, 1, 60, 70, 96), Infinity, "a page off both views and the margin is not planned");
  // With no margin the planner treats revealed pages as in view, so they can take relief slots left over.
  assert.ok(Number.isFinite(project(20, 0, 1, 60, 70, 0)));
});

test("lanes never load one page twice, skip pages not due, and prefer missing pages to refreshes", () => {
  const scopes = ["a", "b", "c"].map(query => ({ query }));
  const loading = new Set(["a"]);
  const loaded = new Set(["b"]);
  const pick = now => nextPage(scopes, { now, loading: scope => loading.has(scope.query),
    loaded: scope => loaded.has(scope.query), retryAt: scope => scope.query === "c" ? 100 : 0 })?.query;
  assert.equal(pick(0), "b", "with the missing page not yet due, a refresh is next");
  assert.equal(pick(100), "c", "a missing page goes before a refresh once it is due");
  loading.add("b");
  assert.equal(pick(0), undefined);
});

function fakeLane() {
  return {
    busy: false, polls: 0, stops: 0,
    expedite() { this.polls++; },
    stop() { this.stops++; this.busy = false; }
  };
}

test("a lane stopped by its session no longer holds its page", () => {
  const lanes = new PageLanes(2, fakeLane);
  const [first, second] = lanes.lanes;
  first.busy = second.busy = true;
  lanes.claim(first, { query: "p1" });
  lanes.claim(second, { query: "p2" });
  assert.deepEqual(lanes.scopes().map(scope => scope.query), ["p1", "p2"]);
  lanes.cancel("p2");
  assert.equal(second.stops, 1, "cancelling aborts only the lane loading that page");
  assert.equal(first.stops, 0);
  // Hiding the tab stops every feed directly; the page must become loadable again.
  first.busy = false;
  assert.equal(lanes.has("p1"), false);
  lanes.expedite(5);
  assert.deepEqual(lanes.lanes.map(lane => lane.polls), [1, 1]);
  // A lane that moves on to another page without settling the first no longer holds it.
  first.busy = true;
  lanes.claim(first, { query: "p3" });
  lanes.claim(first, { query: "p4" });
  assert.equal(lanes.has("p3"), false);
  assert.equal(lanes.has("p4"), true);
});

test("a zoom's destination is the camera it settles at, also when Explore tilts on the way", () => {
  for (const preferredMode of ["2d", "explore"]) {
    const view3d = scene({ preferredMode, mode: preferredMode === "explore" ? "3d" : "2d",
      camera: { x: 100, y: 70, z: -40, scale: .8, azimuth: 0, tilt: preferredMode === "explore" ? 1.2 : Math.PI / 2 } });
    const poseAt = preferredMode === "explore"
      ? scale => ({ mode: "3d", tilt: Math.max(.5, 1.4 - scale * .1), azimuth: 0 }) : null;
    const zoom = new ZoomMotion(view3d, {
      heightAt: () => 66, reducedMotion: () => false,
      relayout: () => { if (poseAt) view3d.camera.tilt = poseAt(view3d.camera.scale).tilt; }
    });
    zoom.zoom(6, 610, 220);
    const destination = zoom.destination(poseAt);
    assert.ok(Math.abs(destination.camera.scale - 4.8) < 1e-9);
    const pivot = worldPoint(destination, 610, 220, destination.camera.y);
    let now = performance.now();
    while (zoom.advance(now += 16));
    for (const axis of ["x", "z", "scale", "tilt"]) {
      assert.ok(Math.abs(destination.camera[axis] - view3d.camera[axis]) < 1e-6,
        preferredMode + " " + axis + ": " + destination.camera[axis] + " vs " + view3d.camera[axis]);
    }
    const settled = worldPoint(view3d, 610, 220, destination.camera.y);
    assert.ok(Math.hypot(settled.x - pivot.x, settled.z - pivot.z) < 1e-6, "the anchor holds the same place");
    assert.equal(zoom.destination(poseAt), null, "a settled zoom has no destination");
  }
  assert.equal(defaultTilt > 0, true);
});
