/**
 * Direct editing on the map (docs/NAVIGATION.md#edit-on-the-map): the rules behind dragging and
 * nudging a selected waypoint, approach gate, landing zone or obstruction, without the DOM.
 * map-editor.js applies them to the map, the Navigation drawer and the server.
 *
 * Geometry comes in four shapes, as plain objects:
 *   point     { x, y, z }                           waypoints, approach gates and a new fix
 *   zone      { x, y, z, radius }                   a landing zone; Y is its touchdown surface
 *   cylinder  { x, z, radius, minY, maxY }          a cylinder obstruction
 *   box       { minX, maxX, minZ, maxZ, minY, maxY } a box obstruction
 * Handles have a role: "move" (horizontal), "vertical" (the whole item up or down), "radius",
 * "corner" (a box corner) and "ceiling" (an obstruction's maxY).
 *
 * Coordinates snap to whole blocks, or to 0.1 block when snapping is off (Alt). A point that
 * starts or ends an arc leg slides along that arc's circle instead, at 0.001 block, so the arc
 * stays buildable; two different circles leave it vertical only. The server stays authoritative.
 */
import { courseBetween } from "./navigation-geometry.js";
import { kindNames } from "./procedures.js";

export const blockStep = 1;
export const freeStep = .1;
export const arcStep = .001;
/** Consecutive key nudges are saved together once the keys are idle this long. */
export const nudgeIdleMillis = 500;
/** Handle hit radii in CSS pixels by pointer type: larger for fingers. */
export const handleRadii = Object.freeze({ mouse: 12, pen: 16, touch: 22 });
/** Tap radii for selecting an item, by pointer type. */
export const tapRadii = Object.freeze({ mouse: 11, pen: 14, touch: 20 });
/** Screen distance, in CSS pixels, of a vertical grip from its point. */
export const gripOffset = 30;
/** Below this many screen pixels per block of height, a view has no usable vertical direction. */
const minimumVerticalPixels = .2;
const sameCentre = 1e-6;
const radiusLimits = Object.freeze({ zone: [.5, 1024], cylinder: [.5, 4096] });
const worldLimit = 30_000_000;
const readout = new Intl.NumberFormat("en-US", { maximumFractionDigits: 3, useGrouping: false });
const blocks = new Intl.NumberFormat("en-US", { maximumFractionDigits: 1, useGrouping: false });

/** `value` rounded to a multiple of `step` (1, 0.1 or 0.001), without a negative zero. */
export function roundTo(value, step) {
  const factor = Math.round(1 / step);
  return Math.round(value * factor) / factor + 0;
}

/** A coordinate snapped to whole blocks, or to 0.1 block when `free`. */
export function snap(value, free = false) {
  return roundTo(value, free ? freeStep : blockStep);
}

/** A radius snapped like a coordinate and kept within the shape's limits. */
export function snapRadius(value, free, shape) {
  const [minimum, maximum] = radiusLimits[shape] ?? radiusLimits.zone;
  const snapped = snap(value, free);
  return Math.min(maximum, Math.max(free ? minimum : Math.ceil(minimum), snapped));
}

/** The hit radius for a handle or a tap with this pointer type. */
export function hitRadius(pointerType, radii = handleRadii) {
  return radii[pointerType] ?? radii.mouse;
}

/** The handle nearest viewport `point` within `radius` pixels, or null. Handles carry their screen `x` and `y`. */
export function hitHandle(handles, point, radius) {
  let closest = null, best = radius * radius;
  for (const handle of handles) {
    if (!Number.isFinite(handle.x) || !Number.isFinite(handle.y)) continue;
    const distance = (handle.x - point.x) ** 2 + (handle.y - point.y) ** 2;
    if (distance <= best) {
      closest = handle;
      best = distance;
    }
  }
  return closest;
}

/**
 * The screen motion, in viewport pixels, of one block along each world axis at `point`, through
 * `project`. The projection is affine, so these hold anywhere in the view.
 */
export function axisVectors(project, point) {
  const origin = project(point);
  const along = (dx, dy, dz) => {
    const moved = project({ x: point.x + dx, y: point.y + dy, z: point.z + dz });
    return origin && moved ? { dx: moved.x - origin.x, dy: moved.y - origin.y } : { dx: 0, dy: 0 };
  };
  return { x: along(1, 0, 0), y: along(0, 1, 0), z: along(0, 0, 1) };
}

