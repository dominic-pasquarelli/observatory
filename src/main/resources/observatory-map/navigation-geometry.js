/**
 * Approach geometry for the browser: leg shapes, the densified reference path, projections onto
 * a leg, and the helpers the approach editor uses to build arcs (docs/NAVIGATION.md#curved-legs).
 *
 * The leg and path calculations mirror the server's ApproachNavigation.leg() and geometry(), so
 * the 2D and 3D drawing, the approach tunnel and `/api/v1/approaches/{id}/geometry` describe the
 * same shape. Headings are compass degrees, clockwise from north: X is east and Z is south.
 * Everything here is pure and works on plain `{x, y, z}` gates with an optional `leg`.
 */

export const minimumArcRadius = 1;
export const maximumArcRadius = 4096;
/** Within this horizontal distance of an arc's centre, its track and cross-track are unavailable. */
export const arcCenterExclusion = 1;
export const defaultPathSpacing = 4;
export const minimumPathSpacing = .5;
export const maximumPathSpacing = 64;
export const maximumPathPoints = 4096;
const minimumHeadingLength = 1e-9;
const toDegrees = 180 / Math.PI;
const toRadians = Math.PI / 180;
const blockFormat = new Intl.NumberFormat("en-US", { maximumFractionDigits: 1 });

/**
 * The words leg errors use for the points they join. Approaches have gates; SIDs and STARs pass
 * their own terms (procedures.js), so the same rules read naturally in each editor.
 */
export const gateTerms = Object.freeze({
  previous: "the previous gate", current: "this gate", both: "Both gates", between: "between its gates",
  first: "The first gate has no incoming leg", repeated: "Consecutive gates must be at different positions",
  join: "these gates", zone: "Choose this approach's landing zone to centre the arc on it"
});

/** A gate's leg that can't be built, with the zero-based gate it reaches and a reason for people. */
export class LegError extends Error {
  constructor(gate, message) {
    super(message);
    this.name = "LegError";
    this.gate = gate;
  }
}

/** `degrees` in the range from 0 up to 360, as the server normalizes headings. */
export function normalizeHeading(degrees) {
  const angle = degrees % 360;
  if (angle === 0) return 0;
  const positive = angle < 0 ? angle + 360 : angle;
  return positive === 360 ? 0 : positive;
}

/** The compass direction of the horizontal vector `x`, `z`. */
export function compass(x, z) {
  return normalizeHeading(Math.atan2(x, -z) * toDegrees);
}

/** The compass course from `a` to `b`, or null when they share a horizontal position. */
export function courseBetween(a, b) {
  const dx = b.x - a.x, dz = b.z - a.z;
  return Math.hypot(dx, dz) < minimumHeadingLength ? null : compass(dx, dz);
}

/** The largest difference allowed between an arc's two radii, measured from the previous gate's radius. */
export function arcRadiusTolerance(startRadius) {
  return Math.max(.5, .01 * startRadius);
}

function isArc(leg) {
  return leg?.type === "arc";
}

function radiusText(value) {
  return blockFormat.format(value) + " blocks";
}

/**
 * The exact parameters of the leg from `start` to `end`, as the server computes them. A missing or
 * straight `leg` is straight. Throws a LegError with a readable reason, worded with `terms`, for an
 * arc the server would reject.
 */
export function legGeometry(gate, start, end, leg, terms = gateTerms) {
  if (!isArc(leg)) {
    const course = courseBetween(start, end);
    return { gate, type: "straight", start, end, length: Math.hypot(end.x - start.x, end.z - start.z),
      startCourseDegrees: course, endCourseDegrees: course };
  }
  const { turn, centerX, centerZ } = leg;
  if (turn !== "left" && turn !== "right") throw new LegError(gate, "Choose whether the arc turns left or right");
  if (!Number.isFinite(centerX) || !Number.isFinite(centerZ)) throw new LegError(gate, "Enter the arc's centre");
  const startRadius = Math.hypot(start.x - centerX, start.z - centerZ);
  const endRadius = Math.hypot(end.x - centerX, end.z - centerZ);
  for (const [radius, where] of [[startRadius, terms.previous], [endRadius, terms.current]]) {
    if (!(radius >= minimumArcRadius && radius <= maximumArcRadius)) {
      throw new LegError(gate, `The arc's radius at ${where} is ${radiusText(radius)}. It must be 1 to 4,096 blocks`);
    }
  }
  if (Math.abs(startRadius - endRadius) > arcRadiusTolerance(startRadius)) {
    throw new LegError(gate, `${terms.both} must be the same distance from the arc's centre. They are ${
      radiusText(startRadius)} and ${radiusText(endRadius)}`);
  }
  const radius = (startRadius + endRadius) / 2;
  const startBearing = compass(start.x - centerX, start.z - centerZ);
  const endBearing = compass(end.x - centerX, end.z - centerZ);
  const right = turn === "right";
  const sweep = normalizeHeading(right ? endBearing - startBearing : startBearing - endBearing);
  if (!(sweep > 0 && sweep < 360)) throw new LegError(gate, `The arc must turn ${terms.between}`);
  const quarter = right ? 90 : -90;
  return { gate, type: "arc", start, end, length: radius * sweep * toRadians,
    startCourseDegrees: normalizeHeading(startBearing + quarter), endCourseDegrees: normalizeHeading(endBearing + quarter),
    turn, centerX, centerZ, radius, startBearingDegrees: startBearing, sweepDegrees: sweep };
}

