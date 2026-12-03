/**
 * Airfields, SIDs, STARs and shared fixes in the browser (docs/NAVIGATION.md#airfields-sids-and-stars,
 * docs/decisions/0016-airfields-sids-stars-and-charts.md).
 *
 * Pure functions that mirror the server's records and rules: reading the polled lists, a
 * procedure's route points and nominal altitudes, its legs and densified path, validation for the
 * editors, constraint labels, which approaches a STAR feeds, and the PUT bodies. Legs and paths
 * come from navigation-geometry.js, so arcs follow the same rules as approaches. No DOM.
 *
 * A fix is a saved waypoint. Its X and Z place the point; its Y is the nominal height, moved into
 * the point's altitude window. A SID's route starts at its departure zone's centre on the
 * touchdown surface, so its first point has an incoming leg; a STAR's first point has none.
 */
import {
  LegError, defaultPathSpacing, legGeometry, legStarts, maximumPathSpacing, minimumPathSpacing, routePath,
  tolerantLegs
} from "./navigation-geometry.js";

export const airfieldNameLimit = 48;
export const identPattern = /^[A-Z0-9]{2,8}$/;
export const airfieldZoneLimit = 32;
export const procedureNameLimit = 64;
/** The fewest and most points of each kind of procedure. */
export const pointLimits = Object.freeze({ sid: Object.freeze([1, 31]), star: Object.freeze([2, 32]) });
export const speedLimit = 1024;
/** The least horizontal distance, in blocks, between consecutive route points. */
export const minimumSeparation = 1;
export const kindNames = Object.freeze({ sid: "SID", star: "STAR", approach: "approach" });
/** Leg errors in the procedure editor speak of points. */
export const pointTerms = Object.freeze({
  previous: "the previous point", current: "this point", both: "Both points", between: "between its points",
  first: "A STAR's first point has no incoming leg", repeated: "Consecutive points must be at different positions",
  join: "these points", zone: "Choose the departure zone to centre the arc on it"
});

const worldLimit = 30_000_000;
const idPattern = /^[A-Za-z0-9_-]{1,64}$/;
const usageKinds = new Set(["sid", "star", "approach"]);
const label = new Intl.NumberFormat("en-US", { maximumFractionDigits: 1, useGrouping: false });
const blocks = new Intl.NumberFormat("en-US", { maximumFractionDigits: 1 });

function codePoints(text) {
  return [...text].length;
}

function finite(value) {
  return typeof value === "number" && Number.isFinite(value);
}

function validId(id) {
  return typeof id === "string" && idPattern.test(id);
}

function validRevision(revision) {
  return Number.isSafeInteger(revision) && revision > 0;
}

function hasPosition(item) {
  return [item?.x, item?.y, item?.z].every(value => finite(value) && Math.abs(value) <= worldLimit);
}

function optionalNumber(value) {
  return value == null || finite(value);
}

function byName(a, b) {
  return a.name.localeCompare(b.name) || a.id.localeCompare(b.id);
}

/** Fixes keyed by ID, from a list or a map. */
export function fixIndex(fixes) {
  if (fixes instanceof Map) return fixes;
  return new Map((fixes ?? []).map(fix => [fix.id, fix]));
}

/** Saved airfields in `dimension` that the browser can show. */
export function readAirfields(values, dimension) {
  return values.filter(item => item?.dimension === dimension && validId(item.id) && typeof item.name === "string"
    && validRevision(item.revision) && (item.ident == null || typeof item.ident === "string")
    && Array.isArray(item.landingZoneIds) && item.landingZoneIds.every(validId)).sort(byName);
}

function validLeg(leg) {
  return leg == null || leg.type === "straight"
    || leg.type === "arc" && (leg.turn === "left" || leg.turn === "right") && finite(leg.centerX) && finite(leg.centerZ);
}

function validPoint(point) {
  return validId(point?.fixId) && hasPosition(point) && validLeg(point.leg)
    && optionalNumber(point.minAltitude) && optionalNumber(point.maxAltitude) && optionalNumber(point.maxSpeed);
}

/** Saved SIDs and STARs in `dimension` that the browser can draw, with resolved points. */
export function readProcedures(values, dimension) {
  return values.filter(item => item?.dimension === dimension && validId(item.id) && typeof item.name === "string"
    && (item.kind === "sid" || item.kind === "star") && validId(item.airfieldId) && validRevision(item.revision)
    && (item.zoneId == null || validId(item.zoneId)) && Array.isArray(item.points) && item.points.length > 0
    && item.points.every(validPoint)).sort(byName);
}