const keyDirections = Object.freeze({ ArrowRight: [1, 0], ArrowLeft: [-1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] });

/**
 * The world axis and direction an arrow key nudges along: whichever of ±X and ±Z moves closest to
 * the key's direction on screen, so the keys follow a rotated 3D camera. Null for other keys.
 */
export function nudgeAxis(vectors, key) {
  const direction = keyDirections[key];
  if (!direction) return null;
  let best = null;
  for (const axis of ["x", "z"]) {
    const { dx, dy } = vectors[axis];
    const length = Math.hypot(dx, dy);
    if (!(length > 1e-9)) continue;
    for (const sign of [1, -1]) {
      const score = sign * (dx * direction[0] + dy * direction[1]) / length;
      if (!best || score > best.score + 1e-9) best = { axis, sign, score };
    }
  }
  return best && { axis: best.axis, sign: best.sign };
}

/** Whether the view shows height: a vertical grip needs a usable screen direction for +Y. */
export function showsHeight(vertical) {
  return Math.hypot(vertical.dx, vertical.dy) >= minimumVerticalPixels;
}

/** Blocks per pixel for Shift+drag where the view doesn't show height, such as the overhead map. */
export function heightRate(scale) {
  return Math.min(2, Math.max(1 / 16, 1 / scale));
}

/**
 * Blocks of height for a screen drag of `delta` pixels: along the view's own vertical direction
 * when it shows height, otherwise up the screen at `fallback` blocks per pixel.
 */
export function verticalBlocks(delta, vertical, fallback) {
  const length = vertical.dx * vertical.dx + vertical.dy * vertical.dy;
  if (Math.sqrt(length) >= minimumVerticalPixels) return (delta.x * vertical.dx + delta.y * vertical.dy) / length;
  return -delta.y * fallback;
}

/** Height above the ground at the same X and Z, or null when the ground isn't known. */
export function aboveGround(y, ground) {
  return Number.isFinite(y) && Number.isFinite(ground) ? y - ground : null;
}

/** `6 b above ground`, `2 b below ground`, `on the ground` or `ground unknown`. */
export function describeHeight(y, ground) {
  const height = aboveGround(y, ground);
  if (height === null) return "ground unknown";
  const rounded = roundTo(height, freeStep);
  if (rounded === 0) return "on the ground";
  return `${blocks.format(Math.abs(rounded))} b ${rounded > 0 ? "above" : "below"} ground`;
}

/** A coordinate for the readouts: up to three decimals, so free and arc positions show exactly. */
export function formatCoordinate(value) {
  return Number.isFinite(value) ? readout.format(value + 0) : "—";
}

/** The cursor readout: X and Z under the pointer and the ground there. */
export function cursorText(position, ground) {
  if (!position) return "";
  const where = `X ${formatCoordinate(roundTo(position.x, freeStep))}  Z ${formatCoordinate(roundTo(position.z, freeStep))}`;
  return where + " · " + (Number.isFinite(ground) ? "ground Y " + formatCoordinate(ground) : "ground unknown");
}

/** Compass course and horizontal distance from `previous` to `point`, or null. */
export function legFrom(previous, point) {
  if (!previous || !point) return null;
  const distance = Math.hypot(point.x - previous.x, point.z - previous.z);
  const course = courseBetween(previous, point);
  return { course, distance, name: previous.name ?? "" };
}

/** `090° 20 b from Entry`. */
export function describeLeg(leg) {
  if (!leg) return "";
  const course = leg.course === null ? "" : String(Math.round(leg.course) % 360).padStart(3, "0") + "° ";
  return `${course}${blocks.format(leg.distance)} b from ${leg.name || "the previous point"}`;
}

/** The horizontal point a handle moves: a box's minimum corner, otherwise its centre. */
export function referenceOf(shape, geometry) {
  if (shape === "box") return { x: geometry.minX, y: geometry.maxY, z: geometry.minZ };
  if (shape === "cylinder") return { x: geometry.x, y: geometry.maxY, z: geometry.z };
  return { x: geometry.x, y: geometry.y, z: geometry.z };
}

/** The point where a shape's centre handle is drawn: on its ceiling for an obstruction. */
export function centreOf(shape, geometry) {
  if (shape === "box") return { x: (geometry.minX + geometry.maxX) / 2, y: geometry.maxY, z: (geometry.minZ + geometry.maxZ) / 2 };
  return referenceOf(shape, geometry);
}