/** Every leg of an ordered gate list; element `i` reaches gate `i + 1`. Throws a LegError. */
export function routeLegs(gates, terms = gateTerms) {
  if (gates[0]?.leg && isArc(gates[0].leg)) throw new LegError(0, terms.first);
  const legs = [];
  for (let index = 1; index < gates.length; index++) {
    const from = gates[index - 1], to = gates[index];
    if (from.x === to.x && from.y === to.y && from.z === to.z) {
      throw new LegError(index, terms.repeated);
    }
    legs.push(legGeometry(index, from, to, to.leg, terms));
  }
  return legs;
}

/**
 * Each leg of a route, or for a leg that can't be built, a straight stand-in marked `invalid`
 * with its `error`. Lets an editor keep drawing a route while one of its arcs is incomplete.
 */
export function tolerantLegs(gates, terms = gateTerms) {
  const legs = [];
  for (let index = 1; index < gates.length; index++) {
    const from = gates[index - 1], to = gates[index];
    try {
      legs.push(legGeometry(index, from, to, to.leg, terms));
    } catch (error) {
      if (!(error instanceof LegError)) throw error;
      legs.push({ ...legGeometry(index, from, to, null), invalid: true, error: error.message });
    }
  }
  return legs;
}

function bearingAt(leg, progress) {
  return normalizeHeading(leg.turn === "right" ? leg.startBearingDegrees + progress : leg.startBearingDegrees - progress);
}

function trackAtProgress(leg, progress) {
  return normalizeHeading(bearingAt(leg, progress) + (leg.turn === "right" ? 90 : -90));
}

function clamp(value, minimum, maximum) {
  return Math.min(maximum, Math.max(minimum, value));
}

/** The point at a fraction of a leg's horizontal length, with altitude varying linearly. */
export function pointAt(leg, fraction) {
  const f = clamp(fraction, 0, 1);
  if (f === 0) return { x: leg.start.x, y: leg.start.y, z: leg.start.z };
  if (f === 1) return { x: leg.end.x, y: leg.end.y, z: leg.end.z };
  const y = leg.start.y + f * (leg.end.y - leg.start.y);
  if (leg.type !== "arc") {
    return { x: leg.start.x + f * (leg.end.x - leg.start.x), y, z: leg.start.z + f * (leg.end.z - leg.start.z) };
  }
  const bearing = bearingAt(leg, f * leg.sweepDegrees) * toRadians;
  return { x: leg.centerX + leg.radius * Math.sin(bearing), y, z: leg.centerZ - leg.radius * Math.cos(bearing) };
}

/** The compass direction of travel at a fraction of a leg, or null for a vertical-only leg. */
export function courseAt(leg, fraction) {
  if (leg.type !== "arc") return leg.startCourseDegrees;
  return trackAtProgress(leg, clamp(fraction, 0, 1) * leg.sweepDegrees);
}

/** Degrees turned from an arc's start at a horizontal position's projection, clamped to the nearer end. */
export function arcProgress(leg, x, z) {
  const dx = x - leg.centerX, dz = z - leg.centerZ;
  if (Math.hypot(dx, dz) < minimumHeadingLength) return 0;
  const bearing = compass(dx, dz);
  const turned = normalizeHeading(leg.turn === "right" ? bearing - leg.startBearingDegrees : leg.startBearingDegrees - bearing);
  if (turned <= leg.sweepDegrees) return turned;
  return turned - leg.sweepDegrees <= 360 - turned ? leg.sweepDegrees : 0;
}

