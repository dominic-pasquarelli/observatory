// Chart fixtures in the HTTP API's JSON shapes (ADR 0016): an airfield, its zones, obstructions,
// a SID, a STAR that feeds an approach, the approach, and a dense STAR for label placement.
// Procedure geometry is computed with the browser's copy of the server's leg rules, as
// `/api/v1/procedures/{id}/geometry` would return it.
import { routeLegs, routePath } from "../../../main/resources/observatory-map/navigation-geometry.js";

export const dimension = "minecraft:overworld";

export const zones = [
  { id: "north-pad", name: "North Pad", category: "landing_pad", dimension, revision: 2, x: 10, y: 64, z: -30, radius: 6, headingDegrees: 0 },
  { id: "south-pad", name: "South Pad", category: "landing_pad", dimension, revision: 1, x: 70, y: 66, z: 70, radius: 8 },
  { id: "cargo-ring", name: "Cargo Ring", category: "dock", dimension, revision: 1, x: -60, y: 64, z: 20, radius: 10 },
  { id: "elsewhere", name: "Elsewhere", category: "dock", dimension, revision: 1, x: 4000, y: 70, z: 4000, radius: 10 }
];

export const airfield = { schemaVersion: 1, worldId: "demo-save", id: "skyhaven", name: "Skyhaven Field", ident: "SKY1", dimension,
  landingZoneIds: ["north-pad", "south-pad", "cargo-ring"], revision: 3 };

export const obstructions = [
  { id: "mast", name: "Radio mast", dimension, revision: 1, buffer: 4, shape: { type: "cylinder", x: 210, z: -120, radius: 6, minY: 60, maxY: 150 } },
  { id: "cliff", name: "Cliff", dimension, revision: 1, buffer: 4, shape: { type: "box", minX: 60, minY: 60, minZ: -240, maxX: 110, maxY: 120, maxZ: -200 } },
  { id: "far-tower", name: "Far tower", dimension, revision: 1, buffer: 4, shape: { type: "cylinder", x: 3000, z: 3000, radius: 6, minY: 60, maxY: 100 } }
];

/** A leg as the API returns it: ends as plain coordinates. */
function apiLeg({ start, end, ...leg }) {
  return { ...leg, start: { x: start.x, y: start.y, z: start.z }, end: { x: end.x, y: end.y, z: end.z } };
}

/** The nominal altitude: the fix's Y moved into the point's window. */
function nominal(point) {
  let altitude = point.y;
  if (Number.isFinite(point.minAltitude)) altitude = Math.max(altitude, point.minAltitude);
  if (Number.isFinite(point.maxAltitude)) altitude = Math.min(altitude, point.maxAltitude);
  return altitude;
}

/**
 * `/api/v1/procedures/{id}/geometry` for `fixes` (`{fixId, name, x, y, z, leg?, minAltitude?, maxAltitude?, maxSpeed?}`).
 * A SID starts at `zone`'s centre on its surface.
 */
export function procedureGeometry({ id, kind, revision = 1, airfieldId = "skyhaven", zone = null, feeds = [], fixes, spacing = 4 }) {
  const start = kind === "sid" ? [{ zoneId: zone.id, name: zone.name, x: zone.x, y: zone.y, z: zone.z, nominalAltitude: zone.y }] : [];
  const points = [...start, ...fixes.map(fix => ({ ...fix, nominalAltitude: nominal(fix) }))];
  // The reference path climbs linearly between nominal altitudes, so legs run between those heights.
  const legs = routeLegs(points.map(point => ({ x: point.x, y: point.nominalAltitude, z: point.z, leg: point.leg })));
  const { spacing: used, length, path } = routePath(legs, spacing);
  let distance = 0;
  const resolved = points.map((point, index) => {
    if (index > 0) distance += legs[index - 1].length;
    return { ...point, distance };
  });
  const geometry = { schemaVersion: 1, worldId: "demo-save", procedureId: id, kind, revision, dimension, airfieldId };
  if (kind === "sid") geometry.zone = { id: zone.id, name: zone.name, x: zone.x, y: zone.y, z: zone.z, radius: zone.radius };
  if (kind === "star") geometry.feeds = feeds;
  return { ...geometry, points: resolved, requestedSpacing: spacing, spacing: used, length, legs: legs.map(apiLeg), path };
}