/**
 * The dimension's fixes: saved waypoints with their name, position and the procedures and
 * approaches that use them (`usedBy`). The list response is already scoped to one dimension.
 */
export function readFixes(values) {
  return values.filter(item => validId(item?.id) && typeof item.name === "string" && hasPosition(item))
    .map(item => ({ ...item, usedBy: Array.isArray(item.usedBy) ? item.usedBy.filter(user => usageKinds.has(user?.kind)
      && typeof user.id === "string" && typeof user.name === "string") : [] }))
    .sort(byName);
}

/** `≥ 120`, `≤ 150`, `100–150` or `120` for a point's altitude window, or "" without one. */
export function altitudeLabel({ minAltitude, maxAltitude } = {}) {
  const low = finite(minAltitude) ? minAltitude : null;
  const high = finite(maxAltitude) ? maxAltitude : null;
  if (low !== null && high !== null) return low === high ? label.format(low) : `${label.format(low)}–${label.format(high)}`;
  if (low !== null) return "≥ " + label.format(low);
  if (high !== null) return "≤ " + label.format(high);
  return "";
}

/** `≤ 20 b/s` for a point's speed limit, or "" without one. */
export function speedLabel({ maxSpeed } = {}) {
  return finite(maxSpeed) ? `≤ ${label.format(maxSpeed)} b/s` : "";
}

/** A point's constraint labels: its altitude window and its speed limit, when it has them. */
export function constraintLabels(point) {
  return [altitudeLabel(point), speedLabel(point)].filter(Boolean);
}

/** A fix's Y moved into the point's altitude window. */
export function nominalAltitude(y, { minAltitude, maxAltitude } = {}) {
  let altitude = y;
  if (finite(minAltitude) && altitude < minAltitude) altitude = minAltitude;
  if (finite(maxAltitude) && altitude > maxAltitude) altitude = maxAltitude;
  return altitude;
}

function optionalFields(point) {
  const fields = {};
  if (point.leg?.type === "arc") {
    const { turn, centerX, centerZ } = point.leg;
    fields.leg = { type: "arc", turn, centerX, centerZ };
  }
  for (const field of ["minAltitude", "maxAltitude", "maxSpeed"]) if (finite(point[field])) fields[field] = point[field];
  return fields;
}

/**
 * The route through a procedure: a SID's departure zone centre on its touchdown surface, then each
 * point's fix. A fix point is the API's resolved point: `fixId`, `name`, `x`, `y`, `z`, its
 * optional `leg` and constraints, and `nominalAltitude`. Positions come from `fixes` when the fix
 * is listed there, otherwise from the point itself. A point whose fix has no known position is
 * left out and makes the route `incomplete`, as is a SID whose zone isn't known.
 */
export function routePoints(procedure, { zone = null, fixes = null } = {}) {
  const index = fixIndex(fixes);
  const points = [];
  let incomplete = false;
  if (procedure.kind === "sid") {
    if (hasPosition(zone)) {
      points.push({ zoneId: zone.id, name: zone.name, x: zone.x, y: zone.y, z: zone.z, nominalAltitude: zone.y });
    } else incomplete = true;
  }
  for (const [order, point] of (procedure.points ?? []).entries()) {
    const fix = point.fixId ? index.get(point.fixId) : null;
    const source = fix ?? point;
    if (!hasPosition(source)) {
      incomplete = true;
      continue;
    }
    // A STAR's first point has no incoming leg.
    const fields = optionalFields(point);
    if (procedure.kind === "star" && order === 0) delete fields.leg;
    points.push({ fixId: point.fixId, name: fix?.name ?? point.name ?? "", x: source.x, y: source.y, z: source.z, ...fields,
      nominalAltitude: nominalAltitude(source.y, point), order });
  }
  return { points, incomplete };
}

/** Route points as gates for navigation-geometry.js: at their nominal altitude, with their incoming leg. */
function geometryGates(points) {
  return points.map((point, index) => ({ x: point.x, y: point.nominalAltitude, z: point.z,
    leg: index > 0 ? point.leg : undefined }));
}

