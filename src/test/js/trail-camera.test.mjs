// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import test from "node:test";
import { FollowCamera, followMarker, radiansPerDegree, screenPoint, wrapAngle } from "../../main/resources/observatory-map/camera.js";
import {
  MotionEstimate, TrailCamera, flightPathPoint, lookaheadScale, predictTrack, trailSettings, trailTilt, viewReach
} from "../../main/resources/observatory-map/trail-camera.js";

function scene(overrides = {}) {
  return {
    camera: { x: 0, y: 64, z: 0, scale: 4, azimuth: 0, tilt: 54 * radiansPerDegree },
    view: { width: 800, height: 600, pixelRatio: 1 }, mode: "3d", preferredMode: "3d",
    followOffset: { x: 0, z: 0 }, zoomFocus: null, overviewScale: 0, ...overrides
  };
}

function trailing(view, { reduced = false, ground = null } = {}) {
  const camera = new FollowCamera(view, { heightAt: () => ground, relayout: () => {}, reducedMotion: () => reduced });
  camera.select("trail");
  return camera;
}

/** Flies `craft` for `frames` frames of `step` ms, moving it with its velocity, and returns the last result. */
function fly(camera, view, craft, frames, { step = 16, start = 0, held = false, velocity = () => craft.velocity } = {}) {
  let result, now = start;
  for (let frame = 0; frame < frames; frame++) {
    now += step;
    craft.velocity = velocity(now);
    if (craft.velocity) {
      craft.x += craft.velocity.x * step / 1000;
      craft.y += craft.velocity.y * step / 1000;
      craft.z += craft.velocity.z * step / 1000;
    }
    followMarker(view, craft);
    result = camera.advance(craft, now, held);
  }
  return { result, now };
}

test("Trail looks along the course from low behind, with the craft in the lower third", () => {
  const view = scene();
  const craft = { x: 0, y: 90, z: 0, yaw: 0, velocity: { x: 6, y: 0, z: 0 } };
  const camera = trailing(view);
  camera.follow(craft);
  const { now } = fly(camera, view, craft, 1000);
  assert.ok(Math.abs(wrapAngle(view.camera.azimuth - Math.PI / 2)) < .01, "east-bound flight looks east");
  assert.ok(Math.abs(view.camera.tilt - trailSettings.baseTilt) < .01, "level flight uses the base tilt");
  const point = screenPoint(view, craft.x, craft.z, craft.y);
  assert.ok(Math.abs(point.x - 400) < .5, "the craft stays centred across the view");
  assert.ok(Math.abs(point.y - 400) < .5, "the craft sits two thirds of the way down");
  const settled = camera.advance(craft, now + 16);
  assert.equal(settled.animating, false, "steady flight needs no further frames");
});

test("Trail widens to keep about twelve seconds of flight in view and returns to the chosen framing", () => {
  const view = scene();
  const craft = { x: 0, y: 90, z: 0, yaw: 0, velocity: { x: 0, y: 0, z: -2 } };
  const camera = trailing(view);
  camera.follow(craft);
  const framing = view.camera.scale;
  fly(camera, view, craft, 600);
  assert.ok(Math.abs(view.camera.scale - framing) < 1e-3, "slow flight keeps the user's framing");
  craft.velocity = { x: 0, y: 0, z: -30 };
  fly(camera, view, craft, 900);
  const ahead = 400 / (view.camera.scale * Math.sin(view.camera.tilt));
  assert.ok(Math.abs(ahead - (30 * trailSettings.lookaheadSeconds + trailSettings.margin)) < 1,
    `about twelve seconds ahead are visible (${ahead.toFixed(1)} blocks)`);
  craft.velocity = { x: 0, y: 0, z: -1 };
  fly(camera, view, craft, 900);
  assert.ok(Math.abs(view.camera.scale - framing) < 1e-2, "slowing down zooms back in");
});

test("Trail tilts with the climb and descent within its limits", () => {
  assert.equal(trailTilt(0), trailSettings.baseTilt);
  assert.ok(trailTilt(20 * radiansPerDegree) < trailSettings.baseTilt, "climbing looks further ahead");
  assert.ok(trailTilt(-20 * radiansPerDegree) > trailSettings.baseTilt, "descending looks down at the approach");
  assert.equal(trailTilt(Math.PI / 2), trailSettings.minimumTilt);
  assert.equal(trailTilt(-Math.PI / 2), trailSettings.maximumTilt);
  const view = scene();
  const craft = { x: 0, y: 90, z: 0, yaw: 0, velocity: { x: 0, y: -4, z: -8 } };
  const camera = trailing(view);
  camera.follow(craft);
  fly(camera, view, craft, 600);
  assert.ok(Math.abs(view.camera.tilt - trailTilt(Math.atan2(-4, 8))) < .01, "the camera settles on the descent's tilt");
});