export const sidRecord = { schemaVersion: 1, worldId: "demo-save", id: "north-one", name: "North One departure", kind: "sid",
  airfieldId: "skyhaven", dimension, zoneId: "north-pad", revision: 3 };
export const sidGeometry = procedureGeometry({ id: "north-one", kind: "sid", revision: 3, zone: zones[0], fixes: [
  { fixId: "novak", name: "NOVAK", x: 10, y: 88, z: -150, minAltitude: 80 },
  { fixId: "kestrel", name: "KESTREL", x: 130, y: 110, z: -270, leg: { type: "arc", turn: "right", centerX: 130, centerZ: -150 },
    minAltitude: 100, maxAltitude: 120 },
  { fixId: "highway", name: "HIGHWAY", x: 330, y: 130, z: -270, minAltitude: 120, maxAltitude: 150, maxSpeed: 20 }
] });

export const starRecord = { schemaVersion: 1, worldId: "demo-save", id: "east-arrival", name: "Eastern Arrival", kind: "star",
  airfieldId: "skyhaven", dimension, revision: 5 };
export const starGeometry = procedureGeometry({ id: "east-arrival", kind: "star", revision: 5,
  feeds: [{ id: "north-pad-approach", name: "North Pad Approach" }], fixes: [
    { fixId: "eastgate", name: "EASTGATE", x: 620, y: 190, z: -60, maxAltitude: 200 },
    { fixId: "bridge", name: "BRIDGE", x: 440, y: 160, z: 20, minAltitude: 140, maxAltitude: 170 },
    { fixId: "mills", name: "MILLS", x: 300, y: 135, z: 40, minAltitude: 120, maxSpeed: 30 },
    { fixId: "downwind", name: "DOWNWIND", x: 140, y: 110, z: 40, minAltitude: 110, maxAltitude: 110, maxSpeed: 20 }
  ] });

export const approach = { schemaVersion: 1, worldId: "demo-save", id: "north-pad-approach", name: "North Pad Approach", dimension,
  revision: 7, airfieldId: "skyhaven", landingZoneId: "north-pad", gates: [
    { name: "DOWNWIND", fixId: "downwind", x: 140, y: 110, z: 40, headingDegrees: 270, horizontalTolerance: 8, verticalTolerance: 4,
      headingToleranceDegrees: 20, maxSpeed: 20 },
    { name: "Base", x: 40, y: 96, z: 40, headingDegrees: 270, horizontalTolerance: 6, verticalTolerance: 3, headingToleranceDegrees: 15 },
    { name: "Final", x: 10, y: 80, z: 10, headingDegrees: 0, horizontalTolerance: 4, verticalTolerance: 2, headingToleranceDegrees: 10,
      leg: { type: "arc", turn: "right", centerX: 40, centerZ: 10 } },
    { name: "Pad", x: 10, y: 66, z: -30, headingDegrees: 0, horizontalTolerance: 2, verticalTolerance: 1, headingToleranceDegrees: 10,
      maxSpeed: 2 }
  ] };

/** `/api/v1/approaches/{id}/geometry` for `route`. */
export function approachGeometry(route, spacing = 4) {
  const legs = routeLegs(route.gates);
  const { spacing: used, length, path } = routePath(legs, spacing);
  return { schemaVersion: 1, worldId: "demo-save", approachId: route.id, revision: route.revision, dimension, requestedSpacing: spacing,
    spacing: used, length, path, legs: legs.map(apiLeg) };
}
export const approachGeometryResponse = approachGeometry(approach);

/** A STAR with fourteen fixes crowded into a small area, for label placement. */
export function denseStar() {
  const fixes = [];
  for (let index = 0; index < 14; index++) {
    const row = Math.floor(index / 4), column = row % 2 ? 3 - index % 4 : index % 4;
    fixes.push({ fixId: "dense-" + index, name: "WAYPOINT " + String.fromCharCode(65 + index), x: column * 28, y: 150 - index * 4,
      z: row * 26, minAltitude: index % 3 === 0 ? 140 - index * 4 : undefined, maxAltitude: index % 3 === 1 ? 150 - index * 4 : undefined,
      maxSpeed: index % 4 === 0 ? 25 : undefined });
  }
  return procedureGeometry({ id: "dense", kind: "star", fixes, feeds: [] });
}