/**
 * The drawable route of a saved procedure or an editor draft: its route points with cumulative
 * horizontal `distance`, and each leg. A leg that can't be built is a straight stand-in marked
 * `invalid` with its `error`, so a route being edited can still be drawn.
 */
export function procedureRoute(procedure, context = {}) {
  const { points, incomplete } = routePoints(procedure, context);
  const legs = tolerantLegs(geometryGates(points), pointTerms);
  const starts = legStarts(legs);
  for (const [index, point] of points.entries()) point.distance = starts[index];
  return { points, legs, length: starts.at(-1), incomplete };
}

function plainPosition({ x, y, z }) {
  return { x, y, z };
}

function legResponse(leg) {
  const { start, end, invalid, error, ...fields } = leg;
  const response = { ...fields, start: plainPosition(start), end: plainPosition(end) };
  if (response.startCourseDegrees === null) delete response.startCourseDegrees;
  if (response.endCourseDegrees === null) delete response.endCourseDegrees;
  return response;
}

/**
 * The reference geometry of a procedure, in the shape `GET /api/v1/procedures/{id}/geometry`
 * returns: route points with their distance, each leg, and the densified path at `spacing` blocks
 * (0.5–64, default 4). Throws a LegError when a leg can't be built or the route is incomplete.
 */
export function procedureGeometry(procedure, { zone = null, fixes = null, approaches = [], spacing = defaultPathSpacing } = {}) {
  const requestedSpacing = Math.min(maximumPathSpacing, Math.max(minimumPathSpacing, spacing));
  const { points, legs, incomplete } = procedureRoute(procedure, { zone, fixes });
  if (incomplete) throw new LegError(0, "The route has a point without a known position");
  const broken = legs.find(leg => leg.invalid);
  if (broken) throw new LegError(broken.gate, broken.error);
  const { spacing: used, length, path } = routePath(legs, requestedSpacing);
  const geometry = { schemaVersion: 1, procedureId: procedure.id, kind: procedure.kind, revision: procedure.revision,
    dimension: procedure.dimension, airfieldId: procedure.airfieldId };
  if (procedure.kind === "sid") geometry.zone = { id: zone.id, name: zone.name, x: zone.x, y: zone.y, z: zone.z, radius: zone.radius };
  if (procedure.kind === "star") geometry.feeds = starFeeds(procedure, approaches);
  return { ...geometry, points: points.map(({ order, ...point }) => point), requestedSpacing, spacing: used, length,
    legs: legs.map(legResponse), path };
}

/** The approaches a STAR feeds: same airfield, and the approach's first gate uses the STAR's last fix. */
export function starFeeds(star, approaches = []) {
  const last = star?.kind === "star" ? star.points?.at(-1)?.fixId : null;
  if (!last || !star.airfieldId) return [];
  return approaches.filter(approach => approach.airfieldId === star.airfieldId && approach.gates?.[0]?.fixId === last)
    .map(approach => ({ id: approach.id, name: approach.name }));
}

/** The STARs that feed an approach. */
export function feedingStars(approach, procedures = []) {
  if (!approach) return [];
  return procedures.filter(procedure => starFeeds(procedure, [approach]).length > 0);
}

/** The airfield that lists landing zone `zoneId`, other than `exceptId`. */
export function zoneOwner(zoneId, airfields = [], exceptId = null) {
  return airfields.find(airfield => airfield.id !== exceptId && airfield.landingZoneIds.includes(zoneId)) ?? null;
}

/** An airfield's SIDs and STARs and the approaches that name it. */
export function airfieldContents(airfieldId, { procedures = [], approaches = [] } = {}) {
  const own = procedures.filter(procedure => procedure.airfieldId === airfieldId);
  return { sids: own.filter(procedure => procedure.kind === "sid"), stars: own.filter(procedure => procedure.kind === "star"),
    approaches: approaches.filter(approach => approach.airfieldId === airfieldId) };
}

/** The middle of an airfield's landing zones, for centring the map on it, or null without any. */
export function airfieldCentre(airfield, zones = []) {
  const own = zones.filter(zone => airfield?.landingZoneIds.includes(zone.id));
  if (!own.length) return null;
  const mean = axis => own.reduce((sum, zone) => sum + zone[axis], 0) / own.length;
  return { x: mean("x"), y: mean("y"), z: mean("z") };
}

