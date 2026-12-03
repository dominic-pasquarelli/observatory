// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { LegError, legGeometry, routePath } from "../../main/resources/observatory-map/navigation-geometry.js";
import {
  airfieldBody, airfieldProblems, altitudeLabel, constraintLabels, describeProblem, feedingStars, fixUsers, nominalAltitude,
  procedureBody, procedureGeometry, procedureProblems, procedureRoute, readAirfields, readFixes, readProcedures,
  speedLabel, starFeeds
} from "../../main/resources/observatory-map/procedures.js";

const dimension = "minecraft:overworld";
const close = (actual, expected, message, tolerance = 1e-9) =>
  assert.ok(Math.abs(actual - expected) <= tolerance, `${message ?? ""} expected ${expected}, got ${actual}`);

const pad = { id: "pad", name: "Harbor Pad", dimension, x: 0, y: 64, z: 0, radius: 6 };
const north = { id: "north", name: "NORTH", category: "waypoint", x: 0, y: 140, z: -100, usedBy: [] };
const east = { id: "east", name: "EAST", category: "waypoint", x: 100, y: 90, z: 0, usedBy: [] };
const gate = { id: "gate", name: "GATE", category: "waypoint", x: 0, y: 80, z: 40, usedBy: [] };
const fixes = [north, east, gate];
const skyport = { id: "sky", name: "Skyport", ident: "SKY1", dimension, landingZoneIds: ["pad"], revision: 2 };
const context = { airfields: [skyport], zones: [pad], fixes };

function sid(points, extra = {}) {
  return { id: "north-one", name: "North One departure", kind: "sid", airfieldId: "sky", dimension, revision: 3, zoneId: "pad",
    points, ...extra };
}

function star(points, extra = {}) {
  return { id: "east-arrival", name: "East Arrival", kind: "star", airfieldId: "sky", dimension, revision: 1, points, ...extra };
}

function messages(problems) {
  return problems.map(describeProblem);
}

test("constraint labels read as charted: at or above, at or below, between, at, and a speed limit", () => {
  assert.equal(altitudeLabel({ minAltitude: 120 }), "≥ 120");
  assert.equal(altitudeLabel({ maxAltitude: 150 }), "≤ 150");
  assert.equal(altitudeLabel({ minAltitude: 100, maxAltitude: 150 }), "100–150");
  assert.equal(altitudeLabel({ minAltitude: 120, maxAltitude: 120 }), "120");
  assert.equal(altitudeLabel({ minAltitude: 1200.25 }), "≥ 1200.3", "no digit grouping, one decimal");
  assert.equal(altitudeLabel({ minAltitude: -8 }), "≥ -8");
  assert.equal(altitudeLabel({ minAltitude: null, maxAltitude: undefined }), "");
  assert.equal(speedLabel({ maxSpeed: 20 }), "≤ 20 b/s");
  assert.equal(speedLabel({ maxSpeed: 0 }), "≤ 0 b/s", "a zero limit is a limit");
  assert.deepEqual(constraintLabels({ minAltitude: 100, maxAltitude: 150, maxSpeed: 12.5 }), ["100–150", "≤ 12.5 b/s"]);
  assert.deepEqual(constraintLabels({}), []);
});

test("a point's nominal altitude is the fix's Y moved into its window", () => {
  assert.equal(nominalAltitude(90, { minAltitude: 120 }), 120);
  assert.equal(nominalAltitude(200, { maxAltitude: 150 }), 150);
  assert.equal(nominalAltitude(130, { minAltitude: 100, maxAltitude: 150 }), 130);
  assert.equal(nominalAltitude(90, { minAltitude: 120, maxAltitude: 120 }), 120);
  assert.equal(nominalAltitude(90, {}), 90);
});

test("a SID starts at its zone's centre on the touchdown surface and climbs linearly to each fix's nominal altitude", () => {
  const route = procedureRoute(sid([{ fixId: "north", minAltitude: 150 }, { fixId: "east", maxAltitude: 100,
    leg: { type: "arc", turn: "right", centerX: 0, centerZ: 0 } }]), { zone: pad, fixes });
  assert.equal(route.incomplete, false);
  const [start, first, second] = route.points;
  assert.deepEqual(start, { zoneId: "pad", name: "Harbor Pad", x: 0, y: 64, z: 0, nominalAltitude: 64, distance: 0 });
  assert.equal(first.y, 140, "a route point keeps the fix's own Y");
  assert.equal(first.nominalAltitude, 150);
  assert.equal(second.nominalAltitude, 90);
  close(first.distance, 100);
  close(second.distance, 100 + 100 * Math.PI / 2, "the arc counts its length around the curve");
  assert.equal(route.legs[0].start.y, 64);
  assert.equal(route.legs[0].end.y, 150);
  assert.equal(route.legs[1].type, "arc");
  assert.equal(route.legs[1].gate, 2, "a leg's gate indexes the route points, counting the zone");
});

