// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import test from "node:test";
import { screenPoint } from "../../main/resources/observatory-map/camera.js";
import {
  EditHistory, arcCircles, axisVectors, circleConstraint, cursorText, describeHeight, dragGeometry, editReadout, handleRadii,
  heightRate, hitHandle, hitRadius, legFrom, nudgeAxis, nudgeGeometry, previousRoutePoint, sameGeometry, snap, snapRadius,
  verticalBlocks, waypointSignature
} from "../../main/resources/observatory-map/map-edit.js";

const close = (actual, expected, message, tolerance = 1e-9) =>
  assert.ok(Math.abs(actual - expected) <= tolerance, `${message ?? ""} expected ${expected}, got ${actual}`);
const onGrid = (value, step) => Math.abs(value / step - Math.round(value / step)) < 1e-6;

const view = { width: 1280, height: 860 };
const overhead = position => screenPoint({ mode: "2d", camera: { x: 0, y: 64, z: 0, scale: 8 }, view }, position.x, position.z, position.y);
const orbit = azimuthDegrees => position => screenPoint({ mode: "3d", view,
  camera: { x: 0, y: 64, z: 0, scale: 6, azimuth: azimuthDegrees * Math.PI / 180, tilt: 54 * Math.PI / 180 } },
position.x, position.z, position.y);
const noGround = () => null;
const flatGround = height => () => height;

/** A drag of a point at `start` with nothing below it, moved by `dx`, `dz` blocks on its plane. */
function moved(shape, start, dx, dz, { free = false, constraint = null, groundAt = noGround, role = "move", corner } = {}) {
  const grab = { x: 3, z: -2 };
  return dragGeometry({ shape, role, start, grab, constraint, corner, groundAt, vertical: { dx: 0, dy: 0 }, fallback: .25 },
    { x: grab.x + dx, y: 0, z: grab.z + dz }, { x: 0, y: 0 }, free);
}

test("coordinates snap to whole blocks, or to 0.1 block with Alt, without a negative zero", () => {
  assert.equal(snap(12.4), 12);
  assert.equal(snap(-7.6), -8);
  assert.equal(snap(12.46, true), 12.5);
  assert.ok(Object.is(snap(-.3), 0));
  assert.ok(Object.is(snap(-.04, true), 0));
  const point = moved("point", { x: 10, y: 80, z: 10 }, 2.37, -1.62);
  assert.deepEqual(point, { x: 12, y: 80, z: 8 });
  const free = moved("point", { x: 10, y: 80, z: 10 }, 2.37, -1.62, { free: true });
  assert.deepEqual(free, { x: 12.4, y: 80, z: 8.4 });
});

test("a radius snaps to whole blocks of at least one, or 0.5 with Alt, within its shape's limit", () => {
  assert.equal(snapRadius(.2, false, "zone"), 1);
  assert.equal(snapRadius(.2, true, "zone"), .5);
  assert.equal(snapRadius(6.6, false, "zone"), 7);
  assert.equal(snapRadius(5000, false, "zone"), 1024);
  assert.equal(snapRadius(5000, false, "cylinder"), 4096);
  // The radius follows the pointer from where the handle was grabbed, not from the handle's exact point.
  const zone = { x: 0, y: 64, z: 0, radius: 8 };
  const grown = dragGeometry({ shape: "zone", role: "radius", start: zone, grab: { x: 8.4, z: 0 } }, { x: 12.3, y: 64, z: 0 },
    { x: 0, y: 0 });
  assert.equal(grown.radius, 12);
  assert.deepEqual({ ...grown, radius: 8 }, zone, "a radius drag changes only the radius");
});

test("handles are hit within a larger radius for fingers than for a mouse", () => {
  const handles = [{ role: "move", x: 100, y: 100 }, { role: "radius", x: 140, y: 100 }];
  assert.equal(hitHandle(handles, { x: 118, y: 100 }, hitRadius("mouse")), null);
  assert.equal(hitHandle(handles, { x: 118, y: 100 }, hitRadius("touch"))?.role, "move");
  assert.equal(hitHandle(handles, { x: 125, y: 100 }, hitRadius("touch"))?.role, "radius", "the nearest handle wins");
  assert.ok(hitRadius("touch") > hitRadius("pen") && hitRadius("pen") > hitRadius("mouse"));
  assert.equal(hitRadius("unknown"), handleRadii.mouse);
});

