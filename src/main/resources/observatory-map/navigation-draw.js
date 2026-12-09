/**
 * Canvas drawing for navigation: approach legs, landing zones, obstructions, the approach tunnel,
 * the flight-path vector and predicted conflicts. Each function draws world geometry through a
 * `project(point) => {x, y}` callback, so the same code serves the overhead map and the 3D view
 * (which projects onto the 2D overlay canvas above the WebGL terrain). Pass `threeD` when the
 * projection uses height, so volumes show their floor and ceiling.
 */
import { circlePoints, legDrawPoints } from "./navigation-geometry.js";

export const navigationColors = Object.freeze({
  route: "#80e6cc", active: "#f2bd75", zone: "#85c9ff", obstruction: "#ff9a86", conflict: "#ff5c50",
  tunnel: "#d7a8ff", flight: "#a9f59a", outline: "#10191f"
});
const angle = Math.PI / 180;

/** Whether a viewport point is on screen or within `margin` pixels of it. */
export function visible(point, { width, height }, margin = 18) {
  return !!point && point.x >= -margin && point.x <= width + margin && point.y >= -margin && point.y <= height + margin;
}

/** Strokes the current path twice: a dark casing, then `color`. */
export function strokePath(context, color, width) {
  context.strokeStyle = navigationColors.outline;
  context.lineWidth = width + 2.5;
  context.stroke();
  context.strokeStyle = color;
  context.lineWidth = width;
  context.stroke();
}

/** A short label in a dark pill to the right of `x`, `y`, or to its left near the right edge. */
export function mapLabel(context, screenWidth, x, y, label, color) {
  context.font = "600 11px system-ui";
  const width = Math.min(160, context.measureText(label).width + 13);
  const left = x + width + 12 <= screenWidth ? x + 11 : x - width - 11;
  context.beginPath();
  context.roundRect(left, y - 9, width, 18, 4);
  context.fillStyle = "rgba(14, 24, 29, .94)";
  context.fill();
  context.fillStyle = color;
  context.textBaseline = "middle";
  context.fillText(label, left + 6, y, width - 12);
}

function trace(context, points, close = false) {
  context.beginPath();
  points.forEach((point, index) => index ? context.lineTo(point.x, point.y) : context.moveTo(point.x, point.y));
  if (close) context.closePath();
}

function rgba(hex, alpha) {
  const value = Number.parseInt(hex.slice(1), 16);
  return `rgba(${value >> 16 & 255}, ${value >> 8 & 255}, ${value & 255}, ${alpha})`;
}

/** The convex hull of screen points, counter-clockwise, by the monotone chain. */
export function convexHull(points) {
  const sorted = [...points].sort((a, b) => a.x - b.x || a.y - b.y);
  if (sorted.length < 3) return sorted;
  const cross = (o, a, b) => (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x);
  const lower = [], upper = [];
  for (const point of sorted) {
    while (lower.length >= 2 && cross(lower.at(-2), lower.at(-1), point) <= 0) lower.pop();
    lower.push(point);
  }
  for (const point of sorted.reverse()) {
    while (upper.length >= 2 && cross(upper.at(-2), upper.at(-1), point) <= 0) upper.pop();
    upper.push(point);
  }
  return lower.slice(0, -1).concat(upper.slice(0, -1));
}

/**
 * Draws each leg along its shape, arcs as smooth curves. The leg reaching `activeGate` is drawn
 * brighter. A leg that can't be built (`invalid`, while editing) is a dashed straight stand-in.
 */
export function drawRouteLegs(context, project, legs, { activeGate = -1 } = {}) {
  context.save();
  context.lineCap = context.lineJoin = "round";
  for (const leg of legs) {
    trace(context, legDrawPoints(leg).map(project));
    if (leg.invalid) context.setLineDash([5, 5]);
    strokePath(context, leg.invalid ? navigationColors.active : navigationColors.route, leg.gate === activeGate ? 2.4 : 1.8);
    context.setLineDash([]);
  }
  context.restore();
}

