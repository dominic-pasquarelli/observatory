/**
 * Canvas drawing for SIDs, STARs and their fixes (docs/NAVIGATION.md#airfields-sids-and-stars). Like
 * navigation-draw.js, each function draws world geometry through a `project(point) => {x, y}`
 * callback, so the same code serves the overhead map and the 3D view.
 *
 * A SID is a solid pink line and a STAR a dashed violet one, both with chevrons along the
 * direction of flight, so neither is mistaken for the teal approach route or for each other. A
 * fix is a triangle at the waypoint's own position. Names appear once a fix is far enough from
 * its neighbours on screen, and constraint labels when zoomed in further; the selected
 * procedure always shows both. Drawing happens only when the map is invalidated: nothing here
 * schedules a frame.
 */
import { legDrawPoints, pointAt } from "./navigation-geometry.js";
import { mapLabel, navigationColors, strokePath, visible } from "./navigation-draw.js";
import { constraintLabels, kindNames } from "./procedures.js";

export const procedureColors = Object.freeze({ sid: "#ff8fd0", star: "#aaa3ff", fix: "#e6eef2" });
const dashes = Object.freeze({ sid: [], star: [9, 5] });
/** Map pixels per block from which every fix is named, and from which constraints are labelled. */
export const nameScale = .6;
export const constraintScale = 1.5;
/** For the selected procedure, constraints appear from this scale. */
const selectedConstraintScale = .3;
const order = { dim: 0, normal: 1, selected: 2 };

function trace(context, points) {
  context.beginPath();
  points.forEach((point, index) => index ? context.lineTo(point.x, point.y) : context.moveTo(point.x, point.y));
}

/** Screen pixels per block around a world point, or 0 when it can't be projected. */
export function pixelsPerBlock(project, point) {
  const centre = project(point);
  const east = project({ x: point.x + 8, y: point.y, z: point.z });
  const south = project({ x: point.x, y: point.y, z: point.z + 8 });
  if (!centre || !east || !south) return 0;
  return Math.max(Math.hypot(east.x - centre.x, east.y - centre.y), Math.hypot(south.x - centre.x, south.y - centre.y)) / 8;
}

/** A chevron pointing along a leg at its middle, when the leg is long enough on screen. */
function chevron(context, project, leg, color, width) {
  const middle = project(pointAt(leg, .5));
  const ahead = project(pointAt(leg, .5 + Math.min(.05, 4 / Math.max(leg.length, 1))));
  const start = project(leg.start), end = project(leg.end);
  if (!middle || !ahead || !start || !end || Math.hypot(end.x - start.x, end.y - start.y) < 44) return null;
  const length = Math.hypot(ahead.x - middle.x, ahead.y - middle.y);
  if (length < 1e-6) return null;
  const ux = (ahead.x - middle.x) / length, uy = (ahead.y - middle.y) / length;
  context.beginPath();
  context.moveTo(middle.x - ux * 5 - uy * 4.5, middle.y - uy * 5 + ux * 4.5);
  context.lineTo(middle.x + ux * 2, middle.y + uy * 2);
  context.lineTo(middle.x - ux * 5 + uy * 4.5, middle.y - uy * 5 - ux * 4.5);
  context.setLineDash([]);
  strokePath(context, color, width);
  return middle;
}

function fixSymbol(context, point, color, filled) {
  context.beginPath();
  context.moveTo(point.x, point.y - 6.5);
  context.lineTo(point.x + 5.8, point.y + 3.6);
  context.lineTo(point.x - 5.8, point.y + 3.6);
  context.closePath();
  context.fillStyle = filled ? color : navigationColors.outline;
  context.fill();
  strokePath(context, color, 1.5);
}

/**
 * Draws procedures and the fixes they use. Each entry of `procedures` is `{id, kind, name,
 * emphasis, route}`, with `emphasis` one of "selected", "normal" or "dim" and `route` from
 * procedureRoute(). `fixes` maps a fix ID to its waypoint (`name`, `x`, `y`, `z`), where its symbol
 * goes; `selectedFixId` is the fix whose waypoint is selected. Records `{type: "procedure", id}`
 * at each leg's middle and `{type: "waypoint", id: "manual/<fix>"}` at each fix in `hits`.
 * Returns the IDs of the fixes drawn, so the waypoint layer can leave them to this one.
 */