/** Moves a shape so its reference point is at `x`, `z`, keeping its size and height. */
export function translate(shape, geometry, x, z) {
  if (shape === "box") {
    return { ...geometry, minX: x, maxX: x + geometry.maxX - geometry.minX, minZ: z, maxZ: z + geometry.maxZ - geometry.minZ };
  }
  return { ...geometry, x, z };
}

/** The shape's height: Y for points and zones, its floor for an obstruction. */
export function heightOf(shape, geometry) {
  return shape === "cylinder" || shape === "box" ? geometry.minY : geometry.y;
}

/** Moves a shape so its height (see heightOf) is `y`; an obstruction keeps its floor-to-ceiling span. */
export function lift(shape, geometry, y) {
  if (shape === "cylinder" || shape === "box") return { ...geometry, minY: y, maxY: y + geometry.maxY - geometry.minY };
  return { ...geometry, y };
}

/** The four corners of a box, at its ceiling, named by the bounds they sit on. */
export function boxCorners(geometry) {
  return [["minX", "minZ"], ["maxX", "minZ"], ["maxX", "maxZ"], ["minX", "maxZ"]]
    .map(([xKey, zKey]) => ({ corner: xKey + "/" + zKey, x: geometry[xKey], y: geometry.maxY, z: geometry[zKey] }));
}

/** A box with corner `corner` (from boxCorners) at `x`, `z` and the opposite corner where it was. */
export function moveCorner(geometry, corner, x, z) {
  const [xKey, zKey] = corner.split("/");
  const oppositeX = geometry[xKey === "minX" ? "maxX" : "minX"], oppositeZ = geometry[zKey === "minZ" ? "maxZ" : "minZ"];
  return { ...geometry, minX: Math.min(x, oppositeX), maxX: Math.max(x, oppositeX), minZ: Math.min(z, oppositeZ),
    maxZ: Math.max(z, oppositeZ) };
}

/** Whether two geometries are the same, to the arc precision. */
export function sameGeometry(a, b) {
  if (!a || !b) return a === b;
  const keys = new Set([...Object.keys(a), ...Object.keys(b)]);
  for (const key of keys) {
    const left = a[key], right = b[key];
    if (typeof left === "number" && typeof right === "number") {
      if (Math.abs(left - right) > arcStep / 2) return false;
    } else if (left !== right) return false;
  }
  return true;
}

/** Whether every coordinate of a geometry is a finite world coordinate. */
export function validGeometry(geometry) {
  return !!geometry && Object.values(geometry).every(value => Number.isFinite(value) && Math.abs(value) <= worldLimit);
}

function arcCircle(leg, x, z, route) {
  if (leg?.type !== "arc" || !Number.isFinite(leg.centerX) || !Number.isFinite(leg.centerZ)) return null;
  const radius = Math.hypot(x - leg.centerX, z - leg.centerZ);
  return radius > 1e-9 ? { centerX: leg.centerX, centerZ: leg.centerZ, radius, route } : null;
}

/** The arc leg a gate in the approach editor keeps around a fixed centre: a zone or explicit centre, not one built from a radius. */
function fixedArc(gate) {
  if (!gate?.legDraft) return gate?.leg;
  return gate.legDraft.shape !== "straight" && gate.legDraft.centre !== "radius" ? gate.leg : null;
}

/**
 * The arc circles that hold a point in place horizontally: every arc leg that starts or ends at
 * it, with the radius it has now. `subject` is one of:
 *   { kind: "fix", id, x, z }               a saved waypoint, in every SID, STAR and approach that uses it
 *   { kind: "zone", id, x, z }              a landing zone, where a SID's first arc leg starts
 *   { kind: "gate", gates, index, name }    gate `index` of an approach's gates (saved, or the editor's
 *                                           drafts, whose arcs built from a radius follow the gates)
 * Each circle is `{centerX, centerZ, radius, route}` with `route` naming the route for people.
 */