/**
 * Landing zones as rings on their touchdown surface, with a touchdown cross at the centre and a
 * tick toward the preferred heading. `routeZoneId` is the selected approach's zone, drawn in the
 * route colour. `highlightIds` are zones drawn emphasised too, such as the selected airfield's.
 * Records each centre in `hits` as `{type: "zone", id, x, y}`.
 */
export function drawZones(context, project, view, zones, { selectedId = null, hoveredId = null, routeZoneId = null,
  highlightIds = null, hits = [] } = {}) {
  context.save();
  context.lineCap = context.lineJoin = "round";
  for (const zone of zones) {
    const center = project(zone);
    const ring = circlePoints(zone.x, zone.y, zone.z, zone.radius, 72).map(project);
    const near = ring.some(point => visible(point, view)) || visible(center, view);
    if (!near) continue;
    const color = zone.id === routeZoneId ? navigationColors.route : navigationColors.zone;
    const emphasis = zone.id === selectedId || zone.id === hoveredId || !!highlightIds?.has(zone.id);
    trace(context, ring, true);
    context.fillStyle = rgba(color, emphasis ? .2 : .1);
    context.fill();
    strokePath(context, color, emphasis ? 2.2 : 1.5);
    if (Number.isFinite(zone.headingDegrees)) {
      const heading = zone.headingDegrees * angle;
      const reach = (radius) => project({ x: zone.x + Math.sin(heading) * radius, y: zone.y, z: zone.z - Math.cos(heading) * radius });
      const inner = reach(zone.radius * .55), outer = reach(zone.radius * 1.3);
      context.beginPath();
      context.moveTo(inner.x, inner.y);
      context.lineTo(outer.x, outer.y);
      strokePath(context, color, 1.8);
      const length = Math.hypot(outer.x - inner.x, outer.y - inner.y);
      if (length > 6) {
        const ux = (outer.x - inner.x) / length, uy = (outer.y - inner.y) / length;
        context.beginPath();
        context.moveTo(outer.x - ux * 7 - uy * 4, outer.y - uy * 7 + ux * 4);
        context.lineTo(outer.x, outer.y);
        context.lineTo(outer.x - ux * 7 + uy * 4, outer.y - uy * 7 - ux * 4);
        strokePath(context, color, 1.8);
      }
    }
    context.beginPath();
    context.arc(center.x, center.y, 5, 0, Math.PI * 2);
    context.fillStyle = navigationColors.outline;
    context.fill();
    context.beginPath();
    context.moveTo(center.x - 4, center.y);
    context.lineTo(center.x + 4, center.y);
    context.moveTo(center.x, center.y - 4);
    context.lineTo(center.x, center.y + 4);
    context.strokeStyle = color;
    context.lineWidth = 1.6;
    context.stroke();
    if (visible(center, view)) {
      hits.push({ type: "zone", id: zone.id, x: center.x, y: center.y });
      // The label sits below the ring, clear of the touchdown cross and the heading tick.
      const below = Math.max(center.y + 12, ...ring.map(point => point.y)) + 11;
      if (emphasis || zones.length <= 24) mapLabel(context, view.width, center.x - 11, below, zone.name, color);
    }
  }
  context.restore();
}

/** The world outline points of a shape grown by `margin` blocks on every side, at its floor and ceiling. */
function shapeRings(shape, margin) {
  const minY = shape.minY - margin, maxY = shape.maxY + margin;
  if (shape.type === "cylinder") {
    const radius = shape.radius + margin;
    return [circlePoints(shape.x, minY, shape.z, radius, 40), circlePoints(shape.x, maxY, shape.z, radius, 40)];
  }
  const corners = y => [{ x: shape.minX - margin, y, z: shape.minZ - margin }, { x: shape.maxX + margin, y, z: shape.minZ - margin },
    { x: shape.maxX + margin, y, z: shape.maxZ + margin }, { x: shape.minX - margin, y, z: shape.maxZ + margin },
    { x: shape.minX - margin, y, z: shape.minZ - margin }];
  return [corners(minY), corners(maxY)];
}