test("arrow keys nudge along the world axis that moves the item most nearly in the key's direction on screen", () => {
  assert.deepEqual(nudgeAxis(axisVectors(overhead, { x: 0, y: 64, z: 0 }), "ArrowRight"), { axis: "x", sign: 1 });
  assert.deepEqual(nudgeAxis(axisVectors(overhead, { x: 0, y: 64, z: 0 }), "ArrowUp"), { axis: "z", sign: -1 });
  const keys = { ArrowRight: [1, 0], ArrowLeft: [-1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] };
  for (const azimuth of [0, 30, 90, 135, 200, 290]) {
    const project = orbit(azimuth);
    const point = { x: 40, y: 90, z: -25 };
    const vectors = axisVectors(project, point);
    const origin = project(point);
    const along = (axis, sign, [kx, ky]) => {
      const step = project({ ...point, [axis]: point[axis] + sign });
      return ((step.x - origin.x) * kx + (step.y - origin.y) * ky) / Math.hypot(step.x - origin.x, step.y - origin.y);
    };
    for (const [key, direction] of Object.entries(keys)) {
      const { axis, sign } = nudgeAxis(vectors, key);
      const chosen = along(axis, sign, direction);
      // Of ±X and ±Z, the chosen direction moves the item on screen most nearly the way the key points.
      const best = Math.max(...["x", "z"].flatMap(name => [1, -1].map(other => along(name, other, direction))));
      assert.ok(chosen > .5 && chosen >= best - 1e-9, `${key} at ${azimuth}° moved ${axis} ${sign}, ${chosen.toFixed(3)} along the key`);
    }
  }
  assert.equal(nudgeAxis(axisVectors(overhead, { x: 0, y: 0, z: 0 }), "PageUp"), null);
});

test("height drags follow the view's own vertical direction, or up the screen in the overhead map", () => {
  const point = { x: 0, y: 70, z: 0 };
  const up = axisVectors(orbit(30), point).y;
  assert.ok(Math.hypot(up.dx, up.dy) > 1, "the 3D view shows height");
  close(verticalBlocks({ x: up.dx * 5, y: up.dy * 5 }, up, .25), 5, "five blocks of screen height");
  const flat = axisVectors(overhead, point).y;
  assert.deepEqual(flat, { dx: 0, dy: 0 }, "the overhead map has no vertical direction");
  close(verticalBlocks({ x: 0, y: -16 }, flat, heightRate(4)), 4, "16 px up at 4 px per block");
  const raised = dragGeometry({ shape: "point", role: "vertical", start: { x: 3, y: 70, z: 4 }, vertical: up, fallback: .25 },
    null, { x: up.dx * 6.4, y: up.dy * 6.4 });
  assert.deepEqual(raised, { x: 3, y: 76, z: 4 }, "a height drag keeps X and Z and snaps Y");
});

test("height above ground reads above, below, on the ground, or unknown", () => {
  assert.equal(describeHeight(76, 64), "12 b above ground");
  assert.equal(describeHeight(60.5, 64), "3.5 b below ground");
  assert.equal(describeHeight(64.02, 64), "on the ground");
  assert.equal(describeHeight(80, null), "ground unknown");
  assert.equal(cursorText({ x: 12.34, z: -4.06 }, 63), "X 12.3  Z -4.1 · ground Y 63");
  assert.equal(cursorText({ x: 1, z: 2 }, null), "X 1  Z 2 · ground unknown");
});

test("a horizontal drag keeps a point's absolute Y, while a landing zone's surface follows the ground", () => {
  assert.equal(moved("point", { x: 0, y: 95, z: 0 }, 10, 4, { groundAt: flatGround(64) }).y, 95);
  const zone = { x: 0, y: 64, z: 0, radius: 6 };
  assert.deepEqual(moved("zone", zone, 10, 4, { groundAt: (x, z) => x === 10 && z === 4 ? 71 : 64 }),
    { x: 10, y: 71, z: 4, radius: 6 });
  assert.deepEqual(moved("zone", zone, 10, 4), { x: 10, y: 64, z: 4, radius: 6 }, "unknown ground keeps the zone's Y");
});