export function arcCircles(subject, { procedures = [], approaches = [] } = {}) {
  const circles = [];
  const add = circle => circle && circles.push(circle);
  const routeName = (kind, name) => `${name} (${kindNames[kind] ?? kind})`;
  if (subject.kind === "gate") {
    const { gates, index } = subject;
    const gate = gates[index];
    if (!gate) return circles;
    const name = routeName("approach", subject.name ?? "this approach");
    if (index > 0) add(arcCircle(fixedArc(gate), gate.x, gate.z, name));
    if (index + 1 < gates.length) add(arcCircle(fixedArc(gates[index + 1]), gate.x, gate.z, name));
    return circles;
  }
  const { x, z } = subject;
  for (const procedure of procedures) {
    const name = routeName(procedure.kind, procedure.name);
    const points = procedure.points ?? [];
    if (subject.kind === "zone") {
      if (procedure.kind === "sid" && procedure.zoneId === subject.id) add(arcCircle(points[0]?.leg, x, z, name));
      continue;
    }
    for (const [index, point] of points.entries()) {
      if (point.fixId !== subject.id) continue;
      // A STAR's first point has no incoming leg; a SID's first leg starts at its zone.
      if (!(procedure.kind === "star" && index === 0)) add(arcCircle(point.leg, x, z, name));
      add(arcCircle(points[index + 1]?.leg, x, z, name));
    }
  }
  if (subject.kind === "fix") {
    for (const approach of approaches) {
      const name = routeName("approach", approach.name);
      for (const [index, gate] of (approach.gates ?? []).entries()) {
        if (gate.fixId !== subject.id) continue;
        if (index > 0) add(arcCircle(gate.leg, x, z, name));
        add(arcCircle(approach.gates[index + 1]?.leg, x, z, name));
      }
    }
  }
  return circles;
}

/**
 * How arcs limit a point's horizontal movement: `{type: "free"}`, `{type: "circle", circle,
 * routes}` to slide along one circle, or `{type: "locked", routes, reason}` when circles around
 * different centres meet there.
 */
export function circleConstraint(circles) {
  const distinct = [];
  for (const circle of circles) {
    if (!distinct.some(other => Math.abs(other.centerX - circle.centerX) < sameCentre && Math.abs(other.centerZ - circle.centerZ) < sameCentre)) {
      distinct.push(circle);
    }
  }
  const routes = [...new Set(circles.map(circle => circle.route))];
  if (!distinct.length) return { type: "free", routes };
  if (distinct.length === 1) return { type: "circle", circle: distinct[0], routes };
  return { type: "locked", routes, reason: `Up and down only: it starts or ends arcs around ${distinct.length} different centres (${
    routes.join(", ")}). Change one of those arcs to move it sideways.` };
}

/** The point on `circle` nearest `x`, `z`, at 0.001 block; null at the centre. */
export function slideOnCircle(circle, x, z) {
  const dx = x - circle.centerX, dz = z - circle.centerZ;
  const distance = Math.hypot(dx, dz);
  if (!(distance > 1e-9)) return null;
  return { x: roundTo(circle.centerX + dx * circle.radius / distance, arcStep),
    z: roundTo(circle.centerZ + dz * circle.radius / distance, arcStep) };
}

/** A horizontal target for a point under `constraint`, snapped as the rules say, or null when it can't move. */
export function constrainMove(constraint, x, z, free = false) {
  if (constraint?.type === "locked") return null;
  if (constraint?.type === "circle") return slideOnCircle(constraint.circle, x, z);
  return { x: snap(x, free), z: snap(z, free) };
}

/**
 * The geometry after a drag. `drag` holds what was fixed when it began:
 *   shape, role, start (the geometry), corner (for "corner")
 *   reference: the start's handle point, and grab: the world point under the pointer then, on
 *     the handle's horizontal plane
 *   constraint: arc limits for "move" (circleConstraint)
 *   vertical: the screen vector of one block up (axisVectors().y) and fallback: blocks per pixel
 *   groundAt(x, z): ground height or null; a landing zone's surface follows it
 * `pointer` is the world point now under the pointer on that plane, `delta` the screen motion since
 * the drag began, and `free` whether snapping is off.
 */