test("Trail stays steady under telemetry jitter and turns no faster than its limit", () => {
  const view = scene();
  const craft = { x: 0, y: 90, z: 0, yaw: 0, velocity: { x: 0, y: 0, z: -10 } };
  const camera = trailing(view);
  camera.follow(craft);
  let { now } = fly(camera, view, craft, 300);
  // Every quarter-second sample wobbles up to ten degrees either side of north, as a noisy reading might.
  let seed = 7;
  const random = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
  let sample = { x: 0, y: 0, z: -10 };
  let previous = view.camera.azimuth;
  let largest = 0, steepest = 0;
  for (let frame = 0; frame < 900; frame++) {
    now += 16;
    if (frame % 16 === 0) {
      const wobble = (random() * 2 - 1) * 10 * radiansPerDegree;
      sample = { x: Math.sin(wobble) * 10, y: (random() * 2 - 1) * .4, z: -Math.cos(wobble) * 10 };
    }
    craft.velocity = sample;
    followMarker(view, craft);
    camera.advance(craft, now);
    largest = Math.max(largest, Math.abs(wrapAngle(view.camera.azimuth)));
    steepest = Math.max(steepest, Math.abs(wrapAngle(view.camera.azimuth - previous)) / .016);
    previous = view.camera.azimuth;
  }
  assert.ok(largest < 4 * radiansPerDegree, `ten-degree jitter moves the view less than 4° (${(largest / radiansPerDegree).toFixed(2)}°)`);
  assert.ok(steepest <= trailSettings.maximumTurnRate + 1e-9, "turns stay within the rate limit");
});

test("Trail falls back to the nose at low speed and holds while the user drags", () => {
  const view = scene();
  // Minecraft yaw 90 faces west, a compass heading of 270°.
  const craft = { x: 0, y: 90, z: 0, yaw: 90, velocity: { x: .2, y: 0, z: 0 } };
  const camera = trailing(view);
  camera.follow(craft);
  const { now } = fly(camera, view, craft, 400);
  assert.ok(Math.abs(wrapAngle(view.camera.azimuth + Math.PI / 2)) < .01, "a hovering craft is framed from behind its nose");
  const before = { ...view.camera };
  const framed = view.followOffset.x;
  view.followOffset.x += 20;
  followMarker(view, craft);
  const held = camera.advance(craft, now + 16, true);
  assert.equal(held.moved, false);
  assert.ok(Math.abs(view.followOffset.x - framed - 20) < 1e-9, "a drag keeps its offset while held");
  fly(camera, view, craft, 400, { start: now + 16 });
  const point = screenPoint(view, craft.x, craft.z, craft.y);
  assert.ok(Math.abs(point.y - 400) < 1 && Math.abs(point.x - 400) < 1, "after the drag the framing eases back");
  assert.equal(view.camera.scale, before.scale);
});

test("Reduced motion re-aims Trail only in steps when the course clearly changes", () => {
  const view = scene();
  const craft = { x: 0, y: 90, z: 0, yaw: 0, velocity: { x: 0, y: 0, z: -10 } };
  const camera = trailing(view, { reduced: true });
  camera.follow(craft);
  let { now, result } = fly(camera, view, craft, 5);
  assert.ok(Math.abs(wrapAngle(view.camera.azimuth)) < .02, "the first frame aims at once");
  assert.equal(result.animating, false, "reduced motion never asks for animation frames");
  const turned = angle => ({ x: Math.sin(angle) * 10, y: 0, z: -Math.cos(angle) * 10 });
  // While the course is still changing, a 15° drift leaves the view where it is.
  ({ now } = fly(camera, view, craft, 30, { start: now, velocity: () => turned(15 * radiansPerDegree) }));
  assert.ok(Math.abs(wrapAngle(view.camera.azimuth)) < .02, "a small drift leaves the view where it is");
  let jumps = 0, previous = view.camera.azimuth;
  for (let frame = 0; frame < 400; frame++) {
    ({ now } = fly(camera, view, craft, 1, { start: now, velocity: () => turned(60 * radiansPerDegree) }));
    if (Math.abs(wrapAngle(view.camera.azimuth - previous)) > 1e-9) jumps++;
    previous = view.camera.azimuth;
  }
  assert.ok(Math.abs(wrapAngle(view.camera.azimuth - 60 * radiansPerDegree)) < .04, "a 60° turn ends lined up");
  assert.ok(jumps <= 3, `the turn re-aims in a few discrete steps (${jumps})`);
  assert.ok(Math.abs(view.camera.tilt - trailSettings.baseTilt) < 1e-9, "reduced motion keeps the base tilt");
});

test("Trail in north-up 2D leads along the course without turning the map", () => {
  const view = scene({ mode: "2d", camera: { x: 0, y: 64, z: 0, scale: 4, azimuth: .3, tilt: Math.PI / 2 } });
  const craft = { x: 0, y: 90, z: 0, yaw: 0, velocity: { x: 0, y: 0, z: 5 } };
  const camera = trailing(view);
  camera.follow(craft);
  fly(camera, view, craft, 400);
  assert.equal(view.camera.azimuth, .3, "the overhead map keeps its orientation");
  const point = screenPoint(view, craft.x, craft.z, craft.y);
  assert.ok(Math.abs(point.x - 400) < .5, "a south-bound craft stays centred across");
  assert.ok(Math.abs(point.y - 200) < .5, `and sits a third of the way down, trailing its course (${point.y.toFixed(1)})`);
});