/**
 * What uses fix `fixId`: the server's reverse index when the fix list has it, otherwise the SIDs,
 * STARs and approaches in the browser's lists. Each user is `{kind, id, name}`.
 */
export function fixUsers(fixId, { fixes = null, procedures = [], approaches = [] } = {}) {
  const fix = fixIndex(fixes).get(fixId);
  if (fix) return fix.usedBy ?? [];
  const users = procedures.filter(procedure => procedure.points.some(point => point.fixId === fixId))
    .map(procedure => ({ kind: procedure.kind, id: procedure.id, name: procedure.name }));
  for (const approach of approaches) {
    if (approach.gates?.some(gate => gate.fixId === fixId)) users.push({ kind: "approach", id: approach.id, name: approach.name });
  }
  return users;
}

/** `North One (SID), Harbor Arrival (approach)`. */
export function describeUsers(users) {
  return users.map(user => `${user.name} (${kindNames[user.kind] ?? user.kind})`).join(", ");
}

/** An airfield's one-line description: its ident, zone count and procedure count. */
export function describeAirfield(airfield, { procedures = [] } = {}) {
  const zones = airfield.landingZoneIds.length;
  const own = procedures.filter(procedure => procedure.airfieldId === airfield.id);
  const counts = ["sid", "star"].map(kind => [kindNames[kind], own.filter(procedure => procedure.kind === kind).length])
    .filter(([, count]) => count > 0).map(([name, count]) => `${count} ${name}${count === 1 ? "" : "s"}`);
  return [airfield.ident, `${zones} zone${zones === 1 ? "" : "s"}`, ...counts].filter(Boolean).join(" · ");
}

/** Validation of an airfield draft: `[{field, message}]`, empty when the server would accept it. */
export function airfieldProblems(draft, { zones = [], airfields = [], id = null } = {}) {
  const problems = [];
  const name = (draft.name ?? "").trim();
  if (!name || codePoints(name) > airfieldNameLimit) problems.push({ field: "name", message: "Enter a name of up to 48 characters" });
  if (draft.ident && !identPattern.test(draft.ident)) {
    problems.push({ field: "ident", message: "Use 2 to 8 capital letters or digits for the ident, or leave it empty" });
  }
  const zoneIds = draft.landingZoneIds ?? [];
  if (zoneIds.length > airfieldZoneLimit) problems.push({ field: "landingZoneIds", message: "Choose up to 32 landing zones" });
  const known = new Map(zones.map(zone => [zone.id, zone]));
  for (const zoneId of new Set(zoneIds)) {
    const zone = known.get(zoneId);
    const owner = zoneOwner(zoneId, airfields, id);
    if (!zone) problems.push({ field: "landingZoneIds", message: "A chosen landing zone is no longer available" });
    else if (owner) problems.push({ field: "landingZoneIds", message: `${zone.name} already belongs to ${owner.name}` });
  }
  return problems;
}

/** The PUT body for an airfield draft in `dimension`. */
export function airfieldBody(draft, dimension, expectedRevision) {
  const body = { name: draft.name.trim(), dimension, landingZoneIds: [...new Set(draft.landingZoneIds ?? [])], expectedRevision };
  if (draft.ident) body.ident = draft.ident;
  return body;
}

function inWorld(value) {
  return finite(value) && Math.abs(value) <= worldLimit;
}

/**
 * Validation of a procedure draft against the server's rules. `draft.points` hold `fixId`, an
 * optional `leg` and constraints, and may carry `legError` from the editor when an arc couldn't
 * be built from its controls. Returns `[{point, field, message}]` with `point` the zero-based
 * point index or null for the whole procedure; empty when the server would accept it.
 */