export function dragGeometry(drag, pointer, delta, free = false) {
  const { shape, role, start } = drag;
  if (role === "vertical" || role === "ceiling") {
    const rise = verticalBlocks(delta, drag.vertical, drag.fallback);
    if (role === "ceiling") return { ...start, maxY: Math.max(start.minY, snap(start.maxY + rise, free)) };
    return lift(shape, start, snap(heightOf(shape, start) + rise, free));
  }
  if (!pointer) return start;
  const dx = pointer.x - drag.grab.x, dz = pointer.z - drag.grab.z;
  if (role === "radius") {
    const centre = referenceOf(shape, start);
    const offset = start.radius - Math.hypot(drag.grab.x - centre.x, drag.grab.z - centre.z);
    return { ...start, radius: snapRadius(Math.hypot(pointer.x - centre.x, pointer.z - centre.z) + offset, free, shape) };
  }
  if (role === "corner") {
    const [xKey, zKey] = drag.corner.split("/");
    return moveCorner(start, drag.corner, snap(start[xKey] + dx, free), snap(start[zKey] + dz, free));
  }
  const reference = referenceOf(shape, start);
  const target = constrainMove(drag.constraint, reference.x + dx, reference.z + dz, free);
  if (!target) return start;
  return followGround(shape, translate(shape, start, target.x, target.z), start, drag.groundAt);
}

/** A landing zone's touchdown surface follows the ground under its centre, and keeps its Y where the ground isn't known. */
export function followGround(shape, geometry, start, groundAt) {
  if (shape !== "zone" || !groundAt) return geometry;
  const ground = groundAt(geometry.x, geometry.z);
  return { ...geometry, y: Number.isFinite(ground) ? ground : start.y };
}

/**
 * The geometry after one key nudge: `axis` "x" or "z" with `sign` and `step` blocks for the arrow
 * keys, or `axis` "y" for Page Up and Page Down. Horizontal nudges follow `constraint`; a locked
 * point returns null.
 */
export function nudgeGeometry(shape, geometry, { axis, sign, step }, { constraint = null, groundAt = null } = {}) {
  if (axis === "y") return lift(shape, geometry, snap(heightOf(shape, geometry) + sign * step));
  const reference = referenceOf(shape, geometry);
  const moved = { x: reference.x, z: reference.z };
  moved[axis] += sign * step;
  let target;
  if (constraint?.type === "locked") return null;
  if (constraint?.type === "circle") target = slideOnCircle(constraint.circle, moved.x, moved.z);
  else target = { x: axis === "x" ? snap(moved.x) : reference.x, z: axis === "z" ? snap(moved.z) : reference.z };
  if (!target) return null;
  return followGround(shape, translate(shape, geometry, target.x, target.z), geometry, groundAt);
}

/**
 * The readout during a drag or nudge. `values` holds `shape`, `role`, `geometry`, `ground` (at the
 * item's centre, or null), `leg` (legFrom() to the previous route point), `free`, `constraint` and
 * `note` (for example which fix a gate moves).
 */
export function editReadout({ shape, role, geometry, ground = null, leg = null, free = false, constraint = null, note = "" }) {
  const parts = [];
  if (note) parts.push(note);
  if (shape === "cylinder" || shape === "box") {
    const centre = centreOf(shape, geometry);
    if (role === "corner" || shape === "box" && role === "move") {
      parts.push(`X ${formatCoordinate(geometry.minX)}…${formatCoordinate(geometry.maxX)}  Z ${formatCoordinate(geometry.minZ)}…${
        formatCoordinate(geometry.maxZ)}`);
    } else parts.push(`X ${formatCoordinate(centre.x)}  Z ${formatCoordinate(centre.z)}`);
    if (shape === "cylinder") parts.push(`Radius ${formatCoordinate(geometry.radius)} b`);
    parts.push(`Floor Y ${formatCoordinate(geometry.minY)} (${describeHeight(geometry.minY, ground)})`);
    parts.push(`Ceiling Y ${formatCoordinate(geometry.maxY)} (${describeHeight(geometry.maxY, ground)})`);
  } else {
    parts.push(`X ${formatCoordinate(geometry.x)}  Y ${formatCoordinate(geometry.y)}  Z ${formatCoordinate(geometry.z)}`);
    parts.push(describeHeight(geometry.y, ground));
    if (shape === "zone") parts.push(`Radius ${formatCoordinate(geometry.radius)} b`);
    if (leg) parts.push(describeLeg(leg));
  }
  if (constraint?.type === "circle" && role === "move") parts.push("On the arc's circle");
  else if (constraint?.type === "locked" && role === "move") parts.push("Up and down only");
  else parts.push(free ? "Free (Alt)" : "Snap 1 b");
  return parts.join(" · ");
}