export function drawProcedures(context, project, view, procedures, { fixes = new Map(), selectedFixId = null, threeD = false,
  hits = [] } = {}) {
  const drawn = new Set();
  if (!procedures.length) return drawn;
  context.save();
  context.lineCap = context.lineJoin = "round";
  const sorted = [...procedures].sort((a, b) => order[a.emphasis] - order[b.emphasis]);
  // Each fix collects how it is used: the strongest emphasis, and each use's constraints.
  const uses = new Map();
  for (const procedure of sorted) {
    const { kind, route, emphasis } = procedure;
    const color = procedureColors[kind];
    const selected = emphasis === "selected";
    const width = selected ? 2.6 : 1.6;
    context.globalAlpha = emphasis === "dim" ? .42 : 1;
    for (const leg of route.legs) {
      trace(context, legDrawPoints(leg).map(project));
      context.setLineDash(leg.invalid ? [3, 4] : dashes[kind]);
      strokePath(context, leg.invalid ? navigationColors.active : color, width);
      const middle = chevron(context, project, leg, color, selected ? 1.8 : 1.4);
      if (middle && visible(middle, view)) hits.push({ type: "procedure", id: procedure.id, x: middle.x, y: middle.y });
    }
    context.setLineDash([]);
    for (const point of route.points) {
      if (!point.fixId) continue;
      const use = uses.get(point.fixId) ?? { emphasis: "dim", labels: [], kinds: new Set(), point };
      if (order[emphasis] > order[use.emphasis]) Object.assign(use, { emphasis, color, point });
      if (emphasis !== "dim") use.labels.push({ text: constraintLabels(point).join("  "), color, selected });
      use.kinds.add(kind);
      uses.set(point.fixId, use);
    }
    if (selected && route.legs.length) {
      const leg = route.legs[Math.floor((route.legs.length - 1) / 2)];
      const middle = project(pointAt(leg, .5));
      if (visible(middle, view)) mapLabel(context, view.width, middle.x + 2, middle.y + 15, `${procedure.name} · ${kindNames[kind]}`, color);
    }
  }
  context.globalAlpha = 1;
  // Fixes are drawn above every line, the selected procedure's last so their labels win.
  const cells = new Set();
  const entries = [...uses.entries()].sort((a, b) => order[a[1].emphasis] - order[b[1].emphasis]);
  for (const [fixId, use] of entries) {
    const fix = fixes.get(fixId) ?? use.point;
    const position = { x: fix.x, y: fix.y, z: fix.z };
    const point = project(position);
    if (!visible(point, view)) continue;
    drawn.add(fixId);
    const chosen = selectedFixId === fixId;
    const selected = use.emphasis === "selected" || chosen;
    const symbolColor = use.emphasis === "dim" ? "#8b989f" : procedureColors.fix;
    // In 3D a fix whose nominal altitude differs from its own height is joined to the route.
    if (threeD && use.emphasis !== "dim" && Math.abs(use.point.nominalAltitude - fix.y) >= .5) {
      const onRoute = project({ x: fix.x, y: use.point.nominalAltitude, z: fix.z });
      if (onRoute) {
        context.beginPath();
        context.moveTo(point.x, point.y);
        context.lineTo(onRoute.x, onRoute.y);
        context.setLineDash([2, 3]);
        context.strokeStyle = use.color ?? procedureColors.fix;
        context.lineWidth = 1;
        context.stroke();
        context.setLineDash([]);
      }
    }
    fixSymbol(context, point, symbolColor, chosen);
    hits.push({ type: "waypoint", id: "manual/" + fixId, x: point.x, y: point.y });
    const scale = pixelsPerBlock(project, position);
    const cell = Math.floor(point.x / 126) + "/" + Math.floor(point.y / 23);
    if (!selected && (scale < nameScale || use.emphasis === "dim" || cells.has(cell))) continue;
    cells.add(cell);
    mapLabel(context, view.width, point.x, point.y, fix.name ?? use.point.name, symbolColor);
    // Constraints show for the selected procedure, or when every visible use of the fix agrees.
    const shown = use.labels.filter(label => label.selected);
    const candidates = shown.length ? shown : use.labels;
    const texts = new Set(candidates.map(label => label.text));
    const text = texts.size === 1 ? candidates[0].text : "";
    if (text && scale >= (shown.length ? selectedConstraintScale : constraintScale)) {
      cells.add(Math.floor(point.x / 126) + "/" + Math.floor((point.y + 19) / 23));
      mapLabel(context, view.width, point.x, point.y + 19, text, candidates[0].color);
    }
  }
  context.restore();
  return drawn;
}
