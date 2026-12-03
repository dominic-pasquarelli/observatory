// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import {
  LegError, arcCenterFromRadius, compass, legGeometry, normalizeHeading, pointAt, projectOntoLeg, routeLegs, routePath,
  snapToCircle, tolerantLegs, tunnelFrames
} from "../../main/resources/observatory-map/navigation-geometry.js";
import { legDraft, resolveLeg, snapGateToZone } from "../../main/resources/observatory-map/approach-legs.js";

const close = (actual, expected, message, tolerance = 1e-9) =>
  assert.ok(Math.abs(actual - expected) <= tolerance, `${message ?? ""} expected ${expected}, got ${actual}`);

function gate(name, x, y, z, extra = {}) {
  return { name, x, y, z, headingDegrees: 0, horizontalTolerance: 4, verticalTolerance: 2, headingToleranceDegrees: 15, ...extra };
}

test("headings normalize like the server and compass bearings run clockwise from north", () => {
  assert.equal(normalizeHeading(-90), 270);
  assert.equal(normalizeHeading(720), 0);
  assert.equal(normalizeHeading(-0), 0);
  assert.equal(compass(0, -1), 0, "negative Z is north");
  assert.equal(compass(1, 0), 90, "positive X is east");
  assert.equal(compass(0, 1), 180);
  assert.equal(compass(-1, 0), 270);
});

test("a right arc turns clockwise between the gates' bearings, with altitude along its length", () => {
  const leg = legGeometry(1, { x: 0, y: 80, z: 0 }, { x: 10, y: 70, z: 10 }, { type: "arc", turn: "right", centerX: 0, centerZ: 10 });
  assert.equal(leg.radius, 10);
  assert.equal(leg.startBearingDegrees, 0);
  assert.equal(leg.sweepDegrees, 90);
  close(leg.length, 5 * Math.PI);
  assert.equal(leg.startCourseDegrees, 90, "leaving north of the centre, a clockwise turn heads east");
  assert.equal(leg.endCourseDegrees, 180);
  const middle = pointAt(leg, .5);
  close(middle.x, 10 * Math.SQRT1_2);
  close(middle.z, 10 - 10 * Math.SQRT1_2);
  close(middle.y, 75);
  // The same gates turning left go the long way round: 270° anticlockwise.
  const left = legGeometry(1, { x: 0, y: 80, z: 0 }, { x: 10, y: 70, z: 10 }, { type: "arc", turn: "left", centerX: 0, centerZ: 10 });
  assert.equal(left.sweepDegrees, 270);
  assert.equal(left.startCourseDegrees, 270);
});

test("arcs follow the server's radius rules and reject a full or empty turn", () => {
  const start = { x: 0, y: 64, z: -10 };
  const arc = (end, centre = { centerX: 0, centerZ: 0 }) => legGeometry(2, start, end, { type: "arc", turn: "right", ...centre });
  assert.doesNotThrow(() => arc({ x: 10.49, y: 64, z: 0 }), "within half a block of the first radius");
  assert.throws(() => arc({ x: 10.51, y: 64, z: 0 }), error => error instanceof LegError && error.gate === 2
    && /same distance/.test(error.message));
  // Larger circles allow one percent of the first radius.
  const wide = { x: 0, y: 64, z: -1000 };
  assert.doesNotThrow(() => legGeometry(1, wide, { x: 1009.9, y: 64, z: 0 }, { type: "arc", turn: "right", centerX: 0, centerZ: 0 }));
  assert.throws(() => arc({ x: .6, y: 64, z: 0 }, { centerX: 0, centerZ: -9.5 }), /1 to 4,096 blocks/);
  assert.throws(() => arc({ x: 0, y: 64, z: -10.2 }), /must turn/, "the same bearing is no turn at all");
  assert.throws(() => routeLegs([gate("A", 0, 64, 0), gate("B", 0, 64, 0)]), /different positions/);
  assert.throws(() => routeLegs([gate("A", 0, 64, 0, { leg: { type: "arc", turn: "left", centerX: 5, centerZ: 0 } }),
    gate("B", 1, 64, 0)]), /first gate/);
});