/** The horizontal centre and ceiling of a shape, where its label and hit point go. */
export function shapeTop(shape) {
  if (shape.type === "cylinder") return { x: shape.x, y: shape.maxY, z: shape.z };
  return { x: (shape.minX + shape.maxX) / 2, y: shape.maxY, z: (shape.minZ + shape.maxZ) / 2 };
}

/**
 * Obstructions as translucent volumes: the projected silhouette is filled, the ceiling and floor
 * outlined, and the warning buffer shown as a faint dashed silhouette around it. Overhead, the
 * silhouette is the footprint. `conflictIds` holds obstructions with a predicted conflict.
 * Records each top centre in `hits` as `{type: "obstruction", id, x, y}`.
 */
export function drawObstructions(context, project, view, obstructions, { selectedId = null, hoveredId = null,
  conflictIds = new Set(), threeD = false, hits = [] } = {}) {
  context.save();
  context.lineCap = context.lineJoin = "round";
  for (const obstruction of obstructions) {
    const shape = obstruction.shape;
    const [floor, ceiling] = shapeRings(shape, 0).map(ring => ring.map(project));
    const silhouette = convexHull([...floor, ...ceiling]);
    const buffer = obstruction.buffer > 0
      ? convexHull(shapeRings(shape, obstruction.buffer).flat().map(project)) : null;
    if (![...silhouette, ...(buffer ?? [])].some(point => visible(point, view, 64))) continue;
    const conflict = conflictIds.has(obstruction.id);
    const emphasis = conflict || obstruction.id === selectedId || obstruction.id === hoveredId;
    const color = conflict ? navigationColors.conflict : navigationColors.obstruction;
    if (buffer) {
      trace(context, buffer, true);
      context.fillStyle = rgba(color, conflict ? .08 : .035);
      context.fill();
      context.setLineDash([3, 5]);
      context.strokeStyle = rgba(color, conflict ? .8 : .45);
      context.lineWidth = 1;
      context.stroke();
      context.setLineDash([]);
    }
    trace(context, silhouette, true);
    context.fillStyle = rgba(color, conflict ? .3 : emphasis ? .24 : .16);
    context.fill();
    strokePath(context, color, emphasis ? 2.2 : 1.4);
    if (threeD) {
      trace(context, ceiling);
      context.strokeStyle = rgba(color, .9);
      context.lineWidth = 1.2;
      context.stroke();
      trace(context, floor);
      context.setLineDash([2, 4]);
      context.strokeStyle = rgba(color, .55);
      context.stroke();
      context.setLineDash([]);
    }
    const top = project(shapeTop(shape));
    if (visible(top, view)) {
      hits.push({ type: "obstruction", id: obstruction.id, x: top.x, y: top.y });
      if (emphasis || obstructions.length <= 24) mapLabel(context, view.width, top.x, top.y, obstruction.name, color);
    }
  }
  context.restore();
}

function frameCorners(frame, halfWidth, halfHeight) {
  const course = (frame.courseDegrees ?? 0) * angle;
  const rx = Math.cos(course), rz = Math.sin(course);
  return [[-1, -1], [1, -1], [1, 1], [-1, 1]].map(([side, up]) => ({
    x: frame.x + rx * halfWidth * side, y: frame.y + halfHeight * up, z: frame.z + rz * halfWidth * side
  }));
}

/**
 * The approach tunnel from tunnelFrames(): in 3D a corridor of frames sized by the gates'
 * tolerances and joined by rails; overhead a ribbon as wide as the horizontal tolerance. Frames
 * fade with distance ahead.
 */