/**
 * Projects a horizontal position onto a leg as guidance does: the clamped `fraction` of the leg,
 * the `desiredTrack` there, `crossTrack` (positive right of track) and `alongTrackRemaining`.
 * Track and cross-track are null within one block of an arc's centre or on a vertical-only leg.
 */
export function projectOntoLeg(leg, x, z) {
  if (leg.type === "arc") {
    const fromCenter = Math.hypot(x - leg.centerX, z - leg.centerZ);
    const progress = arcProgress(leg, x, z);
    const centred = fromCenter < arcCenterExclusion;
    return { fraction: progress / leg.sweepDegrees,
      crossTrack: centred ? null : leg.turn === "right" ? leg.radius - fromCenter : fromCenter - leg.radius,
      desiredTrack: centred ? null : trackAtProgress(leg, progress),
      alongTrackRemaining: leg.radius * (leg.sweepDegrees - progress) * toRadians };
  }
  let fraction = 1;
  if (leg.length >= minimumHeadingLength) {
    const projection = (x - leg.start.x) * ((leg.end.x - leg.start.x) / leg.length)
      + (z - leg.start.z) * ((leg.end.z - leg.start.z) / leg.length);
    fraction = clamp(projection / leg.length, 0, 1);
  }
  const course = leg.startCourseDegrees;
  let crossTrack = null;
  if (course !== null) {
    const radians = course * toRadians;
    crossTrack = (x - leg.end.x) * Math.cos(radians) + (z - leg.end.z) * Math.sin(radians);
  }
  return { fraction, crossTrack, desiredTrack: course, alongTrackRemaining: leg.length * (1 - fraction) };
}

/**
 * The route's densified reference path, as `/api/v1/approaches/{id}/geometry` returns it: points
 * evenly spaced along each leg, each gate once, with cumulative horizontal `distance`,
 * `courseDegrees` and the gate its `leg` reaches. Spacing coarsens to stay within 4,096 points.
 */
export function routePath(legs, spacing = defaultPathSpacing) {
  if (!legs.length) return { spacing, length: 0, path: [] };
  const total = legs.reduce((sum, leg) => sum + leg.length, 0);
  const used = Math.max(spacing, total / (maximumPathPoints - 1 - legs.length));
  const first = legs[0];
  const path = [{ x: first.start.x, y: first.start.y, z: first.start.z, distance: 0,
    courseDegrees: first.startCourseDegrees, leg: first.gate }];
  let travelled = 0;
  for (const leg of legs) {
    const segments = Math.max(1, Math.ceil(leg.length / used));
    for (let step = 1; step <= segments; step++) {
      const fraction = step / segments;
      path.push({ ...pointAt(leg, fraction), distance: travelled + leg.length * fraction,
        courseDegrees: courseAt(leg, fraction), leg: leg.gate });
    }
    travelled += leg.length;
  }
  return { spacing: used, length: travelled, path };
}

/**
 * Points for drawing a leg as a smooth line: the two ends of a straight leg, or an arc in steps of
 * at most two degrees and `maximumChord` blocks.
 */
export function legDrawPoints(leg, maximumChord = 16) {
  if (leg.type !== "arc") return [leg.start, leg.end];
  const segments = Math.min(1440, Math.max(1, Math.ceil(leg.sweepDegrees / 2), Math.ceil(leg.length / maximumChord)));
  const points = [];
  for (let step = 0; step <= segments; step++) points.push(pointAt(leg, step / segments));
  return points;
}

/** Points around a horizontal circle at height `y`, closed (the first point repeats at the end). */
export function circlePoints(x, y, z, radius, segments = 64) {
  const points = [];
  for (let step = 0; step <= segments; step++) {
    const angle = step / segments * Math.PI * 2;
    points.push({ x: x + radius * Math.sin(angle), y, z: z - radius * Math.cos(angle) });
  }
  return points;
}

/**
 * The centre of an arc of `radius` from `start` to `end`, turning `turn` ("left" or "right").
 * The minor arc (180° or less) is chosen unless `major`. Returns null when the radius is shorter
 * than half the distance between the gates or the gates share a horizontal position.
 */