test("obstructions keep their floor and ceiling when moved, and corners keep the opposite corner", () => {
  const cylinder = { x: 0, z: 0, radius: 9, minY: 60, maxY: 90 };
  assert.deepEqual(moved("cylinder", cylinder, -5, 7, { groundAt: flatGround(70) }), { ...cylinder, x: -5, z: 7 });
  const box = { minX: 0, maxX: 10, minZ: 0, maxZ: 4, minY: 60, maxY: 70 };
  assert.deepEqual(moved("box", box, 3, -2), { minX: 3, maxX: 13, minZ: -2, maxZ: 2, minY: 60, maxY: 70 });
  // Dragging the minX/minZ corner past the opposite one reorders the bounds.
  assert.deepEqual(moved("box", box, 14, 1, { role: "corner", corner: "minX/minZ" }),
    { minX: 10, maxX: 14, minZ: 1, maxZ: 4, minY: 60, maxY: 70 });
  const lifted = dragGeometry({ shape: "cylinder", role: "vertical", start: cylinder, vertical: { dx: 0, dy: -8 }, fallback: .25 },
    null, { x: 0, y: -40 });
  assert.deepEqual(lifted, { ...cylinder, minY: 65, maxY: 95 }, "a height drag moves floor and ceiling together");
  const ceiling = dragGeometry({ shape: "cylinder", role: "ceiling", start: cylinder, vertical: { dx: 0, dy: -8 }, fallback: .25 },
    null, { x: 0, y: 400 });
  assert.deepEqual(ceiling, { ...cylinder, maxY: 60 }, "the ceiling stops at the floor");
});

const pad = { id: "pad", name: "Harbor Pad", x: 0, y: 64, z: 0, radius: 6 };
const arc = (centerX, centerZ, turn = "right") => ({ type: "arc", turn, centerX, centerZ });

test("a fix that ends an arc slides along that arc's circle, at 0.001 block", () => {
  const procedures = [{ id: "s", name: "North One", kind: "sid", zoneId: "pad", points: [
    { fixId: "a" }, { fixId: "b", leg: arc(0, 0) }] }];
  const fix = { kind: "fix", id: "b", x: 30, z: 40 };
  const constraint = circleConstraint(arcCircles(fix, { procedures }));
  assert.equal(constraint.type, "circle");
  close(constraint.circle.radius, 50);
  assert.deepEqual(constraint.routes, ["North One (SID)"]);
  const start = { x: 30, y: 120, z: 40 };
  for (const [dx, dz] of [[20, 0], [-31.3, 7.77], [5, -90]]) {
    const result = moved("point", start, dx, dz, { constraint });
    close(Math.hypot(result.x, result.z), 50, "stays on the circle", 1e-3);
    assert.ok(onGrid(result.x, .001) && onGrid(result.z, .001), `rounded to 0.001: ${result.x}, ${result.z}`);
    assert.equal(result.y, 120);
  }
  const nudged = nudgeGeometry("point", start, { axis: "x", sign: 1, step: 10 }, { constraint });
  close(Math.hypot(nudged.x, nudged.z), 50, "a nudge stays on the circle too", 1e-3);
  assert.ok(nudged.x > start.x);
});

test("a fix between arcs around two different centres moves only up and down, naming the routes", () => {
  const procedures = [
    { id: "s", name: "North One", kind: "sid", zoneId: "pad", points: [{ fixId: "a", leg: arc(0, 0) }, { fixId: "b", leg: arc(100, 0) }] },
    { id: "t", name: "East Arrival", kind: "star", points: [{ fixId: "c" }, { fixId: "a" }] }
  ];
  const constraint = circleConstraint(arcCircles({ kind: "fix", id: "a", x: 50, z: 50 }, { procedures }));
  assert.equal(constraint.type, "locked");
  assert.match(constraint.reason, /Up and down only/);
  assert.match(constraint.reason, /North One \(SID\)/);
  const start = { x: 50, y: 100, z: 50 };
  assert.deepEqual(moved("point", start, 9, 9, { constraint }), start, "the drag can't move it sideways");
  assert.equal(nudgeGeometry("point", start, { axis: "z", sign: 1, step: 1 }, { constraint }), null);
  assert.deepEqual(nudgeGeometry("point", start, { axis: "y", sign: 1, step: 10 }, { constraint }), { ...start, y: 110 },
    "Page Up still works");
  // Two arcs around the same centre are one circle.
  const same = [{ id: "s", name: "Loop", kind: "sid", zoneId: "pad", points: [{ fixId: "a", leg: arc(0, 0) }, { fixId: "b", leg: arc(0, 0, "left") }] }];
  assert.equal(circleConstraint(arcCircles({ kind: "fix", id: "a", x: 50, z: 50 }, { procedures: same })).type, "circle");
});

