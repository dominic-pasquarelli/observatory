// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import test from "node:test";
import {
  conflictReading, flightReadings, formatHeading, formatSeconds, formatSigned, formatVerticalSpeed, noseHeading
} from "../../main/resources/observatory-map/flight-instruments.js";

test("headings read as three digits and wrap at north", () => {
  assert.equal(formatHeading(0), "000°");
  assert.equal(formatHeading(87.4), "087°");
  assert.equal(formatHeading(359.6), "000°", "rounding up to 360 reads as north");
  assert.equal(formatHeading(-90), "270°");
  assert.equal(formatHeading(null), "—");
  assert.equal(formatHeading(Number.NaN), "—");
});

test("signed errors name their side, and level flight reads as level", () => {
  assert.equal(formatSigned(4, " b", "R", "L"), "4.0 b R");
  assert.equal(formatSigned(-2.26, " b", "high", "low"), "2.3 b low");
  assert.equal(formatSigned(.04, " b", "R", "L"), "0.0 b", "below the display precision there is no side");
  assert.equal(formatSigned(undefined, " b", "R", "L"), "—");
  assert.equal(formatVerticalSpeed(1.24), "↑ 1.2 b/s");
  assert.equal(formatVerticalSpeed(-.4), "↓ 0.4 b/s");
  assert.equal(formatVerticalSpeed(.02), "Level");
  assert.equal(formatSeconds(.4), "<1 s");
  assert.equal(formatSeconds(8.4), "8 s");
  assert.equal(formatSeconds(65), "1 min 5 s");
  assert.equal(formatSeconds(120), "2 min");
});

test("the nose heading matches guidance: local +Z through the orientation, or yaw plus 180°", () => {
  assert.equal(noseHeading({ x: 0, y: 0, z: 0, w: 1 }, null, 0), 180, "an unrotated craft's +Z points south");
  // A quarter turn about Y: local +Z maps to world +X, which is east.
  const quarter = { x: 0, y: Math.SQRT1_2, z: 0, w: Math.SQRT1_2 };
  assert.ok(Math.abs(noseHeading(quarter, null, 0) - 90) < 1e-9);
  assert.ok(Math.abs(noseHeading(quarter, null, 90) - 180) < 1e-9, "a bow offset turns clockwise");
  assert.equal(noseHeading(null, 90, 0), 270, "Minecraft yaw 90 faces west");
  assert.equal(noseHeading(null, null, 0), null);
  // Pointing straight up, the bow has no compass heading.
  assert.equal(noseHeading({ x: -Math.SQRT1_2, y: 0, z: 0, w: Math.SQRT1_2 }, 0, 0), null);
});

test("the nearest conflict is a warning with its time, a danger when inside, and clear otherwise", () => {
  assert.deepEqual(conflictReading(null), { value: "—", state: "unknown", text: "No conflict prediction" });
  assert.equal(conflictReading({ list: [], truncated: false, lookaheadSeconds: 15 }).state, "clear");
  const ahead = conflictReading({ list: [{ name: "Tower", inside: false, secondsToEntry: 7.6 },
    { name: "Crane", inside: false, secondsToEntry: 11 }], truncated: false, lookaheadSeconds: 15 });
  assert.equal(ahead.state, "warning");
  assert.equal(ahead.value, "Tower · 8 s (+1)");
  const inside = conflictReading({ list: [{ name: "Tower", inside: true, secondsToEntry: 0 },
    { name: "Crane", inside: false, secondsToEntry: 3 }], truncated: true, lookaheadSeconds: 15 });
  assert.equal(inside.state, "danger");
  assert.equal(inside.value, "Inside Tower (+1+)");
});

test("instrument rows add approach errors only with live guidance", () => {
  const craft = { x: 1, y: 72.25, z: 3, yaw: 0, orientation: null, velocity: { x: 0, y: -1.5, z: -4 } };
  const plain = flightReadings({ craft, conflicts: null });
  assert.deepEqual(plain.map(row => row.id), ["heading", "track", "altitude", "vertical", "speed", "conflict"]);
  assert.deepEqual(Object.fromEntries(plain.map(row => [row.id, row.value])), {
    heading: "180°", track: "000°", altitude: "Y 72.3", vertical: "↓ 1.5 b/s", speed: "4.3 b/s", conflict: "—"
  });
  const guided = flightReadings({ craft, guidance: { noseHeadingDegrees: 3, crossTrack: -1.5, verticalPathError: 2 },
    conflicts: { list: [], truncated: false, lookaheadSeconds: 15 } });
  const values = Object.fromEntries(guided.map(row => [row.id, row.value]));
  assert.equal(values.heading, "003°", "guidance supplies the calibrated nose");
  assert.equal(values["cross-track"], "1.5 b L");
  assert.equal(values.path, "2.0 b high");
  assert.equal(guided.at(-1).state, "clear");
  const hovering = flightReadings({ craft: { ...craft, velocity: { x: .01, y: 0, z: .02 } } });
  assert.equal(hovering.find(row => row.id === "track").value, "—", "no track below 0.05 blocks per second");
  assert.equal(flightReadings({ craft: { ...craft, velocity: null } }).find(row => row.id === "speed").value, "—");
  assert.deepEqual(flightReadings({ craft: null }), []);
});