test("projection gives the tangent track and the server's cross-track signs", () => {
  const right = legGeometry(1, { x: 0, y: 64, z: -10 }, { x: 10, y: 64, z: 0 }, { type: "arc", turn: "right", centerX: 0, centerZ: 0 });
  const inside = projectOntoLeg(right, 6 * Math.SQRT1_2, -6 * Math.SQRT1_2);
  close(inside.crossTrack, 4, "inside a right turn is right of track");
  close(inside.desiredTrack, 135);
  close(inside.fraction, .5);
  close(inside.alongTrackRemaining, 10 * Math.PI / 4);
  const left = legGeometry(1, { x: 10, y: 64, z: 0 }, { x: 0, y: 64, z: -10 }, { type: "arc", turn: "left", centerX: 0, centerZ: 0 });
  close(projectOntoLeg(left, 6 * Math.SQRT1_2, -6 * Math.SQRT1_2).crossTrack, -4, "inside a left turn is left of track");
  assert.equal(projectOntoLeg(right, .5, 0).desiredTrack, null, "within a block of the centre there is no track");
  const beyond = projectOntoLeg(right, -8, 1);
  assert.equal(beyond.fraction, 0, "a point past the start clamps to the nearer end");
  const straight = legGeometry(1, { x: 0, y: 64, z: 0 }, { x: 20, y: 64, z: 0 }, null);
  const off = projectOntoLeg(straight, 5, 3);
  close(off.crossTrack, 3, "south of an east-bound leg is right of course");
  close(off.alongTrackRemaining, 15);
});

test("a radius builds the minor arc in the chosen direction unless the major arc is asked for", () => {
  const start = { x: 0, y: 64, z: 0 }, end = { x: 20, y: 64, z: 0 };
  for (const turn of ["left", "right"]) {
    for (const major of [false, true]) {
      const centre = arcCenterFromRadius(start, end, 15, turn, major);
      const leg = legGeometry(1, start, end, { type: "arc", turn, ...centre });
      close(leg.radius, 15, `${turn} ${major ? "major" : "minor"} radius`, 1e-9);
      assert.equal(leg.sweepDegrees > 180, major, `${turn} ${major ? "major" : "minor"} sweep ${leg.sweepDegrees}`);
    }
  }
  const half = arcCenterFromRadius(start, end, 10, "right");
  close(half.centerX, 10);
  close(half.centerZ, 0);
  assert.equal(arcCenterFromRadius(start, end, 9.9, "right"), null, "a radius under half the gap can't join the gates");
  assert.equal(arcCenterFromRadius(start, { x: 0, y: 70, z: 0 }, 5, "right"), null);
});

test("snapping keeps a concentric arc within the radius tolerance", () => {
  const zone = { x: 100, y: 64, z: 100 };
  const previous = { x: 100, y: 80, z: 60 };
  const snapped = snapGateToZone(zone, previous, { x: 170, y: 70, z: 100 });
  close(snapped.x, 140);
  close(snapped.z, 100);
  assert.equal(snapped.y, 70, "the gate keeps its altitude");
  assert.equal(snapToCircle(100, 100, previous, { x: 100, y: 70, z: 100 }), null);
  const result = resolveLeg({ shape: "right", centre: "zone" }, previous, snapped, zone);
  assert.equal(result.error, null);
  assert.deepEqual(result.leg, { type: "arc", turn: "right", centerX: 100, centerZ: 100 });
  assert.equal(result.geometry.sweepDegrees, 90);
});