test("arc constraints cover a SID's departure zone, approach gates and their fixes, but not a STAR's first point", () => {
  const sid = { id: "s", name: "North One", kind: "sid", zoneId: "pad", points: [{ fixId: "a", leg: arc(-20, 0) }] };
  assert.equal(circleConstraint(arcCircles({ kind: "zone", id: "pad", x: 0, z: 0 }, { procedures: [sid] })).type, "circle");
  assert.equal(circleConstraint(arcCircles({ kind: "zone", id: "other", x: 0, z: 0 }, { procedures: [sid] })).type, "free");
  // A STAR's first point has no incoming leg, even if its data carries one.
  const star = { id: "t", name: "East Arrival", kind: "star", points: [{ fixId: "a", leg: arc(5, 5) }, { fixId: "b" }] };
  assert.equal(circleConstraint(arcCircles({ kind: "fix", id: "a", x: 0, z: 0 }, { procedures: [star] })).type, "free");
  const approach = { id: "p", name: "Pad 1", gates: [{ name: "A", x: 0, y: 90, z: -40, fixId: "f" },
    { name: "B", x: 40, y: 80, z: 0, leg: arc(0, 0) }, { name: "C", x: 20, y: 70, z: 30 }] };
  assert.deepEqual(circleConstraint(arcCircles({ kind: "fix", id: "f", x: 0, z: -40 }, { approaches: [approach] })).routes,
    ["Pad 1 (approach)"], "a fix used by a gate that starts an arc");
  assert.equal(circleConstraint(arcCircles({ kind: "gate", gates: approach.gates, index: 1, name: "Pad 1" })).type, "circle");
  assert.equal(circleConstraint(arcCircles({ kind: "gate", gates: approach.gates, index: 2, name: "Pad 1" })).type, "free");
  // In the approach form, an arc built from a radius follows its gates; one around a zone or a set centre holds them.
  const drafts = approach.gates.map(gate => ({ ...gate }));
  drafts[1].legDraft = { shape: "right", centre: "radius", radius: 40 };
  assert.equal(circleConstraint(arcCircles({ kind: "gate", gates: drafts, index: 0, name: "Draft" })).type, "free");
  drafts[1].legDraft = { shape: "right", centre: "zone" };
  assert.equal(circleConstraint(arcCircles({ kind: "gate", gates: drafts, index: 0, name: "Draft" })).type, "circle");
});

test("arrow nudges snap only the axis they move, and Page keys change Y by the step", () => {
  const free = { x: 10.3, y: 70.4, z: -2.7 };
  assert.deepEqual(nudgeGeometry("point", free, { axis: "z", sign: -1, step: 10 }), { x: 10.3, y: 70.4, z: -13 });
  assert.deepEqual(nudgeGeometry("point", free, { axis: "y", sign: 1, step: 1 }), { x: 10.3, y: 71, z: -2.7 });
  const zone = { x: 0, y: 64, z: 0, radius: 4 };
  assert.deepEqual(nudgeGeometry("zone", zone, { axis: "x", sign: 1, step: 1 }, { groundAt: flatGround(66) }),
    { x: 1, y: 66, z: 0, radius: 4 }, "a nudged zone follows the ground");
  const box = { minX: 0, maxX: 10, minZ: 0, maxZ: 4, minY: 60, maxY: 70 };
  assert.deepEqual(nudgeGeometry("box", box, { axis: "y", sign: -1, step: 10 }), { ...box, minY: 50, maxY: 60 });
});

