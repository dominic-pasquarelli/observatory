// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import test from "node:test";
import { PanMomentum, glideMillis, releaseVelocity } from "../../main/resources/observatory-map/camera.js";

/** Runs a glide to its end at `frame` milliseconds per frame; returns each frame's step and the end time. */
function glide(velocity, frame) {
  const momentum = new PanMomentum();
  assert.equal(momentum.start(velocity, 1000), true);
  const steps = [];
  let now = 1000;
  while (momentum.active && now < 10000) {
    now += frame;
    steps.push(momentum.advance(now));
  }
  return { steps, ended: now - 1000, total: steps.reduce((sum, step) => ({ x: sum.x + step.dx, y: sum.y + step.dy }),
    { x: 0, y: 0 }) };
}

test("a released drag glides on in the direction the view was moving, and the pointer's last motion sets its speed", () => {
  // The pointer moved left by 10 px every 16 ms: the view pans right at 625 px/s.
  const samples = Array.from({ length: 8 }, (_, index) => ({ t: 1000 + index * 16, x: 500 - index * 10, y: 300 }));
  const velocity = releaseVelocity(samples, 1112);
  assert.ok(Math.abs(velocity.x - 625) < 1 && velocity.y === 0, JSON.stringify(velocity));
  // A pointer held still before it was let go does not throw the view.
  assert.deepEqual(releaseVelocity(samples, 1112 + 200), { x: 0, y: 0 });
  assert.deepEqual(releaseVelocity(samples.slice(0, 1), 1001), { x: 0, y: 0 });
});

test("a glide decays exponentially, travels about its speed times the decay time, and then stops by itself", () => {
  const { steps, ended, total } = glide({ x: 1000, y: -500 }, 16);
  const expected = { x: 1000 * glideMillis / 1000, y: -500 * glideMillis / 1000 };
  assert.ok(Math.abs(total.x - expected.x) < expected.x * .02 && Math.abs(total.y - expected.y) < -expected.y * .02,
    JSON.stringify(total));
  for (let index = 1; index < steps.length; index++) {
    assert.ok(Math.abs(steps[index].dx) <= Math.abs(steps[index - 1].dx) + 1e-9, "each frame moves less than the one before");
  }
  // Brief: about 1.2 s from 1,118 px/s to a stop, so the map is idle again soon after.
  assert.ok(ended > 600 && ended < 1500, String(ended));
});

test("a glide covers the same distance whatever the frame rate", () => {
  const smooth = glide({ x: 900, y: 0 }, 16).total.x;
  const busy = glide({ x: 900, y: 0 }, 70).total.x;
  assert.ok(Math.abs(smooth - busy) < 4, smooth + " vs " + busy);
});

test("a slow release does not glide, a flick is capped, and any other input stops a glide", () => {
  const momentum = new PanMomentum();
  assert.equal(momentum.start({ x: 40, y: 20 }, 0), false);
  assert.equal(momentum.active, false);
  assert.equal(momentum.advance(16), null);
  const flick = glide({ x: 40000, y: 0 }, 16).total.x;
  assert.ok(flick <= 3200 * glideMillis / 1000 + 1, String(flick));
  momentum.start({ x: 800, y: 0 }, 0);
  assert.ok(momentum.advance(16).dx > 0);
  momentum.stop();
  assert.equal(momentum.active, false);
  assert.equal(momentum.advance(32), null);
  assert.equal(momentum.start({ x: Number.NaN, y: 0 }, 0), false);
});