test("the leg editor keeps saved arcs exactly and explains arcs it can't build", () => {
  const previous = { x: 3.25, y: 70, z: -40.125 };
  const saved = { x: 43.375, y: 66, z: .5, leg: { type: "arc", turn: "right", centerX: 3.125, centerZ: .4375 } };
  const draft = legDraft(saved, previous, null);
  assert.equal(draft.centre, "custom", "an arc not centred on the zone keeps its explicit centre");
  assert.deepEqual(resolveLeg(draft, previous, saved, null).leg, saved.leg, "an unchanged arc saves unchanged");
  const zone = { id: "pad", x: 3.125, z: .4375, y: 64 };
  assert.equal(legDraft(saved, previous, zone).centre, "zone", "an arc around the zone edits as concentric");
  assert.equal(legDraft({ x: 1, y: 2, z: 3 }, previous, null).shape, "straight");
  assert.match(resolveLeg({ shape: "left", centre: "radius", radius: 5 }, { x: 0, y: 0, z: 0 }, { x: 20, y: 0, z: 0 }).error,
    /at least 10 blocks/);
  assert.match(resolveLeg({ shape: "left", centre: "zone" }, previous, saved, null).error, /landing zone/);
  assert.match(resolveLeg({ shape: "left", centre: "custom", centerX: null, centerZ: 1 }, previous, saved, null).error, /centre/);
  const legs = tolerantLegs([gate("A", 0, 64, 0), gate("B", 20, 64, 0, { leg: { type: "arc", turn: "left", centerX: 0, centerZ: 30 } })]);
  assert.equal(legs[0].invalid, true, "an arc that can't be built is drawn as a straight stand-in");
  assert.match(legs[0].error, /same distance/);
});

test("tunnel frames follow the route ahead with interpolated tolerances and every gate", () => {
  const gates = [gate("Entry", 0, 80, 0, { horizontalTolerance: 8, verticalTolerance: 4 }),
    gate("Final", 40, 70, 0, { horizontalTolerance: 4, verticalTolerance: 2 }),
    gate("Pad", 40, 64, 40, { horizontalTolerance: 2, verticalTolerance: 1, leg: { type: "arc", turn: "right", centerX: 40, centerZ: 20 } })];
  const legs = routeLegs(gates);
  const frames = tunnelFrames(gates, legs, 10, { step: 10 });
  assert.equal(frames[0].distance, 10);
  close(frames[0].halfWidth, 7);
  close(frames[0].halfHeight, 3.5);
  assert.ok(frames.some(frame => frame.distance === 40 && frame.halfWidth === 4), "the second gate is a frame");
  const last = frames.at(-1);
  close(last.distance, 40 + 20 * Math.PI);
  assert.equal(last.halfWidth, 2);
  close(last.x, 40);
  close(last.z, 40);
  assert.ok(frames.every((frame, index) => index === 0 || frame.distance > frames[index - 1].distance));
  const arcFrame = frames.find(frame => frame.leg === 2 && frame.fraction > .3 && frame.fraction < .7);
  close(Math.hypot(arcFrame.x - 40, arcFrame.z - 20), 20, "arc frames lie on the arc", 1e-9);
});

test("the reference path matches the server's /geometry output for the same route", () => {
  const fixture = JSON.parse(readFileSync(new URL("./fixtures/approach-geometry.json", import.meta.url), "utf8"));
  const { approach, geometry } = fixture;
  const legs = routeLegs(approach.gates);
  for (const [index, leg] of geometry.legs.entries()) {
    for (const field of ["length", "startCourseDegrees", "endCourseDegrees", "radius", "startBearingDegrees", "sweepDegrees",
      "centerX", "centerZ"]) {
      if (leg[field] === undefined) assert.equal(legs[index][field] ?? undefined, undefined, `leg ${index} ${field}`);
      else close(legs[index][field], leg[field], `leg ${index} ${field}`, 1e-9);
    }
    assert.equal(legs[index].type, leg.type);
    assert.equal(legs[index].gate, leg.gate);
  }
  const path = routePath(legs, geometry.requestedSpacing);
  close(path.spacing, geometry.spacing, "spacing");
  close(path.length, geometry.length, "length");
  assert.equal(path.path.length, geometry.path.length, "point count");
  for (const [index, point] of geometry.path.entries()) {
    const mine = path.path[index];
    for (const axis of ["x", "y", "z", "distance"]) close(mine[axis], point[axis], `point ${index} ${axis}`, 1e-9);
    // A vertical-only leg has no course; the server omits it.
    if (point.courseDegrees === undefined) assert.equal(mine.courseDegrees, null, `point ${index} course`);
    else close(mine.courseDegrees, point.courseDegrees, `point ${index} course`, 1e-9);
    assert.equal(mine.leg, point.leg);
  }
});