test("the prefetch hook predicts the Trail view a few seconds ahead", () => {
  const view = scene();
  const craft = { x: 0, y: 90, z: 0, yaw: 0, velocity: { x: 10, y: 0, z: 0 } };
  const camera = trailing(view);
  assert.equal(camera.upcomingView(3), null, "nothing to predict before following");
  camera.follow(craft);
  fly(camera, view, craft, 1000);
  const now = { x: view.camera.x, z: view.camera.z };
  const ahead = camera.upcomingView(3);
  assert.ok(Math.abs(ahead.x - now.x - 30) < .5, "the view centre moves 30 blocks east in three seconds");
  assert.ok(Math.abs(ahead.z - now.z) < .5);
  assert.ok(Math.abs(ahead.scale - view.camera.scale) < 1e-3 && Math.abs(wrapAngle(ahead.azimuth - view.camera.azimuth)) < .01);
  camera.select("chase");
  assert.equal(camera.upcomingView(3), null, "only Trail reports an upcoming view");
});

test("the follow camera leads terrain loading with the craft's velocity, and Trail with its upcoming view", () => {
  const view = scene();
  const leads = [];
  const camera = new FollowCamera(view, { heightAt: () => null, relayout: () => {}, reducedMotion: () => false,
    lead: (velocity, now, ahead) => leads.push({ velocity, now, ahead }) });
  const craft = { x: 0, y: 90, z: 0, yaw: 0, velocity: { x: 10, y: 0, z: 0 } };
  camera.follow(craft);
  fly(camera, view, craft, 3);
  assert.deepEqual(leads.at(-1), { velocity: craft.velocity, now: 48, ahead: null }, "Fixed passes the velocity alone");
  camera.select("trail");
  fly(camera, view, craft, 1000, { start: 48 });
  const { ahead } = leads.at(-1);
  const expected = camera.upcomingView(3);
  assert.equal(ahead.seconds, 3);
  assert.ok(Math.abs(ahead.x - expected.x) < .2 && Math.abs(ahead.z - expected.z) < .2, "Trail reports its view three seconds out");
  assert.ok(Math.abs(ahead.x - view.camera.x - 30) < .5, "which is 30 blocks along the course at 10 blocks per second");
  craft.velocity = null;
  followMarker(view, craft);
  camera.advance(craft, 20000, true);
  assert.deepEqual(leads.at(-1), { velocity: null, now: 20000, ahead: null }, "an unknown velocity releases the lead, even while held");
});

test("the motion estimate predicts a steady turn as an arc and points the flight-path vector along the velocity", () => {
  const motion = new MotionEstimate();
  const rate = 10 * radiansPerDegree;
  let heading = 0;
  for (let frame = 0; frame < 600; frame++) {
    heading += rate * .016;
    motion.update({ x: 0, y: 70, z: 0, yaw: null, velocity: { x: Math.sin(heading) * 8, y: 1, z: -Math.cos(heading) * 8 } }, 16);
  }
  assert.ok(Math.abs(motion.turnRate - rate) < .3 * radiansPerDegree, "the turn rate is estimated");
  const track = predictTrack(motion, 36, .05);
  const end = track.at(-1);
  // A full 360° circle at 10°/s takes 36 s, so the track returns near its start, 36 blocks higher.
  const radius = 8 / motion.turnRate;
  assert.ok(Math.hypot(end.x, end.z) < radius * .12, "a full circle returns near its start");
  assert.ok(Math.abs(end.y - 106) < .5);
  const vector = flightPathPoint(motion, 3);
  assert.ok(Math.abs(vector.y - 73) < .05);
  motion.update({ x: 0, y: 70, z: 0, velocity: null }, 16);
  assert.equal(motion.valid, false, "a missing velocity clears the prediction");
  assert.deepEqual(predictTrack(motion, 5), []);
  assert.equal(flightPathPoint(motion, 3), null);
});

test("the look-ahead reach measures to the leading edge in both views", () => {
  const view = { width: 800, height: 600 };
  const tilted = viewReach(view, 0, true);
  assert.ok(Math.abs(tilted.ahead - 400) < 1e-9 && Math.abs(tilted.lead - 100) < 1e-9);
  const east = viewReach(view, Math.PI / 2, false);
  assert.ok(Math.abs(east.ahead - 400 * 4 / 3) < 1e-9 && Math.abs(east.lead - 400 / 3) < 1e-9);
  assert.ok(Math.abs(lookaheadScale({ ahead: 400 }, 1, 10, 12, 24) - 400 / 144) < 1e-12);
  assert.equal(new TrailCamera().heading(), null, "no heading without motion or a nose");
});