test("the geometry has the server's shape: route points, legs indexed by route point and a densified path", () => {
  const approaches = [{ id: "final", name: "Final", airfieldId: "sky", gates: [{ fixId: "gate" }] }];
  // The first leg is measured from the zone's centre, so its arc radius uses that position.
  const curved = procedureGeometry(sid([{ fixId: "north", leg: { type: "arc", turn: "left", centerX: -10, centerZ: -50 } }]),
    { zone: pad, fixes });
  close(curved.legs[0].radius, Math.hypot(10, 50));
  assert.throws(() => procedureGeometry(sid([{ fixId: "north", leg: { type: "arc", turn: "left", centerX: -50, centerZ: -100 } }]),
    { zone: pad, fixes }), error => error instanceof LegError && error.gate === 1
    && /^Both points must be the same distance from the arc's centre/.test(error.message));
  const geometry = procedureGeometry(sid([{ fixId: "north", minAltitude: 150 }, { fixId: "east",
    leg: { type: "arc", turn: "right", centerX: 0, centerZ: 0 } }]), { zone: pad, fixes, approaches, spacing: 8 });
  assert.deepEqual(Object.keys(geometry).sort(), ["airfieldId", "dimension", "kind", "legs", "length", "path", "points",
    "procedureId", "requestedSpacing", "revision", "schemaVersion", "spacing", "zone"]);
  assert.deepEqual(geometry.zone, { id: "pad", name: "Harbor Pad", x: 0, y: 64, z: 0, radius: 6 });
  assert.deepEqual(Object.keys(geometry.points[1]).sort(), ["distance", "fixId", "minAltitude", "name", "nominalAltitude", "x", "y", "z"]);
  assert.deepEqual(geometry.legs[0].start, { x: 0, y: 64, z: 0 });
  assert.deepEqual(geometry.legs.map(leg => leg.gate), [1, 2]);
  assert.deepEqual(Object.keys(geometry.legs[1]).sort(), ["centerX", "centerZ", "end", "endCourseDegrees", "gate", "length",
    "radius", "start", "startBearingDegrees", "startCourseDegrees", "sweepDegrees", "turn", "type"]);
  // The same legs and path as navigation-geometry.js builds for approaches, at the nominal altitudes.
  const legs = [legGeometry(1, { x: 0, y: 64, z: 0 }, { x: 0, y: 150, z: -100 }, null),
    legGeometry(2, { x: 0, y: 150, z: -100 }, { x: 100, y: 90, z: 0 }, { type: "arc", turn: "right", centerX: 0, centerZ: 0 })];
  const expected = routePath(legs, 8);
  assert.equal(geometry.path.length, expected.path.length);
  close(geometry.length, expected.length);
  for (const [index, point] of expected.path.entries()) {
    for (const axis of ["x", "y", "z", "distance"]) close(geometry.path[index][axis], point[axis], `point ${index} ${axis}`);
    assert.equal(geometry.path[index].leg, point.leg);
  }
  const middle = geometry.path.find(point => point.leg === 1 && point.distance >= 50);
  close(middle.y, 64 + (150 - 64) * middle.distance / 100, "altitude is linear in distance between nominal altitudes");
  assert.equal(geometry.requestedSpacing, 8);
  assert.equal(procedureGeometry(sid([{ fixId: "north" }]), { zone: pad, fixes, spacing: 500 }).requestedSpacing, 64);
});

test("a STAR's first point has no incoming leg, and its feeds follow the airfield and last fix", () => {
  const arrival = star([{ fixId: "east", leg: { type: "arc", turn: "left", centerX: 0, centerZ: 0 } }, { fixId: "gate", maxSpeed: 8 }]);
  const route = procedureRoute(arrival, { fixes });
  assert.equal(route.points[0].leg, undefined);
  assert.equal(route.points.length, 2);
  assert.deepEqual(messages(procedureProblems(arrival, context)), ["Point 1: A STAR's first point has no incoming leg"]);
  const body = procedureBody(arrival, dimension, 0);
  assert.equal(body.points[0].leg, undefined, "the body drops a first point's leg");
  const approaches = [
    { id: "final", name: "Final", airfieldId: "sky", gates: [{ fixId: "gate" }, { fixId: null }] },
    { id: "other-field", name: "Other", airfieldId: "elsewhere", gates: [{ fixId: "gate" }] },
    { id: "no-field", name: "Loose", gates: [{ fixId: "gate" }] },
    { id: "later", name: "Later", airfieldId: "sky", gates: [{ fixId: "north" }, { fixId: "gate" }] }];
  assert.deepEqual(starFeeds(arrival, approaches), [{ id: "final", name: "Final" }]);
  assert.deepEqual(starFeeds(sid([{ fixId: "gate" }]), approaches), [], "only STARs feed approaches");
  assert.deepEqual(feedingStars(approaches[0], [arrival, sid([{ fixId: "gate" }])]).map(item => item.id), ["east-arrival"]);
  assert.deepEqual(procedureGeometry(arrival, { fixes, approaches }).feeds, [{ id: "final", name: "Final" }]);
});

test("procedure validation follows the server's counts, zone, separation, window and speed rules", () => {
  assert.deepEqual(procedureProblems(sid([{ fixId: "north" }]), context), []);
  assert.deepEqual(messages(procedureProblems(sid([]), context)), ["A SID needs 1 to 31 points"]);
  assert.ok(messages(procedureProblems(sid(Array.from({ length: 32 }, (_, index) => ({ fixId: index % 2 ? "north" : "east" }))),
    context)).includes("A SID needs 1 to 31 points"));
  assert.deepEqual(messages(procedureProblems(star([{ fixId: "east" }]), context)), ["A STAR needs 2 to 32 points"]);
  assert.deepEqual(messages(procedureProblems(sid([{ fixId: "north" }], { zoneId: null }), context)), ["Choose the departure zone"]);
  const otherZone = { ...pad, id: "far", name: "Far Pad", x: 500 };
  assert.deepEqual(messages(procedureProblems(sid([{ fixId: "north" }], { zoneId: "far" }), { ...context, zones: [pad, otherZone] })),
    ["Choose a departure zone that belongs to Skyport"]);
  assert.deepEqual(messages(procedureProblems(sid([{ fixId: "north" }], { airfieldId: "" }), context)), ["Choose an airfield"]);
  assert.deepEqual(messages(procedureProblems(sid([{ fixId: "" }, { fixId: "missing" }]), context)),
    ["Point 1: Choose a fix", "Point 2: This fix is no longer a saved waypoint in this dimension"]);
  assert.deepEqual(messages(procedureProblems(sid([{ fixId: "north" }], { name: "N".repeat(64) }), context)), []);
  assert.deepEqual(messages(procedureProblems(sid([{ fixId: "north" }], { name: "✈".repeat(65) }), context)),
    ["Enter a name of up to 64 characters"], "names count code points");
  // Horizontal separation counts the zone centre as the first point, and ignores height.
  const near = { id: "near", name: "NEAR", x: .6, y: 200, z: .6, usedBy: [] };
  const edge = { id: "edge", name: "EDGE", x: 1, y: 64, z: 0, usedBy: [] };
  assert.deepEqual(messages(procedureProblems(sid([{ fixId: "near" }]), { ...context, fixes: [...fixes, near] })),
    ["Point 1: This fix is less than 1 block from the departure zone's centre"]);
  assert.deepEqual(procedureProblems(sid([{ fixId: "edge" }]), { ...context, fixes: [...fixes, edge] }), [], "exactly 1 block is enough");
  assert.deepEqual(messages(procedureProblems(star([{ fixId: "east" }, { fixId: "east" }]), context)),
    ["Point 2: This fix is less than 1 block from the previous point"]);
  assert.deepEqual(messages(procedureProblems(sid([{ fixId: "north", minAltitude: 160, maxAltitude: 150 }]), context)),
    ["Point 1: The minimum altitude must not be above the maximum"]);
  assert.deepEqual(procedureProblems(sid([{ fixId: "north", minAltitude: 150, maxAltitude: 150 }]), context), []);
  assert.deepEqual(messages(procedureProblems(sid([{ fixId: "north", maxSpeed: 1024.5 }]), context)),
    ["Point 1: Use a speed limit from 0 to 1,024 blocks per second, or leave it empty"]);
  assert.deepEqual(procedureProblems(sid([{ fixId: "north", maxSpeed: 0 }]), context), []);
  // Arc rules use the fixes' horizontal positions and speak of points.
  assert.deepEqual(messages(procedureProblems(star([{ fixId: "north" }, { fixId: "east",
    leg: { type: "arc", turn: "right", centerX: 0, centerZ: -99.5 } }]), context)),
    ["Point 2: The arc's radius at the previous point is 0.5 blocks. It must be 1 to 4,096 blocks"]);
  assert.deepEqual(procedureProblems(star([{ fixId: "north" }, { fixId: "east",
    leg: { type: "arc", turn: "right", centerX: 0, centerZ: 0 } }]), context), []);
  assert.deepEqual(messages(procedureProblems(star([{ fixId: "north" }, { fixId: "east", legError: "Enter the arc's radius" }]), context)),
    ["Point 2: Enter the arc's radius"], "the editor's reason for an arc it couldn't build is kept");
});

test("procedure bodies carry exactly the contract's fields", () => {
  const body = procedureBody(sid([{ fixId: "north", minAltitude: 120, maxAltitude: null, maxSpeed: undefined, legError: null,
    leg: { type: "arc", turn: "left", centerX: 1, centerZ: 2, extra: true } }, { fixId: "east", leg: { type: "straight" } }],
  { name: "  North One  " }), dimension, 3);
  assert.deepEqual(body, { name: "North One", kind: "sid", airfieldId: "sky", dimension, zoneId: "pad", expectedRevision: 3,
    points: [{ fixId: "north", minAltitude: 120, leg: { type: "arc", turn: "left", centerX: 1, centerZ: 2 } }, { fixId: "east" }] });
  const arrival = procedureBody(star([{ fixId: "east" }, { fixId: "gate" }], { zoneId: "pad" }), dimension, 0);
  assert.equal("zoneId" in arrival, false, "a STAR has no zone");
});

test("airfield validation: ident syntax, zone ownership and the exact body", () => {
  const zones = [pad, { ...pad, id: "dock", name: "Dock Ring" }];
  const airfields = [skyport, { id: "bay", name: "Bay Field", dimension, landingZoneIds: ["dock"], revision: 1 }];
  const draft = { name: "Skyport", ident: "SKY1", landingZoneIds: ["pad"] };
  assert.deepEqual(airfieldProblems(draft, { zones, airfields, id: "sky" }), [], "an airfield keeps its own zones");
  assert.deepEqual(airfieldProblems({ ...draft, landingZoneIds: ["pad"] }, { zones, airfields }).map(problem => problem.message),
    ["Harbor Pad already belongs to Skyport"]);
  for (const ident of ["sky1", "S", "SKY123456", "SK-1"]) {
    assert.equal(airfieldProblems({ ...draft, ident }, { zones, airfields, id: "sky" })[0]?.field, "ident", ident);
  }
  assert.deepEqual(airfieldProblems({ ...draft, ident: "" }, { zones, airfields, id: "sky" }), []);
  assert.equal(airfieldProblems({ ...draft, name: "x".repeat(49) }, { zones, airfields, id: "sky" })[0].field, "name");
  assert.equal(airfieldProblems({ ...draft, landingZoneIds: ["gone"] }, { zones, airfields, id: "sky" })[0].message,
    "A chosen landing zone is no longer available");
  assert.deepEqual(airfieldBody({ name: " Skyport ", ident: "", landingZoneIds: ["pad", "pad"] }, dimension, 0),
    { name: "Skyport", dimension, landingZoneIds: ["pad"], expectedRevision: 0 });
  assert.equal(airfieldBody(draft, dimension, 2).ident, "SKY1");
});

test("lists keep drawable airfields, procedures and fixes", () => {
  assert.deepEqual(readAirfields([skyport, { ...skyport, id: "bad id" }, { ...skyport, id: "x", landingZoneIds: "pad" },
    { ...skyport, id: "y", dimension: "minecraft:the_nether" }], dimension).map(item => item.id), ["sky"]);
  const saved = sid([{ fixId: "north", name: "NORTH", x: 0, y: 140, z: -100, nominalAltitude: 140 }]);
  assert.deepEqual(readProcedures([saved, { ...saved, id: "no-points", points: [] }, { ...saved, id: "approach", kind: "approach" },
    { ...saved, id: "unresolved", points: [{ fixId: "north" }] }], dimension).map(item => item.id), ["north-one"]);
  const read = readFixes([{ ...north, usedBy: [{ kind: "sid", id: "north-one", name: "North One" }, { kind: "zone", id: "x", name: "X" }] },
    { id: "nowhere", name: "Nowhere", x: 0, y: null, z: 0 }, { ...east, usedBy: undefined }]);
  assert.deepEqual(read.map(fix => [fix.id, fix.usedBy.length]), [["east", 0], ["north", 1]]);
});

test("a fix's users come from the server's index, or from the lists when the fix list is unavailable", () => {
  const listed = [{ ...north, usedBy: [{ kind: "star", id: "s", name: "Server says" }] }];
  assert.deepEqual(fixUsers("north", { fixes: listed }), [{ kind: "star", id: "s", name: "Server says" }]);
  const procedures = [sid([{ fixId: "north" }]), star([{ fixId: "east" }, { fixId: "gate" }])];
  const approaches = [{ id: "final", name: "Final", gates: [{ fixId: "north" }] }];
  assert.deepEqual(fixUsers("north", { procedures, approaches }), [{ kind: "sid", id: "north-one", name: "North One departure" },
    { kind: "approach", id: "final", name: "Final" }]);
});

test("procedureGeometry matches the server's /geometry output for a real SID and STAR", () => {
  // Captured from a dev server: a SID with an arc leg and a STAR that feeds an approach, at spacing 3.5.
  const fixture = JSON.parse(readFileSync(new URL("./fixtures/procedure-geometry.json", import.meta.url), "utf8"));
  for (const [label, { procedure, zone = null, approaches = [], geometry }] of Object.entries(fixture)) {
    const mine = procedureGeometry(procedure, { zone, approaches, spacing: geometry.requestedSpacing });
    assert.equal(mine.kind, geometry.kind, label);
    assert.deepEqual(mine.feeds, geometry.feeds, label + " feeds");
    assert.deepEqual(mine.zone, geometry.zone, label + " zone");
    assert.equal(mine.points.length, geometry.points.length, label + " points");
    for (const [index, point] of geometry.points.entries()) {
      for (const field of ["x", "y", "z", "nominalAltitude", "distance"]) close(mine.points[index][field], point[field], `${label} point ${index} ${field}`);
      for (const field of ["fixId", "zoneId", "name", "minAltitude", "maxAltitude", "maxSpeed"]) {
        assert.equal(mine.points[index][field], point[field], `${label} point ${index} ${field}`);
      }
    }
    assert.equal(mine.legs.length, geometry.legs.length, label + " legs");
    for (const [index, leg] of geometry.legs.entries()) {
      assert.equal(mine.legs[index].type, leg.type, `${label} leg ${index}`);
      for (const field of ["length", "startCourseDegrees", "endCourseDegrees", "radius", "startBearingDegrees", "sweepDegrees", "centerX", "centerZ"]) {
        if (leg[field] === undefined) assert.equal(mine.legs[index][field], undefined, `${label} leg ${index} ${field}`);
        else close(mine.legs[index][field], leg[field], `${label} leg ${index} ${field}`);
      }
      for (const end of ["start", "end"]) for (const axis of ["x", "y", "z"]) close(mine.legs[index][end][axis], leg[end][axis], `${label} leg ${index} ${end}`);
    }
    close(mine.spacing, geometry.spacing, label + " spacing");
    close(mine.length, geometry.length, label + " length");
    assert.equal(mine.path.length, geometry.path.length, label + " path");
    for (const [index, point] of geometry.path.entries()) {
      for (const axis of ["x", "y", "z", "distance"]) close(mine.path[index][axis], point[axis], `${label} path ${index} ${axis}`);
      if (point.courseDegrees === undefined) assert.equal(mine.path[index].courseDegrees, null, `${label} path ${index} course`);
      else close(mine.path[index].courseDegrees, point.courseDegrees, `${label} path ${index} course`);
      assert.equal(mine.path[index].leg, point.leg, `${label} path ${index} leg`);
    }
  }
  assert.ok(fixture.sid.geometry.legs.some(leg => leg.type === "arc"), "the fixture covers an arc");
  assert.equal(fixture.star.geometry.feeds.length, 1, "the fixture covers a STAR that feeds an approach");
});