export function arcCenterFromRadius(start, end, radius, turn, major = false) {
  const dx = end.x - start.x, dz = end.z - start.z;
  const chord = Math.hypot(dx, dz);
  if (!(chord >= minimumHeadingLength) || !(radius > 0)) return null;
  const half = chord / 2;
  if (radius < half * (1 - 1e-12)) return null;
  const offset = Math.sqrt(Math.max(0, radius * radius - half * half));
  // Turning right keeps the centre on the right of travel; a major arc puts it across the chord.
  const side = (turn === "right") !== major ? 1 : -1;
  return { centerX: start.x + dx / 2 + side * offset * (-dz / chord), centerZ: start.z + dz / 2 + side * offset * (dx / chord) };
}

/** The shortest radius an arc between two gates can have: half their horizontal distance. */
export function minimumRadiusBetween(start, end) {
  return Math.max(minimumArcRadius, Math.hypot(end.x - start.x, end.z - start.z) / 2);
}

/**
 * Moves `point` along the ray from the centre so it is as far from the centre as `previous`, which
 * keeps an arc around that centre within the server's radius tolerance. Returns null when either
 * point is at the centre.
 */
export function snapToCircle(centerX, centerZ, previous, point) {
  const radius = Math.hypot(previous.x - centerX, previous.z - centerZ);
  const dx = point.x - centerX, dz = point.z - centerZ;
  const distance = Math.hypot(dx, dz);
  if (radius < minimumHeadingLength || distance < minimumHeadingLength) return null;
  return { x: centerX + dx * radius / distance, y: point.y, z: centerZ + dz * radius / distance };
}

/** Cumulative horizontal distance at the start of each leg, plus the total at the end. */
export function legStarts(legs) {
  const starts = [0];
  for (const leg of legs) starts.push(starts.at(-1) + leg.length);
  return starts;
}

/**
 * Samples a route by distance from gate 0. Returns `at(distance)`, giving the point, its course,
 * the gate its leg reaches and the fraction of that leg, and the route's `length`.
 */
export function routeSampler(legs) {
  const starts = legStarts(legs);
  const length = starts.at(-1);
  return {
    length,
    starts,
    at(distance) {
      if (!legs.length) return null;
      const target = clamp(distance, 0, length);
      let index = 0;
      while (index < legs.length - 1 && starts[index + 1] < target) index++;
      const leg = legs[index];
      const fraction = leg.length > 0 ? (target - starts[index]) / leg.length : 1;
      return { ...pointAt(leg, fraction), courseDegrees: courseAt(leg, fraction), leg: leg.gate, index, fraction,
        distance: target };
    }
  };
}

/**
 * Corridor frames for the approach tunnel: from `startDistance` along the route, at most
 * `maximumFrames` frames `step` blocks apart plus each gate on the way. Each frame carries the
 * gate tolerances interpolated along its leg as `halfWidth` (horizontal) and `halfHeight`
 * (vertical). The interpolation is a visual aid; gates themselves define the tolerances.
 */
export function tunnelFrames(gates, legs, startDistance, { step = 16, maximumDistance = 640, maximumFrames = 48 } = {}) {
  const sampler = routeSampler(legs);
  if (!legs.length) return [];
  const end = Math.min(sampler.length, startDistance + maximumDistance);
  const steps = [];
  for (let distance = Math.max(0, startDistance); distance < end && steps.length < maximumFrames; distance += step) {
    steps.push(distance);
  }
  // Gates ahead are frames of their own and replace a step frame that would nearly coincide.
  const gatesAhead = sampler.starts.slice(1).filter(distance => distance > startDistance && distance <= end);
  const distances = [...steps.filter(distance => !gatesAhead.some(gate => Math.abs(gate - distance) < step / 4)), ...gatesAhead]
    .sort((a, b) => a - b);
  const frames = [];
  for (const distance of distances) {
    const sample = sampler.at(distance);
    const from = gates[sample.index], to = gates[sample.index + 1];
    const mix = (a, b) => {
      const first = Number.isFinite(a) ? a : b;
      const last = Number.isFinite(b) ? b : first;
      return first + sample.fraction * (last - first);
    };
    frames.push({ ...sample, halfWidth: mix(from?.horizontalTolerance, to?.horizontalTolerance),
      halfHeight: mix(from?.verticalTolerance, to?.verticalTolerance) });
  }
  return frames;
}

/** The distance along the route of a horizontal position's projection onto the leg reaching gate `gateIndex`. */
export function distanceAlongRoute(legs, gateIndex, x, z) {
  const starts = legStarts(legs);
  if (gateIndex <= 0 || !legs[gateIndex - 1]) return 0;
  const leg = legs[gateIndex - 1];
  return starts[gateIndex - 1] + projectOntoLeg(leg, x, z).fraction * leg.length;
}
