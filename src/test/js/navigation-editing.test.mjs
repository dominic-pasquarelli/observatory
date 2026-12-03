// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import test from "node:test";
import {
  obstructionBody, obstructionProblem, readObstructions, readZones, zoneBody, zoneProblem
} from "../../main/resources/observatory-map/navigation-areas.js";
import { gateBody, guidanceRows } from "../../main/resources/observatory-map/navigation.js";

test("a saved gate keeps exactly the documented fields, its speed cap and an arc after the first gate", () => {
  const gate = { name: "Pad", x: 1, y: 2, z: 3, headingDegrees: 90, horizontalTolerance: 2, verticalTolerance: 1,
    headingToleranceDegrees: 10, maxSpeed: null, legDraft: { shape: "left" }, legError: null, legGeometry: {},
    leg: { type: "arc", turn: "left", centerX: 4, centerZ: 5, extra: true } };
  assert.deepEqual(gateBody(gate, 1), { name: "Pad", x: 1, y: 2, z: 3, headingDegrees: 90, horizontalTolerance: 2,
    verticalTolerance: 1, headingToleranceDegrees: 10, leg: { type: "arc", turn: "left", centerX: 4, centerZ: 5 } });
  assert.equal(gateBody(gate, 0).leg, undefined, "the first gate has no incoming leg");
  assert.equal(gateBody({ ...gate, maxSpeed: 0 }, 1).maxSpeed, 0, "a zero speed cap is kept");
  assert.equal(gateBody({ ...gate, leg: undefined }, 1).leg, undefined, "a straight leg is sent without a leg");
});

test("zone and obstruction bodies match the contract's exact fields", () => {
  const zone = { name: "Harbor Pad", category: "landing_pad", x: 10, y: 64, z: -4, radius: 6, headingDegrees: null,
    maxTouchdownSpeed: 1.5 };
  assert.equal(zoneProblem(zone), null);
  assert.deepEqual(Object.keys(zoneBody(zone, "minecraft:overworld", 0)).sort(),
    ["category", "dimension", "expectedRevision", "maxTouchdownSpeed", "name", "radius", "x", "y", "z"]);
  assert.match(zoneProblem({ ...zone, radius: .25 }), /0.5 to 1,024/);
  assert.match(zoneProblem({ ...zone, name: "x".repeat(49) }), /48 characters/);
  const box = { name: "Crane", shapeType: "box", ax: 20, az: 8, bx: 4, bz: -2, minY: 60, maxY: 90, buffer: null };
  assert.equal(obstructionProblem(box), null);
  assert.deepEqual(obstructionBody(box, "minecraft:overworld", 3), { name: "Crane", dimension: "minecraft:overworld",
    expectedRevision: 3, shape: { type: "box", minX: 4, minY: 60, minZ: -2, maxX: 20, maxY: 90, maxZ: 8 } },
    "corners are ordered and an empty buffer uses the server's default");
  const cylinder = { name: "Tower", shapeType: "cylinder", cx: 1, cz: 2, radius: 3, minY: 64, maxY: 100, buffer: 6 };
  assert.deepEqual(obstructionBody(cylinder, "minecraft:overworld", 0).shape,
    { type: "cylinder", x: 1, z: 2, radius: 3, minY: 64, maxY: 100 });
  assert.match(obstructionProblem({ ...cylinder, minY: 101 }), /floor/);
  assert.match(obstructionProblem({ ...box, bx: 9000 }), /8,192/);
  assert.match(obstructionProblem({ ...cylinder, buffer: 300 }), /buffer/);
});

test("lists keep only drawable zones and obstructions in the dimension", () => {
  const overworld = "minecraft:overworld";
  const zones = readZones([{ id: "b", name: "B", category: "dock", dimension: overworld, revision: 1, x: 0, y: 0, z: 0, radius: 2 },
    { id: "a", name: "A", category: "dock", dimension: overworld, revision: 1, x: 0, y: 0, z: 0, radius: 2, headingDegrees: 90 },
    { id: "c", name: "C", category: "dock", dimension: "minecraft:the_nether", revision: 1, x: 0, y: 0, z: 0, radius: 2 },
    { id: "d", name: "D", category: "dock", dimension: overworld, revision: 1, x: 0, y: 0, z: 0, radius: "2" }], overworld);
  assert.deepEqual(zones.map(zone => zone.id), ["a", "b"]);
  const obstructions = readObstructions([
    { id: "t", name: "T", dimension: overworld, revision: 2, buffer: 4, shape: { type: "cylinder", x: 0, z: 0, radius: 1, minY: 0, maxY: 9 } },
    { id: "u", name: "U", dimension: overworld, revision: 2, buffer: 4, shape: { type: "box", minX: 2, minY: 0, minZ: 0, maxX: 1, maxY: 1, maxZ: 1 } },
    { id: "v", name: "V", dimension: overworld, revision: 2, buffer: 4, shape: { type: "sphere" } }], overworld);
  assert.deepEqual(obstructions.map(item => item.id), ["t"]);
});

test("guidance rows describe arcs and the landing zone", () => {
  const base = { crossTrack: 1, altitudeError: 0, headingErrorDegrees: 0, verticalPathError: 0, distanceToGate: 10,
    noseHeadingDegrees: 0, groundTrackDegrees: 0, currentSpeed: 1, courseDegrees: 90 };
  const arc = guidanceRows({ ...base, legType: "arc", desiredTrackDegrees: 135, alongTrackRemaining: 31.4,
    arc: { turn: "right", radius: 20, sweepDegrees: 180, progressDegrees: 90 },
    landingZone: { id: "pad", horizontalDistance: 3, inside: true, heightAboveSurface: 2.5, withinTouchdownSpeed: false } },
  { id: "pad", name: "Harbor Pad", maxTouchdownSpeed: 1 });
  const values = Object.fromEntries(arc.map(([name, value, state]) => [name, [value, state]]));
  assert.deepEqual(values.Turn, ["Arc right · r 20 b", undefined]);
  assert.equal(values["Track to hold"][0], "135°");
  assert.equal(values["Arc remaining"][0], "31.4 b · 90°");
  assert.deepEqual(values["Harbor Pad"], ["Inside", "live"]);
  assert.equal(values["Above surface"][0], "2.5 b above");
  assert.deepEqual(values["Touchdown speed"], ["Too fast", "error"]);
  const straight = guidanceRows({ ...base, legType: "straight", alongTrackRemaining: 12 }, null);
  assert.ok(straight.some(([name, value]) => name === "Leg remaining" && value === "12 b"));
  assert.ok(!straight.some(([name]) => name === "Turn"));
});
