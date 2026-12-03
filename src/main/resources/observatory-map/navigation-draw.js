/**
 * Canvas drawing for navigation: approach legs, landing zones, obstructions and predicted
 * conflicts. Each function draws world geometry through a
 * `project(point) => {x, y}` callback, so the same code serves the overhead map and the 3D view
 * (which projects onto the 2D overlay canvas above the WebGL terrain). Pass `threeD` when the
 * projection uses height, so volumes show their floor and ceiling.
 */
import { circlePoints, legDrawPoints } from "./navigation-geometry.js";

export const navigationColors = Object.freeze({
  route: "#80e6cc", active: "#f2bd75", zone: "#85c9ff", obstruction: "#ff9a86", conflict: "#ff5c50",
  outline: "#10191f"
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
 * route colour. Records each centre in `hits` as `{type: "zone", id, x, y}`.
 */
export function drawZones(context, project, view, zones, { selectedId = null, hoveredId = null, routeZoneId = null,
  hits = [] } = {}) {
  context.save();
  context.lineCap = context.lineJoin = "round";
  for (const zone of zones) {
    const center = project(zone);
    const ring = circlePoints(zone.x, zone.y, zone.z, zone.radius, 72).map(project);
    const near = ring.some(point => visible(point, view)) || visible(center, view);
    if (!near) continue;
    const color = zone.id === routeZoneId ? navigationColors.route : navigationColors.zone;
    const emphasis = zone.id === selectedId || zone.id === hoveredId;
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