export function procedureProblems(draft, { airfields = [], zones = [], fixes = null } = {}) {
  const problems = [];
  const add = (point, field, message) => problems.push({ point, field, message });
  const name = (draft.name ?? "").trim();
  if (!name || codePoints(name) > procedureNameLimit) add(null, "name", "Enter a name of up to 64 characters");
  const kind = draft.kind;
  if (kind !== "sid" && kind !== "star") {
    add(null, "kind", "Choose SID or STAR");
    return problems;
  }
  const airfield = airfields.find(candidate => candidate.id === draft.airfieldId) ?? null;
  if (!draft.airfieldId) add(null, "airfieldId", "Choose an airfield");
  else if (!airfield) add(null, "airfieldId", "The airfield is no longer available");
  let zone = null;
  if (kind === "sid") {
    zone = zones.find(candidate => candidate.id === draft.zoneId) ?? null;
    if (!draft.zoneId) add(null, "zoneId", "Choose the departure zone");
    else if (!zone) add(null, "zoneId", "The departure zone is no longer available");
    else if (airfield && !airfield.landingZoneIds.includes(zone.id)) {
      add(null, "zoneId", `Choose a departure zone that belongs to ${airfield.name}`);
    }
  }
  const points = draft.points ?? [];
  const [fewest, most] = pointLimits[kind];
  if (points.length < fewest || points.length > most) {
    add(null, "points", kind === "sid" ? "A SID needs 1 to 31 points" : "A STAR needs 2 to 32 points");
  }
  const index = fixIndex(fixes);
  // The route so far, with the zone centre first for a SID; null where a position is unknown.
  let previous = kind === "sid" && hasPosition(zone) ? { x: zone.x, y: zone.y, z: zone.z } : null;
  for (const [order, point] of points.entries()) {
    const fix = point.fixId ? index.get(point.fixId) : null;
    if (!point.fixId) add(order, "fixId", "Choose a fix");
    else if (!fix) add(order, "fixId", "This fix is no longer a saved waypoint in this dimension");
    const low = point.minAltitude, high = point.maxAltitude;
    if (low != null && !inWorld(low) || high != null && !inWorld(high)) add(order, "altitude", "Enter altitudes as block heights");
    else if (low != null && high != null && low > high) add(order, "altitude", "The minimum altitude must not be above the maximum");
    if (point.maxSpeed != null && !(finite(point.maxSpeed) && point.maxSpeed >= 0 && point.maxSpeed <= speedLimit)) {
      add(order, "maxSpeed", "Use a speed limit from 0 to 1,024 blocks per second, or leave it empty");
    }
    const position = fix ? { x: fix.x, y: nominalAltitude(fix.y, point), z: fix.z } : null;
    const first = order === 0 && kind === "star";
    if (first && point.leg?.type === "arc") add(order, "leg", pointTerms.first);
    if (position && previous) {
      const separation = Math.hypot(position.x - previous.x, position.z - previous.z);
      if (separation < minimumSeparation) {
        add(order, "fixId", order === 0 ? "This fix is less than 1 block from the departure zone's centre"
          : "This fix is less than 1 block from the previous point");
      } else if (!first && point.legError) add(order, "leg", point.legError);
      else if (!first) {
        try {
          legGeometry(order, previous, position, point.leg, pointTerms);
        } catch (error) {
          if (!(error instanceof LegError)) throw error;
          add(order, "leg", error.message);
        }
      }
    } else if (!first && point.legError) add(order, "leg", point.legError);
    previous = position;
  }
  return problems;
}

/** A problem as a sentence: `Point 2: Choose a fix`. */
export function describeProblem(problem) {
  return problem.point === null ? problem.message : `Point ${problem.point + 1}: ${problem.message}`;
}

/** The API form of a procedure point: its fix, an arc leg where it has one, and its constraints. */
export function pointBody(point, first = false) {
  const body = { fixId: point.fixId, ...optionalFields(point) };
  if (first) delete body.leg;
  return body;
}

/** The PUT body for a procedure draft in `dimension`. */
export function procedureBody(draft, dimension, expectedRevision) {
  const body = { name: draft.name.trim(), kind: draft.kind, airfieldId: draft.airfieldId, dimension,
    points: draft.points.map((point, index) => pointBody(point, draft.kind === "star" && index === 0)), expectedRevision };
  if (draft.kind === "sid" && draft.zoneId) body.zoneId = draft.zoneId;
  return body;
}

/** A route point's one-line description: its constraints, nominal altitude and distance along the route. */
export function describeRoutePoint(point) {
  const parts = point.zoneId ? ["Departure zone"] : constraintLabels(point);
  parts.push("Y " + blocks.format(point.nominalAltitude));
  if (point.distance > 0) parts.push(blocks.format(point.distance) + " b");
  if (point.leg?.type === "arc") parts.push(point.leg.turn === "left" ? "↶ arc" : "↷ arc");
  return parts.join(" · ");
}