/**
 * The route point before a saved waypoint used as a fix, for the course and distance readout:
 * from its first user, in the server's order of SIDs, STARs and approaches. A SID's first point
 * follows its departure zone's centre. Returns `{name, x, z}` or null.
 */
export function previousRoutePoint(fixId, { procedures = [], approaches = [], zones = [], fixes = [] } = {}) {
  const byId = new Map(fixes.map(fix => [fix.id, fix]));
  const ordered = [...procedures.filter(procedure => procedure.kind === "sid"), ...procedures.filter(procedure => procedure.kind === "star")];
  for (const procedure of ordered) {
    const points = procedure.points ?? [];
    const index = points.findIndex(point => point.fixId === fixId);
    if (index < 0) continue;
    if (index > 0) {
      const previous = byId.get(points[index - 1].fixId) ?? points[index - 1];
      if (Number.isFinite(previous.x)) return { name: previous.name ?? "", x: previous.x, z: previous.z };
    } else if (procedure.kind === "sid") {
      const zone = zones.find(candidate => candidate.id === procedure.zoneId);
      if (zone) return { name: zone.name, x: zone.x, z: zone.z };
    }
  }
  for (const approach of approaches) {
    const index = (approach.gates ?? []).findIndex(gate => gate.fixId === fixId);
    if (index > 0) {
      const previous = approach.gates[index - 1];
      return { name: previous.name, x: previous.x, z: previous.z };
    }
  }
  return null;
}

/**
 * Undo and redo for saved map edits. Each entry is `{key, before, after, revision, ...}`: the item,
 * its geometry before and after, and the revision (or, for a waypoint, the content signature) the
 * last save left it at. An entry applies only while the item is still at that revision: if
 * someone else saved it since, undoing would overwrite their change, so it is refused.
 */
export class EditHistory {
  constructor(limit = 50) {
    this.limit = limit;
    this.undoStack = [];
    this.redoStack = [];
  }

  get canUndo() { return this.undoStack.length > 0; }
  get canRedo() { return this.redoStack.length > 0; }

  /** Records a new saved edit. A new edit clears what could be redone. */
  record(entry) {
    this.undoStack.push(entry);
    if (this.undoStack.length > this.limit) this.undoStack.shift();
    this.redoStack.length = 0;
  }

  /** The entry Ctrl+Z (`"undo"`) or Ctrl+Shift+Z (`"redo"`) would apply, or null. */
  peek(direction) {
    return (direction === "undo" ? this.undoStack : this.redoStack).at(-1) ?? null;
  }

  /** The geometry `direction` restores for `entry`. */
  static target(entry, direction) {
    return direction === "undo" ? entry.before : entry.after;
  }

  /**
   * Why `entry` can't be undone (or redone, with `direction` "redo") while its item is at `current`
   * (its revision or signature, or undefined when the item is gone), or null when it can.
   */
  static conflict(entry, current, direction = "undo") {
    if (current === undefined || current === null) {
      return `${entry.name} no longer exists, so the edit can't be ${direction === "undo" ? "undone" : "redone"}`;
    }
    return current !== entry.revision ? EditHistory.changed(entry, direction) : null;
  }

  /** The refusal when someone else saved the item after `entry`. */
  static changed(entry, direction = "undo") {
    return `${entry.name} changed since this edit, probably saved by someone else. ${
      direction === "undo" ? "Undo" : "Redo"} was refused so their change stays`;
  }

  /** Moves the top entry of `direction` to the other stack after it was saved at `revision`. */
  settle(direction, revision) {
    const [from, to] = direction === "undo" ? [this.undoStack, this.redoStack] : [this.redoStack, this.undoStack];
    const entry = from.pop();
    if (!entry) return;
    entry.revision = revision;
    to.push(entry);
  }

  /** Drops the top entry of `direction`, after it was refused. */
  discard(direction) {
    (direction === "undo" ? this.undoStack : this.redoStack).pop();
  }

  clear() {
    this.undoStack.length = 0;
    this.redoStack.length = 0;
  }
}

/** A saved waypoint's content signature, which stands in for a revision in undo. */
export function waypointSignature(marker) {
  if (!marker) return undefined;
  const { label, category, x, y, z } = marker;
  return JSON.stringify([label, category, x, y, z]);
}