export function drawTunnel(context, project, view, frames, { threeD = false } = {}) {
  if (frames.length < 2) return;
  context.save();
  context.lineCap = context.lineJoin = "round";
  const color = navigationColors.tunnel;
  if (!threeD) {
    const left = frames.map(frame => project(frameCorners(frame, frame.halfWidth, 0)[0]));
    const right = frames.map(frame => project(frameCorners(frame, frame.halfWidth, 0)[1]));
    trace(context, [...left, ...right.reverse()], true);
    context.fillStyle = rgba(color, .14);
    context.fill();
    for (const edge of [left, right]) {
      trace(context, edge);
      context.strokeStyle = color;
      context.lineWidth = 1.4;
      context.stroke();
    }
    context.restore();
    return;
  }
  const rings = frames.map(frame => frameCorners(frame, frame.halfWidth, frame.halfHeight).map(project));
  for (let index = rings.length - 1; index >= 0; index--) {
    const fade = .3 + .65 * (1 - index / rings.length);
    const ring = rings[index];
    if (!ring.some(point => visible(point, view, 32))) continue;
    if (index + 1 < rings.length) {
      context.beginPath();
      for (let corner = 0; corner < 4; corner++) {
        context.moveTo(ring[corner].x, ring[corner].y);
        context.lineTo(rings[index + 1][corner].x, rings[index + 1][corner].y);
      }
      context.strokeStyle = rgba(color, fade * .45);
      context.lineWidth = 1;
      context.stroke();
    }
    trace(context, ring, true);
    context.fillStyle = rgba(color, fade * .06);
    context.fill();
    context.strokeStyle = rgba(color, fade);
    context.lineWidth = index === 0 ? 2 : 1.3;
    context.stroke();
  }
  context.restore();
}

/**
 * The flight-path vector and predicted track: a dashed line along `track` (world points with `t`
 * in seconds, a dot each second) and the flight-path symbol at `vector`, where the current velocity
 * leads. `position` is the craft.
 */
export function drawFlightPath(context, project, view, { position, vector, track = [] }) {
  context.save();
  context.lineCap = context.lineJoin = "round";
  const color = navigationColors.flight;
  if (track.length >= 2) {
    trace(context, track.map(project));
    context.setLineDash([6, 5]);
    strokePath(context, color, 1.5);
    context.setLineDash([]);
    for (const point of track) {
      if (point.t <= 0 || Math.abs(point.t - Math.round(point.t)) > 1e-6) continue;
      const screen = project(point);
      context.beginPath();
      context.arc(screen.x, screen.y, Math.round(point.t) % 5 === 0 ? 3 : 1.8, 0, Math.PI * 2);
      context.fillStyle = color;
      context.fill();
    }
  }
  if (position && vector) {
    const from = project(position), to = project(vector);
    if (visible(to, view)) {
      const length = Math.hypot(to.x - from.x, to.y - from.y);
      if (length > 14) {
        context.beginPath();
        context.moveTo(from.x, from.y);
        context.lineTo(to.x - (to.x - from.x) / length * 8, to.y - (to.y - from.y) / length * 8);
        context.strokeStyle = rgba(color, .55);
        context.lineWidth = 1;
        context.stroke();
      }
      context.beginPath();
      context.arc(to.x, to.y, 6, 0, Math.PI * 2);
      context.moveTo(to.x - 6, to.y);
      context.lineTo(to.x - 14, to.y);
      context.moveTo(to.x + 6, to.y);
      context.lineTo(to.x + 14, to.y);
      context.moveTo(to.x, to.y - 6);
      context.lineTo(to.x, to.y - 11);
      strokePath(context, color, 1.8);
    }
  }
  context.restore();
}

/** Marks each predicted conflict's entry point with a cross and its time to entry. */
export function drawConflicts(context, project, view, conflicts, format) {
  context.save();
  for (const conflict of conflicts) {
    if (!conflict.entry) continue;
    const point = project(conflict.entry);
    if (!visible(point, view)) continue;
    context.beginPath();
    context.moveTo(point.x - 6, point.y - 6);
    context.lineTo(point.x + 6, point.y + 6);
    context.moveTo(point.x + 6, point.y - 6);
    context.lineTo(point.x - 6, point.y + 6);
    strokePath(context, navigationColors.conflict, 2.2);
    mapLabel(context, view.width, point.x + 2, point.y,
      conflict.inside ? "Inside " + conflict.name : conflict.name + " · " + format(conflict.secondsToEntry), navigationColors.conflict);
  }
  context.restore();
}