test("the drag readout shows position, height above ground, the leg from the previous point and the snapping", () => {
  const leg = legFrom({ name: "Entry", x: 0, z: 0 }, { x: 20, z: 0 });
  const text = editReadout({ shape: "point", role: "move", geometry: { x: 20, y: 90, z: 0 }, ground: 70, leg });
  assert.equal(text, "X 20  Y 90  Z 0 · 20 b above ground · 090° 20 b from Entry · Snap 1 b");
  assert.match(editReadout({ shape: "point", role: "vertical", geometry: { x: 1, y: 2, z: 3 }, free: true }), /ground unknown · Free \(Alt\)$/);
  const constraint = { type: "circle", circle: { centerX: 0, centerZ: 0, radius: 5 } };
  assert.match(editReadout({ shape: "point", role: "move", geometry: { x: 3, y: 2, z: 4 }, constraint }), /On the arc's circle$/);
  assert.match(editReadout({ shape: "point", role: "move", geometry: { x: 3, y: 2, z: 4 }, note: "Moves fix NORTH" }), /^Moves fix NORTH · /);
  const cylinder = editReadout({ shape: "cylinder", role: "ceiling", geometry: { x: 0, z: 0, radius: 9, minY: 60, maxY: 90 }, ground: 64 });
  assert.match(cylinder, /Floor Y 60 \(4 b below ground\) · Ceiling Y 90 \(26 b above ground\)/);
});

test("the previous route point of a fix is its SID zone, the fix before it, or the gate before it", () => {
  const lists = { zones: [pad], fixes: [{ id: "a", name: "ALPHA", x: 10, z: 0 }, { id: "b", name: "BRAVO", x: 20, z: 0 }],
    procedures: [{ id: "s", name: "North One", kind: "sid", zoneId: "pad", points: [{ fixId: "a" }, { fixId: "b" }] }],
    approaches: [{ id: "p", name: "Pad 1", gates: [{ name: "G1", x: 0, z: 9 }, { name: "G2", x: 4, z: 9, fixId: "c" }] }] };
  assert.deepEqual(previousRoutePoint("a", lists), { name: "Harbor Pad", x: 0, z: 0 });
  assert.deepEqual(previousRoutePoint("b", lists), { name: "ALPHA", x: 10, z: 0 });
  assert.deepEqual(previousRoutePoint("c", lists), { name: "G1", x: 0, z: 9 });
  assert.equal(previousRoutePoint("zzz", lists), null);
});

test("undo applies only while the item is still at the revision this browser saved", () => {
  const history = new EditHistory();
  const entry = { key: "zone:pad", name: "Harbor Pad", before: { x: 0 }, after: { x: 5 }, revision: 4 };
  history.record(entry);
  assert.equal(EditHistory.conflict(history.peek("undo"), 4), null);
  assert.match(EditHistory.conflict(history.peek("undo"), 5), /Harbor Pad changed since this edit.*Undo was refused/);
  assert.match(EditHistory.conflict(history.peek("undo"), undefined), /no longer exists/);
  assert.match(EditHistory.conflict(history.peek("undo"), 5, "redo"), /Redo was refused/);
  assert.deepEqual(EditHistory.target(entry, "undo"), { x: 0 });
  history.settle("undo", 6);
  assert.equal(history.peek("undo"), null);
  assert.equal(history.peek("redo").revision, 6, "the undo's own save is the revision redo expects");
  assert.deepEqual(EditHistory.target(history.peek("redo"), "redo"), { x: 5 });
  history.record({ ...entry, key: "zone:other", revision: 1 });
  assert.equal(history.peek("redo"), null, "a new edit clears redo");
  history.discard("undo");
  assert.ok(!history.canUndo);
  // Waypoints have no revision: their content stands in, so someone else's move is detected.
  const marker = { label: "NORTH", category: "waypoint", x: 0, y: 90, z: -40 };
  assert.notEqual(waypointSignature(marker), waypointSignature({ ...marker, x: 1 }));
  assert.equal(waypointSignature(undefined), undefined);
});

test("geometry comparison ignores differences below the arc precision", () => {
  assert.ok(sameGeometry({ x: 1, y: 2 }, { x: 1.0004, y: 2 }));
  assert.ok(!sameGeometry({ x: 1, y: 2 }, { x: 1.001, y: 2 }));
  assert.ok(!sameGeometry({ x: 1 }, null));
});
